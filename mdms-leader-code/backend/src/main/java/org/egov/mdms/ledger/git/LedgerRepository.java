package org.egov.mdms.ledger.git;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.egov.mdms.ledger.config.LedgerProperties;

/**
 * The tool's private clone of the ledger repo. Only {@code mdms-leader-data/<env>/} is
 * checked out (sparse), and only that folder is ever committed, so the tool never touches
 * the code folder or another environment's data.
 */
public class LedgerRepository {

    private static final Pattern SSH_GREETING = Pattern.compile("Hi ([A-Za-z0-9-]+)!");
    private static final Pattern SCP_LIKE_URL = Pattern.compile("^([^@/]+@[^:/]+):.*$");
    private static final Pattern SSH_URL = Pattern.compile("^ssh://([^@/]+@[^:/]+)(?::(\\d+))?/.*$");
    private static final String LOCAL_LOGIN = "local-user";

    public enum PushOutcome { PUSHED, REJECTED_STALE }

    public record Change(char status, String path) {
    }

    public record CommitResult(String sha, List<Change> changes, PushOutcome outcome) {
    }

    /**
     * One commit touching a file. note is what the person wrote when publishing; trailers carry
     * the audit fields (Published-By, Cluster-Env, ...).
     */
    /** path is the file's env-relative path at that commit; it differs from today's after a rename. */
    public record HistoryEntry(String sha, String authorName, String authorEmail, Instant date, String subject,
                               String note, Map<String, String> trailers, String path) {
    }

    /** A held record lock: a ref on the remote pointing at a commit that names the holder. */
    public record Lock(String ref, String sha) {
    }

    public static class LockHeldException extends RuntimeException {
        private final String heldBy;
        private final Instant since;

        public LockHeldException(String heldBy, Instant since) {
            super("Being edited by @" + heldBy + " since " + since + ". Try again in a moment.");
            this.heldBy = heldBy;
            this.since = since;
        }

        public String heldBy() {
            return heldBy;
        }

        public Instant since() {
            return since;
        }
    }

    private final LedgerProperties properties;
    private final GitCli cli;
    private final Path workDir;
    // Sync and publish both rewrite the working tree; only one may do so at a time.
    private final ReentrantLock workspace = new ReentrantLock();

    public LedgerRepository(LedgerProperties properties, GitCli cli) {
        this.properties = properties;
        this.cli = cli;
        this.workDir = Path.of(properties.git().workDir()).toAbsolutePath();
    }

    public Path workDir() {
        return workDir;
    }

    /** Runs work that changes the working tree, waiting up to the given time for another one to finish. */
    public <T> T exclusively(Duration wait, Supplier<T> work) {
        try {
            if (!workspace.tryLock(wait.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new WorkspaceBusyException();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new WorkspaceBusyException();
        }
        try {
            return work.get();
        } finally {
            workspace.unlock();
        }
    }

    public static class WorkspaceBusyException extends RuntimeException {
        public WorkspaceBusyException() {
            super("A sync or publish is already running in this tool; try again when it finishes.");
        }
    }

    /** Absolute path of this environment's folder in the working tree. */
    public Path envDir() {
        return workDir.resolve(properties.envDataDir());
    }

    /**
     * Asks GitHub who owns the SSH key (the "Hi &lt;login&gt;!" greeting). This is the audit
     * identity: it comes from GitHub, not from anything the user can type.
     */
    public GitIdentity resolveIdentity() {
        String login = isRemoteOverSsh() ? githubLoginOverSsh() : LOCAL_LOGIN;
        String name = globalConfig("user.name");
        String email = globalConfig("user.email");
        return new GitIdentity(login,
                name.isEmpty() ? login : name,
                email.isEmpty() ? login + "@users.noreply.github.com" : email);
    }

    /**
     * Proves write access by creating and deleting a throw-away ref. Read access alone
     * (e.g. a public repo) is not enough to publish.
     */
    public void verifyWriteAccess(GitIdentity identity) {
        ensureCloned();
        String probe = createCommitObject(identity, "mdms-ledger write-access check");
        String ref = "refs/ledger/access-check/" + identity.githubLogin();
        GitCli.Result push = cli.git(workDir, "push", "--quiet", "origin", "+" + probe + ":" + ref);
        if (!push.ok()) {
            throw new GitException("No push access to " + properties.git().repo()
                    + ". Ask the repo owner to add your GitHub account as a collaborator. Details: " + push.stderr().trim());
        }
        cli.git(workDir, "push", "--quiet", "origin", ":" + ref);
    }

    /** Clones on first use and points the sparse checkout at the current environment. */
    public synchronized void ensureCloned() {
        try {
            if (!Files.isDirectory(workDir.resolve(".git"))) {
                Files.createDirectories(workDir.getParent());
                cli.gitOrThrow(workDir.getParent(), "clone", "--quiet", "--no-checkout", properties.git().repo(), workDir.getFileName().toString());
            }
        } catch (IOException e) {
            throw new GitException("Cannot create work dir " + workDir, e);
        }
        cli.gitOrThrow(workDir, "sparse-checkout", "set", "--cone", properties.envDataDir());
    }

    /**
     * Makes the working tree exactly match the remote branch, discarding anything local.
     * The remote is the shared truth; nothing worth keeping lives only in this clone.
     */
    public synchronized void refresh() {
        ensureCloned();
        String branch = properties.git().branch();
        cli.gitOrThrow(workDir, "fetch", "--quiet", "--prune", "origin");
        if (remoteBranchExists()) {
            cli.gitOrThrow(workDir, "checkout", "--quiet", "-B", branch, "origin/" + branch);
            cli.gitOrThrow(workDir, "reset", "--quiet", "--hard", "origin/" + branch);
            cli.gitOrThrow(workDir, "clean", "--quiet", "-fdx", "--", properties.envDataDir());
        } else {
            // Empty repo (or branch not created yet): start from an unborn branch.
            cli.gitOrThrow(workDir, "symbolic-ref", "HEAD", "refs/heads/" + branch);
            cli.git(workDir, "update-ref", "-d", "refs/heads/" + branch);
            cli.gitOrThrow(workDir, "read-tree", "--empty");
            deleteRecursively(envDir());
        }
    }

    /** Empties this environment's folder on disk so it can be rewritten from a full snapshot. */
    public void clearEnvDir() {
        deleteRecursively(envDir());
    }

    /**
     * Stages the environment folder, commits it as the given author and pushes.
     * Returns null when nothing changed. A push rejected because someone else pushed first
     * is reported as REJECTED_STALE so the caller can redo its work on fresh state.
     * The message is built from the staged changes so it can state what actually changed.
     */
    public synchronized CommitResult commitAndPush(GitIdentity author, Function<List<Change>, String> messageFor) {
        String envPath = properties.envDataDir();
        cli.gitOrThrow(workDir, "add", "-A", "--", envPath);
        List<Change> changes = stagedChanges(envPath);
        if (changes.isEmpty()) {
            return null;
        }
        cli.gitOrThrow(workDir, authorEnv(author), messageFor.apply(changes), "commit", "--quiet", "--no-verify", "-F", "-");
        String sha = cli.gitOrThrow(workDir, "rev-parse", "HEAD").stdout().trim();

        GitCli.Result push = cli.git(workDir, "push", "--porcelain", "origin", "HEAD:refs/heads/" + properties.git().branch());
        if (push.ok()) {
            return new CommitResult(sha, changes, PushOutcome.PUSHED);
        }
        String output = push.stdout() + push.stderr();
        if (output.contains("[rejected]") || output.contains("fetch first") || output.contains("non-fast-forward")) {
            return new CommitResult(sha, changes, PushOutcome.REJECTED_STALE);
        }
        throw new GitException("Push to " + properties.git().repo() + " failed: " + push.stderr().trim());
    }

    /** Writes one file inside the environment folder (path relative to the env folder). */
    public void writeEnvFile(String envRelativePath, String content) {
        Path file = envDir().resolve(envRelativePath).normalize();
        if (!file.startsWith(envDir())) {
            throw new GitException("Refusing to write outside the environment folder: " + envRelativePath);
        }
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new GitException("Cannot write " + file, e);
        }
    }

    /** Deletes one file inside the environment folder, if it exists (path relative to the env folder). */
    public void deleteEnvFile(String envRelativePath) {
        Path file = envDir().resolve(envRelativePath).normalize();
        if (!file.startsWith(envDir())) {
            throw new GitException("Refusing to delete outside the environment folder: " + envRelativePath);
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new GitException("Cannot delete " + file, e);
        }
    }

    // ---- Reads. These use committed objects (HEAD / a sha), never the working tree, so they
    // ---- stay consistent while a sync or publish is rewriting files.

    /** Paths (relative to the env folder) of committed files under a sub-folder, e.g. "data/pb/x.Y". */
    public List<String> listFiles(String envRelativeDir) {
        String prefix = properties.envDataDir() + "/";
        GitCli.Result result = cli.git(workDir, "ls-tree", "-r", "--name-only", "HEAD", "--", prefix + envRelativeDir + "/");
        List<String> files = new ArrayList<>();
        if (!result.ok()) {
            return files; // empty repo: no HEAD yet
        }
        for (String line : result.stdout().split("\n")) {
            if (line.startsWith(prefix)) {
                files.add(line.substring(prefix.length()));
            }
        }
        return files;
    }

    /** File content at a commit (HEAD when sha is null), or null if the file did not exist there. */
    public String show(String sha, String envRelativePath) {
        GitCli.Result result = cli.git(workDir, "show", (sha == null ? "HEAD" : sha) + ":" + properties.envDataDir() + "/" + envRelativePath);
        return result.ok() ? result.stdout() : null;
    }

    /** Commits that changed a file, newest first, following it across renames (e.g. a file-name scheme change). */
    public List<HistoryEntry> history(String envRelativePath, int limit) {
        String prefix = properties.envDataDir() + "/";
        GitCli.Result result = cli.git(workDir, "log", "--follow", "--name-only", "-n", String.valueOf(limit),
                "--format=%x1e%H%x1f%an%x1f%ae%x1f%aI%x1f%s%x1f%(trailers:only,unfold)%x1f%b%x1f",
                "HEAD", "--", prefix + envRelativePath);
        List<HistoryEntry> entries = new ArrayList<>();
        if (!result.ok()) {
            return entries;
        }
        for (String record : result.stdout().split("\u001e")) {
            String[] f = record.strip().split("\u001f", -1);
            if (f.length < 8) {
                continue;
            }
            // --name-only prints the file's name at that commit after the formatted fields.
            String name = f[7].strip();
            String path = name.startsWith(prefix) ? name.substring(prefix.length()) : envRelativePath;
            Map<String, String> trailers = new LinkedHashMap<>();
            for (String line : f[5].split("\n")) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    trailers.put(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
                }
            }
            entries.add(new HistoryEntry(f[0], f[1], f[2], OffsetDateTime.parse(f[3]).toInstant(), f[4],
                    noteWithoutTrailers(f[6]), trailers, path));
        }
        return entries;
    }

    /** The commit body minus its trailer block: the "what and why" the person typed when publishing. */
    static String noteWithoutTrailers(String body) {
        String[] paragraphs = body.strip().split("\n\\s*\n");
        int keep = paragraphs.length;
        if (keep > 0 && paragraphs[keep - 1].lines().allMatch(l -> l.matches("^[A-Za-z][A-Za-z0-9-]*: .*"))) {
            keep--;
        }
        return String.join("\n\n", java.util.Arrays.copyOf(paragraphs, keep)).strip();
    }

    // ---- Record locks, shared between every developer through the remote.

    /**
     * Takes the lock for one record by creating a ref on the remote. Creating a ref that must
     * not already exist is atomic on the server, so two laptops can never both get it.
     * A lock older than ttl is assumed abandoned (crashed laptop) and taken over.
     */
    public Lock acquireLock(GitIdentity me, String key, Duration ttl) {
        ensureCloned();
        String ref = "refs/ledger/locks/" + properties.clusterEnvName() + "/" + sha256(key).substring(0, 40);
        String sha = createCommitObject(me, "lock: " + key + "\n\nLock-Key: " + key + "\nHeld-By: " + me.githubLogin());
        if (cli.git(workDir, "push", "--quiet", "--force-with-lease=" + ref + ":", "origin", sha + ":" + ref).ok()) {
            return new Lock(ref, sha);
        }
        // Someone holds it: find out who, and whether it has expired.
        GitCli.Result fetch = cli.git(workDir, "fetch", "--quiet", "origin", "+" + ref + ":refs/ledger-seen/lock");
        if (!fetch.ok()) {
            // Released between our push and fetch: try once more.
            if (cli.git(workDir, "push", "--quiet", "--force-with-lease=" + ref + ":", "origin", sha + ":" + ref).ok()) {
                return new Lock(ref, sha);
            }
            throw new GitException("Could not read the lock on this record: " + fetch.stderr().trim());
        }
        String[] info = cli.gitOrThrow(workDir, "log", "-1", "--format=%H%x1f%ct%x1f%(trailers:key=Held-By,valueonly)", "refs/ledger-seen/lock")
                .stdout().strip().split("\u001f", -1);
        Instant since = Instant.ofEpochSecond(Long.parseLong(info[1]));
        String heldBy = info.length > 2 && !info[2].isBlank() ? info[2].strip() : "unknown";
        // Expired, or our own leftover (e.g. GitHub dropped before we could release it).
        boolean takeover = since.plus(ttl).isBefore(Instant.now()) || heldBy.equals(me.githubLogin());
        if (takeover
                && cli.git(workDir, "push", "--quiet", "--force-with-lease=" + ref + ":" + info[0], "origin", sha + ":" + ref).ok()) {
            return new Lock(ref, sha);
        }
        throw new LockHeldException(heldBy, since);
    }

    /** Releases a lock, but only if it is still ours (never deletes a lock someone took over). */
    public void releaseLock(Lock lock) {
        cli.git(workDir, "push", "--quiet", "--force-with-lease=" + lock.ref() + ":" + lock.sha(), "origin", ":" + lock.ref());
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Change> stagedChanges(String envPath) {
        String out = cli.gitOrThrow(workDir, "diff", "--cached", "--name-status", "--no-renames", "--", envPath).stdout();
        List<Change> changes = new ArrayList<>();
        for (String line : out.split("\n")) {
            if (!line.isBlank()) {
                changes.add(new Change(line.charAt(0), line.substring(line.indexOf('\t') + 1)));
            }
        }
        return changes;
    }

    private boolean remoteBranchExists() {
        return cli.git(workDir, "rev-parse", "--verify", "--quiet", "refs/remotes/origin/" + properties.git().branch()).ok();
    }

    private String createCommitObject(GitIdentity identity, String message) {
        String emptyTree = cli.gitOrThrow(workDir, Map.of(), "", "mktree").stdout().trim();
        return cli.gitOrThrow(workDir, authorEnv(identity), message, "commit-tree", emptyTree).stdout().trim();
    }

    /** The developer is both author and committer: there is no bot account. */
    private static Map<String, String> authorEnv(GitIdentity identity) {
        return Map.of(
                "GIT_AUTHOR_NAME", identity.name(),
                "GIT_AUTHOR_EMAIL", identity.email(),
                "GIT_COMMITTER_NAME", identity.name(),
                "GIT_COMMITTER_EMAIL", identity.email());
    }

    private boolean isRemoteOverSsh() {
        String repo = properties.git().repo();
        return repo.startsWith("git@") || repo.startsWith("ssh://");
    }

    private String githubLoginOverSsh() {
        String repo = properties.git().repo();
        List<String> command = new ArrayList<>(List.of(cli.sshCommand().split(" ")));
        Matcher ssh = SSH_URL.matcher(repo);
        Matcher scp = SCP_LIKE_URL.matcher(repo);
        if (ssh.matches()) {
            if (ssh.group(2) != null) {
                command.add("-p");
                command.add(ssh.group(2));
            }
            command.add("-T");
            command.add(ssh.group(1));
        } else if (scp.matches()) {
            command.add("-T");
            command.add(scp.group(1));
        } else {
            throw new GitException("Cannot work out the SSH host from GITHUB_REPO: " + repo);
        }
        GitCli.Result result = cli.run(null, Map.of(), null, command);
        Matcher greeting = SSH_GREETING.matcher(result.stdout() + result.stderr());
        if (!greeting.find()) {
            throw new GitException("GitHub did not accept your SSH key. Check that ssh-agent is running and `ssh -T git@github.com` works on your machine. Details: "
                    + result.stderr().trim());
        }
        return greeting.group(1);
    }

    private String globalConfig(String key) {
        GitCli.Result result = cli.git(null, "config", "--global", "--get", key);
        return result.ok() ? result.stdout().trim() : "";
    }

    private static void deleteRecursively(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        } catch (IOException e) {
            throw new GitException("Cannot clear " + dir, e);
        }
    }
}
