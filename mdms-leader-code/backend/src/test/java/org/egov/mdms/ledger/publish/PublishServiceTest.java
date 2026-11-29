package org.egov.mdms.ledger.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.egov.mdms.ledger.config.LedgerProperties;
import org.egov.mdms.ledger.mdms.MdmsClient;
import org.egov.mdms.ledger.publish.PublishService.Action;
import org.egov.mdms.ledger.publish.PublishService.Request;
import org.egov.mdms.ledger.publish.PublishService.Status;
import org.egov.mdms.ledger.validation.RecordValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

class PublishServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ME = "alice-gh";
    private static final String SCHEMA = "HCM.Types";
    private static final String DEFINITION = """
            {"type":"object","required":["code","name"],"x-unique":["code"],
             "properties":{"code":{"type":"string"},"name":{"type":"string"},"rank":{"type":"integer"}}}""";

    private final MdmsClient mdms = mock(MdmsClient.class);
    private final Map<String, ObjectNode> table = new HashMap<>();   // uniqueIdentifier -> row
    private final AtomicLong clock = new AtomicLong(1000);
    private final AtomicBoolean persisterRunning = new AtomicBoolean(true);
    private PublishService publish;

    @BeforeEach
    void setUp() {
        LedgerProperties props = new LedgerProperties("https://unified-dev.digit.org",
                new LedgerProperties.Mdms("/mdms-v2", "dev", 500), "/audit-service");
        publish = new PublishService(props, mdms, new RecordValidator(mdms), Duration.ofMillis(300), Duration.ofMillis(50));
        fakeMdms();
    }

    @Test
    void updateIsPublishedAndConfirmedOnceMdmsHasSavedIt() {
        seed("CO-DELIVERY", "{\"code\":\"CO-DELIVERY\",\"name\":\"Old\"}", true);

        PublishService.Result result = publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"New\"}"), 1000L));

        assertThat(result.status()).isEqualTo(Status.PUBLISHED);
        assertThat(result.record().path("data").path("name").asText()).isEqualTo("New");
        assertThat(table.get("CO-DELIVERY").path("auditDetails").path("lastModifiedBy").asText()).isEqualTo(ME);
    }

    /** A and B both load version 1; A publishes version 2; B's publish from version 1 must not overwrite it. */
    @Test
    void secondPublisherStartingFromTheOldVersionIsRefusedWithTheNewVersion() {
        seed("CO-DELIVERY", "{\"code\":\"CO-DELIVERY\",\"name\":\"v1\"}", true); // both load lastModified 1000

        publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"A's change\"}"), 1000L));

        assertThatThrownBy(() -> publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"B's change from v1\"}"), 1000L)))
                .isInstanceOfSatisfying(PublishException.Conflict.class,
                        c -> assertThat(c.current().path("data").path("name").asText()).isEqualTo("A's change"));
        assertThat(table.get("CO-DELIVERY").path("data").path("name").asText()).isEqualTo("A's change");
    }

    @Test
    void staleEditIsRejectedWithTheServerVersionAndNothingIsWritten() {
        seed("CO-DELIVERY", "{\"code\":\"CO-DELIVERY\",\"name\":\"Changed by B\"}", true); // lastModified 1000

        assertThatThrownBy(() -> publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"A's stale edit\"}"), 999L)))
                .isInstanceOfSatisfying(PublishException.Conflict.class,
                        c -> assertThat(c.current().path("data").path("name").asText()).isEqualTo("Changed by B"));
        verify(mdms, never()).update(any());
    }

    @Test
    void anotherWriteLandingAtTheSameMomentIsReportedAsAConflict() {
        seed("CO-DELIVERY", "{\"code\":\"CO-DELIVERY\",\"name\":\"Old\"}", true);
        doAnswer(inv -> {
            ObjectNode ours = inv.<JsonNode>getArgument(0).deepCopy();
            stamp(ours, ME);
            ObjectNode theirs = ours.deepCopy();
            theirs.putObject("data").put("code", "CO-DELIVERY").put("name", "Bob's change");
            stamp(theirs, "bob-gh");
            table.put("CO-DELIVERY", theirs);
            return ours;
        }).when(mdms).update(any());

        assertThatThrownBy(() -> publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"Alice's change\"}"), 1000L)))
                .isInstanceOfSatisfying(PublishException.Conflict.class, c -> {
                    assertThat(c.getMessage()).contains("at the same moment").contains("bob-gh");
                    assertThat(c.current().path("data").path("name").asText()).isEqualTo("Bob's change");
                });
    }

    @Test
    void createOverAnInactiveRecordAsksToReactivateInstead() {
        seed("OLD", "{\"code\":\"OLD\",\"name\":\"x\"}", false);

        assertThatThrownBy(() -> publish.publish(new Request(Action.CREATE, "dev", SCHEMA, null,
                data("{\"code\":\"OLD\",\"name\":\"again\"}"), null)))
                .isInstanceOf(PublishException.Conflict.class)
                .hasMessageContaining("Reactivate");
    }

    @Test
    void createThenDeactivateThenReactivateAreEachConfirmed() {
        PublishService.Result created = publish.publish(new Request(Action.CREATE, "dev", SCHEMA, null,
                data("{\"code\":\"NEW\",\"name\":\"Brand new\"}"), null));
        assertThat(created.status()).isEqualTo(Status.PUBLISHED);

        long lm = table.get("NEW").path("auditDetails").path("lastModifiedTime").asLong();
        assertThat(publish.publish(new Request(Action.DEACTIVATE, "dev", SCHEMA, "NEW", null, lm)).status())
                .isEqualTo(Status.PUBLISHED);
        assertThat(table.get("NEW").path("isActive").asBoolean()).isFalse();

        lm = table.get("NEW").path("auditDetails").path("lastModifiedTime").asLong();
        assertThat(publish.publish(new Request(Action.REACTIVATE, "dev", SCHEMA, "NEW", null, lm)).status())
                .isEqualTo(Status.PUBLISHED);
        assertThat(table.get("NEW").path("isActive").asBoolean()).isTrue();
    }

    @Test
    void unchangedVersionIsNotSent() {
        seed("SAME", "{\"code\":\"SAME\",\"name\":\"x\"}", true);

        assertThatThrownBy(() -> publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "SAME",
                data("{\"code\":\"SAME\",\"name\":\"x\"}"), 1000L)))
                .isInstanceOf(PublishException.BadRequest.class)
                .hasMessageContaining("Nothing to publish");
        verify(mdms, never()).update(any());
    }

    @Test
    void invalidDataIsRefusedBeforeWriting() {
        assertThatThrownBy(() -> publish.publish(new Request(Action.CREATE, "dev", SCHEMA, null,
                data("{\"code\":\"X\",\"rank\":\"high\"}"), null)))
                .isInstanceOfSatisfying(PublishException.Invalid.class, e -> assertThat(e.validation().problems())
                        .extracting(RecordValidator.Problem::keyword).contains("required", "type"));
        verify(mdms, never()).create(any());
    }

    @Test
    void validateChecksTheSchemaBeforeLookingForAnExistingRecord() {
        seed("TAKEN", "{\"code\":\"TAKEN\",\"name\":\"x\"}", true);

        RecordValidator.Result invalid = publish.validate("dev", SCHEMA, data("{\"code\":\"TAKEN\"}"), null);
        assertThat(invalid.problems()).extracting(RecordValidator.Problem::keyword).containsExactly("required");
        verify(mdms, never()).searchRecord(anyString(), anyString(), anyString());

        RecordValidator.Result duplicate = publish.validate("dev", SCHEMA, data("{\"code\":\"TAKEN\",\"name\":\"y\"}"), null);
        assertThat(duplicate.problems()).extracting(RecordValidator.Problem::keyword).containsExactly("exists");

        assertThat(publish.validate("dev", SCHEMA, data("{\"code\":\"FREE\",\"name\":\"y\"}"), null).valid()).isTrue();
    }

    @Test
    void sessionEndingWhileConfirmingSaysTheChangeWasSent() {
        seed("CO-DELIVERY", "{\"code\":\"CO-DELIVERY\",\"name\":\"Old\"}", true);
        JsonNode[] calls = {null};
        when(mdms.searchRecord(anyString(), anyString(), anyString())).thenAnswer(inv -> {
            if (calls[0] != null) {
                throw new org.egov.mdms.ledger.auth.DigitSession.NotLoggedIn("Your DIGIT session has expired. Log in again.");
            }
            return table.get("CO-DELIVERY").deepCopy();
        });
        doAnswer(inv -> {
            calls[0] = inv.getArgument(0);
            return calls[0];
        }).when(mdms).update(any());

        PublishService.Result result = publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"New\"}"), 1000L));

        assertThat(result.status()).isEqualTo(Status.UNCONFIRMED);
        assertThat(result.message()).contains("MDMS accepted the change").contains("session has expired");
    }

    @Test
    void writeThatNeverLandsIsReportedUnconfirmed() {
        seed("CO-DELIVERY", "{\"code\":\"CO-DELIVERY\",\"name\":\"Old\"}", true);
        persisterRunning.set(false);

        PublishService.Result result = publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"New\"}"), 1000L));

        assertThat(result.status()).isEqualTo(Status.UNCONFIRMED);
        assertThat(table.get("CO-DELIVERY").path("data").path("name").asText()).isEqualTo("Old");
    }

    // ---- in-memory MDMS: writes land only while the "persister" runs, and stamp the user like MDMS does

    private void fakeMdms() {
        when(mdms.objectMapper()).thenReturn(JSON);
        when(mdms.searchSchema(SCHEMA)).thenAnswer(inv -> node("{\"code\":\"" + SCHEMA + "\",\"definition\":" + DEFINITION + "}"));
        when(mdms.searchRecord(anyString(), anyString(), anyString())).thenAnswer(inv -> {
            ObjectNode row = table.get(inv.<String>getArgument(2));
            return row == null ? null : row.deepCopy();
        });
        when(mdms.countExisting(anyString(), anyString(), anyList())).thenReturn(0);
        doAnswer(inv -> {
            ObjectNode row = inv.<JsonNode>getArgument(0).deepCopy();
            String uid = row.path("data").path("code").asText();
            row.put("id", "id-" + uid).put("uniqueIdentifier", uid);
            stamp(row, ME);
            if (persisterRunning.get()) {
                table.put(uid, row);
            }
            return row;
        }).when(mdms).create(any());
        doAnswer(inv -> {
            ObjectNode row = inv.<JsonNode>getArgument(0).deepCopy();
            stamp(row, ME);
            if (persisterRunning.get()) {
                table.put(row.path("uniqueIdentifier").asText(), row);
            }
            return row;
        }).when(mdms).update(any());
    }

    private void stamp(ObjectNode row, String user) {
        row.putObject("auditDetails").put("lastModifiedBy", user).put("lastModifiedTime", clock.incrementAndGet());
    }

    private void seed(String uid, String data, boolean active) {
        ObjectNode row = (ObjectNode) node("{\"id\":\"id-" + uid + "\",\"tenantId\":\"dev\",\"schemaCode\":\"" + SCHEMA
                + "\",\"uniqueIdentifier\":\"" + uid + "\",\"isActive\":" + active + ",\"data\":" + data
                + ",\"auditDetails\":{\"lastModifiedBy\":\"someone\",\"lastModifiedTime\":1000}}");
        table.put(uid, row);
    }

    private static JsonNode data(String json) {
        return node(json);
    }

    private static JsonNode node(String json) {
        try {
            return JSON.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }
}
