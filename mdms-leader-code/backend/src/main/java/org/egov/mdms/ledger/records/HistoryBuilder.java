package org.egov.mdms.ledger.records;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import org.egov.mdms.ledger.records.RecordService.HistoryEntry;
import org.egov.mdms.ledger.records.RecordService.HistoryView;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Turns the audit logs of one MDMS row into its versions, newest first. */
class HistoryBuilder {

    private static final Set<String> CREATE_OPERATIONS = Set.of("CREATE", "UPSERT");
    private static final String CURRENT_SNAPSHOT = "CURRENT_SNAPSHOT";

    private final ObjectMapper objectMapper;

    HistoryBuilder(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    HistoryView build(JsonNode record, List<JsonNode> auditLogs, int maxVersions) {
        List<JsonNode> logs = new ArrayList<>(auditLogs);
        // lastModifiedTime is server time set by mdms-v2; changeDate and id break ties.
        logs.sort(Comparator.comparing(HistoryBuilder::modifiedTime, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(log -> longOrNull(log.path("changeDate")), Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(log -> log.path("id").asText(), Comparator.reverseOrder()));
        boolean truncated = logs.size() > maxVersions;

        List<HistoryEntry> entries = new ArrayList<>();
        for (JsonNode log : truncated ? logs.subList(0, maxVersions) : logs) {
            entries.add(entryOf(log));
        }
        boolean baselineMissing = !truncated
                && logs.stream().noneMatch(log -> CREATE_OPERATIONS.contains(log.path("operationType").asText()));

        // The live record is shown only when it holds a value no audit log carries: it predates
        // the audit logs, or its latest change has not reached audit-service yet.
        if (liveIsNewer(record, entries)) {
            entries.add(0, currentSnapshot(record));
            if (entries.size() > maxVersions) {
                entries.remove(entries.size() - 1);
                truncated = true;
            }
        }
        return new HistoryView(entries, baselineMissing, truncated, null);
    }

    private HistoryEntry entryOf(JsonNode log) {
        JsonNode values = log.path("keyValueMap");
        Long modified = modifiedTime(log);
        String changedBy = values.hasNonNull("lastModifiedBy") ? values.path("lastModifiedBy").asText() : text(log, "userUUID");
        return new HistoryEntry(text(log, "id"), log.path("operationType").asText(), changedBy,
                modified == null ? null : Instant.ofEpochMilli(modified), booleanOrNull(values.path("isActive")),
                jsonOf(values.path("data")), text(log, "integrityHash"));
    }

    private static HistoryEntry currentSnapshot(JsonNode record) {
        JsonNode audit = record.path("auditDetails");
        Long modified = longOrNull(audit.path("lastModifiedTime"));
        return new HistoryEntry(null, CURRENT_SNAPSHOT, text(audit, "lastModifiedBy"),
                modified == null ? null : Instant.ofEpochMilli(modified), booleanOrNull(record.path("isActive")),
                record.path("data"), null);
    }

    private static boolean liveIsNewer(JsonNode record, List<HistoryEntry> entries) {
        if (entries.isEmpty()) {
            return true;
        }
        Long live = longOrNull(record.path("auditDetails").path("lastModifiedTime"));
        Instant latest = entries.get(0).date();
        return live != null && (latest == null || live > latest.toEpochMilli());
    }

    // audit-service stores a jsonb value as a serialised PGobject: {"type":"jsonb","value":"<json>"}.
    private JsonNode jsonOf(JsonNode value) {
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        if (value.isObject() && value.has("type") && value.path("value").isTextual()) {
            return parse(value.path("value").asText(), value);
        }
        if (value.isTextual()) {
            return parse(value.asText(), value);
        }
        return value;
    }

    private JsonNode parse(String json, JsonNode fallback) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static Long modifiedTime(JsonNode log) {
        Long modified = longOrNull(log.path("keyValueMap").path("lastModifiedTime"));
        return modified != null ? modified : longOrNull(log.path("changeDate"));
    }

    private static Long longOrNull(JsonNode value) {
        if (value.isNumber()) {
            return value.asLong();
        }
        if (value.isTextual()) {
            try {
                return Long.parseLong(value.asText());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static Boolean booleanOrNull(JsonNode value) {
        if (value.isBoolean()) {
            return value.asBoolean();
        }
        if (value.isTextual()) {
            return Boolean.parseBoolean(value.asText());
        }
        return null;
    }

    private static String text(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.path(field).asText() : null;
    }
}
