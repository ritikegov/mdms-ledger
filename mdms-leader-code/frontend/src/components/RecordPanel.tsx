import { useCallback, useEffect, useMemo, useState } from 'react';
import { api, type Key, type RecordView, type Row } from '../api';
import { EditTab, type Notice } from './EditTab';
import { HistoryTab } from './HistoryTab';

interface Props {
  env: string;
  schemaCode: string;
  schemaTenantId: string | null;
  tenantId: string;
  /** null = new record */
  uniqueIdentifier: string | null;
  onPublished: (uniqueIdentifier: string, result: Notice) => void;
  onUnsavedChange: (unsaved: boolean) => void;
  /** A schema sync committed: the schema and record lists may have changed. */
  onSchemaSynced: () => void;
}

type Tab = 'edit' | 'history';

export function RecordPanel(props: Props) {
  const isNew = props.uniqueIdentifier === null;
  const [tab, setTab] = useState<Tab>('edit');
  const [view, setView] = useState<RecordView | null>(null);
  const [schema, setSchema] = useState<RecordView | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [restored, setRestored] = useState<{ data: Row; label: string } | null>(null);
  // Bumped by a full (re)load, which restarts the editor from the server. Plain view updates
  // (after Validate or a schema sync) leave your version alone.
  const [resetToken, setResetToken] = useState(0);

  const dataKey = useMemo<Key | null>(() => (isNew ? null
    : { kind: 'DATA', tenantId: props.tenantId, schemaCode: props.schemaCode, uniqueIdentifier: props.uniqueIdentifier! }),
  [isNew, props.tenantId, props.schemaCode, props.uniqueIdentifier]);
  // Loaded for the New-record template (required fields); schemas themselves are not edited here.
  const schemaKey = useMemo<Key>(() => ({ kind: 'SCHEMA', tenantId: props.schemaTenantId ?? props.tenantId, schemaCode: props.schemaCode }),
    [props.schemaTenantId, props.tenantId, props.schemaCode]);

  const load = useCallback(() => {
    setError(null);
    if (dataKey) {
      api.record(dataKey).then((v) => { setView(v); setResetToken((t) => t + 1); }).catch((e) => setError(e.message));
    }
  }, [props.tenantId, props.schemaCode, props.uniqueIdentifier]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    setView(null);
    setRestored(null);
    setTab('edit');
    load();
  }, [load]);

  useEffect(() => {
    api.record(schemaKey).then(setSchema).catch(() => setSchema(null));
  }, [props.schemaCode, props.schemaTenantId]); // eslint-disable-line react-hooks/exhaustive-deps

  const definition = (schema?.server ?? schema?.ledger?.content)?.definition ?? null;
  const row = view?.server ?? view?.ledger?.content ?? null;

  return (
    <>
      <header className="record-head">
        <h1>{isNew ? 'New record' : props.uniqueIdentifier}</h1>
        <p className="where">{props.schemaCode} at {props.tenantId}</p>
        {view && (
          <div className="chips">
            {row && (row.isActive === false
              ? <span className="chip bad">Inactive</span> : <span className="chip ok">Active</span>)}
            {view.server && (view.inSync
              ? <span className="chip">Ledger matches server</span>
              : <span className="chip warn">Server differs from ledger</span>)}
            {view.ledger?.lastChange && (
              <span className="chip">Last recorded change by {view.ledger.lastChange.trailers['Published-By']
                ?? view.ledger.lastChange.trailers['Synced-By'] ?? view.ledger.lastChange.authorName}</span>
            )}
          </div>
        )}
        <div className="tabs" role="tablist">
          {(['edit', 'history'] as Tab[]).filter((t) => !(isNew && t === 'history')).map((t) => (
            <button key={t} type="button" role="tab" aria-selected={tab === t} onClick={() => setTab(t)}>
              {t === 'edit' ? (isNew ? 'Create' : 'Edit') : 'History'}
            </button>
          ))}
        </div>
      </header>

      {error && <div className="tab-body"><div className="notice bad"><p>{error}</p></div></div>}

      {/* Kept mounted (just hidden) while History is open, so your unpublished edits survive. */}
      {!error && (isNew || view) && (
        <div className="tab-panel" hidden={tab !== 'edit'}>
        <EditTab
          env={props.env}
          tenantId={props.tenantId}
          schemaCode={props.schemaCode}
          uniqueIdentifier={props.uniqueIdentifier}
          definition={definition}
          view={view}
          resetToken={resetToken}
          restored={restored}
          onReload={load}
          onViewUpdate={setView}
          onSchemaSynced={props.onSchemaSynced}
          onUnsavedChange={props.onUnsavedChange}
          onPublished={(uid, result) => { props.onPublished(uid, result); if (!isNew) load(); }}
        />
        </div>
      )}
      {!error && tab === 'edit' && !isNew && !view && <div className="tab-body"><p>Loading record…</p></div>}

      {tab === 'history' && dataKey && (
        <HistoryTab recordKey={dataKey} server={view?.server ?? null}
          onRestore={(data, label) => { setRestored({ data, label }); setTab('edit'); }} />
      )}

    </>
  );
}
