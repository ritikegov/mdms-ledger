import { useEffect, useState } from 'react';
import { api, type HistoryEntry, type HistoryView, type Key, type Row } from '../api';
import { fullDate, operationOf, pretty, timeAgo } from '../util';
import { MergeEditor } from './MergeEditor';

const SERVER = 'server';

interface Props {
  recordKey: Key;
  /** Live server copy, offered as a comparison target. */
  server: Row | null;
  onRestore?: (data: Row, label: string) => void;
}

const comparable = (isActive: boolean | null | undefined, data: Row | null | undefined) =>
  ({ isActive: isActive ?? true, data: data ?? null });

export function HistoryTab({ recordKey, server, onRestore }: Props) {
  const [history, setHistory] = useState<HistoryView | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [left, setLeft] = useState<string>('');
  const [right, setRight] = useState<string>('');

  useEffect(() => {
    setHistory(null);
    api.history(recordKey).then((h) => {
      setHistory(h);
      setRight(idOf(h.entries, 0));
      setLeft(idOf(h.entries, h.entries.length > 1 ? 1 : 0));
    }).catch((e) => setError(e.message));
  }, [recordKey]);

  if (error) return <div className="tab-body"><div className="notice bad"><p>{error}</p></div></div>;
  if (!history) return <div className="tab-body"><p>Loading history…</p></div>;
  if (history.unavailable) {
    return <div className="tab-body"><div className="notice warn"><p>{history.unavailable}</p></div></div>;
  }
  const entries = history.entries;
  if (entries.length === 0) {
    return <div className="tab-body"><div className="placeholder">
      <h2>No history yet</h2><p>MDMS has not recorded any change to this record.</p>
    </div></div>;
  }

  const entryOf = (id: string) => entries[Number(id)];
  const notes = entries.map((e, i) => noteOf(e, entries[i + 1]));
  const content = (id: string) => {
    if (id === SERVER) return server ? comparable(server.isActive, server.data) : undefined;
    const e = entryOf(id);
    return e ? comparable(e.isActive, e.data) : undefined;
  };
  const label = (e: HistoryEntry) =>
    `${e.date ? fullDate(e.date) : 'unknown date'} by ${e.changedBy ?? 'unknown'}`;
  const name = (id: string) => (id === SERVER ? 'Server now' : entryOf(id) ? label(entryOf(id)) : '');
  const pick = (i: number) => {
    setRight(String(i));
    setLeft(String(Math.min(i + 1, entries.length - 1)));
  };
  const options = [
    ...(server ? [{ value: SERVER, label: 'Server now' }] : []),
    ...entries.map((e, i) => ({ value: String(i), label: label(e) })),
  ];
  const rightEntry = right === SERVER ? null : entryOf(right);

  return (
    <div className="tab-body">
      {history.baselineMissing && (
        <div className="notice" role="status"><p>This record was created before MDMS changes were recorded, so its
          oldest version here is not the original.</p></div>
      )}
      {history.truncated && (
        <div className="notice" role="status"><p>Only the latest {entries.length} versions are shown.</p></div>
      )}
      <div className="history">
        <ol className="commits" aria-label="Versions, newest first">
          {entries.map((e, i) => {
            const op = operationOf(e);
            return (
              <li key={e.id ?? `current-${i}`}>
                <button type="button" aria-current={String(i) === right} onClick={() => pick(i)}>
                  <span><span className={`tag ${op.tag}`}>{op.label}</span><span className="who">{e.changedBy ?? 'unknown'}</span></span>
                  {notes[i] && <span className="what">{notes[i]}</span>}
                  <span className="when" title={e.date ? fullDate(e.date) : undefined}>
                    {e.date ? timeAgo(e.date) : 'unknown date'}
                    {e.integrityHash && <span className="sha" title={`Signed: ${e.integrityHash}`}> signed</span>}
                  </span>
                </button>
              </li>
            );
          })}
        </ol>
        <div className="compare">
          <div className="compare-pick">
            <label>Left <select className="input" value={left} onChange={(e) => setLeft(e.target.value)}>
              {options.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
            </select></label>
            <label>Right <select className="input" value={right} onChange={(e) => setRight(e.target.value)}>
              {options.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
            </select></label>
            {onRestore && rightEntry?.data && (
              <button type="button" className="btn" onClick={() => onRestore(rightEntry.data!, `the version of ${label(rightEntry)}`)}>
                Edit from the right version
              </button>
            )}
          </div>
          <MergeEditor
            modelKey={`history/${recordKey.schemaCode}/${recordKey.uniqueIdentifier ?? ''}`}
            original={content(left) === undefined ? '' : pretty(content(left))}
            modified={content(right) === undefined ? '' : pretty(content(right))}
            originalLabel={name(left)}
            modifiedLabel={name(right)}
            editable={false}
          />
        </div>
      </div>
    </div>
  );
}

function noteOf(entry: HistoryEntry, previous: HistoryEntry | undefined): string {
  if (!previous) return entry.operation === 'CREATE' || entry.operation === 'UPSERT' ? 'created' : '';
  if (previous.isActive !== false && entry.isActive === false) return 'deactivated';
  if (previous.isActive === false && entry.isActive !== false) return 'reactivated';
  return '';
}

const idOf = (entries: HistoryEntry[], i: number) => (entries.length ? String(i) : '');
