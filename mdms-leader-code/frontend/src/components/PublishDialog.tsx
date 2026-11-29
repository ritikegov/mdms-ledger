import { useEffect, useRef } from 'react';
import type { Action } from '../api';

const VERB: Record<Action, string> = {
  CREATE: 'Create', UPDATE: 'Publish', DEACTIVATE: 'Deactivate', REACTIVATE: 'Reactivate',
};

export function PublishDialog(props: {
  env: string;
  action: Action;
  what: string;
  onCancel: () => void;
  onConfirm: () => void;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => ref.current?.showModal(), []);

  return (
    <dialog ref={ref} onCancel={props.onCancel} aria-labelledby="publish-title">
      <form method="dialog" onSubmit={(e) => { e.preventDefault(); props.onConfirm(); }}>
        <h2 id="publish-title">{VERB[props.action]} on <span className="env-badge">{props.env}</span>?</h2>
        <p className="summary">{props.what}</p>
        {props.action === 'DEACTIVATE' && (
          <p className="summary">The record stays in MDMS and in the history with <code>isActive: false</code>. You can reactivate it later.</p>
        )}
        <div className="buttons">
          <button type="button" className="btn" onClick={props.onCancel}>Cancel</button>
          <button type="submit" className="btn publish" autoFocus>{VERB[props.action]} on {props.env}</button>
        </div>
      </form>
    </dialog>
  );
}
