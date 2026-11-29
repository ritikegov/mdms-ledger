package org.egov.mdms.ledger.mdms;

import com.fasterxml.jackson.databind.JsonNode;

/** Compares MDMS JSON the way MDMS stores it. */
public final class JsonCompare {

    private JsonCompare() {
    }

    /**
     * Same JSON value. Numbers compare by value, so 1.0 equals 1 and 0.10 equals 0.1, as they do
     * once stored in jsonb.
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
}
