package org.egov.mdms.ledger.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.egov.mdms.ledger.access.AccessService;
import org.egov.mdms.ledger.config.LedgerProperties;
import org.egov.mdms.ledger.git.GitCli;
import org.egov.mdms.ledger.git.GitIdentity;
import org.egov.mdms.ledger.git.LedgerRepository;
import org.egov.mdms.ledger.mdms.MdmsClient;
import org.egov.mdms.ledger.records.RecordService;
import org.egov.mdms.ledger.snapshot.SnapshotLayout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Runs sync against a real (local, bare) git remote and a stubbed MDMS. */
class SyncServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final GitIdentity ALICE = new GitIdentity("alice-gh", "Alice", "alice@example.org");

    @TempDir
    Path tmp;

    private final GitCli cli = new GitCli("ssh");
    private final MdmsClient mdms = mock(MdmsClient.class);
    private final SnapshotLayout layout = new SnapshotLayout();
    private Path remote;
    private LedgerRepository repository;
    private SyncService sync;

    @BeforeEach
    void setUp() throws Exception {
        remote = tmp.resolve("remote.git");
        cli.gitOrThrow(tmp, "init", "--quiet", "--bare", "-b", "main", remote.toString());
        LedgerProperties props = new LedgerProperties("qa",
                new LedgerProperties.Mdms("http://localhost:8094", "/mdms-v2", null, "pb", false, 500),
                new LedgerProperties.Git(remote.toString(), "main", tmp.resolve("work/repo").toString(),
                        "mdms-leader-data", null, tmp.resolve("kh").toString()));
        repository = new LedgerRepository(props, cli);
        sync = new SyncService(props, mdms, repository, layout, mock(AccessService.class));

        when(mdms.searchSchemas("pb")).thenReturn(List.of(
                node("{\"tenantId\":\"pb\",\"code\":\"tenant.tenants\",\"definition\":{}}"),
                node("{\"tenantId\":\"pb\",\"code\":\"common.Dept\",\"definition\":{\"x-unique\":[\"code\"]}}")));
        when(mdms.searchData("pb", "tenant.tenants")).thenReturn(List.of(
                row("t1", "pb", "tenant.tenants", "pb.amritsar", "{\"code\":\"pb.amritsar\"}")));
        stubData("pb", List.of(
                row("t1", "pb", "tenant.tenants", "pb.amritsar", "{\"code\":\"pb.amritsar\"}"),
                row("d1", "pb", "common.Dept", "HR", "{\"code\":\"HR\",\"name\":\"Human Resources\"}")));
        stubData("pb.amritsar", List.of(
                row("d2", "pb.amritsar", "common.Dept", "ENG", "{\"code\":\"ENG\"}")));
    }

    @Test
    void initialImportCommitsEverythingAsTheUser() {
        SyncJob job = runSync();

        assertThat(job.state()).isEqualTo(SyncJob.State.SUCCEEDED);
        assertThat(job.tenants()).containsExactly("pb", "pb.amritsar");
        assertThat(job.added()).isEqualTo(5);
        assertThat(remoteFile(dataPath("pb.amritsar", "common.Dept", "ENG"))).contains("\"id\": \"d2\"");
        assertThat(remoteFile("mdms-leader-data/qa/" + layout.schemaPath("pb", "common.Dept"))).contains("x-unique");

        String log = git("log", "-1", "--format=%an <%ae>|%cn|%s%n%b");
        assertThat(log).startsWith("Alice <alice@example.org>|Alice|sync(qa): initial import of 2 schemas, 3 records");
        assertThat(log).contains("Cluster-Env: qa").contains("Synced-By: alice-gh").contains("Mdms-Tenants: pb, pb.amritsar");
    }

    @Test
    void secondSyncWithNoServerChangesMakesNoCommit() {
        runSync();
        SyncJob again = runSync();

        assertThat(again.state()).isEqualTo(SyncJob.State.SUCCEEDED);
        assertThat(again.commitSha()).isNull();
        assertThat(git("rev-list", "--count", "main").trim()).isEqualTo("1");
    }

    @Test
    void outOfBandChangesAreRecordedAsModifiedAndRemoved() {
        runSync();
        stubData("pb", List.of(
                row("t1", "pb", "tenant.tenants", "pb.amritsar", "{\"code\":\"pb.amritsar\"}"),
                row("d1", "pb", "common.Dept", "HR", "{\"code\":\"HR\",\"name\":\"People Ops\"}")));
        stubData("pb.amritsar", List.of());

        SyncJob job = runSync();

        assertThat(job.modified()).isEqualTo(1);
        assertThat(job.removed()).isEqualTo(1);
        assertThat(git("log", "-1", "--format=%s")).startsWith("sync(qa): 0 added, 1 modified, 1 removed");
        assertThat(remoteFile(dataPath("pb", "common.Dept", "HR"))).contains("People Ops");
    }

    @Test
    void retriesWhenSomeoneElsePushesMidSyncAndNeverTouchesCodeOrOtherEnvs() throws Exception {
        Path other = cloneElsewhere("other");
        Files.createDirectories(other.resolve("mdms-leader-code"));
        Files.writeString(other.resolve("mdms-leader-code/README.md"), "code\n");
        Files.createDirectories(other.resolve("mdms-leader-data/dev"));
        Files.writeString(other.resolve("mdms-leader-data/dev/keep.json"), "{}\n");
        commitAndPush(other, "seed code and dev data");

        // The first time sync reads MDMS, a teammate pushes; our push must be rejected and redone.
        AtomicBoolean pushedOnce = new AtomicBoolean();
        when(mdms.searchSchemas("pb")).thenAnswer(inv -> {
            if (pushedOnce.compareAndSet(false, true)) {
                cli.gitOrThrow(other, "pull", "--quiet");
                Files.writeString(other.resolve("mdms-leader-code/README.md"), "code v2\n");
                commitAndPush(other, "teammate change");
            }
            return List.of(node("{\"tenantId\":\"pb\",\"code\":\"common.Dept\",\"definition\":{}}"));
        });

        SyncJob job = runSync();

        assertThat(job.state()).isEqualTo(SyncJob.State.SUCCEEDED);
        verify(mdms, times(2)).searchSchemas("pb");
        assertThat(remoteFile("mdms-leader-code/README.md")).isEqualTo("code v2\n");
        assertThat(remoteFile("mdms-leader-data/dev/keep.json")).isEqualTo("{}\n");
        assertThat(git("log", "--format=%s", "main")).contains("teammate change", "sync(qa)");
    }

    @Test
    void writeAccessCheckLeavesNoRefsBehind() {
        repository.verifyWriteAccess(ALICE);
        assertThat(git("for-each-ref", "refs/ledger")).isBlank();
    }

    @Test
    void mdmsFailureFailsTheJobWithoutCommitting() {
        doThrow(new RuntimeException("MDMS not reachable")).when(mdms).forEachData(eq("pb.amritsar"), isNull(), any());

        SyncJob job = runSync();

        assertThat(job.state()).isEqualTo(SyncJob.State.FAILED);
        assertThat(job.message()).contains("MDMS not reachable");
        assertThat(cli.git(remote, "rev-parse", "--verify", "--quiet", "main").ok()).isFalse();
    }

    @Test
    void aCrashOutsideNormalErrorsStillEndsTheJobInsteadOfLeavingItRunning() {
        doThrow(new OutOfMemoryError("Java heap space")).when(mdms).forEachData(eq("pb.amritsar"), isNull(), any());

        SyncJob job = runSync();

        assertThat(job.state()).isEqualTo(SyncJob.State.FAILED);
        assertThat(job.message()).contains("ran out of memory");
    }

    @Test
    void unchangedFilesAreNotRewrittenAndRemovedRecordsAreDeleted() throws Exception {
        runSync();
        Path hr = repository.envDir().resolve(layout.dataPath("pb", "common.Dept", "HR"));
        java.nio.file.attribute.FileTime before = java.nio.file.attribute.FileTime.fromMillis(1_000_000L);
        Files.setLastModifiedTime(hr, before);
        stubData("pb.amritsar", List.of());

        SyncJob job = runSync();

        assertThat(job.removed()).isEqualTo(1);
        assertThat(Files.getLastModifiedTime(hr)).isEqualTo(before);
        assertThat(Files.exists(repository.envDir().resolve(layout.dataPath("pb.amritsar", "common.Dept", "ENG")))).isFalse();
    }

    @Test
    void recordsWrittenUnderTheOldFileNamesAreStillListedAndShown() throws Exception {
        Path other = cloneElsewhere("other");
        Path legacy = other.resolve("mdms-leader-data/qa/data/pb/common.Dept/HR.json");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy, layout.toCanonicalJson(
                row("d1", "pb", "common.Dept", "HR", "{\"code\":\"HR\",\"name\":\"Human Resources\"}")));
        commitAndPush(other, "written by an older build");
        when(mdms.objectMapper()).thenReturn(JSON);
        repository.refresh();
        RecordService records = new RecordService(repository, layout, mdms);

        assertThat(records.records("pb", "common.Dept")).containsExactly("HR");
        RecordService.RecordView view = records.view(new RecordService.Key(RecordService.Kind.DATA, "pb", "common.Dept", "HR"));
        assertThat(view.ledger().content().path("data").path("name").asText()).isEqualTo("Human Resources");
        assertThat(records.schemas()).extracting(RecordService.SchemaSummary::schemaCode).contains("common.Dept");
    }

    @Test
    void recordsDifferingOnlyInCaseGetFilesThatDoNotClashOnMacOrWindows() {
        stubData("pb.amritsar", List.of(
                row("d2", "pb.amritsar", "common.Dept", "ENG", "{\"code\":\"ENG\"}"),
                row("d3", "pb.amritsar", "common.Dept", "eng", "{\"code\":\"eng\"}"),
                row("d4", "pb.amritsar", "common.Dept", "Eng", "{\"code\":\"Eng\"}")));

        SyncJob job = runSync();

        assertThat(job.state()).isEqualTo(SyncJob.State.SUCCEEDED);
        List<String> files = List.of(git("ls-tree", "-r", "--name-only", "main").split("\n"));
        assertThat(files.stream().map(f -> f.toLowerCase(java.util.Locale.ROOT)).distinct()).hasSameSizeAs(files);
        assertThat(remoteFile(dataPath("pb.amritsar", "common.Dept", "eng"))).contains("\"id\": \"d3\"");
        assertThat(remoteFile(dataPath("pb.amritsar", "common.Dept", "Eng"))).contains("\"id\": \"d4\"");
    }

    @Test
    void historyFollowsARecordAcrossAFileNameChange() throws Exception {
        // A ledger written with the old file names (original case, no suffix).
        Path other = cloneElsewhere("other");
        Path legacy = other.resolve("mdms-leader-data/qa/data/pb/common.Dept/HR.json");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy, layout.toCanonicalJson(
                row("d1", "pb", "common.Dept", "HR", "{\"code\":\"HR\",\"name\":\"Human Resources\"}")));
        commitAndPush(other, "old layout");
        String oldSha = git("rev-parse", "main").trim();

        runSync();

        String path = layout.dataPath("pb", "common.Dept", "HR");
        List<LedgerRepository.HistoryEntry> history = repository.history(path, 10);
        assertThat(history).extracting(LedgerRepository.HistoryEntry::sha).contains(oldSha);
        LedgerRepository.HistoryEntry old = history.stream().filter(h -> h.sha().equals(oldSha)).findFirst().orElseThrow();
        assertThat(old.path()).isEqualTo("data/pb/common.Dept/HR.json");
        assertThat(repository.show(oldSha, old.path())).contains("Human Resources");
        assertThat(history.get(0).path()).isEqualTo(path);
    }

    // ---- One schema only.

    @Test
    void schemaSyncRecordsOnlyThatSchemaAndLeavesEverythingElseAlone() {
        runSync();
        String tenantFile = remoteFile(dataPath("pb", "tenant.tenants", "pb.amritsar"));
        // On the server: HR renamed, ENG removed, a new FIN at pb.amritsar, and also a change to
        // another schema (tenant.tenants) that this sync must not pick up.
        stubSchema();
        stubSchemaData("pb", "common.Dept", List.of(
                row("d1", "pb", "common.Dept", "HR", "{\"code\":\"HR\",\"name\":\"People Ops\"}"),
                // Child-tenant rows MDMS repeats for the parent, and a stray row of another schema.
                row("t1", "pb", "tenant.tenants", "pb.amritsar", "{\"code\":\"changed\"}")));
        stubSchemaData("pb.amritsar", "common.Dept", List.of(
                row("d1", "pb", "common.Dept", "HR", "{\"code\":\"HR\",\"name\":\"People Ops\"}"),
                row("d5", "pb.amritsar", "common.Dept", "FIN", "{\"code\":\"FIN\"}")));

        SyncJob job = runSchemaSync("common.Dept");

        assertThat(job.state()).isEqualTo(SyncJob.State.SUCCEEDED);
        assertThat(job.records()).isEqualTo(2);
        assertThat(List.of(job.added(), job.modified(), job.removed())).containsExactly(1, 1, 1);
        assertThat(remoteFile(dataPath("pb", "common.Dept", "HR"))).contains("People Ops");
        assertThat(remoteFile(dataPath("pb.amritsar", "common.Dept", "FIN"))).contains("\"id\": \"d5\"");
        assertThat(cli.git(remote, "cat-file", "-e", "main:" + dataPath("pb.amritsar", "common.Dept", "ENG")).ok()).isFalse();
        assertThat(remoteFile(dataPath("pb", "tenant.tenants", "pb.amritsar"))).isEqualTo(tenantFile);
        assertThat(remoteFile("mdms-leader-data/qa/" + layout.schemaPath("pb", "tenant.tenants"))).isNotBlank();

        String log = git("log", "-1", "--format=%s%n%b");
        assertThat(log).startsWith("sync(qa): common.Dept - 1 added, 1 modified, 1 removed");
        assertThat(log).contains("Sync-Scope: schema").contains("Schema-Code: common.Dept").contains("Synced-By: alice-gh");
    }

    @Test
    void schemaSyncWithNothingNewMakesNoCommit() {
        runSync();
        stubSchema();
        stubSchemaData("pb", "common.Dept", List.of(
                row("d1", "pb", "common.Dept", "HR", "{\"code\":\"HR\",\"name\":\"Human Resources\"}")));
        stubSchemaData("pb.amritsar", "common.Dept", List.of(
                row("d2", "pb.amritsar", "common.Dept", "ENG", "{\"code\":\"ENG\"}")));

        SyncJob job = runSchemaSync("common.Dept");

        assertThat(job.commitSha()).isNull();
        assertThat(job.message()).startsWith("Already up to date");
        assertThat(git("rev-list", "--count", "main").trim()).isEqualTo("1");
    }

    @Test
    void schemaSyncMovesRecordsStillUnderTheOldFileNames() throws Exception {
        Path other = cloneElsewhere("other");
        Path legacy = other.resolve("mdms-leader-data/qa/data/pb/common.Dept/HR.json");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy, layout.toCanonicalJson(
                row("d1", "pb", "common.Dept", "HR", "{\"code\":\"HR\",\"name\":\"Human Resources\"}")));
        commitAndPush(other, "written by an older build");
        stubSchema();
        stubSchemaData("pb", "common.Dept", List.of(
                row("d1", "pb", "common.Dept", "HR", "{\"code\":\"HR\",\"name\":\"Human Resources\"}")));
        stubSchemaData("pb.amritsar", "common.Dept", List.of());

        runSchemaSync("common.Dept");

        List<String> files = List.of(git("ls-tree", "-r", "--name-only", "main").split("\n"));
        assertThat(files).contains(dataPath("pb", "common.Dept", "HR")).doesNotContain("mdms-leader-data/qa/data/pb/common.Dept/HR.json");
    }

    @Test
    void schemaSyncIsRefusedWhileAFullSyncHoldsTheWorkspace() throws Exception {
        java.util.concurrent.CountDownLatch holding = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Thread fullSync = new Thread(() -> repository.exclusively(java.time.Duration.ZERO, () -> {
            holding.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return null;
        }));
        fullSync.start();
        holding.await();
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> sync.runSchema(
                    SyncJob.running("job", "qa", ALICE.githubLogin()), ALICE, "common.Dept", java.time.Duration.ZERO))
                    .isInstanceOf(LedgerRepository.WorkspaceBusyException.class);
        } finally {
            release.countDown();
            fullSync.join();
        }
    }

    private void stubSchema() {
        when(mdms.searchSchema("common.Dept")).thenReturn(node("{\"tenantId\":\"pb\",\"code\":\"common.Dept\",\"definition\":{\"x-unique\":[\"code\"]}}"));
        when(mdms.searchSchema("tenant.tenants")).thenReturn(node("{\"tenantId\":\"pb\",\"code\":\"tenant.tenants\",\"definition\":{}}"));
    }

    @SuppressWarnings("unchecked")
    private void stubSchemaData(String tenant, String schemaCode, List<JsonNode> rows) {
        doAnswer(inv -> {
            rows.forEach(inv.getArgument(2, Consumer.class));
            return null;
        }).when(mdms).forEachData(eq(tenant), eq(schemaCode), any());
    }

    private SyncJob runSchemaSync(String schemaCode) {
        return sync.runSchema(SyncJob.running("job", "qa", ALICE.githubLogin()), ALICE, schemaCode, java.time.Duration.ofSeconds(5));
    }

    /** MDMS returns these rows for a tenant, page by page as the real client does. */
    @SuppressWarnings("unchecked")
    private void stubData(String tenant, List<JsonNode> rows) {
        doAnswer(inv -> {
            rows.forEach(inv.getArgument(2, Consumer.class));
            return null;
        }).when(mdms).forEachData(eq(tenant), isNull(), any());
    }

    private String dataPath(String tenant, String schema, String uid) {
        return "mdms-leader-data/qa/" + layout.dataPath(tenant, schema, uid);
    }

    private SyncJob runSync() {
        return sync.run(SyncJob.running("job", "qa", ALICE.githubLogin()), ALICE);
    }

    private Path cloneElsewhere(String name) {
        Path dir = tmp.resolve(name);
        cli.gitOrThrow(tmp, "clone", "--quiet", remote.toString(), dir.toString());
        cli.gitOrThrow(dir, "checkout", "--quiet", "-B", "main");
        return dir;
    }

    private void commitAndPush(Path dir, String message) {
        cli.gitOrThrow(dir, "add", "-A");
        cli.gitOrThrow(dir, "-c", "user.name=Bob", "-c", "user.email=bob@example.org", "commit", "--quiet", "-m", message);
        cli.gitOrThrow(dir, "push", "--quiet", "origin", "HEAD:refs/heads/main");
    }

    private String remoteFile(String path) {
        return git("show", "main:" + path);
    }

    private String git(String... args) {
        return cli.gitOrThrow(remote, args).stdout();
    }

    private static JsonNode node(String json) {
        try {
            return JSON.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static JsonNode row(String id, String tenant, String schema, String uid, String data) {
        return node("{\"id\":\"" + id + "\",\"tenantId\":\"" + tenant + "\",\"schemaCode\":\"" + schema
                + "\",\"uniqueIdentifier\":\"" + uid + "\",\"isActive\":true,\"data\":" + data
                + ",\"auditDetails\":{\"lastModifiedTime\":1}}");
    }
}
