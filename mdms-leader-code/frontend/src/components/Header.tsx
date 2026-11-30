import type { Status, Writes } from '../api';
import { setTheme, useTheme } from '../util';

interface Props {
  status: Status | null;
  onLogout: () => void;
}

export function Header({ status, onLogout }: Props) {
  const user = status?.user;
  const theme = useTheme();
  const next = theme === 'dark' ? 'light' : 'dark';
  return (
    <header className="topbar">
      <span className="brand">MDMS Ledger</span>
      {status && <span className="env-badge" title={status.mdms.url}>{status.clusterEnv}</span>}
      {user && (
        <span className="fact" title={status.mdms.error ?? status.mdms.url}>
          <span className={`dot ${status.mdms.reachable ? 'on' : ''}`} />
          MDMS <strong>{status.mdms.reachable ? 'reachable' : 'not reachable'}</strong>
        </span>
      )}
      {user && status.writes && status.writes.state !== 'GATEWAY' && (
        <span className="fact" title={writesTitle(status.writes)}>
          <span className={`dot ${status.writes.state === 'UP' ? 'on' : ''}`} />
          Writes <strong>{status.writes.state === 'UP' ? 'port-forward' : `port-forward ${status.writes.state.toLowerCase()}`}</strong>
        </span>
      )}
      <span className="spacer" />
      {user && (
        <span className="fact" title={`DIGIT user ${user.uuid}; roles: ${user.roles.join(', ')}`}>
          Logged in as <strong>{user.name ?? user.userName}</strong> ({user.userName})
          <button type="button" className="btn small logout" onClick={onLogout}>Log out</button>
        </span>
      )}
      <button type="button" className="theme-toggle" onClick={() => setTheme(next)}
        aria-label={`Switch to ${next} mode`} title={`Switch to ${next} mode`}>
        {theme === 'dark' ? (
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" aria-hidden="true">
            <circle cx="12" cy="12" r="4.2" />
            <path d="M12 2.5v2.2M12 19.3v2.2M4.6 4.6l1.6 1.6M17.8 17.8l1.6 1.6M2.5 12h2.2M19.3 12h2.2M4.6 19.4l1.6-1.6M17.8 6.2l1.6-1.6" />
          </svg>
        ) : (
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinejoin="round" aria-hidden="true">
            <path d="M20 14.6A8.2 8.2 0 0 1 9.4 4a8.2 8.2 0 1 0 10.6 10.6Z" />
          </svg>
        )}
      </button>
    </header>
  );
}

function writesTitle(w: Writes): string {
  const where = `${w.namespace}/${w.service} via kubectl context ${w.context}`;
  if (w.state === 'UP') return `Creates and updates go to ${where} on 127.0.0.1:${w.localPort}`;
  return `Port-forward to ${where} is ${w.state.toLowerCase()}${w.error ? `: ${w.error}` : ''}. Publishing waits for it.`;
}
