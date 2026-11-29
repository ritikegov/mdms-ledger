import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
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
    enableFolding(editor);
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

  /** Runs a folding command on both sides, so they stay lined up. */
  const foldBoth = (command: 'editor.foldAll' | 'editor.unfoldAll') => {
    const ed = editorRef.current;
    if (!ed) return;
    for (const side of [ed.getOriginalEditor(), ed.getModifiedEditor()]) {
      side.trigger('toolbar', command, null);
      // Keep the outermost { } open, so "collapse all" shows the record's top-level keys.
      if (command === 'editor.foldAll') side.trigger('toolbar', 'editor.unfold', { levels: 1, selectionLines: [0] });
    }
  };

  // A stable object: @monaco-editor/react re-applies options whenever this object changes identity.
  const options = useMemo<monaco.editor.IDiffEditorConstructionOptions>(() => ({
    readOnly: !props.editable,
    originalEditable: false,
    renderSideBySide: true,
    useInlineViewWhenSpaceIsLimited: true,
    // An arrow beside every change copies it from the left into your version (as in VS Code).
    // Monaco only draws these arrows when its gutter menu is off, in the right side's glyph margin.
    renderMarginRevertIcon: props.editable,
    renderGutterMenu: false,
    glyphMargin: props.editable,
    ignoreTrimWhitespace: false,
    minimap: { enabled: false },
    scrollBeyondLastLine: false,
    fontSize: 13,
    automaticLayout: true,
    formatOnPaste: true,
  }), [props.editable]);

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
        <button type="button" className="btn small" onClick={() => foldBoth('editor.foldAll')}
          title="Collapse every object and array on both sides, leaving the top-level keys">Collapse all</button>
        <button type="button" className="btn small" onClick={() => foldBoth('editor.unfoldAll')}
          title="Expand everything on both sides">Expand all</button>
        {props.editable && (
          <>
            <button type="button" className="btn small" disabled={n === 0} onClick={takeLeft}
              title="Replace the selected change (Previous/Next) in your version with the left side. You can also click the arrow beside each change.">Copy left to right</button>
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
          theme={dark ? 'ledger-dark' : 'ledger-light'}
          originalModelPath={`inmemory://ledger/${instance.current}/${props.modelKey}/left.json`}
          modifiedModelPath={`inmemory://ledger/${instance.current}/${props.modelKey}/right.json`}
          keepCurrentOriginalModel
          keepCurrentModifiedModel
          onMount={onMount}
          options={options}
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

type CodeEditor = monaco.editor.ICodeEditor;

/** Monaco's folding internals (stable in monaco-editor 0.52): enough to read and set fold states. */
interface FoldingRegions {
  length: number;
  getStartLineNumber(i: number): number;
  getEndLineNumber(i: number): number;
  isCollapsed(i: number): boolean;
  toRegion(i: number): unknown;
}
interface FoldingModel {
  regions: FoldingRegions;
  toggleCollapseState(regions: unknown[]): void;
}
function foldingModel(editor: CodeEditor): FoldingModel | null {
  const controller = editor.getContribution('editor.contrib.folding') as { foldingModel?: FoldingModel | null } | null;
  return controller?.foldingModel ?? null;
}

const FOLDING: monaco.editor.IEditorOptions = { folding: true, showFoldingControls: 'always', foldingHighlight: true };

/**
 * Collapsible objects and arrays on both sides, as in Postman.
 *
 * Monaco's diff editor switches folding off in both halves, because it lines the halves up line by
 * line and a fold on one side only would break that. So folding is switched back on, and every
 * fold or unfold is mirrored onto the matching line of the other side. A fold can still hide
 * lines that differ between the sides; the blank padding the diff editor adds for those lines is
 * dropped while they are folded away (see `hideFoldedPadding`), so the sides stay lined up.
 */
function enableFolding(diff: Diff) {
  const left = diff.getOriginalEditor();
  const right = diff.getModifiedEditor();
  for (const ed of [left, right]) {
    ed.updateOptions(FOLDING);
    // The diff editor turns folding off again whenever its own options are applied.
    ed.onDidChangeConfiguration((e) => {
      if (e.hasChanged(monaco.editor.EditorOption.folding) && !ed.getOption(monaco.editor.EditorOption.folding)) {
        queueMicrotask(() => ed.updateOptions(FOLDING));
      }
    });
  }
  let mirroring = false;
  const mirror = (from: CodeEditor, to: CodeEditor, fromIsLeft: boolean) => () => {
    if (mirroring) return;
    const src = foldingModel(from);
    const dst = foldingModel(to);
    if (!src || !dst) return;
    const changes = diff.getLineChanges() ?? [];
    const fromModel = from.getModel();
    const toModel = to.getModel();
    if (!fromModel || !toModel) return;
    // Fold start line on the target side -> region index there.
    const targetIndex = new Map<number, number>();
    for (let i = 0; i < dst.regions.length; i++) {
      const line = dst.regions.getStartLineNumber(i);
      if (!targetIndex.has(line)) targetIndex.set(line, i);
    }
    const toggle: unknown[] = [];
    const seen = new Set<number>();
    for (let i = 0; i < src.regions.length; i++) {
      const line = src.regions.getStartLineNumber(i);
      const target = matchingLine(changes, line, fromIsLeft);
      if (target === null || target > toModel.getLineCount()) continue;
      // Only where the target line opens the same thing (same text), so a fold never lands on unrelated JSON.
      if (fromModel.getLineContent(line).trim() !== toModel.getLineContent(target).trim()) continue;
      const j = targetIndex.get(target);
      if (j === undefined || seen.has(j)) continue;
      seen.add(j);
      if (dst.regions.isCollapsed(j) !== src.regions.isCollapsed(i)) toggle.push(dst.regions.toRegion(j));
    }
    if (toggle.length === 0) return;
    mirroring = true;
    try {
      dst.toggleCollapseState(toggle);
    } finally {
      mirroring = false;
    }
  };
  hideFoldedPadding(diff, left, right, true);
  hideFoldedPadding(diff, right, left, false);
  // After folds change, have the diff editor lay out its padding again (it does so whenever view
  // zones change, so add and remove an empty one). Deferred so both sides' folds are in place.
  let pending = 0;
  const realign = () => {
    if (pending) return;
    pending = window.setTimeout(() => {
      pending = 0;
      left.changeViewZones((a) => a.removeZone(a.addZone({ afterLineNumber: 0, heightInPx: 0, domNode: document.createElement('div') })));
    }, 0);
  };
  const onLeft = mirror(left, right, true);
  const onRight = mirror(right, left, false);
  left.onDidChangeHiddenAreas(() => { onLeft(); realign(); });
  right.onDidChangeHiddenAreas(() => { onRight(); realign(); });
}

/**
 * The diff editor pads one side with blank lines where the other side has extra lines, and keeps
 * that padding visible even inside a fold. Padding loses one line for every line it stands for
 * that is folded away on the other side, so both sides fold to the same height.
 */
function hideFoldedPadding(diff: Diff, editor: CodeEditor, other: CodeEditor, isLeft: boolean) {
  const change = editor.changeViewZones.bind(editor);
  editor.changeViewZones = (callback) => change((accessor) => callback({
    addZone: (zone) => {
      const lineHeight = other.getOption(monaco.editor.EditorOption.lineHeight);
      const height = zone.heightInPx ?? (zone.heightInLines ?? 0) * lineHeight;
      if (zone.afterLineNumber >= 1 && height > 0) {
        // The padding after this line stands for the other side's lines right after the matching line.
        const target = matchingLine(diff.getLineChanges() ?? [], zone.afterLineNumber, isLeft);
        if (target !== null) {
          let folded = 0;
          for (let i = 1; i <= Math.round(height / lineHeight); i++) if (isFolded(other, target + i)) folded++;
          if (folded > 0) return accessor.addZone({ ...zone, heightInLines: undefined, heightInPx: Math.max(0, height - folded * lineHeight) });
        }
      }
      return accessor.addZone(zone);
    },
    removeZone: (id) => accessor.removeZone(id),
    layoutZone: (id) => accessor.layoutZone(id),
  }));
}

/** Whether `line` is hidden inside a collapsed fold. */
function isFolded(editor: CodeEditor, line: number): boolean {
  const model = foldingModel(editor);
  if (!model) return false;
  const r = model.regions;
  for (let i = 0; i < r.length; i++) {
    if (r.isCollapsed(i) && r.getStartLineNumber(i) < line && line <= r.getEndLineNumber(i)) return true;
  }
  return false;
}

/**
 * The line on the other side that corresponds to `line`: shifted past every change above it, or,
 * inside a changed block, the same offset into the other side's block. Null if the other side has
 * nothing there.
 */
function matchingLine(changes: LineChange[], line: number, fromLeft: boolean): number | null {
  let shift = 0;
  for (const c of changes) {
    const [fs, fe, ts, te] = fromLeft
      ? [c.originalStartLineNumber, c.originalEndLineNumber, c.modifiedStartLineNumber, c.modifiedEndLineNumber]
      : [c.modifiedStartLineNumber, c.modifiedEndLineNumber, c.originalStartLineNumber, c.originalEndLineNumber];
    const fromLen = fe === 0 ? 0 : fe - fs + 1;
    const toLen = te === 0 ? 0 : te - ts + 1;
    // Lines up to `before` come before this change (an empty side means "after line fs").
    const before = fe === 0 ? fs : fs - 1;
    if (line <= before) break;
    if (fe !== 0 && line <= fe) return te === 0 ? null : Math.min(ts + (line - fs), te);
    shift += toLen - fromLen;
  }
  return line + shift;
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
