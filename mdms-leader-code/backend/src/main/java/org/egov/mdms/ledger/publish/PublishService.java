package org.egov.mdms.ledger.publish;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.egov.mdms.ledger.auth.DigitSession;
import org.egov.mdms.ledger.config.LedgerProperties;
import org.egov.mdms.ledger.mdms.JsonCompare;
import org.egov.mdms.ledger.mdms.MdmsClient;
import org.egov.mdms.ledger.mdms.MdmsException;
import org.egov.mdms.ledger.validation.RecordValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

@Service
public class PublishService {

    private static final Logger log = LoggerFactory.getLogger(PublishService.class);

    public enum Action { CREATE, UPDATE, DEACTIVATE, REACTIVATE }

    public enum Status {
        PUBLISHED,
        UNCONFIRMED
    }

    /**
     * @param baseLastModifiedTime auditDetails.lastModifiedTime of the server record the user
     *                             started from; required for every action except CREATE
     */
    public record Request(Action action, String tenantId, String schemaCode, String uniqueIdentifier, JsonNode data,
                          Long baseLastModifiedTime) {
    }

    public record Result(Status status, JsonNode record, String message) {
    }

    private final LedgerProperties properties;
    private final MdmsClient mdmsClient;
    private final RecordValidator validator;
    private final Duration confirmTimeout;
    private final Duration pollInterval;

    public PublishService(LedgerProperties properties, MdmsClient mdmsClient, RecordValidator validator,
                          @Value("${ledger.publish.confirm-timeout:PT30S}") Duration confirmTimeout,
                          @Value("${ledger.publish.poll-interval:PT1S}") Duration pollInterval) {
        this.properties = properties;
        this.mdmsClient = mdmsClient;
        this.validator = validator;
        this.confirmTimeout = confirmTimeout;
        this.pollInterval = pollInterval;
    }

    /**
     * Validation only, for the preview, in the same order as publish: the schema is fetched from
     * MDMS and the data checked against it first; only data that passes is checked against the
     * server (for a new record, that its unique identifier is not taken yet).
     * existingUniqueIdentifier is null for a new record.
     */
    public RecordValidator.Result validate(String tenantId, String schemaCode, JsonNode data, String existingUniqueIdentifier) {
        RecordValidator.Result result = validator.validate(schemaDefinition(schemaCode), tenantId, data, existingUniqueIdentifier);
        if (!result.valid() || existingUniqueIdentifier != null) {
            return result;
        }
        JsonNode existing = mdmsClient.searchRecord(tenantId, schemaCode, result.uniqueIdentifier());
        if (existing == null) {
            return result;
        }
        return new RecordValidator.Result(List.of(new RecordValidator.Problem("", "exists",
                alreadyExists(existing, result.uniqueIdentifier()))), result.uniqueIdentifier());
    }

    public Result publish(Request req) {
        boolean create = req.action() == Action.CREATE;
        if (!create && (req.uniqueIdentifier() == null || req.baseLastModifiedTime() == null)) {
            throw new PublishException.BadRequest("uniqueIdentifier and baseLastModifiedTime are required for " + req.action());
        }
        JsonNode definition = schemaDefinition(req.schemaCode());

        // Validate against what will actually be sent (deactivate/reactivate re-send the current data).
        JsonNode started = create ? null : mdmsClient.searchRecord(req.tenantId(), req.schemaCode(), req.uniqueIdentifier());
        if (!create && started == null) {
            throw new PublishException.NotFound("No record " + req.uniqueIdentifier() + " of " + req.schemaCode()
                    + " at tenant " + req.tenantId() + " on " + properties.clusterEnvName());
        }
        JsonNode data = switch (req.action()) {
            case CREATE, UPDATE -> req.data();
            case DEACTIVATE, REACTIVATE -> started.path("data");
        };
        RecordValidator.Result validation = validator.validate(definition, req.tenantId(), data,
                create ? null : started.path("uniqueIdentifier").asText());
        if (!validation.valid()) {
            throw new PublishException.Invalid(validation);
        }
        String uniqueIdentifier = create ? validation.uniqueIdentifier() : started.path("uniqueIdentifier").asText();

        // Re-read right before sending: this is the compare in compare-and-swap.
        JsonNode current = mdmsClient.searchRecord(req.tenantId(), req.schemaCode(), uniqueIdentifier);
        ObjectNode outgoing = outgoing(req, current, data, uniqueIdentifier);

        JsonNode submitted = create ? mdmsClient.create(outgoing) : mdmsClient.update(outgoing);
        log.info("{} submitted to MDMS: {} {} {}", req.action(), req.tenantId(), req.schemaCode(), uniqueIdentifier);

        JsonNode confirmed;
        try {
            confirmed = awaitPersisted(req.tenantId(), req.schemaCode(), uniqueIdentifier, outgoing,
                    create ? null : lastModified(current));
        } catch (DigitSession.NotLoggedIn | MdmsException e) {
            // The change was already sent: say so instead of failing as if nothing happened.
            return new Result(Status.UNCONFIRMED, submitted, "MDMS accepted the change, but it could not be confirmed: "
                    + e.getMessage() + " Log in again if needed and reload the record to check.");
        }
        if (confirmed == null) {
            return new Result(Status.UNCONFIRMED, submitted,
                    "MDMS accepted the change but it is not in the database after " + confirmTimeout.toSeconds()
                            + "s (the persister may be slow or failing). Reload the record later to check.");
        }
        return new Result(Status.PUBLISHED, confirmed,
                "Published to " + properties.clusterEnvName() + ". The change is recorded in the record's history.");
    }

    /** Builds the MDMS payload, refusing if the server moved on since the user loaded it. */
    private ObjectNode outgoing(Request req, JsonNode current, JsonNode data, String uniqueIdentifier) {
        ObjectNode mdms = mdmsClient.objectMapper().createObjectNode()
                .put("tenantId", req.tenantId())
                .put("schemaCode", req.schemaCode());
        if (req.action() == Action.CREATE) {
            if (current != null) {
                // The table key includes inactive rows, so MDMS's own duplicate check (active only) is not enough.
                throw new PublishException.Conflict(alreadyExists(current, uniqueIdentifier), current);
            }
            mdms.set("data", data);
            mdms.put("isActive", true);
            return mdms;
        }
        if (current == null) {
            throw new PublishException.Conflict("The record was removed from MDMS after you loaded it.", null);
        }
        if (lastModified(current) != req.baseLastModifiedTime()) {
            throw new PublishException.Conflict("Someone changed this record on " + properties.clusterEnvName()
                    + " after you loaded it (last modified by " + current.path("auditDetails").path("lastModifiedBy").asText("?")
                    + "). Review their version, merge, and publish again.", current);
        }
        boolean active = switch (req.action()) {
            case DEACTIVATE -> false;
            case REACTIVATE -> true;
            default -> current.path("isActive").asBoolean(true);
        };
        if (JsonCompare.sameJson(current.path("data"), data) && current.path("isActive").asBoolean(true) == active) {
            throw new PublishException.BadRequest("Nothing to publish: your version is identical to the server.");
        }
        mdms.put("id", current.path("id").asText())
                .put("uniqueIdentifier", uniqueIdentifier)
                .put("isActive", active);
        mdms.set("data", data);
        mdms.set("auditDetails", current.path("auditDetails"));
        return mdms;
    }

    /**
     * MDMS writes asynchronously (Kafka, then the persister), so poll until the row holds what we sent.
     * If it changes to something else instead, another write landed at the same moment: report it as a conflict.
     */
    private JsonNode awaitPersisted(String tenantId, String schemaCode, String uniqueIdentifier, JsonNode sent, Long previousModified) {
        Instant deadline = Instant.now().plus(confirmTimeout);
        JsonNode otherChange = null;
        while (true) {
            JsonNode row = mdmsClient.searchRecord(tenantId, schemaCode, uniqueIdentifier);
            boolean changed = row != null && (previousModified == null || lastModified(row) > previousModified);
            if (changed && JsonCompare.sameJson(row.path("data"), sent.path("data"))
                    && row.path("isActive").asBoolean(true) == sent.path("isActive").asBoolean(true)) {
                return row;
            }
            if (changed) {
                otherChange = row;
            }
            if (Instant.now().isAfter(deadline)) {
                if (otherChange != null) {
                    throw new PublishException.Conflict("Someone else changed this record on " + properties.clusterEnvName()
                            + " at the same moment (last modified by "
                            + otherChange.path("auditDetails").path("lastModifiedBy").asText("?")
                            + "). Their version is the current one; your change, if it was saved, is in the history. "
                            + "Review their version, merge, and publish again.", otherChange);
                }
                return null;
            }
            try {
                Thread.sleep(pollInterval.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
    }

    private JsonNode schemaDefinition(String schemaCode) {
        JsonNode schema = mdmsClient.searchSchema(schemaCode);
        if (schema == null) {
            throw new PublishException.NotFound("Schema " + schemaCode + " does not exist on " + properties.clusterEnvName());
        }
        return schema.path("definition");
    }

    private static String alreadyExists(JsonNode current, String uniqueIdentifier) {
        return current.path("isActive").asBoolean(true)
                ? "A record with unique identifier \"" + uniqueIdentifier + "\" already exists. Open it and update it instead."
                : "An inactive record with unique identifier \"" + uniqueIdentifier + "\" exists. Reactivate it instead of creating a new one.";
    }

    private static long lastModified(JsonNode row) {
        return row.path("auditDetails").path("lastModifiedTime").asLong(0);
    }
}
