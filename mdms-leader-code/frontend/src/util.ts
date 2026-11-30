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

const ENV_COLORS: Record<string, string> = { dev: '#2e7d32', qa: '#b26a00', uat: '#6a3fb5', prod: '#c62828' };

const NON_PRODUCTION = ['uat', 'qa', 'dev'];

/**
 * Each cluster gets its own colour so it is hard to publish to the wrong one by mistake. Only
 * clusters named dev, qa or uat get a calm colour; every other cluster is treated as production.
 */
export function envColor(env: string): string {
  const words = env.toLowerCase().split(/[^a-z0-9]+/);
  const known = NON_PRODUCTION.find((w) => words.includes(w));
  return known ? ENV_COLORS[known] : ENV_COLORS.prod;
}

export function timeAgo(iso: string): string {
  const s = Math.round((Date.now() - new Date(iso).getTime()) / 1000);
  if (s < 60) return 'just now';
  if (s < 3600) return `${Math.floor(s / 60)} min ago`;
  if (s < 86400) return `${Math.floor(s / 3600)} h ago`;
  if (s < 86400 * 30) return `${Math.floor(s / 86400)} d ago`;
  return istParts(iso).date;
}

// The server sends UTC instants (ISO with Z); every date is shown in IST as DD/MM/YYYY,
// whatever the browser's own time zone or locale.
const IST = new Intl.DateTimeFormat('en-GB', {
  timeZone: 'Asia/Kolkata', day: '2-digit', month: '2-digit', year: 'numeric',
  hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
});

function istParts(iso: string | number): { date: string; time: string } {
  const p = Object.fromEntries(IST.formatToParts(new Date(iso)).map((x) => [x.type, x.value]));
  return { date: `${p.day}/${p.month}/${p.year}`, time: `${p.hour}:${p.minute}:${p.second}` };
}

/** DD/MM/YYYY HH:mm:ss IST, from an ISO string or epoch milliseconds. */
export function fullDate(iso: string | number | null | undefined): string {
  if (iso === null || iso === undefined || iso === '') return 'unknown date';
  if (Number.isNaN(new Date(iso).getTime())) return 'unknown date';
  const { date, time } = istParts(iso);
  return `${date} ${time} IST`;
}

export function operationOf(h: HistoryEntry): { label: string; tag: string } {
  switch (h.operation) {
    case 'CREATE': return { label: 'create', tag: 'create' };
    case 'UPSERT': return { label: 'upsert', tag: 'update' };
    case 'CURRENT_SNAPSHOT': return { label: 'current', tag: 'current' };
    default: return { label: 'update', tag: 'update' };
  }
}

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

export type Theme = 'light' | 'dark';

const THEME_KEY = 'mdms-ledger-theme';
const THEME_EVENT = 'ledger:theme';
const SYSTEM_DARK = '(prefers-color-scheme: dark)';

function storedTheme(): Theme | null {
  try {
    const t = localStorage.getItem(THEME_KEY);
    return t === 'light' || t === 'dark' ? t : null;
  } catch {
    return null;
  }
}

/** The chosen theme, or the system's until one is chosen. */
function currentTheme(): Theme {
  return storedTheme() ?? (window.matchMedia(SYSTEM_DARK).matches ? 'dark' : 'light');
}

/** Applies a saved choice before the first render, so the page does not flash the other theme. */
export function applyStoredTheme() {
  const t = storedTheme();
  if (t) document.documentElement.dataset.theme = t;
}

export function setTheme(theme: Theme) {
  try {
    localStorage.setItem(THEME_KEY, theme);
  } catch {
    // private window: the choice lasts until reload
  }
  document.documentElement.dataset.theme = theme;
  window.dispatchEvent(new Event(THEME_EVENT));
}

export function useTheme(): Theme {
  const [theme, setState] = useState<Theme>(currentTheme);
  useEffect(() => {
    const update = () => setState(currentTheme());
    const mq = window.matchMedia(SYSTEM_DARK);
    mq.addEventListener('change', update);
    window.addEventListener(THEME_EVENT, update);
    return () => {
      mq.removeEventListener('change', update);
      window.removeEventListener(THEME_EVENT, update);
    };
  }, []);
  return theme;
}

export function useDarkMode(): boolean {
  return useTheme() === 'dark';
}
