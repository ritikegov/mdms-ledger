package org.egov.mdms.ledger.validation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.egov.mdms.ledger.mdms.MdmsClient;
import org.everit.json.schema.Schema;
import org.everit.json.schema.ValidationException;
import org.everit.json.schema.loader.SchemaLoader;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.PathNotFoundException;

/**
 * Mirrors the checks mdms-v2 runs on create/update (MdmsDataValidator,
 * CompositeUniqueIdentifierGenerationUtil), with the same validator library, so problems
 * show up in the preview instead of as a failed publish.
 */
@Component
public class RecordValidator {

    public record Problem(String pointer, String keyword, String message) {
    }

    public record Result(List<Problem> problems, String uniqueIdentifier) {
        @JsonProperty("valid")
        public boolean valid() {
            return problems.isEmpty();
        }
    }

    private final MdmsClient mdmsClient;

    public RecordValidator(MdmsClient mdmsClient) {
        this.mdmsClient = mdmsClient;
    }

    /**
     * @param existingUniqueIdentifier the record's current identifier for an update, null for a create
     */
    public Result validate(JsonNode schemaDefinition, String tenantId, JsonNode data, String existingUniqueIdentifier) {
        List<Problem> problems = new ArrayList<>();
        if (data == null || !data.isObject()) {
            problems.add(new Problem("", "type", "MDMS data must be a JSON object"));
            return new Result(problems, null);
        }
        JSONObject schemaObject = new JSONObject(schemaDefinition.toString());

        validateAgainstSchema(schemaObject, data, problems);
        String uniqueIdentifier = uniqueIdentifier(schemaObject, data, problems);
        if (uniqueIdentifier != null && existingUniqueIdentifier != null
                && !existingUniqueIdentifier.equalsIgnoreCase(uniqueIdentifier)) {
            problems.add(new Problem("", "x-unique",
                    "Fields listed in x-unique cannot be changed on update (was \"" + existingUniqueIdentifier
                            + "\", now \"" + uniqueIdentifier + "\"). Deactivate this record and create a new one instead."));
        }
        if (problems.isEmpty()) {
            validateReferences(schemaObject, tenantId, data, problems);
        }
        return new Result(problems, uniqueIdentifier);
    }

    private void validateAgainstSchema(JSONObject schemaObject, JsonNode data, List<Problem> problems) {
        try {
            Schema schema = SchemaLoader.load(schemaObject);
            schema.validate(new JSONObject(data.toString()));
        } catch (ValidationException e) {
            collectLeaves(e, problems);
        } catch (RuntimeException e) {
            problems.add(new Problem("", "schema", "The schema itself could not be loaded: " + e.getMessage()));
        }
    }

    private static void collectLeaves(ValidationException e, List<Problem> problems) {
        if (e.getCausingExceptions().isEmpty()) {
            problems.add(new Problem(e.getPointerToViolation(), e.getKeyword(), e.getErrorMessage()));
            return;
        }
        e.getCausingExceptions().forEach(cause -> collectLeaves(cause, problems));
    }

    /** x-unique values joined with "." — the same composite key MDMS stores as uniqueIdentifier. */
    private static String uniqueIdentifier(JSONObject schemaObject, JsonNode data, List<Problem> problems) {
        if (!schemaObject.has("x-unique")) {
            problems.add(new Problem("", "x-unique", "Schema has no x-unique list"));
            return null;
        }
        JSONArray uniqueFields = schemaObject.getJSONArray("x-unique");
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < uniqueFields.length(); i++) {
            String field = uniqueFields.getString(i);
            String pointer = "/" + field.replace(".", "/");
            String value = data.at(pointer).asText("");
            if (value.isEmpty()) {
                problems.add(new Problem("#" + pointer, "x-unique", "Unique field \"" + field + "\" must have a value"));
            }
            parts.add(value);
        }
        return problems.stream().anyMatch(p -> "x-unique".equals(p.keyword())) ? null : String.join(".", parts);
    }

    /** Every x-ref-schema value must exist (active) at this tenant or one of its parents. */
    private void validateReferences(JSONObject schemaObject, String tenantId, JsonNode data, List<Problem> problems) {
        if (!schemaObject.has("x-ref-schema")) {
            return;
        }
        JSONArray refs = schemaObject.getJSONArray("x-ref-schema");
        for (int i = 0; i < refs.length(); i++) {
            JSONObject ref = refs.getJSONObject(i);
            String fieldPath = ref.getString("fieldPath");
            String refSchema = ref.getString("schemaCode");
            Set<String> values = new LinkedHashSet<>();
            try {
                Object found = JsonPath.read(data.toString(), "$." + fieldPath);
                if (found instanceof String || found instanceof Number) {
                    values.add(String.valueOf(found));
                } else if (found instanceof Collection<?> list) {
                    list.forEach(v -> values.add(String.valueOf(v)));
                } else {
                    problems.add(new Problem("#/" + fieldPath.replace(".", "/"), "x-ref-schema",
                            "Reference must be a string, number or list of them"));
                    continue;
                }
            } catch (PathNotFoundException e) {
                problems.add(new Problem("#/" + fieldPath.replace(".", "/"), "x-ref-schema",
                        "Reference field \"" + fieldPath + "\" is missing (MDMS requires it)"));
                continue;
            }
            if (!values.isEmpty() && !existsAtTenantOrParent(tenantId, refSchema, List.copyOf(values))) {
                problems.add(new Problem("#/" + fieldPath.replace(".", "/"), "x-ref-schema",
                        "Referenced " + refSchema + " " + values + " not found (active) at " + tenantId + " or its parent tenants"));
            }
        }
    }

    private boolean existsAtTenantOrParent(String tenantId, String schemaCode, List<String> uniqueIdentifiers) {
        for (String tenant : fallbackChain(tenantId)) {
            if (mdmsClient.countExisting(tenant, schemaCode, uniqueIdentifiers) == uniqueIdentifiers.size()) {
                return true;
            }
        }
        return false;
    }

    /** pb.amritsar.x -> [pb.amritsar.x, pb.amritsar, pb], as mdms-v2 FallbackUtil does. */
    static List<String> fallbackChain(String tenantId) {
        List<String> chain = new ArrayList<>();
        String t = tenantId;
        chain.add(t);
        while (t.contains(".")) {
            t = t.substring(0, t.lastIndexOf('.'));
            chain.add(t);
        }
        return chain;
    }
}
