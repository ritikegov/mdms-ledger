package org.egov.mdms.ledger.records;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class HistoryBuilderTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final HistoryBuilder builder = new HistoryBuilder(JSON);

    private static JsonNode node(String json) {
        try {
            return JSON.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static JsonNode log(String id, String op, long modified, String by, String data, Boolean active) {
        return node("{\"id\":\"" + id + "\",\"operationType\":\"" + op + "\",\"userUUID\":\"u-" + by + "\",\"changeDate\":" + (modified + 5)
                + ",\"integrityHash\":\"h-" + id + "\",\"keyValueMap\":{\"lastModifiedTime\":" + modified
                + (by == null ? "" : ",\"lastModifiedBy\":\"" + by + "\"")
                + ",\"isActive\":" + active + ",\"data\":{\"type\":\"jsonb\",\"value\":" + JSON.valueToTree(data) + "}}}");
    }

    private static final JsonNode RECORD = node(
            "{\"id\":\"row\",\"isActive\":true,\"data\":{\"v\":3},\"auditDetails\":{\"lastModifiedBy\":\"carol\",\"lastModifiedTime\":300}}");

    @Test
    void versionsAreNewestFirstWithTheirDataAndAuthor() {
        RecordService.HistoryView view = builder.build(RECORD, List.of(
                log("a", "CREATE", 100, "alice", "{\"v\":1}", true),
                log("c", "UPDATE", 300, "carol", "{\"v\":3}", true),
                log("b", "UPDATE", 200, null, "{\"v\":2}", false)), 10);

        assertThat(view.entries()).extracting(RecordService.HistoryEntry::id).containsExactly("c", "b", "a");
        RecordService.HistoryEntry b = view.entries().get(1);
        assertThat(b.changedBy()).isEqualTo("u-null");
        assertThat(b.isActive()).isFalse();
        assertThat(b.data().path("v").asInt()).isEqualTo(2);
        assertThat(b.integrityHash()).isEqualTo("h-b");
        assertThat(view.baselineMissing()).isFalse();
        assertThat(view.truncated()).isFalse();
    }

    @Test
    void recordFromBeforeAuditShowsItsLiveValueAsTheNewest() {
        RecordService.HistoryView view = builder.build(RECORD, List.of(log("b", "UPDATE", 200, "bob", "{\"v\":2}", true)), 10);

        assertThat(view.baselineMissing()).isTrue();
        assertThat(view.entries()).extracting(RecordService.HistoryEntry::operation).containsExactly("CURRENT_SNAPSHOT", "UPDATE");
        assertThat(view.entries().get(0).changedBy()).isEqualTo("carol");
    }

    @Test
    void onlyTheNewestVersionsAreKept() {
        RecordService.HistoryView view = builder.build(RECORD, List.of(
                log("a", "CREATE", 100, "x", "{}", true), log("b", "UPDATE", 200, "x", "{}", true),
                log("c", "UPDATE", 300, "x", "{}", true)), 2);

        assertThat(view.truncated()).isTrue();
        assertThat(view.baselineMissing()).isFalse();
        assertThat(view.entries()).extracting(RecordService.HistoryEntry::id).containsExactly("c", "b");
    }

    @Test
    void aChangeNotYetInAuditIsShownEvenWhenTheCreateIsThere() {
        RecordService.HistoryView view = builder.build(RECORD, List.of(log("a", "CREATE", 100, "alice", "{\"v\":1}", true)), 10);

        assertThat(view.baselineMissing()).isFalse();
        assertThat(view.entries()).extracting(RecordService.HistoryEntry::operation).containsExactly("CURRENT_SNAPSHOT", "CREATE");
    }

    @Test
    void theLiveValueIsNotRepeatedWhenTheNewestLogHasIt() {
        RecordService.HistoryView view = builder.build(RECORD, List.of(
                log("a", "CREATE", 100, "alice", "{\"v\":1}", true), log("c", "UPDATE", 300, "carol", "{\"v\":3}", true)), 10);

        assertThat(view.entries()).extracting(RecordService.HistoryEntry::id).containsExactly("c", "a");
    }
}
