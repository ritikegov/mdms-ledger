package org.egov.mdms.ledger.publish;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import org.egov.mdms.ledger.config.LedgerProperties;
import org.egov.mdms.ledger.git.GitIdentity;
import org.egov.mdms.ledger.git.LedgerRepository;
import org.egov.mdms.ledger.git.LedgerRepository.CommitResult;
import org.egov.mdms.ledger.git.LedgerRepository.PushOutcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Ledger commits for changes already published to MDMS, waiting for GitHub to be reachable.
 * Stored as files in the tool's volume so they survive a restart, and retried every minute
 * with the original author, so the audit trail still names the person who made the change.
 */
@Component
public class LedgerOutbox {

    private static final Logger log = LoggerFactory.getLogger(LedgerOutbox.class);

    public record Pending(String path, String content, String message, GitIdentity author, long mdmsLastModified) {
    }

    private final LedgerRepository repository;
    private final ObjectMapper objectMapper;
    private final Path dir;

    public LedgerOutbox(LedgerRepository repository, ObjectMapper objectMapper, LedgerProperties properties) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.dir = Path.of(properties.git().workDir()).toAbsolutePath().getParent().resolve("outbox");
    }

    public void enqueue(Pending pending) {
        try {
            Files.createDirectories(dir);
            String name = System.currentTimeMillis() + "-" + UUID.randomUUID() + ".json";
            Files.writeString(dir.resolve(name), objectMapper.writeValueAsString(pending));
        } catch (IOException e) {
            log.error("Could not queue ledger commit for {}: {}", pending.path(), e.getMessage());
        }
    }

    public int size() {
        return files().size();
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    public void flush() {
        for (Path file : files()) {
            try {
                Pending pending = objectMapper.readValue(Files.readString(file), Pending.class);
                if (push(pending)) {
                    Files.delete(file);
                } else {
                    return; // still failing; keep order and try again next round
                }
            } catch (IOException e) {
                log.error("Unreadable outbox entry {}: {}", file, e.getMessage());
            }
        }
    }

    private boolean push(Pending pending) {
        try {
            return repository.exclusively(Duration.ofSeconds(5), () -> {
                for (int attempt = 0; attempt < 3; attempt++) {
                    repository.refresh();
                    // A later publish or sync may already have recorded a newer version: never go backwards.
                    String existing = repository.show(null, pending.path());
                    if (existing != null && lastModified(existing) >= pending.mdmsLastModified()) {
                        return true;
                    }
                    repository.writeEnvFile(pending.path(), pending.content());
                    CommitResult result = repository.commitAndPush(pending.author(), changes -> pending.message());
                    if (result == null || result.outcome() == PushOutcome.PUSHED) {
                        log.info("Queued ledger commit pushed: {}", pending.path());
                        return true;
                    }
                }
                return false;
            });
        } catch (RuntimeException e) {
            log.warn("Queued ledger commit still failing: {}", e.getMessage());
            return false;
        }
    }

    private long lastModified(String json) {
        try {
            JsonNode node = objectMapper.readTree(json);
            return node.path("auditDetails").path("lastModifiedTime").asLong(0);
        } catch (IOException e) {
            return 0;
        }
    }

    private List<Path> files() {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.toString().endsWith(".json")).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }
}
