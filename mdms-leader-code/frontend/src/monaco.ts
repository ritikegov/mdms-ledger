// Monaco is bundled with the app (no CDN), so the tool also works offline.
import * as monaco from 'monaco-editor';
import { loader } from '@monaco-editor/react';
import EditorWorker from 'monaco-editor/esm/vs/editor/editor.worker?worker';
import JsonWorker from 'monaco-editor/esm/vs/language/json/json.worker?worker';

(self as any).MonacoEnvironment = {
  getWorker: (_: string, label: string) => (label === 'json' ? new JsonWorker() : new EditorWorker()),
};
loader.config({ monaco });

// Syntax errors only. Monaco's schema checking would follow a "$schema" key inside the data
// itself (common in HCM-ADMIN-CONSOLE masters) and flag valid MDMS data against the JSON-Schema
// spec. The Validate button applies MDMS's real rules instead.
monaco.languages.json.jsonDefaults.setDiagnosticsOptions({
  validate: true,
  allowComments: false,
  enableSchemaRequest: false,
  schemaValidation: 'ignore',
  schemaRequest: 'ignore',
  schemas: [],
});

// Editor colours that sit inside the bento tiles (see --inset in styles.css).
monaco.editor.defineTheme('ledger-light', {
  base: 'vs', inherit: true, rules: [],
  colors: {
    'editor.background': '#eff3ef',
    'editorGutter.background': '#eff3ef',
    'editor.lineHighlightBackground': '#e3eae4',
    'editorLineNumber.foreground': '#8a9aab',
    'diffEditor.insertedTextBackground': '#1f7a3d2e',
    'diffEditor.removedTextBackground': '#b3261e26',
  },
});
monaco.editor.defineTheme('ledger-dark', {
  base: 'vs-dark', inherit: true, rules: [],
  colors: {
    'editor.background': '#1b2b47',
    'editorGutter.background': '#1b2b47',
    'editor.lineHighlightBackground': '#223658',
    'editorLineNumber.foreground': '#5f7696',
    'diffEditor.insertedTextBackground': '#74d19b2e',
    'diffEditor.removedTextBackground': '#f2857e2e',
  },
});

export { monaco };
