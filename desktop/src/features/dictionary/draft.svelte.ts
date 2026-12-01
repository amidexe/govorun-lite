import type { EditorSnapshot } from './model';

// Carry the observed revision with unsaved text across settings pages.
export const dictionaryDraft = $state({
  text: '',
  dirty: false,
  rules: null as EditorSnapshot | null,
});
