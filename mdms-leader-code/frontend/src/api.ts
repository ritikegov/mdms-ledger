// Typed client for the backend's /api endpoints.

export type Kind = 'DATA' | 'SCHEMA';

export interface Key {
  kind: Kind;
  tenantId: string;
  schemaCode: string;
  uniqueIdentifier?: string;
}

export interface SyncJob {
  id: string;
  state: 'RUNNING' | 'SUCCEEDED' | 'FAILED';
  clusterEnv: string;
  startedBy: string;
  startedAt: string;
  finishedAt: string | null;
  tenants: string[];
  schemas: number;
  records: number;
  added: number;
  modified: number;
  removed: number;
  commitSha: string | null;
  message: string;
}

export interface Status {
  clusterEnv: string;
  /** Which build of the tool is running; changes when the launcher swaps in new code. */
  toolVersion?: string;
  dataFolder: string;
  mdms: { url: string; tenantId: string; authMode: 'localhost' | 'access-token'; reachable: boolean; error?: string };
  github: { repo: string; branch: string; ready: boolean; login: string | null; error: string | null };
  lastSync: SyncJob | null;
  pendingLedgerCommits: number;
}

export interface SchemaSummary {
  schemaCode: string;
  schemaTenantId: string | null;
  recordsByTenant: Record<string, number>;
}

export interface HistoryEntry {
  sha: string;
  authorName: string;
  authorEmail: string;
  date: string;
  subject: string;
  /** What the person wrote when publishing (empty for most syncs). */
  note: string;
  trailers: Record<string, string>;
}

/** An MDMS row (data record) or schema definition, as stored in the ledger. */
export type Row = Record<string, any>;

export interface RecordView {
  key: Key;
  ledger: { content: Row; lastChange: HistoryEntry | null } | null;
  server: Row | null;
  serverError: string | null;
  inSync: boolean;
}

export interface Problem {
  pointer: string;
  keyword: string;
  message: string;
}

export interface ValidationResult {
  problems: Problem[];
  uniqueIdentifier: string | null;
  valid: boolean;
}

export type Action = 'CREATE' | 'UPDATE' | 'DEACTIVATE' | 'REACTIVATE';

export interface PublishRequest {
  action: Action;
  tenantId: string;
  schemaCode: string;
  uniqueIdentifier?: string;
  baseLastModifiedTime?: number;
  note?: string;
}

export interface PublishResult {
  status: 'PUBLISHED' | 'PENDING_LEDGER' | 'UNCONFIRMED';
  record: Row | null;
  commitSha: string | null;
  message: string;
}

/** A failed call. body carries the backend's {code, message, ...details}. */
export class ApiError extends Error {
  constructor(public status: number, public body: { code?: string; message?: string; [k: string]: any }) {
    super(body?.message || `HTTP ${status}`);
  }
}

async function call<T>(method: string, url: string, body?: string): Promise<T> {
  const res = await fetch(url, {
    method,
    headers: body ? { 'Content-Type': 'application/json' } : undefined,
    body,
  });
  if (res.status === 204) return null as T;
  const text = await res.text();
  const parsed = text ? JSON.parse(text) : null;
  if (!res.ok) throw new ApiError(res.status, parsed ?? {});
  return parsed as T;
}

const qs = (o: object) =>
  new URLSearchParams(Object.entries(o).filter(([, v]) => v != null && v !== '') as [string, string][]).toString();

/**
 * JSON body with `data` spliced in as the editor's raw text, so numbers like 0.10 or very
 * large integers reach MDMS exactly as typed (JSON.parse would round them).
 */
function withRawData(fields: object, rawData: string | null): string {
  const head = JSON.stringify(fields);
  return rawData == null ? head : head.slice(0, -1) + (head === '{}' ? '' : ',') + '"data":' + rawData + '}';
}

export const api = {
  status: () => call<Status>('GET', '/api/status'),
  checkAccess: () => call<unknown>('POST', '/api/access/check'),
  startSync: () => call<SyncJob>('POST', '/api/sync'),
  syncStatus: () => call<SyncJob | null>('GET', '/api/sync'),
  /** Syncs one schema (its definition and records at every tenant) and waits for it. */
  syncSchema: (schemaCode: string) => call<SyncJob>('POST', '/api/sync/schema', JSON.stringify({ schemaCode })),
  schemas: () => call<SchemaSummary[]>('GET', '/api/schemas'),
  records: (tenantId: string, schemaCode: string) => call<string[]>('GET', `/api/records?${qs({ tenantId, schemaCode })}`),
  record: (key: Key) => call<RecordView>('GET', `/api/record?${qs(key)}`),
  history: (key: Key) => call<HistoryEntry[]>('GET', `/api/history?${qs(key)}`),
  version: (key: Key, sha: string) => call<Row | null>('GET', `/api/version?${qs({ ...key, sha })}`),
  validate: (tenantId: string, schemaCode: string, existingUniqueIdentifier: string | undefined, rawData: string) =>
    call<ValidationResult>('POST', '/api/validate', withRawData({ tenantId, schemaCode, existingUniqueIdentifier }, rawData)),
  publish: (req: PublishRequest, rawData: string | null) =>
    call<PublishResult>('POST', '/api/publish', withRawData(req, rawData)),
};
