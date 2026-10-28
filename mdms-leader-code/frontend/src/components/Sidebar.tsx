import { useEffect, useMemo, useState } from 'react';
import { api, type SchemaSummary } from '../api';

export interface Selection {
  schema: SchemaSummary;
  tenantId: string;
  /** null = creating a new record */
  uniqueIdentifier: string | null;
}

interface Props {
  env: string;
  schemas: SchemaSummary[] | null;
  selection: Selection | null;
  recordsVersion: number;
  onSelect: (s: Selection) => void;
  onSync: () => void;
}

export function Sidebar({ env, schemas, selection, recordsVersion, onSelect, onSync }: Props) {
  const [schemaFilter, setSchemaFilter] = useState('');
  const [recordFilter, setRecordFilter] = useState('');
  const [schema, setSchema] = useState<SchemaSummary | null>(null);
  const [tenant, setTenant] = useState<string | null>(null);
  const [records, setRecords] = useState<string[] | null>(null);

  const shownSchemas = useMemo(() => {
    const f = schemaFilter.toLowerCase();
    return (schemas ?? []).filter((s) => s.schemaCode.toLowerCase().includes(f));
  }, [schemas, schemaFilter]);

  const tenants = schema
    ? Array.from(new Set([...(schema.schemaTenantId ? [schema.schemaTenantId] : []), ...Object.keys(schema.recordsByTenant)])).sort()
    : [];

  const chooseSchema = (s: SchemaSummary) => {
    setSchema(s);
    const withData = Object.keys(s.recordsByTenant).sort();
    setTenant(withData[0] ?? s.schemaTenantId);
    setRecordFilter('');
  };

  useEffect(() => {
    if (!schema || !tenant) {
      setRecords(null);
      return;
    }
    setRecords(null);
    api.records(tenant, schema.schemaCode).then(setRecords).catch(() => setRecords([]));
  }, [schema, tenant, recordsVersion]);

  const shownRecords = (records ?? []).filter((r) => r.toLowerCase().includes(recordFilter.toLowerCase()));
  const total = (s: SchemaSummary) => Object.values(s.recordsByTenant).reduce((a, b) => a + b, 0);

  if (schemas && schemas.length === 0) {
    return (
      <aside className="sidebar">
        <section className="grow">
          <div className="empty">
            <p>The ledger has no data for <strong>{env}</strong> yet. Sync pulls every schema and record from MDMS and records them as the first version.</p>
            <button type="button" className="btn primary" onClick={onSync}>Sync from MDMS</button>
          </div>
        </section>
      </aside>
    );
  }

  return (
    <aside className="sidebar">
      <section>
        <h2 id="schemas-h">Schemas</h2>
        <input className="input" placeholder="Filter schemas" value={schemaFilter}
          onChange={(e) => setSchemaFilter(e.target.value)} aria-label="Filter schemas" />
        <ul className="list schemas" aria-labelledby="schemas-h">
          {schemas === null && <li className="empty">Loading…</li>}
          {shownSchemas.map((s) => (
            <li key={s.schemaCode}>
              <button type="button" aria-current={schema?.schemaCode === s.schemaCode} onClick={() => chooseSchema(s)} title={s.schemaCode}>
                <span>{s.schemaCode}</span><span className="count">{total(s)}</span>
              </button>
            </li>
          ))}
        </ul>
      </section>

      {schema && (
        <section className="grow">
          <h2 id="records-h">Records</h2>
          {tenants.length > 1 && (
            <div className="tenants" role="group" aria-label="Tenant">
              {tenants.map((t) => (
                <button key={t} type="button" aria-pressed={t === tenant} onClick={() => setTenant(t)}>
                  {t} <span className="count">{schema.recordsByTenant[t] ?? 0}</span>
                </button>
              ))}
            </div>
          )}
          <div className="actions">
            <input className="input" style={{ flex: 1 }} placeholder="Filter by unique identifier" value={recordFilter}
              onChange={(e) => setRecordFilter(e.target.value)} aria-label="Filter records" />
            <button type="button" className="btn" disabled={!tenant}
              onClick={() => tenant && onSelect({ schema, tenantId: tenant, uniqueIdentifier: null })}>New</button>
          </div>
          <ul className="list" aria-labelledby="records-h">
            {records === null && <li className="empty">Loading…</li>}
            {records?.length === 0 && <li className="empty">No records at {tenant}. Use New to create the first one.</li>}
            {shownRecords.map((r) => (
              <li key={r}>
                <button type="button" title={r}
                  aria-current={selection?.uniqueIdentifier === r && selection.tenantId === tenant && selection.schema.schemaCode === schema.schemaCode}
                  onClick={() => tenant && onSelect({ schema, tenantId: tenant, uniqueIdentifier: r })}>
                  <span>{r}</span>
                </button>
              </li>
            ))}
          </ul>
        </section>
      )}
    </aside>
  );
}
