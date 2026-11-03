package org.egov.mdms.ledger.mdms;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.egov.mdms.ledger.config.LedgerProperties;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Thin client over the existing MDMS-v2 HTTP API. Records are kept as raw JSON so
 * nothing is lost or reshaped on the way into Git.
 */
@Component
public class MdmsClient {

    private static final String API_ID = "mdms-ledger";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final LedgerProperties properties;

    public MdmsClient(RestClient.Builder builder, ObjectMapper objectMapper, LedgerProperties properties) {
        this.restClient = builder.baseUrl(properties.mdmsRootUrl()).build();
        // Exact decimals: 0.10 must stay 0.10 in the snapshot, not become 0.1 or 0.1000000001.
        this.objectMapper = objectMapper.copy()
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .setNodeFactory(JsonNodeFactory.withExactBigDecimals(true));
        this.properties = properties;
    }

    /** All schema definitions of a tenant (schemas live at state level). */
    public List<JsonNode> searchSchemas(String tenantId) {
        int pageSize = properties.mdms().pageSize();
        List<JsonNode> schemas = new ArrayList<>();
        for (int offset = 0; ; offset += pageSize) {
            ObjectNode body = requestWithInfo();
            body.set("SchemaDefCriteria", objectMapper.valueToTree(Map.of(
                    "tenantId", tenantId, "offset", offset, "limit", pageSize)));
            JsonNode page = post("/schema/v1/_search", body).path("SchemaDefinitions");
            page.forEach(schemas::add);
            if (page.size() < pageSize) {
                return schemas;
            }
        }
    }

    /**
     * All master data rows MDMS returns for a tenant (every schema, active and inactive).
     * Note MDMS falls back to a parent tenant when the tenant has no rows; callers file
     * rows by the tenantId on each row, not by the tenant they asked for.
     */
    public List<JsonNode> searchData(String tenantId, String schemaCode) {
        List<JsonNode> rows = new ArrayList<>();
        forEachData(tenantId, schemaCode, rows::add);
        return rows;
    }

    /**
     * Like {@link #searchData}, but hands each row to the consumer as its page arrives, so a
     * whole cluster (close to 1 GB of JSON on qa) never has to sit in memory at once.
     */
    public void forEachData(String tenantId, String schemaCode, Consumer<JsonNode> consumer) {
        int pageSize = properties.mdms().pageSize();
        for (int offset = 0; ; offset += pageSize) {
            ObjectNode criteria = objectMapper.createObjectNode()
                    .put("tenantId", tenantId)
                    .put("offset", offset)
                    .put("limit", pageSize);
            if (schemaCode != null) {
                criteria.put("schemaCode", schemaCode);
            }
            ObjectNode body = requestWithInfo();
            body.set("MdmsCriteria", criteria);
            JsonNode page = post("/v2/_search", body).path("mdms");
            page.forEach(consumer);
            if (page.size() < pageSize) {
                return;
            }
        }
    }

    /** Cheap reachability probe used by the status endpoint. */
    public void ping(String tenantId) {
        ObjectNode body = requestWithInfo();
        body.set("SchemaDefCriteria", objectMapper.valueToTree(Map.of("tenantId", tenantId, "limit", 1)));
        post("/schema/v1/_search", body);
    }

    /** One schema definition, or null. Schemas are always stored at state level. */
    public JsonNode searchSchema(String schemaCode) {
        ObjectNode body = requestWithInfo();
        body.set("SchemaDefCriteria", objectMapper.valueToTree(Map.of(
                "tenantId", properties.mdms().tenantId(), "codes", List.of(schemaCode), "limit", 1)));
        JsonNode schemas = post("/schema/v1/_search", body).path("SchemaDefinitions");
        return schemas.isEmpty() ? null : schemas.get(0);
    }

    /**
     * The record stored at exactly this tenant, or null. MDMS search falls back to a parent
     * tenant when the tenant has nothing, so rows from other tenants are discarded here.
     */
    public JsonNode searchRecord(String tenantId, String schemaCode, String uniqueIdentifier) {
        ObjectNode criteria = objectMapper.createObjectNode()
                .put("tenantId", tenantId)
                .put("schemaCode", schemaCode)
                .put("limit", 10);
        criteria.putArray("uniqueIdentifiers").add(uniqueIdentifier);
        ObjectNode body = requestWithInfo();
        body.set("MdmsCriteria", criteria);
        for (JsonNode row : post("/v2/_search", body).path("mdms")) {
            if (tenantId.equals(row.path("tenantId").asText()) && uniqueIdentifier.equals(row.path("uniqueIdentifier").asText())) {
                return row;
            }
        }
        return null;
    }

    /** Count of active rows with these unique identifiers at a tenant (for x-ref-schema checks). */
    public int countExisting(String tenantId, String schemaCode, List<String> uniqueIdentifiers) {
        ObjectNode criteria = objectMapper.createObjectNode()
                .put("tenantId", tenantId)
                .put("schemaCode", schemaCode)
                .put("isActive", true)
                .put("limit", uniqueIdentifiers.size() + 1);
        uniqueIdentifiers.forEach(criteria.putArray("uniqueIdentifiers")::add);
        ObjectNode body = requestWithInfo();
        body.set("MdmsCriteria", criteria);
        int found = 0;
        for (JsonNode row : post("/v2/_search", body).path("mdms")) {
            if (tenantId.equals(row.path("tenantId").asText())) {
                found++;
            }
        }
        return found;
    }

    /** Submits a create. MDMS persists asynchronously, so the caller must confirm by reading back. */
    public JsonNode create(JsonNode mdms, String actorLogin) {
        return write("/v2/_create/", mdms, actorLogin);
    }

    /** Submits an update. MDMS persists asynchronously, so the caller must confirm by reading back. */
    public JsonNode update(JsonNode mdms, String actorLogin) {
        return write("/v2/_update/", mdms, actorLogin);
    }

    private JsonNode write(String pathPrefix, JsonNode mdms, String actorLogin) {
        ObjectNode body = requestWithInfo();
        // MDMS stamps userInfo.uuid into createdBy/lastModifiedBy. Through the gateway it is
        // replaced by the token's user; on a port-forward it records the GitHub login.
        ObjectNode userInfo = ((ObjectNode) body.get("RequestInfo")).putObject("userInfo");
        userInfo.put("uuid", "github:" + actorLogin)
                .put("userName", actorLogin)
                .put("type", "EMPLOYEE")
                .put("tenantId", properties.mdms().tenantId());
        body.set("Mdms", mdms);
        JsonNode response = post(pathPrefix + mdms.path("schemaCode").asText(), body).path("mdms");
        return response.isArray() && !response.isEmpty() ? response.get(0) : null;
    }

    private ObjectNode requestWithInfo() {
        ObjectNode requestInfo = objectMapper.createObjectNode().put("apiId", API_ID);
        if (properties.usesAccessToken()) {
            requestInfo.put("authToken", properties.mdms().accessToken());
        }
        ObjectNode body = objectMapper.createObjectNode();
        body.set("RequestInfo", requestInfo);
        return body;
    }

    public ObjectMapper objectMapper() {
        return objectMapper;
    }

    private JsonNode post(String path, JsonNode body) {
        try {
            String response = restClient.post()
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(objectMapper.writeValueAsString(body))
                    .retrieve()
                    .body(String.class);
            return response == null || response.isBlank() ? objectMapper.createObjectNode() : objectMapper.readTree(response);
        } catch (RestClientResponseException e) {
            throw new MdmsException(path, e.getStatusCode().value(), describeErrors(e.getResponseBodyAsString()));
        } catch (JsonProcessingException e) {
            throw new MdmsException(path, 0, "response is not valid JSON: " + e.getOriginalMessage());
        } catch (RuntimeException e) {
            throw new MdmsException(path, 0, e.getMessage() + portForwardHint(e));
        }
    }

    /** In localhost mode, "connection refused" almost always means the port-forward is not running. */
    private String portForwardHint(RuntimeException e) {
        if (properties.usesAccessToken() || e.getMessage() == null || !e.getMessage().contains("Connection refused")) {
            return "";
        }
        return ". Is the port-forward to MDMS running on that port? e.g. kubectl port-forward svc/<mdms-service> "
                + "<localPort>:8080 -n <namespace>, or Shift-F on the MDMS pod in k9s";
    }

    /** MDMS reports failures as {"Errors":[{"code","message"}]}; fall back to the raw body. */
    private String describeErrors(String responseBody) {
        try {
            JsonNode errors = objectMapper.readTree(responseBody).path("Errors");
            if (errors.isArray() && !errors.isEmpty()) {
                List<String> parts = new ArrayList<>();
                errors.forEach(err -> parts.add(err.path("code").asText() + ": " + err.path("message").asText()));
                return String.join("; ", parts);
            }
        } catch (Exception ignored) {
            // not JSON - use the raw body below
        }
        return responseBody.length() > 500 ? responseBody.substring(0, 500) + "..." : responseBody;
    }
}
