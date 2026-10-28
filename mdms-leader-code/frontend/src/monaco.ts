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

export { monaco };
