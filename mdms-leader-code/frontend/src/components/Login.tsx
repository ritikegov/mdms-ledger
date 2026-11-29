import { useState } from 'react';
import { api, type Status } from '../api';

export function Login({ status, reason, onLoggedIn }: { status: Status; reason: string | null; onLoggedIn: () => void }) {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await api.login(username, password);
      setPassword('');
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
        <input className="input" type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="current-password" />
      </label>
      {error && <div className="notice bad" role="alert"><p>{error}</p></div>}
      <button type="submit" className="btn primary" disabled={busy || !username || !password}>{busy ? 'Logging in…' : 'Log in'}</button>
    </form>
  );
}
