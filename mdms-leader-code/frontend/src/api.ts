// Typed client for the backend's /api endpoints.

export type Kind = 'DATA' | 'SCHEMA';

export interface Key {
  kind: Kind;
  tenantId: string;
  schemaCode: string;
  uniqueIdentifier?: string;
}

export interface Status {
  clusterEnv: string;
  /** reachable is only known once logged in. */
  mdms: { url: string; tenantId: string; reachable?: boolean; error?: string };
  /** null until the user logs in with their DIGIT username and password. */
  user: User | null;
  /** Why the last session ended (e.g. it expired), when no one is logged in. */
  sessionEnded?: string | null;
  /** Where creates and updates go: through the gateway, or a kubectl port-forward to mdms-v2. */
  writes?: Writes;
}

export interface Writes {
  state: 'GATEWAY' | 'OFF' | 'STARTING' | 'UP' | 'DOWN';
  context?: string;
  namespace?: string;
  service?: string;
  localPort?: number | null;
  error?: string | null;
}

export interface User {
  uuid: string;
  userName: string;
  name: string | null;
  tenantId: string;
  roles: string[];
}

export interface SchemaSummary {
  schemaCode: string;
  schemaTenantId: string | null;
}

export interface HistoryEntry {
  id: string | null;
  operation: 'CREATE' | 'UPDATE' | 'UPSERT' | 'CURRENT_SNAPSHOT' | string;
  changedBy: string | null;
  date: string | null;
  isActive: boolean | null;
  data: Row | null;
  integrityHash: string | null;
}

export interface HistoryView {
  entries: HistoryEntry[];
  baselineMissing: boolean;
  truncated: boolean;
  unavailable: string | null;
}

export type Row = Record<string, any>;

export interface RecordView {
  key: Key;
  server: Row | null;
  serverError: string | null;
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
}

export interface PublishResult {
  status: 'PUBLISHED' | 'UNCONFIRMED';
  record: Row | null;
  message: string;
}

/** A failed call. body carries the backend's {code, message, ...details}. */
export class ApiError extends Error {
  constructor(public status: number, public body: { code?: string; message?: string; [k: string]: any }) {
    super(body?.message || `HTTP ${status}`);
  }
}

export const LOGGED_OUT = 'ledger:logged-out';

async function call<T>(method: string, url: string, body?: string): Promise<T> {
  const res = await fetch(url, {
    method,
    // X-Ledger: the backend accepts changes only from the tool's own page.
    headers: body ? { 'Content-Type': 'application/json', 'X-Ledger': '1' } : { 'X-Ledger': '1' },
    body,
  });
  if (res.status === 204) return null as T;
  const text = await res.text();
  const parsed = text ? JSON.parse(text) : null;
  if (!res.ok) {
    // The session expired or was never opened: the app shows the login screen.
    if (res.status === 401 && parsed?.code === 'NOT_LOGGED_IN') {
      window.dispatchEvent(new CustomEvent(LOGGED_OUT, { detail: parsed.message }));
    }
    throw new ApiError(res.status, parsed ?? {});
  }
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
  login: (username: string, password: string) => call<User>('POST', '/api/login', JSON.stringify({ username, password })),
  logout: () => call<void>('POST', '/api/logout'),
  schemas: () => call<SchemaSummary[]>('GET', '/api/schemas'),
  tenants: (schemaCode: string) => call<Record<string, number>>('GET', `/api/tenants?${qs({ schemaCode })}`),
  records: (tenantId: string, schemaCode: string) => call<string[]>('GET', `/api/records?${qs({ tenantId, schemaCode })}`),
  record: (key: Key) => call<RecordView>('GET', `/api/record?${qs(key)}`),
  history: (key: Key) => call<HistoryView>('GET', `/api/history?${qs(key)}`),
  validate: (tenantId: string, schemaCode: string, existingUniqueIdentifier: string | undefined, rawData: string) =>
    call<ValidationResult>('POST', '/api/validate', withRawData({ tenantId, schemaCode, existingUniqueIdentifier }, rawData)),
  publish: (req: PublishRequest, rawData: string | null) =>
    call<PublishResult>('POST', '/api/publish', withRawData(req, rawData)),
};
