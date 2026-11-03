package org.egov.mdms.ledger.records;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.egov.mdms.ledger.git.GitException;
import org.egov.mdms.ledger.git.LedgerRepository;
import org.egov.mdms.ledger.git.LedgerRepository.HistoryEntry;
import org.egov.mdms.ledger.git.LedgerRepository.WorkspaceBusyException;
import org.egov.mdms.ledger.mdms.MdmsClient;
import org.egov.mdms.ledger.snapshot.SnapshotLayout;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;

/** Read side: what is in the ledger, its history, and how it compares with the live server. */
@Service
public class RecordService {

    private static final Duration FRESHNESS = Duration.ofSeconds(15);

    public enum Kind { SCHEMA, DATA }

    /** Identifies one file in the ledger. uniqueIdentifier is null for a schema. */
    public record Key(Kind kind, String tenantId, String schemaCode, String uniqueIdentifier) {
    }

    public record SchemaSummary(String schemaCode, String schemaTenantId, Map<String, Integer> recordsByTenant) {
    }

    public record LedgerVersion(JsonNode content, HistoryEntry lastChange) {
    }

    /** The ledger's copy next to the live MDMS copy; inSync is false when they differ (drift). */
    public record RecordView(Key key, LedgerVersion ledger, JsonNode server, String serverError, boolean inSync) {
    }

    private final LedgerRepository repository;
    private final SnapshotLayout layout;
    private final MdmsClient mdmsClient;
    private volatile Instant lastFetch = Instant.EPOCH;

    public RecordService(LedgerRepository repository, SnapshotLayout layout, MdmsClient mdmsClient) {
        this.repository = repository;
        this.layout = layout;
        this.mdmsClient = mdmsClient;
    }

    public List<SchemaSummary> schemas() {
        freshen();
        Map<String, String> schemaTenant = new TreeMap<>();
        for (String path : repository.listFiles("schemas")) {
            String[] p = path.split("/");
            if (p.length == 3) {
                schemaTenant.put(SnapshotLayout.decodeSegment(p[2]), SnapshotLayout.decodeSegment(p[1]));
            }
        }
        Map<String, Map<String, Integer>> counts = new TreeMap<>();
        for (String path : repository.listFiles("data")) {
            String[] p = path.split("/");
            if (p.length == 4) {
                counts.computeIfAbsent(SnapshotLayout.decodeSegment(p[2]), k -> new TreeMap<>())
                        .merge(SnapshotLayout.decodeSegment(p[1]), 1, Integer::sum);
            }
        }
        List<SchemaSummary> result = new ArrayList<>();
        schemaTenant.forEach((code, tenant) -> result.add(new SchemaSummary(code, tenant, counts.getOrDefault(code, Map.of()))));
        // Data whose schema is missing from the ledger still shows up, so nothing is hidden.
        counts.forEach((code, byTenant) -> {
            if (!schemaTenant.containsKey(code)) {
                result.add(new SchemaSummary(code, null, byTenant));
            }
        });
        result.sort(Comparator.comparing(SchemaSummary::schemaCode));
        return result;
    }

    /** Unique identifiers of the records of one schema at one tenant. */
    public List<String> records(String tenantId, String schemaCode) {
        freshen();
        // The folder may still carry the pre-case-suffix name if an older build wrote it last.
        Set<String> dirs = new LinkedHashSet<>(List.of(
                "data/" + seg(tenantId) + "/" + seg(schemaCode),
                "data/" + SnapshotLayout.legacySegment(tenantId) + "/" + SnapshotLayout.legacySegment(schemaCode)));
        Set<String> ids = new TreeSet<>();
        for (String dir : dirs) {
            for (String path : repository.listFiles(dir)) {
                ids.add(SnapshotLayout.decodeSegment(path.substring(path.lastIndexOf('/') + 1)));
            }
        }
        List<String> sorted = new ArrayList<>(ids);
        sorted.sort(String.CASE_INSENSITIVE_ORDER);
        return sorted;
    }

    public RecordView view(Key key) {
        freshen();
        LedgerVersion ledger = ledgerVersion(key);
        JsonNode server = null;
        String serverError = null;
        try {
            server = key.kind() == Kind.SCHEMA ? mdmsClient.searchSchema(key.schemaCode())
                    : mdmsClient.searchRecord(key.tenantId(), key.schemaCode(), key.uniqueIdentifier());
        } catch (RuntimeException e) {
            serverError = e.getMessage();
        }
        boolean inSync = serverError == null && SnapshotLayout.sameJson(ledger == null ? null : ledger.content(), server);
        return new RecordView(key, ledger, server, serverError, inSync);
    }

    public List<HistoryEntry> history(Key key) {
        freshen();
        return repository.history(path(key), 200);
    }

    /** The file as it was at one commit, or null if it did not exist there. */
    public JsonNode version(Key key, String sha) {
        if (!sha.matches("[0-9a-f]{7,40}")) {
            throw new IllegalArgumentException("Not a commit id: " + sha);
        }
        String path = path(key);
        String content = repository.show(sha, path);
        if (content == null) {
            // The file may have had another name then (renamed by a file-name scheme change).
            String oldPath = repository.history(path, 200).stream()
                    .filter(h -> h.sha().startsWith(sha) && !h.path().equals(path))
                    .map(HistoryEntry::path).findFirst().orElse(null);
            content = oldPath == null ? null : repository.show(sha, oldPath);
        }
        return parse(content);
    }

    /**
     * The record's file in the ledger. Uses the current file name, or the pre-case-suffix name
     * when only that exists (the folder was last written by an older build of this tool).
     */
    public String path(Key key) {
        String current = key.kind() == Kind.SCHEMA
                ? layout.schemaPath(key.tenantId(), key.schemaCode())
                : layout.dataPath(key.tenantId(), key.schemaCode(), key.uniqueIdentifier());
        String legacy = key.kind() == Kind.SCHEMA
                ? layout.legacySchemaPath(key.tenantId(), key.schemaCode())
                : layout.legacyDataPath(key.tenantId(), key.schemaCode(), key.uniqueIdentifier());
        if (legacy.equals(current) || repository.show(null, current) != null || repository.show(null, legacy) == null) {
            return current;
        }
        return legacy;
    }

    private LedgerVersion ledgerVersion(Key key) {
        String path = path(key);
        JsonNode content = parse(repository.show(null, path));
        if (content == null) {
            return null;
        }
        List<HistoryEntry> last = repository.history(path, 1);
        return new LedgerVersion(content, last.isEmpty() ? null : last.get(0));
    }

    /** Pulls teammates' commits at most every few seconds; skipped while a sync/publish is running. */
    public void freshen() {
        if (Instant.now().isBefore(lastFetch.plus(FRESHNESS))) {
            return;
        }
        try {
            repository.exclusively(Duration.ZERO, () -> {
                repository.refresh();
                return null;
            });
            lastFetch = Instant.now();
        } catch (WorkspaceBusyException ignored) {
            // a sync or publish is refreshing anyway
        } catch (GitException e) {
            // GitHub unreachable: keep serving the last fetched state rather than failing reads
            lastFetch = Instant.now();
        }
    }

    private JsonNode parse(String json) {
        if (json == null) {
            return null;
        }
        try {
            return mdmsClient.objectMapper().readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Ledger file is not valid JSON", e);
        }
    }

    private static String seg(String value) {
        return SnapshotLayout.segment(value);
    }
}
