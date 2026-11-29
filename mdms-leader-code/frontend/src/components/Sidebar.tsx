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
}

export function Sidebar({ env, schemas, selection, recordsVersion, onSelect }: Props) {
  const [schemaFilter, setSchemaFilter] = useState('');
  const [recordFilter, setRecordFilter] = useState('');
  const [schema, setSchema] = useState<SchemaSummary | null>(null);
  const [tenant, setTenant] = useState<string | null>(null);
  const [counts, setCounts] = useState<Record<string, number> | null>(null);
  const [records, setRecords] = useState<string[] | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [tenantsError, setTenantsError] = useState<string | null>(null);

  const shownSchemas = useMemo(() => {
    const f = schemaFilter.toLowerCase();
    return (schemas ?? []).filter((s) => s.schemaCode.toLowerCase().includes(f));
  }, [schemas, schemaFilter]);

  const tenants = schema
    ? Array.from(new Set([...(schema.schemaTenantId ? [schema.schemaTenantId] : []), ...Object.keys(counts ?? {})])).sort()
    : [];

  const chooseSchema = (s: SchemaSummary) => {
    setSchema(s);
    setTenant(null);
    setCounts(null);
    setTenantsError(null);
    setRecordFilter('');
  };

  useEffect(() => {
    if (!schema) return;
    let current = true;
    api.tenants(schema.schemaCode)
      .then((c) => {
        if (!current) return;
        setCounts(c);
        setTenant((t) => t ?? Object.keys(c).sort()[0] ?? schema.schemaTenantId);
      })
      .catch((e) => {
        if (!current) return;
        setCounts({});
        setTenantsError(`Could not list tenants: ${e.message}`);
        setTenant((t) => t ?? schema.schemaTenantId);
      });
    return () => { current = false; };
  }, [schema, recordsVersion]);

  useEffect(() => {
    if (!schema || !tenant) {
      setRecords(null);
      return;
    }
    setRecords(null);
    setLoadError(null);
    api.records(tenant, schema.schemaCode).then(setRecords).catch((e) => {
      setRecords([]);
      setLoadError(`Could not list records: ${e.message}`);
    });
  }, [schema, tenant, recordsVersion]);

  const shownRecords = (records ?? []).filter((r) => r.toLowerCase().includes(recordFilter.toLowerCase()));

  if (schemas && schemas.length === 0) {
    return (
      <aside className="sidebar">
        <section className="grow">
          <div className="empty">
            <p>No schemas found on <strong>{env}</strong>. Check that MDMS is reachable and the tenant in .env is right.</p>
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
                <span>{s.schemaCode}</span>
              </button>
            </li>
          ))}
        </ul>
      </section>

      {schema && (
        <section className="grow">
          <h2 id="records-h">Records</h2>
          {counts === null && <p className="empty">Finding tenants…</p>}
          {tenantsError && <p className="empty error" role="alert">{tenantsError}</p>}
          {tenants.length > 1 && (
            <div className="tenants" role="group" aria-label="Tenant">
              {tenants.map((t) => (
                <button key={t} type="button" aria-pressed={t === tenant} onClick={() => setTenant(t)}>
                  {t} {(counts?.[t] ?? 0) >= 0 && <span className="count">{counts?.[t] ?? 0}</span>}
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
            {loadError && <li className="empty error" role="alert">{loadError}</li>}
            {records?.length === 0 && !loadError && <li className="empty">No records at {tenant}. Use New to create the first one.</li>}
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
