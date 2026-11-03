package org.egov.mdms.ledger.publish;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

import org.egov.mdms.ledger.access.AccessService;
import org.egov.mdms.ledger.config.LedgerProperties;
import org.egov.mdms.ledger.git.GitException;
import org.egov.mdms.ledger.git.GitIdentity;
import org.egov.mdms.ledger.git.LedgerRepository;
import org.egov.mdms.ledger.git.LedgerRepository.CommitResult;
import org.egov.mdms.ledger.git.LedgerRepository.Lock;
import org.egov.mdms.ledger.git.LedgerRepository.PushOutcome;
import org.egov.mdms.ledger.mdms.MdmsClient;
import org.egov.mdms.ledger.snapshot.SnapshotLayout;
import org.egov.mdms.ledger.validation.RecordValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Safe publish of one record:
 * <ol>
 *   <li>validate exactly as MDMS will;</li>
 *   <li>lock the record for every developer (a ref on the shared GitHub repo);</li>
 *   <li>re-read MDMS and refuse if it changed since the user loaded it (no lost updates);</li>
 *   <li>submit to MDMS and wait until the asynchronous write is really in the database;</li>
 *   <li>commit the confirmed record to the ledger as the user (queued if GitHub is down).</li>
 * </ol>
 * MDMS stays the source of truth: it is never rolled back because Git failed.
 */
@Service
public class PublishService {

    private static final Logger log = LoggerFactory.getLogger(PublishService.class);
    private static final int MAX_PUSH_ATTEMPTS = 3;

    public enum Action { CREATE, UPDATE, DEACTIVATE, REACTIVATE }

    public enum Status {
        /** In MDMS and committed to the ledger. */
        PUBLISHED,
        /** In MDMS; the ledger commit is queued and will be pushed automatically. */
        PENDING_LEDGER,
        /** Sent to MDMS but not visible yet; it may still land. Nothing committed. */
        UNCONFIRMED
    }

    /**
     * @param baseLastModifiedTime auditDetails.lastModifiedTime of the server record the user
     *                             started from; required for every action except CREATE
     */
    public record Request(Action action, String tenantId, String schemaCode, String uniqueIdentifier, JsonNode data,
                          Long baseLastModifiedTime, String note) {
    }

    public record Result(Status status, JsonNode record, String commitSha, String message) {
    }

    private final LedgerProperties properties;
    private final MdmsClient mdmsClient;
    private final RecordValidator validator;
    private final LedgerRepository repository;
    private final SnapshotLayout layout;
    private final AccessService accessService;
    private final LedgerOutbox outbox;
    private final Duration confirmTimeout;
    private final Duration pollInterval;
    private final Duration lockTtl;

    public PublishService(LedgerProperties properties, MdmsClient mdmsClient, RecordValidator validator,
                          LedgerRepository repository, SnapshotLayout layout, AccessService accessService,
                          LedgerOutbox outbox,
                          @Value("${ledger.publish.confirm-timeout:PT30S}") Duration confirmTimeout,
                          @Value("${ledger.publish.poll-interval:PT1S}") Duration pollInterval,
                          @Value("${ledger.publish.lock-ttl:PT5M}") Duration lockTtl) {
        this.properties = properties;
        this.mdmsClient = mdmsClient;
        this.validator = validator;
        this.repository = repository;
        this.layout = layout;
        this.accessService = accessService;
        this.outbox = outbox;
        this.confirmTimeout = confirmTimeout;
        this.pollInterval = pollInterval;
        this.lockTtl = lockTtl;
    }

    /**
     * Validation only, for the preview, in the same order as publish: the schema is fetched from
     * MDMS and the data checked against it first; only data that passes is checked against the
     * server (for a new record, that its unique identifier is not taken yet).
     * existingUniqueIdentifier is null for a new record.
     */
    public RecordValidator.Result validate(String tenantId, String schemaCode, JsonNode data, String existingUniqueIdentifier) {
        RecordValidator.Result result = validator.validate(schemaDefinition(schemaCode), tenantId, data, existingUniqueIdentifier);
        if (!result.valid() || existingUniqueIdentifier != null) {
            return result;
        }
        JsonNode existing = mdmsClient.searchRecord(tenantId, schemaCode, result.uniqueIdentifier());
        if (existing == null) {
            return result;
        }
        return new RecordValidator.Result(List.of(new RecordValidator.Problem("", "exists",
                alreadyExists(existing, result.uniqueIdentifier()))), result.uniqueIdentifier());
    }

    public Result publish(Request req) {
        GitIdentity me = accessService.requireIdentity();
        boolean create = req.action() == Action.CREATE;
        if (!create && (req.uniqueIdentifier() == null || req.baseLastModifiedTime() == null)) {
            throw new PublishException.BadRequest("uniqueIdentifier and baseLastModifiedTime are required for " + req.action());
        }
        JsonNode definition = schemaDefinition(req.schemaCode());

        // Validate against what will actually be sent (deactivate/reactivate re-send the current data).
        JsonNode started = create ? null : mdmsClient.searchRecord(req.tenantId(), req.schemaCode(), req.uniqueIdentifier());
        if (!create && started == null) {
            throw new PublishException.NotFound("No record " + req.uniqueIdentifier() + " of " + req.schemaCode()
                    + " at tenant " + req.tenantId() + " on " + properties.clusterEnvName());
        }
        JsonNode data = switch (req.action()) {
            case CREATE, UPDATE -> req.data();
            case DEACTIVATE, REACTIVATE -> started.path("data");
        };
        RecordValidator.Result validation = validator.validate(definition, req.tenantId(), data,
                create ? null : started.path("uniqueIdentifier").asText());
        if (!validation.valid()) {
            throw new PublishException.Invalid(validation);
        }
        String uniqueIdentifier = create ? validation.uniqueIdentifier() : started.path("uniqueIdentifier").asText();
        String lockKey = properties.clusterEnvName() + "/" + req.tenantId() + "/" + req.schemaCode() + "/" + uniqueIdentifier;

        Lock lock = repository.acquireLock(me, lockKey, lockTtl);
        try {
            // Re-read under the lock: this is the compare in compare-and-swap.
            JsonNode current = mdmsClient.searchRecord(req.tenantId(), req.schemaCode(), uniqueIdentifier);
            ObjectNode outgoing = outgoing(req, current, data, uniqueIdentifier);

            JsonNode submitted = create ? mdmsClient.create(outgoing, me.githubLogin()) : mdmsClient.update(outgoing, me.githubLogin());
            log.info("{} submitted to MDMS: {} {} {}", req.action(), req.tenantId(), req.schemaCode(), uniqueIdentifier);

            JsonNode confirmed = awaitPersisted(req.tenantId(), req.schemaCode(), uniqueIdentifier, outgoing,
                    create ? null : lastModified(current));
            if (confirmed == null) {
                return new Result(Status.UNCONFIRMED, submitted, null,
                        "MDMS accepted the change but it is not in the database after " + confirmTimeout.toSeconds()
                                + "s (the persister may be slow or failing). Nothing was committed to the ledger; "
                                + "reload the record later, and run Sync to record it once it lands.");
            }
            return commit(me, req, uniqueIdentifier, confirmed);
        } finally {
            repository.releaseLock(lock);
        }
    }

    /** Builds the MDMS payload, refusing if the server moved on since the user loaded it. */
    private ObjectNode outgoing(Request req, JsonNode current, JsonNode data, String uniqueIdentifier) {
        ObjectNode mdms = mdmsClient.objectMapper().createObjectNode()
                .put("tenantId", req.tenantId())
                .put("schemaCode", req.schemaCode());
        if (req.action() == Action.CREATE) {
            if (current != null) {
                // The table key includes inactive rows, so MDMS's own duplicate check (active only) is not enough.
                throw new PublishException.Conflict(alreadyExists(current, uniqueIdentifier), current);
            }
            mdms.set("data", data);
            mdms.put("isActive", true);
            return mdms;
        }
        if (current == null) {
            throw new PublishException.Conflict("The record was removed from MDMS after you loaded it.", null);
        }
        if (lastModified(current) != req.baseLastModifiedTime()) {
            throw new PublishException.Conflict("Someone changed this record on " + properties.clusterEnvName()
                    + " after you loaded it (last modified by " + current.path("auditDetails").path("lastModifiedBy").asText("?")
                    + "). Review their version, merge, and publish again.", current);
        }
        boolean active = switch (req.action()) {
            case DEACTIVATE -> false;
            case REACTIVATE -> true;
            default -> current.path("isActive").asBoolean(true);
        };
        if (SnapshotLayout.sameJson(current.path("data"), data) && current.path("isActive").asBoolean(true) == active) {
            throw new PublishException.BadRequest("Nothing to publish: your version is identical to the server.");
        }
        mdms.put("id", current.path("id").asText())
                .put("uniqueIdentifier", uniqueIdentifier)
                .put("isActive", active);
        mdms.set("data", data);
        mdms.set("auditDetails", current.path("auditDetails"));
        return mdms;
    }

    /**
     * MDMS writes through Kafka and a persister, so a 202 means nothing yet. Poll until the row
     * holds exactly what we sent (and, for updates, a newer modification time).
     */
    private JsonNode awaitPersisted(String tenantId, String schemaCode, String uniqueIdentifier, JsonNode sent, Long previousModified) {
        Instant deadline = Instant.now().plus(confirmTimeout);
        while (true) {
            JsonNode row = mdmsClient.searchRecord(tenantId, schemaCode, uniqueIdentifier);
            if (row != null
                    && SnapshotLayout.sameJson(row.path("data"), sent.path("data"))
                    && row.path("isActive").asBoolean(true) == sent.path("isActive").asBoolean(true)
                    && (previousModified == null || lastModified(row) > previousModified)) {
                return row;
            }
            if (Instant.now().isAfter(deadline)) {
                return null;
            }
            try {
                Thread.sleep(pollInterval.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
    }

    private Result commit(GitIdentity me, Request req, String uniqueIdentifier, JsonNode confirmed) {
        String path = layout.dataPath(req.tenantId(), req.schemaCode(), uniqueIdentifier);
        String legacyPath = layout.legacyDataPath(req.tenantId(), req.schemaCode(), uniqueIdentifier);
        String content = layout.toCanonicalJson(confirmed);
        String message = commitMessage(me, req, uniqueIdentifier, confirmed);
        try {
            String sha = commitWithRetry(me, path, legacyPath, content, message);
            return new Result(Status.PUBLISHED, confirmed, sha, "Published to " + properties.clusterEnvName() + " and recorded in the ledger.");
        } catch (GitException | LedgerRepository.WorkspaceBusyException e) {
            log.warn("Ledger commit failed, queued for retry: {}", e.getMessage());
            outbox.enqueue(new LedgerOutbox.Pending(path, content, message, me, lastModified(confirmed)));
            return new Result(Status.PENDING_LEDGER, confirmed, null,
                    "Published to " + properties.clusterEnvName() + ". The ledger commit could not be pushed yet ("
                            + e.getMessage() + ") and will be retried automatically.");
        }
    }

    /**
     * Commits one file on top of the latest remote state; another push in between just means retry.
     * A copy of the record under its pre-case-suffix file name (legacyPath) is removed in the same
     * commit, so the record never ends up in the ledger twice.
     */
    String commitWithRetry(GitIdentity me, String path, String legacyPath, String content, String message) {
        return repository.exclusively(Duration.ofSeconds(60), () -> {
            for (int attempt = 1; attempt <= MAX_PUSH_ATTEMPTS; attempt++) {
                repository.refresh();
                if (legacyPath != null && !legacyPath.equals(path)) {
                    repository.deleteEnvFile(legacyPath);
                }
                repository.writeEnvFile(path, content);
                CommitResult result = repository.commitAndPush(me, changes -> message);
                if (result == null) {
                    return null; // the ledger already has exactly this (e.g. a sync recorded it first)
                }
                if (result.outcome() == PushOutcome.PUSHED) {
                    return result.sha();
                }
            }
            throw new GitException("The ledger kept changing; could not push after " + MAX_PUSH_ATTEMPTS + " attempts");
        });
    }

    private String commitMessage(GitIdentity me, Request req, String uniqueIdentifier, JsonNode confirmed) {
        String action = req.action().name().toLowerCase(Locale.ROOT);
        String env = properties.clusterEnvName();
        StringBuilder msg = new StringBuilder()
                .append(action).append('(').append(env).append("): ")
                .append(req.schemaCode()).append(' ').append(uniqueIdentifier).append(" @ ").append(req.tenantId())
                .append("\n\n");
        if (req.note() != null && !req.note().isBlank()) {
            msg.append(req.note().strip()).append("\n\n");
        }
        return msg.append("Ledger-Action: ").append(action).append('\n')
                .append("Cluster-Env: ").append(env).append('\n')
                .append("Tenant: ").append(req.tenantId()).append('\n')
                .append("Schema-Code: ").append(req.schemaCode()).append('\n')
                .append("Unique-Id: ").append(oneLine(uniqueIdentifier)).append('\n')
                .append("Record-Id: ").append(confirmed.path("id").asText()).append('\n')
                .append("Mdms-Last-Modified: ").append(lastModified(confirmed)).append('\n')
                .append("Published-By: ").append(me.githubLogin()).append('\n')
                .toString();
    }

    private JsonNode schemaDefinition(String schemaCode) {
        JsonNode schema = mdmsClient.searchSchema(schemaCode);
        if (schema == null) {
            throw new PublishException.NotFound("Schema " + schemaCode + " does not exist on " + properties.clusterEnvName());
        }
        return schema.path("definition");
    }

    private static String alreadyExists(JsonNode current, String uniqueIdentifier) {
        return current.path("isActive").asBoolean(true)
                ? "A record with unique identifier \"" + uniqueIdentifier + "\" already exists. Open it and update it instead."
                : "An inactive record with unique identifier \"" + uniqueIdentifier + "\" exists. Reactivate it instead of creating a new one.";
    }

    private static long lastModified(JsonNode row) {
        return row.path("auditDetails").path("lastModifiedTime").asLong(0);
    }

    private static String oneLine(String s) {
        return s.replaceAll("[\\r\\n]+", " ");
    }
}
