package org.egov.mdms.ledger.api;

import java.util.LinkedHashMap;
import java.util.Map;

import org.egov.mdms.ledger.access.AccessService;
import org.egov.mdms.ledger.access.AccessService.AccessStatus;
import org.egov.mdms.ledger.config.LedgerProperties;
import org.egov.mdms.ledger.mdms.MdmsClient;
import org.egov.mdms.ledger.publish.LedgerOutbox;
import org.egov.mdms.ledger.sync.SyncJob;
import org.egov.mdms.ledger.sync.SyncService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class LedgerController {

    private final LedgerProperties properties;
    private final AccessService accessService;
    private final MdmsClient mdmsClient;
    private final SyncService syncService;
    private final LedgerOutbox outbox;

    public LedgerController(LedgerProperties properties, AccessService accessService, MdmsClient mdmsClient,
                            SyncService syncService, LedgerOutbox outbox) {
        this.properties = properties;
        this.accessService = accessService;
        this.mdmsClient = mdmsClient;
        this.syncService = syncService;
        this.outbox = outbox;
    }

    /** Everything the UI banner needs: which cluster, which MDMS, who you are, last sync. */
    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> mdms = new LinkedHashMap<>();
        mdms.put("url", properties.mdms().baseUrl() + properties.mdms().contextPath());
        mdms.put("tenantId", properties.mdms().tenantId());
        mdms.put("authMode", properties.usesAccessToken() ? "access-token" : "localhost");
        try {
            mdmsClient.ping(properties.mdms().tenantId());
            mdms.put("reachable", true);
        } catch (RuntimeException e) {
            mdms.put("reachable", false);
            mdms.put("error", e.getMessage());
        }

        AccessStatus access = accessService.status();
        Map<String, Object> github = new LinkedHashMap<>();
        github.put("repo", properties.git().repo());
        github.put("branch", properties.git().branch());
        github.put("ready", access.ready());
        github.put("login", access.identity() == null ? null : access.identity().githubLogin());
        github.put("error", access.error());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clusterEnv", properties.clusterEnvName());
        // Set by launcher.sh: the git tree id of the mdms-leader-code/ version this tool runs.
        String version = System.getenv("LEDGER_CODE_VERSION");
        body.put("toolVersion", version == null ? "dev" : version.substring(0, Math.min(12, version.length())));
        body.put("dataFolder", properties.envDataDir());
        body.put("mdms", mdms);
        body.put("github", github);
        body.put("lastSync", syncService.current());
        body.put("pendingLedgerCommits", outbox.size());
        return body;
    }

    /** Re-runs the GitHub access check, e.g. after starting ssh-agent or being added as collaborator. */
    @PostMapping("/access/check")
    public AccessStatus checkAccess() {
        return accessService.check();
    }

    @PostMapping("/sync")
    public ResponseEntity<SyncJob> startSync() {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(syncService.start());
    }

    public record SchemaSyncRequest(String schemaCode) {
    }

    /** Syncs one schema and waits for it (seconds); used by the record screen when the ledger is behind. */
    @PostMapping("/sync/schema")
    public SyncJob syncSchema(@RequestBody SchemaSyncRequest request) {
        return syncService.syncSchema(request.schemaCode());
    }

    @GetMapping("/sync")
    public ResponseEntity<SyncJob> syncStatus() {
        SyncJob job = syncService.current();
        return job == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(job);
    }
}
