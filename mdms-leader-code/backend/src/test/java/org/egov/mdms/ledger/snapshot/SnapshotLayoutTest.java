package org.egov.mdms.ledger.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

class SnapshotLayoutTest {

    private final SnapshotLayout layout = new SnapshotLayout();

    @Test
    void pathsKeepReadableNamesAndEncodeTheRest() {
        assertThat(layout.dataPath("pb.amritsar", "common-masters.Department", "DEPT_1"))
                .isEqualTo("data/pb.amritsar/common-masters.Department/DEPT_1.json");
        assertThat(layout.dataPath("pb", "x.Y", "a/b c"))
                .isEqualTo("data/pb/x.Y/a%2Fb%20c.json");
        assertThat(layout.schemaPath("pb", "tenant.tenants")).isEqualTo("schemas/pb/tenant.tenants.json");
    }

    @Test
    void neverProducesDotFilesOrTraversal() {
        assertThat(SnapshotLayout.segment("..")).isEqualTo("%2E.");
        assertThat(SnapshotLayout.segment(".hidden")).isEqualTo("%2Ehidden");
    }

    @Test
    void capsVeryLongNamesWithAStableHash() {
        String longId = "क".repeat(128); // 128 Devanagari chars -> 1152 encoded chars
        String a = SnapshotLayout.segment(longId);
        assertThat(a).hasSizeLessThanOrEqualTo(180).contains("~");
        assertThat(SnapshotLayout.segment(longId)).isEqualTo(a);
        assertThat(SnapshotLayout.segment(longId + "x")).isNotEqualTo(a);
    }

    @Test
    void canonicalJsonIsSortedIndentedAndPreservesNumbers() throws Exception {
        // Parsed the same way MdmsClient parses MDMS responses.
        ObjectMapper exact = new ObjectMapper()
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .setNodeFactory(JsonNodeFactory.withExactBigDecimals(true));
        String json = layout.toCanonicalJson(exact.readTree(
                "{\"b\":1,\"a\":{\"z\":[1,2],\"y\":0.10},\"c\":12345678901234567890}"));
        assertThat(json).isEqualTo("""
                {
                  "a": {
                    "y": 0.10,
                    "z": [
                      1,
                      2
                    ]
                  },
                  "b": 1,
                  "c": 12345678901234567890
                }
                """);
    }
}
