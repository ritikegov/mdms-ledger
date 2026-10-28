package org.egov.mdms.ledger.snapshot;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.core.util.Separators;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

/**
 * Where snapshots live inside an environment folder, and how they are serialised.
 * <pre>
 *   schemas/{tenantId}/{schemaCode}.json
 *   data/{tenantId}/{schemaCode}/{uniqueIdentifier}.json
 * </pre>
 * Serialisation is canonical (sorted keys, 2-space indent, LF, trailing newline) so that
 * a Git diff only ever shows real changes.
 */
@Component
public class SnapshotLayout {

    private static final int MAX_SEGMENT_LENGTH = 180;

    private final ObjectMapper canonicalMapper = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private final DefaultPrettyPrinter printer = new DefaultPrettyPrinter()
            .withSeparators(Separators.createDefaultInstance().withObjectFieldValueSpacing(Separators.Spacing.AFTER));

    public SnapshotLayout() {
        DefaultIndenter indenter = new DefaultIndenter("  ", "\n");
        printer.indentObjectsWith(indenter);
        printer.indentArraysWith(indenter);
    }

    public String schemaPath(String tenantId, String schemaCode) {
        return "schemas/" + segment(tenantId) + "/" + segment(schemaCode) + ".json";
    }

    public String dataPath(String tenantId, String schemaCode, String uniqueIdentifier) {
        return "data/" + segment(tenantId) + "/" + segment(schemaCode) + "/" + segment(uniqueIdentifier) + ".json";
    }

    public String toCanonicalJson(JsonNode node) {
        try {
            // Round-trip through plain Java maps so ORDER_MAP_ENTRIES_BY_KEYS sorts every level.
            Object plain = canonicalMapper.treeToValue(node, Object.class);
            return canonicalMapper.writer(printer).writeValueAsString(plain) + "\n";
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Cannot serialise snapshot", e);
        }
    }

    /**
     * Makes a value safe as one path segment on every OS: keeps [A-Za-z0-9._-], percent-encodes
     * everything else, never starts with '.', and caps very long values with a hash suffix.
     * The real value is always stored inside the file, so the name only needs to be unique.
     */
    public static String segment(String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("Path segment must not be empty");
        }
        StringBuilder out = new StringBuilder();
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < bytes.length; i++) {
            int b = bytes[i] & 0xff;
            boolean safe = (b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9')
                    || b == '-' || b == '_' || (b == '.' && i > 0);
            if (safe) {
                out.append((char) b);
            } else {
                out.append('%').append(String.format("%02X", b));
            }
        }
        if (out.length() > MAX_SEGMENT_LENGTH) {
            return out.substring(0, MAX_SEGMENT_LENGTH - 17) + "~" + sha256(value).substring(0, 16);
        }
        return out.toString();
    }

    /** Reverses {@link #segment}; long names that were shortened with a hash cannot be reversed and are returned as-is. */
    public static String decodeSegment(String segment) {
        String name = segment.endsWith(".json") ? segment.substring(0, segment.length() - 5) : segment;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '%' && i + 2 < name.length()) {
                out.write(Integer.parseInt(name.substring(i + 1, i + 3), 16));
                i += 2;
            } else {
                out.write((byte) c);
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    /**
     * Same JSON content? Key order is ignored (Postgres jsonb reorders keys) and numbers are
     * compared by value (1.0 == 1), since MDMS may re-serialise numbers.
     */
    public static boolean sameJson(JsonNode a, JsonNode b) {
        if (a == null || b == null) {
            return a == b;
        }
        return a.equals((x, y) -> {
            if (x.isNumber() && y.isNumber()) {
                return x.decimalValue().compareTo(y.decimalValue()) == 0 ? 0 : 1;
            }
            return x.equals(y) ? 0 : 1;
        }, b);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
