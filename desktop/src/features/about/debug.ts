export type DictationDebugOptions = { terms: boolean; improvement: boolean; timing: boolean };
export function debugOptions(value: unknown): DictationDebugOptions {
  const v = value as Partial<DictationDebugOptions> | null;
  if (!v || typeof v.terms !== 'boolean' || typeof v.improvement !== 'boolean' || typeof v.timing !== 'boolean')
    throw new Error('invalid_debug_options');
  return {terms:v.terms, improvement:v.improvement, timing:v.timing};
}
