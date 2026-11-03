package org.egov.mdms.ledger.sync;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

import org.egov.mdms.ledger.access.AccessService;
import org.egov.mdms.ledger.config.LedgerProperties;
import org.egov.mdms.ledger.git.GitException;
import org.egov.mdms.ledger.git.GitIdentity;
import org.egov.mdms.ledger.git.LedgerRepository;
import org.egov.mdms.ledger.git.LedgerRepository.Change;
import org.egov.mdms.ledger.git.LedgerRepository.CommitResult;
import org.egov.mdms.ledger.git.LedgerRepository.PushOutcome;
import org.egov.mdms.ledger.mdms.MdmsClient;
import org.egov.mdms.ledger.snapshot.SnapshotLayout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;

import jakarta.annotation.PreDestroy;

/**
 * Pulls the full current state of the cluster's MDMS (schemas + data, every tenant) into
 * {@code mdms-leader-data/<env>/} and commits the difference. The first run is the initial
 * import; later runs record anything that changed on the server, including changes made
 * outside this tool.
 */
@Service
public class SyncService {

    private static final Logger log = LoggerFactory.getLogger(SyncService.class);
    private static final String TENANT_SCHEMA = "tenant.tenants";
    private static final int MAX_ATTEMPTS = 3;

    private final LedgerProperties properties;
    private final MdmsClient mdmsClient;
    private final LedgerRepository repository;
    private final SnapshotLayout layout;
    private final AccessService accessService;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> new Thread(r, "ledger-sync"));

    private volatile SyncJob current;

    public SyncService(LedgerProperties properties, MdmsClient mdmsClient, LedgerRepository repository,
                       SnapshotLayout layout, AccessService accessService) {
        this.properties = properties;
        this.mdmsClient = mdmsClient;
        this.repository = repository;
        this.layout = layout;
        this.accessService = accessService;
    }

    /** Starts a sync in the background; if one is already running, returns that one. */
    public synchronized SyncJob start() {
        if (current != null && current.state() == SyncJob.State.RUNNING) {
            return current;
        }
        GitIdentity identity = accessService.requireIdentity();
        SyncJob job = SyncJob.running(UUID.randomUUID().toString(), properties.clusterEnvName(), identity.githubLogin());
        current = job;
        executor.submit(() -> current = run(job, identity));
        return job;
    }

    public SyncJob current() {
        return current;
    }

    /** Runs a sync on the calling thread. Retries from scratch if someone else pushed first. */
    SyncJob run(SyncJob job, GitIdentity identity) {
        try {
            return repository.exclusively(Duration.ofMinutes(2), () -> {
                for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
                    SyncJob result = attempt(job, identity);
                    if (result != null) {
                        return result;
                    }
                    log.info("Push rejected because the ledger moved on; re-syncing (attempt {}/{})", attempt + 1, MAX_ATTEMPTS);
                }
                return job.failed("The ledger repo kept changing while syncing; try again in a moment.");
            });
        } catch (Throwable e) {
            // Catch everything (OutOfMemoryError included): anything that escapes here is swallowed
            // by the executor and the job would show "Sync in progress" until the tool restarts.
            log.error("Sync failed", e);
            String reason = e instanceof OutOfMemoryError
                    ? "The tool ran out of memory while syncing. Give Docker more memory and try again."
                    : e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return job.failed(reason);
        }
    }

    /** One full pass. Returns null when the push was rejected as stale. */
    private SyncJob attempt(SyncJob job, GitIdentity identity) {
        repository.refresh();
        boolean initial = !Files.isDirectory(repository.envDir());

        String rootTenant = properties.mdms().tenantId();
        List<JsonNode> schemas = mdmsClient.searchSchemas(rootTenant);
        List<String> tenants = tenantsToSync(rootTenant, schemas);

        int records = writeSnapshot(schemas, tenants);

        CommitResult commit = repository.commitAndPush(identity,
                changes -> commitMessage(initial, changes, tenants, schemas.size(), records, identity));
        if (commit == null) {
            return job.succeeded(tenants, schemas.size(), records, 0, 0, 0, null,
                    "Already up to date: the ledger matches MDMS on " + properties.clusterEnvName());
        }
        if (commit.outcome() == PushOutcome.REJECTED_STALE) {
            return null;
        }
        int added = count(commit.changes(), 'A');
        int modified = count(commit.changes(), 'M');
        int removed = count(commit.changes(), 'D');
        return job.succeeded(tenants, schemas.size(), records, added, modified, removed, commit.sha(),
                (initial ? "Initial import" : "Sync") + " committed: " + added + " added, " + modified + " modified, " + removed + " removed");
    }

    /** The state tenant plus every tenant listed in tenant.tenants, if that master exists. */
    private List<String> tenantsToSync(String rootTenant, List<JsonNode> schemas) {
        Set<String> tenants = new LinkedHashSet<>();
        tenants.add(rootTenant);
        boolean hasTenantMaster = schemas.stream().anyMatch(s -> TENANT_SCHEMA.equals(s.path("code").asText()));
        if (hasTenantMaster) {
            for (JsonNode row : mdmsClient.searchData(rootTenant, TENANT_SCHEMA)) {
                String code = row.path("data").path("code").asText("");
                if (!code.isBlank()) {
                    tenants.add(code);
                }
            }
        }
        return new ArrayList<>(tenants);
    }

    /**
     * Makes the environment folder hold exactly what MDMS returns; Git then works out what was
     * added, changed or removed. Rows are written page by page as they arrive (never all held in
     * memory), files whose content did not change are left untouched (so `git add` can skip them),
     * and files for records no longer on the server are deleted at the end.
     * Returns the number of data records written.
     */
    private int writeSnapshot(List<JsonNode> schemas, List<String> tenants) {
        Path envDir = repository.envDir();
        Map<String, String> owners = new HashMap<>();
        Set<String> written = new HashSet<>();
        for (JsonNode schema : schemas) {
            String path = layout.schemaPath(schema.path("tenantId").asText(), schema.path("code").asText());
            write(envDir, path, schema, schema.path("code").asText(), owners, written);
        }
        // MDMS falls back to a parent tenant when a tenant has no rows of its own, so the same
        // row can come back for several tenants: de-duplicate by id, file by the row's tenant.
        Set<String> seenIds = new HashSet<>();
        for (String tenant : tenants) {
            mdmsClient.forEachData(tenant, null, row -> {
                if (!seenIds.add(row.path("id").asText())) {
                    return;
                }
                String uniqueIdentifier = row.path("uniqueIdentifier").asText("");
                if (uniqueIdentifier.isBlank()) {
                    uniqueIdentifier = "_by-id_" + row.path("id").asText();
                }
                String path = layout.dataPath(row.path("tenantId").asText(), row.path("schemaCode").asText(), uniqueIdentifier);
                write(envDir, path, row, row.path("id").asText(), owners, written);
            });
        }
        removeFilesNotIn(envDir, written);
        return seenIds.size();
    }

    private void write(Path envDir, String relativePath, JsonNode content, String ownerId, Map<String, String> owners,
                       Set<String> written) {
        // Case-insensitive, as on macOS and Windows: a clash there would overwrite one record with the other.
        String previous = owners.putIfAbsent(relativePath.toLowerCase(Locale.ROOT), ownerId);
        if (previous != null) {
            throw new GitException("Two MDMS records map to the same file " + relativePath + " (" + previous + ", " + ownerId + ")");
        }
        written.add(relativePath);
        Path file = envDir.resolve(relativePath);
        try {
            byte[] bytes = layout.toCanonicalJson(content).getBytes(StandardCharsets.UTF_8);
            if (Files.isRegularFile(file) && Files.size(file) == bytes.length && Arrays.equals(Files.readAllBytes(file), bytes)) {
                return; // unchanged: keep the file (and its timestamps) so git does not re-hash it
            }
            Files.createDirectories(file.getParent());
            Files.write(file, bytes);
        } catch (IOException e) {
            throw new GitException("Cannot write " + file, e);
        }
    }

    /** Deletes every file in the env folder that this sync did not write, then any empty folders. */
    private static void removeFilesNotIn(Path envDir, Set<String> kept) {
        if (!Files.isDirectory(envDir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(envDir)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                if (p.equals(envDir)) {
                    continue;
                }
                if (Files.isDirectory(p)) {
                    try (Stream<Path> children = Files.list(p)) {
                        if (children.findAny().isEmpty()) {
                            Files.delete(p);
                        }
                    }
                } else {
                    String relative = envDir.relativize(p).toString().replace('\\', '/');
                    if (!kept.contains(relative)) {
                        Files.delete(p);
                    }
                }
            }
        } catch (IOException e) {
            throw new GitException("Cannot clean " + envDir, e);
        }
    }

    private String commitMessage(boolean initial, List<Change> changes, List<String> tenants, int schemas, int records,
                                 GitIdentity identity) {
        String env = properties.clusterEnvName();
        String subject = initial
                ? "sync(" + env + "): initial import of " + schemas + " schemas, " + records + " records"
                : "sync(" + env + "): " + count(changes, 'A') + " added, " + count(changes, 'M') + " modified, "
                        + count(changes, 'D') + " removed";
        return subject + "\n\n"
                + "Pulled the current state of MDMS on cluster \"" + env + "\".\n\n"
                + "Ledger-Action: sync\n"
                + "Cluster-Env: " + env + "\n"
                + "Mdms-Url: " + properties.mdms().baseUrl() + properties.mdms().contextPath() + "\n"
                + "Mdms-Tenants: " + String.join(", ", tenants) + "\n"
                + "Schemas: " + schemas + "\n"
                + "Records: " + records + "\n"
                + "Synced-By: " + identity.githubLogin() + "\n";
    }

    private static int count(List<Change> changes, char status) {
        return (int) changes.stream().filter(c -> c.status() == status).count();
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
