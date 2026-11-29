package org.egov.mdms.ledger.records;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.egov.mdms.ledger.audit.AuditClient;
import org.egov.mdms.ledger.config.LedgerProperties;
import org.egov.mdms.ledger.mdms.MdmsClient;
import org.egov.mdms.ledger.mdms.MdmsException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;

@Service
public class RecordService {

    private static final String TENANT_SCHEMA = "tenant.tenants";
    private static final Duration TENANTS_FRESHNESS = Duration.ofMinutes(5);

    public enum Kind { SCHEMA, DATA }

    public record Key(Kind kind, String tenantId, String schemaCode, String uniqueIdentifier) {
    }

    public record SchemaSummary(String schemaCode, String schemaTenantId) {
    }

    public record RecordView(Key key, JsonNode server, String serverError) {
    }

    public record HistoryEntry(String id, String operation, String changedBy, Instant date, Boolean isActive,
                               JsonNode data, String integrityHash) {
    }

    public record HistoryView(List<HistoryEntry> entries, boolean baselineMissing, boolean truncated, String unavailable) {
    }

    private final MdmsClient mdmsClient;
    private final AuditClient auditClient;
    private final HistoryBuilder historyBuilder;
    private final LedgerProperties properties;
    private final int maxVersions;
    private volatile List<String> tenants;
    private volatile Instant tenantsLoadedAt = Instant.EPOCH;

    public RecordService(MdmsClient mdmsClient, AuditClient auditClient, LedgerProperties properties,
                         @Value("${ledger.history.max-versions:100}") int maxVersions) {
        this.mdmsClient = mdmsClient;
        this.auditClient = auditClient;
        this.historyBuilder = new HistoryBuilder(mdmsClient.objectMapper());
        this.properties = properties;
        this.maxVersions = maxVersions;
    }

    public List<SchemaSummary> schemas() {
        String stateTenant = properties.mdms().tenantId();
        List<SchemaSummary> result = new ArrayList<>();
        for (JsonNode schema : mdmsClient.searchSchemas(stateTenant)) {
            result.add(new SchemaSummary(schema.path("code").asText(), schema.path("tenantId").asText(stateTenant)));
        }
        result.sort(Comparator.comparing(SchemaSummary::schemaCode));
        return result;
    }

    /** Record count per tenant that has rows of its own; -1 when the user's role may not count. */
    public Map<String, Long> recordsByTenant(String schemaCode) {
        Map<String, Long> counts = new LinkedHashMap<>();
        boolean mayCount = true;
        for (String tenantId : tenants()) {
            if (!mdmsClient.hasOwnRows(tenantId, schemaCode)) {
                continue;
            }
            long count = -1;
            if (mayCount) {
                try {
                    count = mdmsClient.count(tenantId, schemaCode);
                } catch (MdmsException e) {
                    if (!e.notAllowed()) {
                        throw e;
                    }
                    mayCount = false;
                }
            }
            if (count != 0) {
                counts.put(tenantId, count);
            }
        }
        return counts;
    }

    public List<String> records(String tenantId, String schemaCode) {
        Set<String> ids = new TreeSet<>();
        mdmsClient.forEachData(tenantId, schemaCode, row -> {
            if (tenantId.equals(row.path("tenantId").asText())) {
                ids.add(row.path("uniqueIdentifier").asText());
            }
        });
        List<String> sorted = new ArrayList<>(ids);
        sorted.sort(String.CASE_INSENSITIVE_ORDER);
        return sorted;
    }

    public RecordView view(Key key) {
        try {
            JsonNode server = key.kind() == Kind.SCHEMA ? mdmsClient.searchSchema(key.schemaCode())
                    : mdmsClient.searchRecord(key.tenantId(), key.schemaCode(), key.uniqueIdentifier());
            return new RecordView(key, server, null);
        } catch (MdmsException e) {
            if (e.notAllowed()) {
                throw e;
            }
            return new RecordView(key, null, e.explain());
        }
    }

    public HistoryView history(Key key) {
        if (key.kind() == Kind.SCHEMA) {
            return new HistoryView(List.of(), false, false, "Schemas have no version history.");
        }
        JsonNode record = mdmsClient.searchRecord(key.tenantId(), key.schemaCode(), key.uniqueIdentifier());
        if (record == null) {
            return new HistoryView(List.of(), false, false, null);
        }
        List<JsonNode> logs;
        try {
            logs = auditClient.logsOf(key.tenantId(), record.path("id").asText());
        } catch (MdmsException e) {
            return new HistoryView(List.of(), false, false, "History is not available. " + e.explain());
        }
        return historyBuilder.build(record, logs, maxVersions);
    }

    private List<String> tenants() {
        if (tenants != null && Instant.now().isBefore(tenantsLoadedAt.plus(TENANTS_FRESHNESS))) {
            return tenants;
        }
        String stateTenant = properties.mdms().tenantId();
        Set<String> found = new LinkedHashSet<>();
        found.add(stateTenant);
        if (mdmsClient.searchSchema(TENANT_SCHEMA) != null) {
            for (JsonNode row : mdmsClient.searchData(stateTenant, TENANT_SCHEMA)) {
                String code = row.path("data").path("code").asText("");
                if (!code.isBlank()) {
                    found.add(code);
                }
            }
        }
        tenants = new ArrayList<>(found);
        tenantsLoadedAt = Instant.now();
        return tenants;
    }

    private static String text(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.path(field).asText() : null;
    }
}
