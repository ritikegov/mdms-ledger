import type { Status, SyncJob } from '../api';
import { timeAgo } from '../util';

interface Props {
  status: Status | null;
  sync: SyncJob | null;
  onSync: () => void;
  onRecheckAccess: () => void;
}

export function Header({ status, sync, onSync, onRecheckAccess }: Props) {
  const running = sync?.state === 'RUNNING';
  return (
    <header className="topbar">
      <span className="brand">MDMS Ledger</span>
      {status && <span className="env-badge" title={`Data folder ${status.dataFolder}`}>{status.clusterEnv}</span>}
      {status && (
        <span className="fact" title={status.mdms.error ?? status.mdms.url}>
          <span className={`dot ${status.mdms.reachable ? 'on' : ''}`} />
          MDMS <strong>{status.mdms.reachable ? 'reachable' : 'not reachable'}</strong>
        </span>
      )}
      {status && (
        <span className="fact" title={status.github.error ?? status.github.repo}>
          <span className={`dot ${status.github.ready ? 'on' : ''}`} />
          {status.github.ready
            ? <>GitHub <strong>@{status.github.login}</strong></>
            : <>GitHub <strong>no push access</strong> <button type="button" className="btn small" onClick={onRecheckAccess}>Check again</button></>}
        </span>
      )}
      {status && status.pendingLedgerCommits > 0 && (
        <span className="fact" title="Published to MDMS; the ledger commit is retried every minute">
          <strong>{status.pendingLedgerCommits}</strong> ledger commit{status.pendingLedgerCommits > 1 ? 's' : ''} waiting for GitHub
        </span>
      )}
      <span className="spacer" />
      {sync && (
        <span className="fact" title={sync.message}>
          {running ? 'Syncing…'
            : sync.state === 'FAILED' ? <strong style={{ color: 'var(--del)' }}>Last sync failed</strong>
              : <>Synced {timeAgo(sync.finishedAt ?? sync.startedAt)}</>}
        </span>
      )}
      <button type="button" className="btn primary" onClick={onSync} disabled={running || !status?.github.ready}
        title="Pull every schema and record from MDMS into the ledger and commit what changed">
        {running ? 'Syncing…' : 'Sync from MDMS'}
      </button>
    </header>
  );
}
