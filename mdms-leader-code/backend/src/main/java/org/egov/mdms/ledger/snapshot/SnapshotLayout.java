package org.egov.mdms.ledger.snapshot;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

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
    private static final int CASE_SUFFIX_LENGTH = 8;
    // segment() percent-encodes every '~' in a value, so a bare '~' is always a suffix added here.
    private static final Pattern CASE_SUFFIX = Pattern.compile("~[0-9a-f]{" + CASE_SUFFIX_LENGTH + "}$");
    private static final Pattern WINDOWS_DEVICE_NAME =
            Pattern.compile("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?");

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

    /**
     * Where this record's file was written before the case-suffix naming (commit 26e062352).
     * A ledger folder may still use these names when it was last written by an older build.
     */
    public String legacyDataPath(String tenantId, String schemaCode, String uniqueIdentifier) {
        return "data/" + legacySegment(tenantId) + "/" + legacySegment(schemaCode) + "/" + legacySegment(uniqueIdentifier) + ".json";
    }

    public String legacySchemaPath(String tenantId, String schemaCode) {
        return "schemas/" + legacySegment(tenantId) + "/" + legacySegment(schemaCode) + ".json";
    }

    /** The old {@link #segment}: no case suffix, no device-name encoding, a trailing '.' allowed. */
    public static String legacySegment(String value) {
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
     * everything else, never starts or ends with '.', and caps very long values with a hash suffix.
     * <p>
     * macOS and Windows file systems ignore case, but MDMS does not ("baseTimeout" and "baseTimeOut"
     * are two records). So any name with a capital letter gets a short hash of the exact value
     * ({@code baseTimeOut~3fa9c21b}); case variants then never share a file. All-lowercase names are
     * left as they are. Windows device names (con, nul, com1...) get their first letter encoded.
     * The real value is always stored inside the file, so the name only needs to be unique.
     */
    public static String segment(String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("Path segment must not be empty");
        }
        StringBuilder out = new StringBuilder();
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        boolean upperCase = false;
        for (int i = 0; i < bytes.length; i++) {
            int b = bytes[i] & 0xff;
            boolean safe = (b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9')
                    || b == '-' || b == '_' || (b == '.' && i > 0 && i < bytes.length - 1);
            if (safe) {
                out.append((char) b);
                upperCase |= b >= 'A' && b <= 'Z';
            } else {
                out.append('%').append(String.format("%02X", b));
            }
        }
        if (WINDOWS_DEVICE_NAME.matcher(out).matches()) {
            out.replace(0, 1, String.format("%%%02X", (int) out.charAt(0)));
        }
        if (out.length() > MAX_SEGMENT_LENGTH) {
            return out.substring(0, MAX_SEGMENT_LENGTH - 17) + "~" + sha256(value).substring(0, 16);
        }
        if (upperCase) {
            if (out.length() + CASE_SUFFIX_LENGTH + 1 > MAX_SEGMENT_LENGTH) {
                return out.substring(0, MAX_SEGMENT_LENGTH - 17) + "~" + sha256(value).substring(0, 16);
            }
            return out + "~" + sha256(value).substring(0, CASE_SUFFIX_LENGTH);
        }
        return out.toString();
    }

    /**
     * Reverses {@link #segment}, dropping the case suffix; long names that were shortened with a hash
     * cannot be reversed and are returned as-is.
     */
    public static String decodeSegment(String segment) {
        String name = segment.endsWith(".json") ? segment.substring(0, segment.length() - 5) : segment;
        name = CASE_SUFFIX.matcher(name).replaceFirst("");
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
