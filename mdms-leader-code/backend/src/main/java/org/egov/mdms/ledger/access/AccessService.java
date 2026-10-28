package org.egov.mdms.ledger.access;

import java.time.Instant;

import org.egov.mdms.ledger.git.GitIdentity;
import org.egov.mdms.ledger.git.LedgerRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * Establishes who the user is (GitHub login over SSH) and that they can push to the ledger
 * repo. Nothing that writes is allowed until this has succeeded.
 */
@Service
public class AccessService {

    private static final Logger log = LoggerFactory.getLogger(AccessService.class);

    public record AccessStatus(boolean ready, GitIdentity identity, String error, Instant checkedAt) {
    }

    private final LedgerRepository repository;
    private volatile AccessStatus status = new AccessStatus(false, null, "Access check not run yet", null);

    public AccessService(LedgerRepository repository) {
        this.repository = repository;
    }

    @Async
    @EventListener(ApplicationReadyEvent.class)
    public void checkOnStartup() {
        check();
    }

    public synchronized AccessStatus check() {
        try {
            GitIdentity identity = repository.resolveIdentity();
            repository.verifyWriteAccess(identity);
            status = new AccessStatus(true, identity, null, Instant.now());
            log.info("GitHub access OK as {}", identity.githubLogin());
        } catch (RuntimeException e) {
            status = new AccessStatus(false, null, e.getMessage(), Instant.now());
            log.warn("GitHub access check failed: {}", e.getMessage());
        }
        return status;
    }

    public AccessStatus status() {
        return status;
    }

    /** The verified identity, re-checking once if the startup check failed (e.g. agent started late). */
    public GitIdentity requireIdentity() {
        AccessStatus current = status.ready() ? status : check();
        if (!current.ready()) {
            throw new AccessDeniedException(current.error());
        }
        return current.identity();
    }

    public static class AccessDeniedException extends RuntimeException {
        public AccessDeniedException(String message) {
            super(message);
        }
    }
}
