import { useEffect, useState } from 'react';
import { api, type HistoryEntry, type Key, type Row } from '../api';
import { actionOf, changedBy, fullDate, pretty, summaryOf, timeAgo } from '../util';
import { MergeEditor } from './MergeEditor';

const SERVER = 'server';

interface Props {
  recordKey: Key;
  /** Live server copy, offered as a comparison target. */
  server: Row | null;
  /** Start editing from an older version (data records only). */
  onRestore?: (data: Row, label: string) => void;
}

/** Every ledger version of one file, with who changed it, and a side-by-side compare of any two. */
export function HistoryTab({ recordKey, server, onRestore }: Props) {
  const [entries, setEntries] = useState<HistoryEntry[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [leftSha, setLeftSha] = useState<string>('');
  const [rightSha, setRightSha] = useState<string>('');
  const [versions, setVersions] = useState<Record<string, Row | null>>({});

  useEffect(() => {
    setEntries(null);
    api.history(recordKey).then((h) => {
      setEntries(h);
      setRightSha(h[0]?.sha ?? '');
      setLeftSha(h[1]?.sha ?? h[0]?.sha ?? '');
    }).catch((e) => setError(e.message));
  }, [recordKey]);

  // Fetch versions on demand and keep them.
  useEffect(() => {
    for (const sha of [leftSha, rightSha]) {
      if (sha && sha !== SERVER && !(sha in versions)) {
        api.version(recordKey, sha).then((v) => setVersions((all) => ({ ...all, [sha]: v })));
      }
    }
  }, [leftSha, rightSha, recordKey, versions]);

  if (error) return <div className="tab-body"><div className="notice bad"><p>{error}</p></div></div>;
  if (!entries) return <div className="tab-body"><p>Loading history…</p></div>;
  if (entries.length === 0) {
    return <div className="tab-body"><div className="placeholder">
      <h2>No history yet</h2><p>This file is not in the ledger. Run Sync to record the server copy.</p>
    </div></div>;
  }

  const content = (sha: string) => (sha === SERVER ? server : versions[sha]);
  const name = (sha: string) => {
    if (sha === SERVER) return 'Server now';
    const e = entries.find((x) => x.sha === sha);
    return e ? `${fullDate(e.date)} by ${changedBy(e)}` : sha.slice(0, 8);
  };
  const pick = (entry: HistoryEntry) => {
    const i = entries.indexOf(entry);
    setRightSha(entry.sha);
    setLeftSha(entries[i + 1]?.sha ?? entry.sha);
  };
  const options = [
    ...(server ? [{ value: SERVER, label: 'Server now' }] : []),
    ...entries.map((e) => ({ value: e.sha, label: `${fullDate(e.date)} by ${changedBy(e)}` })),
  ];
  const right = content(rightSha);

  return (
    <div className="tab-body">
      <div className="history">
        <ol className="commits" aria-label="Versions, newest first">
          {entries.map((e) => (
            <li key={e.sha}>
              <button type="button" aria-current={e.sha === rightSha} onClick={() => pick(e)}>
                <span><span className={`tag ${actionOf(e)}`}>{actionOf(e)}</span><span className="who">{changedBy(e)}</span></span>
                <span className="what">{summaryOf(e)}</span>
                <span className="when" title={fullDate(e.date)}>{timeAgo(e.date)} <span className="sha">{e.sha.slice(0, 8)}</span></span>
              </button>
            </li>
          ))}
        </ol>
        <div className="compare">
          <div className="compare-pick">
            <label>Left <select className="input" value={leftSha} onChange={(e) => setLeftSha(e.target.value)}>
              {options.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
            </select></label>
            <label>Right <select className="input" value={rightSha} onChange={(e) => setRightSha(e.target.value)}>
              {options.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
            </select></label>
            {onRestore && right?.data && rightSha !== SERVER && (
              <button type="button" className="btn" onClick={() => onRestore(right.data, `the version of ${name(rightSha)}`)}>
                Edit from the right version
              </button>
            )}
          </div>
          <MergeEditor
            modelKey={`history/${recordKey.schemaCode}/${recordKey.uniqueIdentifier ?? ''}`}
            original={content(leftSha) === undefined ? '' : pretty(content(leftSha))}
            modified={right === undefined ? '' : pretty(right)}
            originalLabel={name(leftSha)}
            modifiedLabel={name(rightSha)}
            editable={false}
          />
        </div>
      </div>
    </div>
  );
}
