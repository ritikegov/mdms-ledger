import { useEffect, useState } from 'react';
import type { HistoryEntry, Row } from './api';

// No trailing newline: pasted JSON rarely has one, and it would show up as a fake difference.
export const pretty = (v: unknown) => (v === undefined ? '' : JSON.stringify(v, null, 2));

/** Parses editor text; returns an error message instead of throwing. */
export function parseJson(text: string): { value?: any; error?: string } {
  if (!text.trim()) return { error: 'The editor is empty' };
  try {
    return { value: JSON.parse(text) };
  } catch (e) {
    return { error: (e as Error).message };
  }
}

/** A full MDMS record pasted where only its data belongs (e.g. copied from a _search response). */
export function looksLikeFullRecord(v: any): boolean {
  return v && typeof v === 'object' && !Array.isArray(v) && v.data && typeof v.data === 'object'
    && ('schemaCode' in v || 'uniqueIdentifier' in v || 'tenantId' in v);
}

const ENV_COLORS: Record<string, string> = {
  dev: '#2e7d32', qa: '#b26a00', uat: '#6a3fb5', demo: '#00796b', staging: '#1565c0', prod: '#c62828', production: '#c62828',
};
const FALLBACK = ['#1565c0', '#ad1457', '#5d4037', '#455a64'];

/** Each cluster gets its own colour so it is hard to publish to the wrong one by mistake. */
export function envColor(env: string): string {
  if (ENV_COLORS[env]) return ENV_COLORS[env];
  let h = 0;
  for (const c of env) h = (h * 31 + c.charCodeAt(0)) >>> 0;
  return FALLBACK[h % FALLBACK.length];
}

export function timeAgo(iso: string): string {
  const s = Math.round((Date.now() - new Date(iso).getTime()) / 1000);
  if (s < 60) return 'just now';
  if (s < 3600) return `${Math.floor(s / 60)} min ago`;
  if (s < 86400) return `${Math.floor(s / 3600)} h ago`;
  if (s < 86400 * 30) return `${Math.floor(s / 86400)} d ago`;
  return new Date(iso).toLocaleDateString();
}

export const fullDate = (iso: string) => new Date(iso).toLocaleString();

/** Who made a ledger change: the GitHub login from the commit, else the git author. */
export const changedBy = (h: HistoryEntry) => h.trailers['Published-By'] || h.trailers['Synced-By'] || h.authorName;
export const actionOf = (h: HistoryEntry) => (h.trailers['Ledger-Action'] || 'commit').toLowerCase();

/** The person's own note when they wrote one; otherwise the subject without its "update(dev): " prefix. */
export const summaryOf = (h: HistoryEntry) =>
  (actionOf(h) !== 'sync' && h.note) || h.subject.replace(/^[a-z]+\([^)]*\):\s*/, '');

/** Starting point for a new record: every required field, typed but empty. */
export function templateFor(definition: Row | null): Row {
  const out: Row = {};
  const props = definition?.properties ?? {};
  for (const name of definition?.required ?? []) {
    const type = Array.isArray(props[name]?.type) ? props[name].type[0] : props[name]?.type;
    out[name] = type === 'number' || type === 'integer' ? 0 : type === 'boolean' ? false
      : type === 'array' ? [] : type === 'object' ? {} : '';
  }
  return out;
}

export function useDarkMode(): boolean {
  const query = '(prefers-color-scheme: dark)';
  const [dark, setDark] = useState(() => window.matchMedia(query).matches);
  useEffect(() => {
    const mq = window.matchMedia(query);
    const on = (e: MediaQueryListEvent) => setDark(e.matches);
    mq.addEventListener('change', on);
    return () => mq.removeEventListener('change', on);
  }, []);
  return dark;
}
