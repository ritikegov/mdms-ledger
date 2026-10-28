package org.egov.mdms.ledger.sync;

import java.time.Instant;
import java.util.List;

/** Snapshot of one sync run, as returned by the API. */
public record SyncJob(
        String id,
        State state,
        String clusterEnv,
        String startedBy,
        Instant startedAt,
        Instant finishedAt,
        List<String> tenants,
        int schemas,
        int records,
        int added,
        int modified,
        int removed,
        String commitSha,
        String message) {

    public enum State { RUNNING, SUCCEEDED, FAILED }

    static SyncJob running(String id, String clusterEnv, String startedBy) {
        return new SyncJob(id, State.RUNNING, clusterEnv, startedBy, Instant.now(), null,
                List.of(), 0, 0, 0, 0, 0, null, "Sync in progress");
    }

    SyncJob succeeded(List<String> tenants, int schemas, int records, int added, int modified, int removed,
                      String commitSha, String message) {
        return new SyncJob(id, State.SUCCEEDED, clusterEnv, startedBy, startedAt, Instant.now(),
                tenants, schemas, records, added, modified, removed, commitSha, message);
    }

    SyncJob failed(String error) {
        return new SyncJob(id, State.FAILED, clusterEnv, startedBy, startedAt, Instant.now(),
                tenants, schemas, records, added, modified, removed, commitSha, error);
    }
}
