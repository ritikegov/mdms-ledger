package org.egov.mdms.ledger.git;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs the git / ssh command line tools. Using the real CLI means the developer's own
 * SSH agent, known_hosts and git identity behave exactly as they do in their terminal.
 */
public class GitCli {

    // Generous: the first sync of a large cluster stages and pushes tens of thousands of files.
    private static final long TIMEOUT_SECONDS = 900;

    public record Result(int exitCode, String stdout, String stderr) {
        public boolean ok() {
            return exitCode == 0;
        }
    }

    private final String sshCommand;

    public GitCli(String sshCommand) {
        this.sshCommand = sshCommand;
    }

    public String sshCommand() {
        return sshCommand;
    }

    public Result git(Path dir, String... args) {
        return git(dir, Map.of(), null, args);
    }

    public Result git(Path dir, Map<String, String> extraEnv, String stdin, String... args) {
        List<String> command = new ArrayList<>();
        command.add("git");
        // A developer's global config may force signing with a key the container does not have.
        command.add("-c");
        command.add("commit.gpgsign=false");
        command.addAll(List.of(args));
        return run(dir, extraEnv, stdin, command);
    }

    public Result gitOrThrow(Path dir, String... args) {
        return orThrow(git(dir, args), args);
    }

    public Result gitOrThrow(Path dir, Map<String, String> extraEnv, String stdin, String... args) {
        return orThrow(git(dir, extraEnv, stdin, args), args);
    }

    public Result run(Path dir, Map<String, String> extraEnv, String stdin, List<String> command) {
        Path out = null;
        Path err = null;
        try {
            out = Files.createTempFile("git-out", ".txt");
            err = Files.createTempFile("git-err", ".txt");
            ProcessBuilder pb = new ProcessBuilder(command)
                    .redirectOutput(out.toFile())
                    .redirectError(err.toFile());
            if (dir != null) {
                pb.directory(dir.toFile());
            }
            Map<String, String> env = pb.environment();
            env.put("GIT_SSH_COMMAND", sshCommand);
            env.put("GIT_TERMINAL_PROMPT", "0");
            env.put("LC_ALL", "C");
            env.putAll(extraEnv);

            Process process = pb.start();
            if (stdin != null) {
                process.getOutputStream().write(stdin.getBytes(StandardCharsets.UTF_8));
            }
            process.getOutputStream().close();
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new GitException("Timed out after " + TIMEOUT_SECONDS + "s: " + String.join(" ", command));
            }
            return new Result(process.exitValue(),
                    Files.readString(out, StandardCharsets.UTF_8),
                    Files.readString(err, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new GitException("Could not run " + command.get(0) + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GitException("Interrupted: " + String.join(" ", command), e);
        } finally {
            deleteQuietly(out);
            deleteQuietly(err);
        }
    }

    private static Result orThrow(Result result, String... args) {
        if (!result.ok()) {
            throw new GitException("git " + String.join(" ", args) + " failed (exit " + result.exitCode() + "): " + result.stderr().trim());
        }
        return result;
    }

    private static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
                // temp file cleanup is best effort
            }
        }
    }
}
