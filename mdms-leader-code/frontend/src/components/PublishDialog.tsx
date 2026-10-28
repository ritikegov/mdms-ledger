import { useEffect, useRef, useState } from 'react';
import type { Action } from '../api';

const VERB: Record<Action, string> = {
  CREATE: 'Create', UPDATE: 'Publish', DEACTIVATE: 'Deactivate', REACTIVATE: 'Reactivate',
};

/** Last check before writing to a cluster: names the cluster and records why, in the commit. */
export function PublishDialog(props: {
  env: string;
  action: Action;
  what: string;
  onCancel: () => void;
  onConfirm: (note: string) => void;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  const [note, setNote] = useState('');
  useEffect(() => ref.current?.showModal(), []);

  return (
    <dialog ref={ref} onCancel={props.onCancel} aria-labelledby="publish-title">
      <form method="dialog" onSubmit={(e) => { e.preventDefault(); props.onConfirm(note.trim()); }}>
        <h2 id="publish-title">{VERB[props.action]} on <span className="env-badge">{props.env}</span>?</h2>
        <p className="summary">{props.what}</p>
        {props.action === 'DEACTIVATE' && (
          <p className="summary">The record stays in MDMS and in the history with <code>isActive: false</code>. You can reactivate it later.</p>
        )}
        <label className="field">
          What changed and why (saved in the ledger commit)
          <textarea className="input" value={note} onChange={(e) => setNote(e.target.value)} autoFocus />
        </label>
        <div className="buttons">
          <button type="button" className="btn" onClick={props.onCancel}>Cancel</button>
          <button type="submit" className="btn publish">{VERB[props.action]} on {props.env}</button>
        </div>
      </form>
    </dialog>
  );
}
