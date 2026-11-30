import { useState } from 'react';
import { api, type Status } from '../api';

export function Login({ status, reason, onLoggedIn }: { status: Status; reason: string | null; onLoggedIn: () => void }) {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await api.login(username, password);
      setPassword('');
      setShowPassword(false);
      onLoggedIn();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <form className="login" onSubmit={submit}>
      <h2>Log in to <span className="env-badge">{status.clusterEnv}</span></h2>
      <p className="summary">Use your own DIGIT employee login for tenant <strong>{status.mdms.tenantId}</strong>.
        Your changes are recorded under this user.</p>
      {reason && !error && <div className="notice warn" role="status"><p>{reason}</p></div>}
      <label className="field">Username
        <input className="input" value={username} onChange={(e) => setUsername(e.target.value)} autoComplete="username" autoFocus />
      </label>
      <label className="field">Password
        <span className="password-field">
          <input className="input" type={showPassword ? 'text' : 'password'} value={password}
            onChange={(e) => setPassword(e.target.value)} autoComplete="current-password" />
          <button type="button" className="reveal" onClick={() => setShowPassword((s) => !s)}
            aria-label={showPassword ? 'Hide password' : 'Show password'} aria-pressed={showPassword}
            title={showPassword ? 'Hide password' : 'Show password'}>
            {showPassword ? (
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <path d="M3 3l18 18" />
                <path d="M10.6 5.1A10.4 10.4 0 0 1 12 5c5.5 0 9.3 4.6 10 7-.3 1-1.1 2.4-2.4 3.7M6.6 6.6C4.3 8 2.6 10.2 2 12c.7 2.4 4.5 7 10 7 1.9 0 3.6-.5 5-1.3" />
                <path d="M9.9 9.9a3 3 0 0 0 4.2 4.2" />
              </svg>
            ) : (
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
                <path d="M2 12c.7-2.4 4.5-7 10-7s9.3 4.6 10 7c-.7 2.4-4.5 7-10 7S2.7 14.4 2 12Z" />
                <circle cx="12" cy="12" r="3" />
              </svg>
            )}
          </button>
        </span>
      </label>
      {error && <div className="notice bad" role="alert"><p>{error}</p></div>}
      <button type="submit" className="btn primary" disabled={busy || !username || !password}>{busy ? 'Logging in…' : 'Log in'}</button>
    </form>
  );
}
