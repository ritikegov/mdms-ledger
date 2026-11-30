package org.egov.mdms.ledger.audit;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.egov.mdms.ledger.auth.DigitSession;
import org.egov.mdms.ledger.config.LedgerProperties;
import org.egov.mdms.ledger.mdms.MdmsClient;
import org.egov.mdms.ledger.mdms.MdmsException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Reads the audit logs audit-service keeps for every MDMS change, through the gateway. */
@Component
public class AuditClient {

    private static final Logger log = LoggerFactory.getLogger(AuditClient.class);
    private static final String SEARCH = "/log/v1/_search";
    private static final String MDMS_MODULE = "MDMS";
    // audit-service caps a page at 30 rows by default.
    private static final int PAGE_SIZE = 30;

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final DigitSession session;
    private final int maxPages;

    public AuditClient(RestClient.Builder builder, MdmsClient mdmsClient, LedgerProperties properties, DigitSession session,
                       @Value("${ledger.history.max-audit-pages:50}") int maxPages) {
        this.restClient = builder.baseUrl(properties.auditRootUrl()).build();
        this.objectMapper = mdmsClient.objectMapper();
        this.session = session;
        this.maxPages = maxPages;
    }

    /**
     * Every audit log of one MDMS row. audit-service may not order its pages, so rows repeated
     * across pages are dropped by id (rows without an id are all kept) and the caller sorts.
     */
    public List<JsonNode> logsOf(String tenantId, String objectId) {
        List<JsonNode> logs = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int page = 0; page < maxPages; page++) {
            JsonNode rows = search(tenantId, objectId, page * PAGE_SIZE).path("AuditLogs");
            for (JsonNode row : rows) {
                String id = row.path("id").asText("");
                if (id.isEmpty() || seen.add(id)) {
                    logs.add(row);
                }
            }
            if (rows.size() < PAGE_SIZE) {
                break;
            }
        }
        return logs;
    }

    private JsonNode search(String tenantId, String objectId, int offset) {
        String token = session.accessToken();
        ObjectNode body = objectMapper.createObjectNode();
        body.putObject("RequestInfo").put("apiId", "mdms-ledger").put("authToken", token);
        try {
            String response = restClient.post()
                    .uri(uri -> uri.path(SEARCH)
                            .queryParam("tenantId", tenantId)
                            .queryParam("objectId", objectId)
                            .queryParam("module", MDMS_MODULE)
                            .queryParam("offset", offset)
                            .queryParam("limit", PAGE_SIZE)
                            .build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(objectMapper.writeValueAsString(body))
                    .retrieve()
                    .body(String.class);
            return response == null || response.isBlank() ? objectMapper.createObjectNode() : objectMapper.readTree(response);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            String responseBody = e.getResponseBodyAsString();
            if (status == 401 || status == 403) {
                log.warn("DIGIT refused /audit-service{} with HTTP {}: {}", SEARCH, status, describe(responseBody, e.getStatusText()));
                if (status == 401 && DigitSession.isInvalidToken(responseBody)) {
                    throw session.expired(token);
                }
                if (status == 401 && DigitSession.isLoginCheckDown(responseBody)) {
                    throw new MdmsException("/audit-service" + SEARCH, 503,
                            "the gateway could not reach DIGIT's user service to check your login. Try again shortly.");
                }
            }
            throw new MdmsException("/audit-service" + SEARCH, status, describe(responseBody, e.getStatusText()));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new MdmsException("/audit-service" + SEARCH, 0, "response is not valid JSON: " + e.getOriginalMessage());
        } catch (DigitSession.NotLoggedIn e) {
            throw e;
        } catch (RuntimeException e) {
            throw new MdmsException("/audit-service" + SEARCH, 0, e.getMessage());
        }
    }

    /** DIGIT services report failures as {"Errors":[{"code","message"}]}. */
    private String describe(String responseBody, String fallback) {
        try {
            JsonNode error = objectMapper.readTree(responseBody).path("Errors").path(0);
            if (!error.isMissingNode()) {
                return error.path("code").asText() + ": " + error.path("message").asText();
            }
        } catch (Exception ignored) {
            // not JSON
        }
        return fallback;
    }
}
