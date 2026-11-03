import { useEffect, useMemo, useState } from 'react';
import { api, ApiError, type Action, type Problem, type RecordView, type Row } from '../api';
import { autoMerge, threeWay } from '../jsonDiff';
import { looksLikeFullRecord, parseJson, pretty, templateFor } from '../util';
import { describeJsonError, MergeEditor } from './MergeEditor';
import { PublishDialog } from './PublishDialog';

interface Props {
  env: string;
  tenantId: string;
  schemaCode: string;
  /** null for a new record */
  uniqueIdentifier: string | null;
  definition: Row | null;
  view: RecordView | null;
  /** Changes when the record is (re)loaded from scratch: the editor then restarts from the server. */
  resetToken: number;
  /** A newer view of the same record (fresher server copy, or the ledger after a sync); your version is kept. */
  onViewUpdate: (view: RecordView) => void;
  /** A schema sync committed something, so the schema and record lists may have changed. */
  onSchemaSynced: () => void;
  /** Data restored from History, to start editing from an older version. */
  restored: { data: Row; label: string } | null;
  onPublished: (uniqueIdentifier: string, result: Notice) => void;
  onReload: () => void;
  /** Told whenever your version gains or loses unpublished edits, so switching records can ask first. */
  onUnsavedChange: (unsaved: boolean) => void;
}

export type Notice = { tone: 'ok' | 'warn' | 'bad' | 'info'; text: string };

/**
 * Left: the record as it is on the server now (what you started from).
 * Right: your version. Publishing sends the right side.
 */
export function EditTab(props: Props) {
  const isNew = props.uniqueIdentifier === null;
  const server = props.view?.server ?? null;
  const startingData = useMemo<Row | null>(
    () => (isNew ? null : server?.data ?? props.view?.ledger?.content?.data ?? null),
    [isNew, server, props.view],
  );

  const [left, setLeft] = useState('');
  const [right, setRight] = useState('');
  // The server row your edit is based on; replaced by the newer one after a conflict is reviewed.
  const [base, setBase] = useState<Row | null>(null);
  // Set when publishing found that someone else changed the record: their current row.
  const [theirs, setTheirs] = useState<Row | null>(null);
  const [problems, setProblems] = useState<Problem[] | null>(null);
  const [notice, setNotice] = useState<Notice | null>(null);
  const [busy, setBusy] = useState(false);
  const [dialog, setDialog] = useState<Action | null>(null);
  const [syncing, setSyncing] = useState(false);

  // (Re)start from the server version when the record is (re)loaded. Not on every view update:
  // a schema sync or a Validate also brings a newer view, and must not throw away your edits.
  useEffect(() => {
    setBase(server);
    setTheirs(null);
    setProblems(null);
    setNotice(null);
    setLeft(isNew ? '' : pretty(startingData ?? {}));
    setRight(isNew ? pretty(templateFor(props.definition)) : pretty(startingData ?? {}));
  }, [props.resetToken, isNew]); // eslint-disable-line react-hooks/exhaustive-deps

  // The schema usually arrives just after a new record opens: fill in the template then,
  // unless the user has already typed something.
  useEffect(() => {
    if (isNew && props.definition && right.trim() === pretty({})) {
      setRight(pretty(templateFor(props.definition)));
    }
  }, [props.definition]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    if (props.restored) {
      setRight(pretty(props.restored.data));
      setNotice({ tone: 'info', text: `Loaded ${props.restored.label} into your version. Review the difference, then publish to restore it.` });
    }
  }, [props.restored]);

  const parsed = parseJson(right);
  const pastedRecord = parsed.value && looksLikeFullRecord(parsed.value) ? parsed.value : null;
  const dirty = isNew || right.trim() !== pretty(startingData ?? {});
  const unsaved = isNew
    ? ![pretty({}), pretty(templateFor(props.definition))].includes(right.trim())
    : right.trim() !== pretty(startingData ?? {});
  useEffect(() => props.onUnsavedChange(unsaved), [unsaved]); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => () => props.onUnsavedChange(false), []); // eslint-disable-line react-hooks/exhaustive-deps

  const conflict = useMemo(() => {
    if (!theirs || !base || !parsed.value) return null;
    return threeWay(base.data, theirs.data, parsed.value);
  }, [theirs, base, parsed.value]);

  /**
   * Re-reads the record from MDMS so the left side is the real server version right now.
   * Returns false when someone changed it since you loaded it: their version then replaces the
   * left side and the conflict summary appears, so you review before publishing.
   */
  const refreshFromServer = async (): Promise<boolean> => {
    if (isNew) return true;
    const fresh = await api.record({
      kind: 'DATA', tenantId: props.tenantId, schemaCode: props.schemaCode, uniqueIdentifier: props.uniqueIdentifier!,
    });
    props.onViewUpdate(fresh);
    const now = fresh.server;
    if (!now) {
      setNotice({ tone: 'bad', text: fresh.serverError
        ? `MDMS could not be read: ${fresh.serverError}`
        : `This record is no longer on ${props.env}.` });
      return false;
    }
    const known = theirs ?? base;
    const modified = (r: Row | null) => r?.auditDetails?.lastModifiedTime;
    setLeft(pretty(now.data));
    if (known && modified(now) !== modified(known)) {
      setTheirs(now);
      setNotice({ tone: 'bad', text: `Someone changed this record on ${props.env} after you loaded it (last modified by `
        + `${now.auditDetails?.lastModifiedBy ?? '?'}). Their version is now on the left; review and merge before publishing.` });
      return false;
    }
    return true;
  };

  /**
   * Used by Validate and before every publish, in this order:
   * 1. the backend fetches the schema from MDMS and checks your version against it;
   * 2. only if that passes, the server is checked: for a new record, that its unique identifier
   *    is not taken; for an existing one, that nobody changed it since you loaded it.
   */
  const validate = async () => {
    if (parsed.error) {
      setProblems([{ pointer: '', keyword: 'syntax', message: describeJsonError(right, parsed.error) + '. Use Beautify once it parses.' }]);
      return false;
    }
    setBusy(true);
    setNotice(null);
    setProblems(null);
    try {
      const r = await api.validate(props.tenantId, props.schemaCode, props.uniqueIdentifier ?? undefined, right);
      setProblems(r.problems);
      if (!r.valid) {
        setNotice({ tone: 'bad', text: r.problems.some((p) => p.keyword === 'exists')
          ? `Your version matches the ${props.schemaCode} schema, but a record with this unique identifier is already on ${props.env}.`
          : `Your version does not match the ${props.schemaCode} schema on ${props.env}. Fix the problems below; `
            + 'the check against the server version runs once it does.' });
        return false;
      }
      if (!(await refreshFromServer())) return false;
      setNotice({ tone: 'ok', text: `Matches the ${props.schemaCode} schema, and `
        + (isNew ? `no record with this unique identifier is on ${props.env}.` : `nobody changed it on ${props.env} since you loaded it.`)
        + ` Unique identifier: ${r.uniqueIdentifier}` });
      return true;
    } catch (e) {
      setNotice({ tone: 'bad', text: (e as Error).message });
      return false;
    } finally {
      setBusy(false);
    }
  };

  const askToPublish = async (action: Action) => {
    setNotice(null);
    if (action === 'CREATE' || action === 'UPDATE') {
      if (!(await validate())) return;
    } else {
      setBusy(true);
      const unchanged = await refreshFromServer().catch((e) => { setNotice({ tone: 'bad', text: e.message }); return false; });
      setBusy(false);
      if (!unchanged) return;
    }
    setDialog(action);
  };

  const publish = async (action: Action, note: string) => {
    setDialog(null);
    setBusy(true);
    setNotice({ tone: 'info', text: `Publishing to ${props.env} and waiting for MDMS to save it…` });
    const current = theirs ?? base;
    try {
      const result = await api.publish({
        action,
        tenantId: props.tenantId,
        schemaCode: props.schemaCode,
        uniqueIdentifier: props.uniqueIdentifier ?? undefined,
        baseLastModifiedTime: current?.auditDetails?.lastModifiedTime,
        note: note || undefined,
      }, action === 'CREATE' || action === 'UPDATE' ? right : null);
      const done = {
        tone: result.status === 'PUBLISHED' ? 'ok' as const : 'warn' as const,
        text: result.message + (result.commitSha ? ` Commit ${result.commitSha.slice(0, 8)}.` : ''),
      };
      setTheirs(null);
      if (result.status !== 'UNCONFIRMED' && result.record) {
        // Shown by the app, so it survives the reload (or the switch to a newly created record).
        props.onPublished(result.record.uniqueIdentifier, done);
      } else {
        setNotice(done);
      }
    } catch (e) {
      handlePublishError(e);
    } finally {
      setBusy(false);
    }
  };

  const handlePublishError = (e: unknown) => {
    if (!(e instanceof ApiError)) {
      setNotice({ tone: 'bad', text: (e as Error).message });
      return;
    }
    if (e.body.code === 'VALIDATION_FAILED') {
      setProblems(e.body.problems ?? []);
      setNotice({ tone: 'bad', text: 'MDMS would reject this version. Fix the problems below and publish again.' });
    } else if (e.body.code === 'CONFLICT' && e.body.current && !isNew) {
      // Someone else published first: show their version on the left, keep yours on the right.
      setTheirs(e.body.current);
      setLeft(pretty(e.body.current.data));
      setNotice({ tone: 'bad', text: e.body.message ?? 'The record changed on the server.' });
    } else {
      setNotice({ tone: e.status === 423 ? 'warn' : 'bad', text: e.body.message ?? e.message });
    }
  };

  /**
   * Records the server's current state of this schema in the ledger (definition and records at
   * every tenant), without a full sync. Your version on the right is never touched while you have
   * unpublished edits. If the server copy changed since you started, it goes on the left and the
   * conflict summary shows what differs, as when publishing finds a newer version.
   */
  const syncSchema = async () => {
    setSyncing(true);
    setNotice({ tone: 'info', text: `Syncing ${props.schemaCode} from MDMS on ${props.env}…` });
    try {
      const job = await api.syncSchema(props.schemaCode);
      props.onSchemaSynced();
      let text = job.message + (job.commitSha ? ` Commit ${job.commitSha.slice(0, 8)}.` : '');
      if (job.state === 'FAILED') {
        setNotice({ tone: 'bad', text });
        return;
      }
      if (!isNew) {
        const fresh = await api.record({
          kind: 'DATA', tenantId: props.tenantId, schemaCode: props.schemaCode, uniqueIdentifier: props.uniqueIdentifier!,
        });
        props.onViewUpdate(fresh);
        const now = fresh.server;
        const known = theirs ?? base;
        const modified = (r: Row | null) => r?.auditDetails?.lastModifiedTime;
        if (now && !unsaved) {
          // Nothing of yours to keep: both sides follow the server.
          setBase(now);
          setTheirs(null);
          setLeft(pretty(now.data));
          setRight(pretty(now.data));
        } else if (now) {
          setLeft(pretty(now.data));
          if (known && modified(now) !== modified(known)) {
            setTheirs(now);
            text += ' The server copy changed after you started editing: it is now on the left, and your edits are kept on the right.'
              + ' Review the differences below before publishing.';
          } else {
            text += ' Your edits are kept on the right.';
          }
        } else if (!fresh.serverError) {
          text += ` This record is no longer on ${props.env}; your edits are still on the right.`;
        }
      }
      setNotice({ tone: 'ok', text });
    } catch (e) {
      setNotice({ tone: 'bad', text: `Could not sync ${props.schemaCode}: ${(e as Error).message}` });
    } finally {
      setSyncing(false);
    }
  };

  const syncButton = (
    <div className="row">
      <button type="button" className="btn small" disabled={busy || syncing} onClick={syncSchema}
        title={`Record the current ${props.schemaCode} data from MDMS in the ledger. Only this schema is synced; your edits are kept.`}>
        {syncing ? 'Syncing…' : `Sync ${props.schemaCode} from MDMS`}
      </button>
    </div>
  );

  const applyAutoMerge = () => {
    if (!theirs || !base || !parsed.value) return;
    setRight(pretty(autoMerge(base.data, theirs.data, parsed.value)));
  };

  const active = server?.isActive !== false;
  const leftLabel = theirs ? `Server now (changed by someone else)` : isNew ? 'Nothing yet' : `Server (${props.env})`;
  const leftNote = theirs
    ? `last modified by ${theirs.auditDetails?.lastModifiedBy ?? '?'}`
    : server ? `last modified ${new Date(server.auditDetails?.lastModifiedTime).toLocaleString()}` : undefined;

  return (
    <div className="tab-body">
      {props.view && !isNew && !props.view.server && (
        <div className="notice warn"><p>
          {props.view.serverError ? `MDMS could not be read: ${props.view.serverError}` : `This record is in the ledger but not on ${props.env}.`}
          {' '}Showing the ledger copy; publishing is disabled until the server copy can be loaded.
        </p>
        {!props.view.serverError && props.view.ledger && syncButton}
        </div>
      )}
      {props.view?.server && !props.view.inSync && (
        <div className="notice warn"><p>
          {props.view.ledger
            ? 'The server copy differs from the last version in the ledger (changed outside this tool, or not synced yet).'
            : 'This record is on the server but not in the ledger yet.'}
          {' '}The left side shows the server. Sync this schema to record it in the history; your version on the right is kept.
        </p>
        {syncButton}
        </div>
      )}
      {pastedRecord && (
        <div className="notice"><p>You pasted a full MDMS record. Only its <code>data</code> is published.</p>
          <div className="row">
            <button type="button" className="btn small" onClick={() => setRight(pretty(pastedRecord.data))}>Keep only its data</button>
            {pastedRecord.schemaCode && pastedRecord.schemaCode !== props.schemaCode &&
              <span>It belongs to <strong>{pastedRecord.schemaCode}</strong>, not {props.schemaCode}.</span>}
          </div>
        </div>
      )}
      {conflict && (
        <div className="notice bad">
          <p>Their version is on the left, yours on the right. Fields in “Both changed” need your decision;
            the others can be merged automatically.</p>
          <div className="conflict-cols">
            <FieldList title="Both changed" className="both" items={conflict.conflicts.map((c) => c.path)} />
            <FieldList title="Only they changed" items={conflict.theirsOnly.map((c) => c.path)} />
            <FieldList title="Only you changed" items={conflict.mineOnly.map((c) => c.path)} />
          </div>
          <div className="row">
            <button type="button" className="btn small" onClick={applyAutoMerge}>Merge non-conflicting fields into my version</button>
            <span>Publishing now applies your version on top of theirs.</span>
          </div>
        </div>
      )}
      {notice && <div className={`notice ${notice.tone === 'info' ? '' : notice.tone}`} role="status"><p>{notice.text}</p></div>}

      <MergeEditor
        modelKey={`${props.tenantId}/${props.schemaCode}/${props.uniqueIdentifier ?? 'new'}`}
        original={left}
        modified={right}
        originalLabel={leftLabel}
        originalNote={leftNote}
        modifiedLabel={isNew ? 'New record' : 'Your version'}
        modifiedNote={dirty ? 'not published' : 'same as server'}
        editable
        onModifiedChange={setRight}
      />

      {problems && problems.length > 0 && (
        <div className="problems" role="alert">
          <h3>{problems.length} problem{problems.length > 1 ? 's' : ''} MDMS would reject</h3>
          <ul>{problems.map((p, i) => (
            <li key={i}><code>{p.pointer || '(record)'}</code><span>{p.message} <small>({p.keyword})</small></span></li>
          ))}</ul>
        </div>
      )}

      <div className="actions">
        <button type="button" className="btn" onClick={validate} disabled={busy}>Validate</button>
        {isNew ? (
          <button type="button" className="btn publish" disabled={busy} onClick={() => askToPublish('CREATE')}>Create on {props.env}</button>
        ) : (
          <button type="button" className="btn publish" disabled={busy || !server || !dirty} onClick={() => askToPublish('UPDATE')}>
            Publish changes to {props.env}
          </button>
        )}
        <span className="spacer" />
        {!isNew && server && (active
          ? <button type="button" className="btn danger" disabled={busy} onClick={() => askToPublish('DEACTIVATE')}>Deactivate</button>
          : <button type="button" className="btn" disabled={busy} onClick={() => askToPublish('REACTIVATE')}>Reactivate</button>)}
        {!isNew && <button type="button" className="btn" disabled={busy} onClick={props.onReload}>Discard and reload</button>}
      </div>

      {dialog && (
        <PublishDialog
          env={props.env}
          action={dialog}
          what={`${props.schemaCode} ${props.uniqueIdentifier ?? '(new)'} at ${props.tenantId}`}
          onCancel={() => setDialog(null)}
          onConfirm={(note) => publish(dialog, note)}
        />
      )}
    </div>
  );
}

function FieldList({ title, items, className }: { title: string; items: string[]; className?: string }) {
  return (
    <div className={className}>
      <h3>{title} ({items.length})</h3>
      {items.length > 0 && <ul className="fields">{items.slice(0, 12).map((p) => <li key={p}>{p}</li>)}
        {items.length > 12 && <li>and {items.length - 12} more</li>}</ul>}
    </div>
  );
}
