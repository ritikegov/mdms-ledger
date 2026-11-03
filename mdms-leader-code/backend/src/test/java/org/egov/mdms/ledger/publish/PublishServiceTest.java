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

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.egov.mdms.ledger.access.AccessService;
import org.egov.mdms.ledger.config.LedgerProperties;
import org.egov.mdms.ledger.git.GitCli;
import org.egov.mdms.ledger.git.GitIdentity;
import org.egov.mdms.ledger.git.LedgerRepository;
import org.egov.mdms.ledger.git.LedgerRepository.LockHeldException;
import org.egov.mdms.ledger.mdms.MdmsClient;
import org.egov.mdms.ledger.publish.PublishService.Action;
import org.egov.mdms.ledger.publish.PublishService.Request;
import org.egov.mdms.ledger.publish.PublishService.Status;
import org.egov.mdms.ledger.snapshot.SnapshotLayout;
import org.egov.mdms.ledger.validation.RecordValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Publish against a real (local, bare) git remote and an in-memory MDMS that behaves like the real one. */
class PublishServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final GitIdentity ALICE = new GitIdentity("alice-gh", "Alice", "alice@example.org");
    private static final GitIdentity BOB = new GitIdentity("bob-gh", "Bob", "bob@example.org");
    private static final String SCHEMA = "HCM.Types";
    private static final String DEFINITION = """
            {"type":"object","required":["code","name"],"x-unique":["code"],
             "properties":{"code":{"type":"string"},"name":{"type":"string"},"rank":{"type":"integer"}}}""";

    @TempDir
    Path tmp;

    private final GitCli cli = new GitCli("ssh");
    private final MdmsClient mdms = mock(MdmsClient.class);
    private final Map<String, ObjectNode> table = new HashMap<>();   // uniqueIdentifier -> row
    private final AtomicLong clock = new AtomicLong(1000);
    private final AtomicBoolean persisterRunning = new AtomicBoolean(true);
    private Path remote;
    private LedgerProperties props;
    private LedgerRepository repository;
    private LedgerOutbox outbox;
    private PublishService publish;

    @BeforeEach
    void setUp() throws Exception {
        remote = tmp.resolve("remote.git");
        cli.gitOrThrow(tmp, "init", "--quiet", "--bare", "-b", "main", remote.toString());
        props = new LedgerProperties("dev",
                new LedgerProperties.Mdms("http://localhost:8080", "/egov-mdms-service", null, "dev", false, 500),
                new LedgerProperties.Git(remote.toString(), "main", tmp.resolve("work/repo").toString(),
                        "mdms-leader-data", null, tmp.resolve("kh").toString()));
        repository = new LedgerRepository(props, cli);
        AccessService access = mock(AccessService.class);
        when(access.requireIdentity()).thenReturn(ALICE);
        outbox = new LedgerOutbox(repository, JSON, props);
        publish = new PublishService(props, mdms, new RecordValidator(mdms), repository, new SnapshotLayout(), access,
                outbox, Duration.ofMillis(300), Duration.ofMillis(50), Duration.ofMinutes(5));
        fakeMdms();
    }

    @Test
    void updatePublishesToMdmsThenCommitsTheConfirmedRecordAsTheUser() {
        seed("CO-DELIVERY", "{\"code\":\"CO-DELIVERY\",\"name\":\"Old\"}", true);

        PublishService.Result result = publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"New\"}"), 1000L, "rename for round 2"));

        assertThat(result.status()).isEqualTo(Status.PUBLISHED);
        assertThat(table.get("CO-DELIVERY").path("data").path("name").asText()).isEqualTo("New");
        String file = git("show", "main:mdms-leader-data/dev/" + new SnapshotLayout().dataPath("dev", "HCM.Types", "CO-DELIVERY"));
        assertThat(file).contains("\"name\": \"New\"").contains("\"lastModifiedBy\": \"github:alice-gh\"");
        String log = git("log", "-1", "--format=%an|%s%n%b");
        assertThat(log).startsWith("Alice|update(dev): HCM.Types CO-DELIVERY @ dev")
                .contains("rename for round 2").contains("Published-By: alice-gh").contains("Ledger-Action: update");
        assertThat(git("for-each-ref", "refs/ledger")).isBlank(); // lock released
    }

    @Test
    void publishReplacesACopyUnderTheOldFileNameInsteadOfDuplicatingIt() {
        // The ledger was last written by a build that used the pre-case-suffix file names.
        SnapshotLayout layout = new SnapshotLayout();
        String legacy = "mdms-leader-data/dev/" + layout.legacyDataPath("dev", SCHEMA, "CO-DELIVERY");
        Path other = tmp.resolve("other");
        cli.gitOrThrow(tmp, "clone", "--quiet", remote.toString(), other.toString());
        cli.gitOrThrow(other, "checkout", "--quiet", "-B", "main");
        try {
            Files.createDirectories(other.resolve(legacy).getParent());
            Files.writeString(other.resolve(legacy), "{\"old\": true}\n");
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        cli.gitOrThrow(other, "add", "-A");
        cli.gitOrThrow(other, "-c", "user.name=Bob", "-c", "user.email=bob@example.org", "commit", "--quiet", "-m", "old layout");
        cli.gitOrThrow(other, "push", "--quiet", "origin", "HEAD:refs/heads/main");
        seed("CO-DELIVERY", "{\"code\":\"CO-DELIVERY\",\"name\":\"Old\"}", true);

        publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"New\"}"), 1000L, null));

        String files = git("ls-tree", "-r", "--name-only", "main");
        assertThat(files).doesNotContain(legacy)
                .contains("mdms-leader-data/dev/" + layout.dataPath("dev", SCHEMA, "CO-DELIVERY"));
    }

    @Test
    void staleEditIsRejectedWithTheServerVersionAndNothingIsWritten() {
        seed("CO-DELIVERY", "{\"code\":\"CO-DELIVERY\",\"name\":\"Changed by B\"}", true); // lastModified 1000

        assertThatThrownBy(() -> publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"A's stale edit\"}"), 999L, null)))
                .isInstanceOfSatisfying(PublishException.Conflict.class,
                        c -> assertThat(c.current().path("data").path("name").asText()).isEqualTo("Changed by B"));
        verify(mdms, never()).update(any(), anyString());
        assertThat(git("for-each-ref", "refs/ledger")).isBlank();
    }

    @Test
    void createOverAnInactiveRecordAsksToReactivateInstead() {
        seed("OLD", "{\"code\":\"OLD\",\"name\":\"x\"}", false);

        assertThatThrownBy(() -> publish.publish(new Request(Action.CREATE, "dev", SCHEMA, null,
                data("{\"code\":\"OLD\",\"name\":\"again\"}"), null, null)))
                .isInstanceOf(PublishException.Conflict.class)
                .hasMessageContaining("Reactivate");
    }

    @Test
    void createThenDeactivateThenReactivateEachLeaveAnAuditedCommit() {
        PublishService.Result created = publish.publish(new Request(Action.CREATE, "dev", SCHEMA, null,
                data("{\"code\":\"NEW\",\"name\":\"Brand new\"}"), null, null));
        assertThat(created.status()).isEqualTo(Status.PUBLISHED);

        long lm = table.get("NEW").path("auditDetails").path("lastModifiedTime").asLong();
        publish.publish(new Request(Action.DEACTIVATE, "dev", SCHEMA, "NEW", null, lm, "no longer used"));
        assertThat(table.get("NEW").path("isActive").asBoolean()).isFalse();

        lm = table.get("NEW").path("auditDetails").path("lastModifiedTime").asLong();
        publish.publish(new Request(Action.REACTIVATE, "dev", SCHEMA, "NEW", null, lm, null));

        assertThat(git("log", "--format=%s", "main")).contains("reactivate(dev)", "deactivate(dev)", "create(dev)");
    }

    @Test
    void invalidDataIsRefusedBeforeLockingOrWriting() {
        assertThatThrownBy(() -> publish.publish(new Request(Action.CREATE, "dev", SCHEMA, null,
                data("{\"code\":\"X\",\"rank\":\"high\"}"), null, null)))
                .isInstanceOfSatisfying(PublishException.Invalid.class, e -> assertThat(e.validation().problems())
                        .extracting(RecordValidator.Problem::keyword).contains("required", "type"));
        verify(mdms, never()).create(any(), anyString());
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
    void someoneElsesLockBlocksAndAnExpiredOneIsTakenOver() {
        seed("CO-DELIVERY", "{\"code\":\"CO-DELIVERY\",\"name\":\"Old\"}", true);
        String key = "dev/dev/" + SCHEMA + "/CO-DELIVERY";

        LedgerRepository bobsLaptop = new LedgerRepository(new LedgerProperties("dev", props.mdms(),
                new LedgerProperties.Git(remote.toString(), "main", tmp.resolve("bob/repo").toString(),
                        "mdms-leader-data", null, tmp.resolve("kh2").toString())), cli);
        bobsLaptop.acquireLock(BOB, key, Duration.ofMinutes(5));

        assertThatThrownBy(() -> publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"New\"}"), 1000L, null)))
                .isInstanceOfSatisfying(LockHeldException.class, e -> assertThat(e.heldBy()).isEqualTo("bob-gh"));

        // Bob's laptop crashed and his lock is now older than the TTL: Alice may take over.
        assertThat(repository.acquireLock(ALICE, key, Duration.ZERO)).isNotNull();
    }

    @Test
    void writeThatNeverLandsIsReportedUnconfirmedAndNotCommitted() {
        seed("CO-DELIVERY", "{\"code\":\"CO-DELIVERY\",\"name\":\"Old\"}", true);
        persisterRunning.set(false);

        PublishService.Result result = publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"New\"}"), 1000L, null));

        assertThat(result.status()).isEqualTo(Status.UNCONFIRMED);
        assertThat(cli.git(remote, "rev-parse", "--verify", "--quiet", "main").ok()).isFalse();
    }

    @Test
    void githubDownBeforePublishingRefusesWithoutTouchingMdms() throws Exception {
        seed("CO-DELIVERY", "{\"code\":\"CO-DELIVERY\",\"name\":\"Old\"}", true);
        repository.ensureCloned();
        Files.move(remote, tmp.resolve("parked.git")); // no GitHub = no cross-developer lock

        assertThatThrownBy(() -> publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"New\"}"), 1000L, null)))
                .isInstanceOf(org.egov.mdms.ledger.git.GitException.class);
        verify(mdms, never()).update(any(), anyString());
    }

    @Test
    void githubDroppingAfterTheMdmsWriteQueuesTheCommitWithTheOriginalAuthor() throws Exception {
        seed("CO-DELIVERY", "{\"code\":\"CO-DELIVERY\",\"name\":\"Old\"}", true);
        Path parked = tmp.resolve("parked.git");
        JsonNode[] sent = new JsonNode[1];
        doAnswer(inv -> {
            ObjectNode row = inv.<JsonNode>getArgument(0).deepCopy();
            stamp(row, inv.getArgument(1));
            table.put(row.path("uniqueIdentifier").asText(), row);
            sent[0] = row;
            Files.move(remote, parked); // GitHub goes away while MDMS persists
            return row;
        }).when(mdms).update(any(), anyString());

        PublishService.Result result = publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"New\"}"), 1000L, null));
        assertThat(result.status()).isEqualTo(Status.PENDING_LEDGER);
        assertThat(table.get("CO-DELIVERY").path("data").path("name").asText()).isEqualTo("New"); // MDMS not rolled back
        assertThat(outbox.size()).isEqualTo(1);

        Files.move(parked, remote);
        outbox.flush();

        assertThat(outbox.size()).isZero();
        assertThat(git("log", "-1", "--format=%an|%s")).isEqualTo("Alice|update(dev): HCM.Types CO-DELIVERY @ dev\n");
        // The lock left behind while GitHub was down does not block Alice's next edit.
        long lm = table.get("CO-DELIVERY").path("auditDetails").path("lastModifiedTime").asLong();
        fakeMdms();
        assertThat(publish.publish(new Request(Action.UPDATE, "dev", SCHEMA, "CO-DELIVERY",
                data("{\"code\":\"CO-DELIVERY\",\"name\":\"Newer\"}"), lm, null)).status()).isEqualTo(Status.PUBLISHED);
    }

    // ---- in-memory MDMS: writes land only while the "persister" runs, and stamp the actor like MDMS does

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
            stamp(row, inv.getArgument(1));
            if (persisterRunning.get()) {
                table.put(uid, row);
            }
            return row;
        }).when(mdms).create(any(), anyString());
        doAnswer(inv -> {
            ObjectNode row = inv.<JsonNode>getArgument(0).deepCopy();
            stamp(row, inv.getArgument(1));
            if (persisterRunning.get()) {
                table.put(row.path("uniqueIdentifier").asText(), row);
            }
            return row;
        }).when(mdms).update(any(), anyString());
    }

    private void stamp(ObjectNode row, String login) {
        row.putObject("auditDetails").put("lastModifiedBy", "github:" + login).put("lastModifiedTime", clock.incrementAndGet());
    }

    private void seed(String uid, String data, boolean active) {
        ObjectNode row = (ObjectNode) node("{\"id\":\"id-" + uid + "\",\"tenantId\":\"dev\",\"schemaCode\":\"" + SCHEMA
                + "\",\"uniqueIdentifier\":\"" + uid + "\",\"isActive\":" + active + ",\"data\":" + data
                + ",\"auditDetails\":{\"lastModifiedBy\":\"someone\",\"lastModifiedTime\":1000}}");
        table.put(uid, row);
    }

    private String git(String... args) {
        return cli.gitOrThrow(remote, args).stdout();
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
