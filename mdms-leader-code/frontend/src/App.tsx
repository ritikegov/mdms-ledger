import { useCallback, useEffect, useRef, useState } from 'react';
import { api, LOGGED_OUT, type SchemaSummary, type Status } from './api';
import { envColor } from './util';
import { Header } from './components/Header';
import { Login } from './components/Login';
import { Sidebar, type Selection } from './components/Sidebar';
import { RecordPanel } from './components/RecordPanel';
import { SidebarResizer, useSidebarWidth } from './components/SidebarResizer';
import type { Notice } from './components/EditTab';

export function App() {
  const [status, setStatus] = useState<Status | null>(null);
  const [statusError, setStatusError] = useState<string | null>(null);
  // Why the login screen is showing again (e.g. the session expired).
  const [loggedOutReason, setLoggedOutReason] = useState<string | null>(null);
  const [schemas, setSchemas] = useState<SchemaSummary[] | null>(null);
  const [selection, setSelection] = useState<Selection | null>(null);
  const [recordsVersion, setRecordsVersion] = useState(0);
  const [sidebarWidth, setSidebarWidth] = useSidebarWidth();
  // Result of the last publish; cleared when another record is opened.
  const [published, setPublished] = useState<Notice | null>(null);
  // Your version has edits that are not published yet.
  const unsaved = useRef(false);
  const select = (s: Selection) => {
    const same = selection && s.schema.schemaCode === selection.schema.schemaCode
      && s.tenantId === selection.tenantId && s.uniqueIdentifier === selection.uniqueIdentifier;
    if (same) return;
    const name = selection?.uniqueIdentifier ?? 'the new record';
    if (unsaved.current && !window.confirm(`Discard your unpublished changes to ${name}?`)) return;
    unsaved.current = false;
    setPublished(null);
    setSelection(s);
  };

  // Closing or reloading the tab with unpublished changes asks first too.
  useEffect(() => {
    const warn = (e: BeforeUnloadEvent) => {
      if (unsaved.current) e.preventDefault();
    };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, []);

  const loadStatus = useCallback(() => {
    api.status().then((s) => {
      setStatus(s);
      setStatusError(null);
    })
      .catch((e) => setStatusError(e.message));
  }, []);
  const loadSchemas = useCallback(() => {
    api.schemas().then(setSchemas).catch((e) => {
      setSchemas([]);
      setStatusError(`Could not load schemas: ${e.message}`);
    });
  }, []);

  useEffect(() => {
    loadStatus();
    const t = setInterval(loadStatus, 15000);
    const onLoggedOut = (e: Event) => {
      setLoggedOutReason((e as CustomEvent<string>).detail ?? null);
      loadStatus();
    };
    window.addEventListener(LOGGED_OUT, onLoggedOut);
    return () => {
      clearInterval(t);
      window.removeEventListener(LOGGED_OUT, onLoggedOut);
    };
  }, [loadStatus]);

  const loggedIn = !!status?.user;
  useEffect(() => {
    if (loggedIn) {
      loadSchemas();
    } else {
      unsaved.current = false;
      setSchemas(null);
      setSelection(null);
      setPublished(null);
    }
  }, [loggedIn, loadSchemas]);

  const logout = () => {
    if (unsaved.current && !window.confirm('Log out and discard your unpublished changes?')) return;
    setLoggedOutReason(null);
    api.logout().finally(loadStatus);
  };

  useEffect(() => {
    if (status) document.documentElement.style.setProperty('--env', envColor(status.clusterEnv));
    if (status) document.title = `MDMS Ledger (${status.clusterEnv})`;
  }, [status?.clusterEnv]); // eslint-disable-line react-hooks/exhaustive-deps

  if (status && !status.user) {
    return (
      <div className="app">
        <div className="env-band" />
        <Header status={status} onLogout={logout} />
        <main className="main"><Login status={status} reason={loggedOutReason ?? status.sessionEnded ?? null}
          onLoggedIn={() => { setLoggedOutReason(null); setStatusError(null); loadStatus(); }} /></main>
      </div>
    );
  }

  return (
    <div className="app">
      <div className="env-band" />
      <Header status={status} onLogout={logout} />
      <div className="body" style={{ '--sidebar-w': `${sidebarWidth}px` } as React.CSSProperties}>
        <Sidebar env={status?.clusterEnv ?? ''} schemas={schemas} selection={selection} recordsVersion={recordsVersion}
          onSelect={select} />
        <SidebarResizer width={sidebarWidth} onResize={setSidebarWidth} />
        <main className="main">
          {statusError && <div className="tab-body" style={{ flex: 'none' }}><div className="notice bad"><p>{statusError}</p></div></div>}
          {published && (
            <div className="tab-body" style={{ flex: 'none', paddingBottom: 0 }}>
              <div className={`notice ${published.tone}`} role="status"><p>{published.text}</p></div>
            </div>
          )}
          {selection && status ? (
            <RecordPanel
              key={`${selection.schema.schemaCode}/${selection.tenantId}/${selection.uniqueIdentifier ?? '+new'}`}
              env={status.clusterEnv}
              schemaCode={selection.schema.schemaCode}
              schemaTenantId={selection.schema.schemaTenantId}
              tenantId={selection.tenantId}
              uniqueIdentifier={selection.uniqueIdentifier}
              onUnsavedChange={(u) => { unsaved.current = u; }}
              onPublished={(uid, result) => {
                setPublished(result);
                setRecordsVersion((v) => v + 1);
                if (selection.uniqueIdentifier === null) setSelection({ ...selection, uniqueIdentifier: uid });
              }}
            />
          ) : (
            <div className="placeholder">
              <h2>Pick a record to review or change</h2>
              <p>Choose a schema and a record on the left. You can compare it with any earlier version,
                paste new JSON, see exactly what changes, and publish it to {status?.clusterEnv ?? 'the cluster'} with
                your DIGIT user on the change.</p>
            </div>
          )}
        </main>
      </div>
    </div>
  );
}
