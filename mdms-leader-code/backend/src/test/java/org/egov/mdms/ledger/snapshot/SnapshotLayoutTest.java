package org.egov.mdms.ledger.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

class SnapshotLayoutTest {

    private final SnapshotLayout layout = new SnapshotLayout();

    @Test
    void pathsKeepReadableNamesAndEncodeTheRest() {
        assertThat(layout.dataPath("pb.amritsar", "common-masters.Department", "DEPT_1"))
                .matches("data/pb\\.amritsar/common-masters\\.Department~[0-9a-f]{8}/DEPT_1~[0-9a-f]{8}\\.json");
        assertThat(layout.dataPath("pb", "x.y", "a/b c"))
                .isEqualTo("data/pb/x.y/a%2Fb%20c.json");
        assertThat(layout.schemaPath("pb", "tenant.tenants")).isEqualTo("schemas/pb/tenant.tenants.json");
    }

    @Test
    void caseVariantsNeverShareAFileOnCaseInsensitiveFileSystems() {
        List<String> variants = List.of("baseTimeout", "baseTimeOut", "basetimeout", "BASETIMEOUT", "NEwTL", "NewTL", "newtl");
        Set<String> folded = new HashSet<>();
        for (String v : variants) {
            folded.add(SnapshotLayout.segment(v).toLowerCase(Locale.ROOT));
        }
        assertThat(folded).hasSameSizeAs(variants);
        assertThat(SnapshotLayout.segment("basetimeout")).isEqualTo("basetimeout");
        assertThat(SnapshotLayout.segment("baseTimeOut")).startsWith("baseTimeOut~").isEqualTo(SnapshotLayout.segment("baseTimeOut"));
    }

    @Test
    void decodeReversesTheCaseSuffixAndEncoding() {
        for (String v : List.of("HCM-ADMIN-CONSOLE.baseTimeOut", "newtl", "a/b c", "x~deadbeef", "CON", "nul", "a.")) {
            assertThat(SnapshotLayout.decodeSegment(SnapshotLayout.segment(v) + ".json")).isEqualTo(v);
        }
    }

    @Test
    void neverProducesDotFilesTraversalOrWindowsDeviceNames() {
        assertThat(SnapshotLayout.segment("..")).isEqualTo("%2E%2E");
        assertThat(SnapshotLayout.segment(".hidden")).isEqualTo("%2Ehidden");
        assertThat(SnapshotLayout.segment("tenant.")).isEqualTo("tenant%2E");
        assertThat(SnapshotLayout.segment("nul")).isEqualTo("%6Eul");
        assertThat(SnapshotLayout.segment("com1.cfg")).isEqualTo("%63om1.cfg");
        assertThat(SnapshotLayout.segment("console")).isEqualTo("console");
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
