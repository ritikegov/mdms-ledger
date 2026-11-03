import { useCallback, useEffect, useRef, useState } from 'react';
import { api, type SchemaSummary, type Status, type SyncJob } from './api';
import { envColor } from './util';
import { Header } from './components/Header';
import { Sidebar, type Selection } from './components/Sidebar';
import { RecordPanel } from './components/RecordPanel';
import { SidebarResizer, useSidebarWidth } from './components/SidebarResizer';
import type { Notice } from './components/EditTab';

export function App() {
  const [status, setStatus] = useState<Status | null>(null);
  const [statusError, setStatusError] = useState<string | null>(null);
  const [sync, setSync] = useState<SyncJob | null>(null);
  const [schemas, setSchemas] = useState<SchemaSummary[] | null>(null);
  const [selection, setSelection] = useState<Selection | null>(null);
  const [recordsVersion, setRecordsVersion] = useState(0);
  const [sidebarWidth, setSidebarWidth] = useSidebarWidth();
  // The build this page was loaded from, and whether a newer one is running now.
  const loadedVersion = useRef<string | null>(null);
  const [newVersion, setNewVersion] = useState(false);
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
      setSync(s.lastSync);
      setStatusError(null);
      if (s.toolVersion) {
        loadedVersion.current ??= s.toolVersion;
        if (s.toolVersion !== loadedVersion.current) setNewVersion(true);
      }
    })
      .catch((e) => setStatusError(e.message));
  }, []);
  const loadSchemas = useCallback(() => {
    api.schemas().then(setSchemas).catch(() => setSchemas([]));
  }, []);

  useEffect(() => {
    loadStatus();
    loadSchemas();
    const t = setInterval(loadStatus, 15000);
    return () => clearInterval(t);
  }, [loadStatus, loadSchemas]);

  useEffect(() => {
    if (status) document.documentElement.style.setProperty('--env', envColor(status.clusterEnv));
    if (status) document.title = `MDMS Ledger (${status.clusterEnv})`;
  }, [status?.clusterEnv]); // eslint-disable-line react-hooks/exhaustive-deps

  // Follow a running sync until it finishes, then reload what it changed.
  useEffect(() => {
    if (sync?.state !== 'RUNNING') return;
    const t = setInterval(() => {
      api.syncStatus().then((j) => {
        setSync(j);
        if (j && j.state !== 'RUNNING') {
          loadSchemas();
          loadStatus();
          setRecordsVersion((v) => v + 1);
        }
      });
    }, 2000);
    return () => clearInterval(t);
  }, [sync?.state, loadSchemas, loadStatus]);

  const startSync = () => api.startSync().then(setSync).catch((e) => setStatusError(e.message));

  return (
    <div className="app">
      <div className="env-band" />
      <Header status={status} sync={sync} onSync={startSync}
        onRecheckAccess={() => api.checkAccess().then(loadStatus)} />
      <div className="body" style={{ '--sidebar-w': `${sidebarWidth}px` } as React.CSSProperties}>
        <Sidebar env={status?.clusterEnv ?? ''} schemas={schemas} selection={selection} recordsVersion={recordsVersion}
          onSelect={select} onSync={startSync} />
        <SidebarResizer width={sidebarWidth} onResize={setSidebarWidth} />
        <main className="main">
          {newVersion && (
            <div className="tab-body" style={{ flex: 'none' }}>
              <div className="notice" role="status">
                <p>A newer version of this tool is running. Reload the page to use it
                  (publish or copy any unpublished edits first).</p>
                <div className="row">
                  <button type="button" className="btn small" onClick={() => window.location.reload()}>Reload</button>
                </div>
              </div>
            </div>
          )}
          {statusError && <div className="tab-body" style={{ flex: 'none' }}><div className="notice bad"><p>{statusError}</p></div></div>}
          {sync?.state === 'FAILED' && (
            <div className="tab-body" style={{ flex: 'none' }}><div className="notice bad"><p>Last sync failed: {sync.message}</p></div></div>
          )}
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
              onSchemaSynced={() => {
                loadSchemas();
                setRecordsVersion((v) => v + 1);
              }}
              onPublished={(uid, result) => {
                setPublished(result);
                loadSchemas();
                loadStatus();
                setRecordsVersion((v) => v + 1);
                if (selection.uniqueIdentifier === null) setSelection({ ...selection, uniqueIdentifier: uid });
              }}
            />
          ) : (
            <div className="placeholder">
              <h2>Pick a record to review or change</h2>
              <p>Choose a schema and a record on the left. You can compare it with any earlier version,
                paste new JSON, see exactly what changes, and publish it to {status?.clusterEnv ?? 'the cluster'} with
                your GitHub name on the change.</p>
            </div>
          )}
        </main>
      </div>
    </div>
  );
}
