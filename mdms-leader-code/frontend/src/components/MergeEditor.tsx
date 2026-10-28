import { useCallback, useEffect, useRef, useState } from 'react';
import { DiffEditor } from '@monaco-editor/react';
import { monaco } from '../monaco';
import { useDarkMode } from '../util';

type Diff = monaco.editor.IStandaloneDiffEditor;
type LineChange = monaco.editor.ILineChange;

interface Props {
  original: string;
  modified: string;
  originalLabel: string;
  modifiedLabel: string;
  originalNote?: string;
  modifiedNote?: string;
  /**
   * True: the right side is yours to edit, with "copy left to right" per change and Beautify.
   * The left side (the server, or an older version) is never editable. False: read-only comparison.
   */
  editable: boolean;
  onModifiedChange?: (text: string) => void;
  /** Identifies the record, for readable model URIs. */
  modelKey: string;
}

let instances = 0;

/** VS Code's diff editor plus a small toolbar: step through changes, take a change from the left, beautify. */
export function MergeEditor(props: Props) {
  const dark = useDarkMode();
  const editorRef = useRef<Diff | null>(null);
  // Fresh text models for every editor instance: a model shared between records would keep the
  // previous record's text in "your version" after switching.
  const instance = useRef(++instances);
  const latest = useRef(props);
  latest.current = props;
  const [changes, setChanges] = useState<LineChange[]>([]);
  const [current, setCurrent] = useState(0);
  const [formatError, setFormatError] = useState<string | null>(null);

  const onMount = useCallback((editor: Diff) => {
    editorRef.current = editor;
    // Make sure both sides show this record, whatever the models held before.
    const { original, modified } = latest.current;
    if (editor.getOriginalEditor().getValue() !== original) editor.getOriginalEditor().setValue(original);
    if (editor.getModifiedEditor().getValue() !== modified) editor.getModifiedEditor().setValue(modified);
    editor.onDidUpdateDiff(() => setChanges(editor.getLineChanges() ?? []));
    editor.getModifiedEditor().onDidChangeModelContent(() => {
      setFormatError(null);
      latest.current.onModifiedChange?.(editor.getModifiedEditor().getValue());
    });
    editor.getModifiedEditor().addAction({
      id: 'ledger.beautify',
      label: 'Beautify JSON',
      keybindings: [monaco.KeyMod.Shift | monaco.KeyMod.Alt | monaco.KeyCode.KeyF],
      run: () => beautify(),
    });
  }, []); // eslint-disable-line react-hooks/exhaustive-deps

  // Models are kept by the editor library on unmount (disposing them early crashes it); free them
  // once the editor itself is gone.
  useEffect(() => () => {
    const ed = editorRef.current;
    const models = ed ? [ed.getOriginalEditor().getModel(), ed.getModifiedEditor().getModel()] : [];
    setTimeout(() => models.forEach((m) => m && !m.isDisposed() && m.dispose()), 0);
  }, []);

  useEffect(() => setCurrent((c) => Math.min(c, Math.max(changes.length - 1, 0))), [changes.length]);

  const goTo = (i: number) => {
    const ed = editorRef.current;
    const c = changes[i];
    if (!ed || !c) return;
    setCurrent(i);
    const line = Math.max(c.modifiedStartLineNumber, 1);
    ed.getModifiedEditor().revealLineInCenter(line);
    ed.getModifiedEditor().setPosition({ lineNumber: line, column: 1 });
    ed.getOriginalEditor().revealLineInCenter(Math.max(c.originalStartLineNumber, 1));
  };

  /** Replaces the current change's lines on the right with the left side's lines. */
  const takeLeft = () => {
    const ed = editorRef.current;
    const c = changes[current];
    if (!ed || !c) return;
    const left = ed.getOriginalEditor().getModel()!;
    const right = ed.getModifiedEditor().getModel()!;
    const text = c.originalEndLineNumber === 0 ? null
      : left.getValueInRange(new monaco.Range(c.originalStartLineNumber, 1, c.originalEndLineNumber, left.getLineMaxColumn(c.originalEndLineNumber)));
    right.pushEditOperations([], [replaceLines(right, c.modifiedStartLineNumber, c.modifiedEndLineNumber, text)], () => null);
  };

  /**
   * Re-indents your version in the same style as the left side (2 spaces), so the diff shows
   * only real changes. Invalid JSON is not touched; the error says where it is.
   */
  const beautify = () => {
    const ed = editorRef.current?.getModifiedEditor();
    const model = ed?.getModel();
    if (!ed || !model) return;
    const text = model.getValue();
    let formatted: string;
    try {
      formatted = JSON.stringify(JSON.parse(text), null, 2);
    } catch (e) {
      setFormatError(describeJsonError(text, (e as Error).message));
      return;
    }
    if (formatted !== text) {
      // An undoable edit (Ctrl+Z restores the original), not setValue.
      ed.executeEdits('beautify', [{ range: model.getFullModelRange(), text: formatted }]);
    }
    setFormatError(null);
  };

  const n = changes.length;
  return (
    <div className="merge">
      <div className="merge-labels">
        <div title={props.originalLabel}>{props.originalLabel}{props.originalNote && <small>{props.originalNote}</small>}</div>
        <div title={props.modifiedLabel}>{props.modifiedLabel}{props.modifiedNote && <small>{props.modifiedNote}</small>}</div>
      </div>
      <div className="merge-tools">
        <span className="count">{n === 0 ? 'No differences' : `Change ${current + 1} of ${n}`}</span>
        <button type="button" className="btn small" disabled={n === 0} onClick={() => goTo((current - 1 + n) % n)}>Previous</button>
        <button type="button" className="btn small" disabled={n === 0} onClick={() => goTo((current + 1) % n)}>Next</button>
        {props.editable && (
          <>
            <button type="button" className="btn small" disabled={n === 0} onClick={takeLeft}
              title="Replace this change in your version with the left side">Copy left to right</button>
            <button type="button" className="btn small" onClick={beautify}
              title="Format your version as indented JSON (Shift+Alt+F)">Beautify</button>
          </>
        )}
        {formatError && <span className="format-error" role="alert">{formatError}</span>}
        <span className="legend" aria-hidden="true">
          <span><i className="l-del" />Only on the left</span>
          <span><i className="l-add" />Only on the right</span>
        </span>
      </div>
      <div className="merge-editor">
        <DiffEditor
          original={props.original}
          modified={props.modified}
          language="json"
          theme={dark ? 'vs-dark' : 'vs'}
          originalModelPath={`inmemory://ledger/${instance.current}/${props.modelKey}/left.json`}
          modifiedModelPath={`inmemory://ledger/${instance.current}/${props.modelKey}/right.json`}
          keepCurrentOriginalModel
          keepCurrentModifiedModel
          onMount={onMount}
          options={{
            readOnly: !props.editable,
            originalEditable: false,
            renderSideBySide: true,
            useInlineViewWhenSpaceIsLimited: true,
            renderMarginRevertIcon: props.editable,
            ignoreTrimWhitespace: false,
            minimap: { enabled: false },
            scrollBeyondLastLine: false,
            fontSize: 13,
            automaticLayout: true,
            formatOnPaste: true,
          }}
        />
      </div>
    </div>
  );
}

/** "Unexpected token } in JSON at position 173" -> "Not valid JSON at line 8, column 1: Unexpected token }". */
export function describeJsonError(text: string, message: string): string {
  const at = /position (\d+)/.exec(message);
  const lineCol = /line (\d+) column (\d+)/.exec(message);
  let where = '';
  if (lineCol) {
    where = ` at line ${lineCol[1]}, column ${lineCol[2]}`;
  } else if (at) {
    const before = text.slice(0, Number(at[1])).split('\n');
    where = ` at line ${before.length}, column ${before[before.length - 1].length + 1}`;
  }
  const reason = message.replace(/\s*\(line \d+ column \d+\)/, '').replace(/ in JSON at position \d+/, '').replace(/^JSON\.parse: /, '');
  return `Not valid JSON${where}: ${reason}`;
}

function replaceLines(model: monaco.editor.ITextModel, start: number, end: number, text: string | null) {
  const last = model.getLineCount();
  if (end === 0) {
    // Nothing on this side: insert after line `start` (0 = top of file).
    return start === 0
      ? { range: new monaco.Range(1, 1, 1, 1), text: (text ?? '') + '\n' }
      : { range: new monaco.Range(start, model.getLineMaxColumn(start), start, model.getLineMaxColumn(start)), text: '\n' + (text ?? '') };
  }
  if (text === null) {
    // The left has nothing here: delete these lines entirely.
    return end < last
      ? { range: new monaco.Range(start, 1, end + 1, 1), text: '' }
      : start > 1
        ? { range: new monaco.Range(start - 1, model.getLineMaxColumn(start - 1), end, model.getLineMaxColumn(end)), text: '' }
        : { range: new monaco.Range(1, 1, end, model.getLineMaxColumn(end)), text: '' };
  }
  return { range: new monaco.Range(start, 1, end, model.getLineMaxColumn(end)), text };
}
