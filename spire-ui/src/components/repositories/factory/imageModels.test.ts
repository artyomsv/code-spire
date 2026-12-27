import { describe, expect, it } from 'vitest';
import type { BuildOptions, HarnessModels } from './buildDefaultsApi';
import { imageModels } from './imageModels';

const runs = (models: Record<string, string[]>): HarnessModels => ({ status: 'OK', offered: Object.entries(models)
  .map(([slug, efforts]) => ({ slug, displayName: slug, defaultEffort: 'medium', efforts, visible: true, priority: 1 })) });
const unknown: HarnessModels = { status: 'UNKNOWN', offered: [] };
const own = runs({ 'TEST-old': ['low'], 'TEST-both': ['low', 'medium'] });
const java = runs({ 'TEST-both': ['medium', 'high'], 'TEST-new': ['high'] });
const options = (chosen?: HarnessModels, base: HarnessModels = own): BuildOptions => ({ harnesses: [], subscriptionHarnesses: [], buildHarnesses: [],
  reportedTypes: {}, models: { codex: base }, ...(chosen ? { toolchainModels: { codex: { 'test-java': chosen } } } : {}) });
const setup = { harness: 'codex', toolchain: 'test-java', preparation: 'composed' as const };
const generated = { ...setup, preparation: 'generated' as const };

describe('imageModels', () => {
  it('is the harness\'s own list without an agent image', () => {
    expect(imageModels(options(java), { ...setup, toolchain: '' })).toBe(own);
  });
  it('is the list of the chosen image for a copied ticket', () => {
    expect(imageModels(options(java), setup)).toBe(java);
  });
  it('is the harness\'s own list from a server that sends no list for each image', () => {
    expect(imageModels(options(), setup)).toBe(own);
  });
  it('keeps the models and levels of both images when the specification is written first', () => {
    expect(imageModels(options(java), generated)?.offered.map(model => [model.slug, model.efforts])).toEqual([['TEST-both', ['medium']]]);
  });
  it('offers no level when the harness\'s own list is not known', () => {
    expect(imageModels(options(java, unknown), generated)?.offered.map(model => [model.slug, model.efforts])).toEqual([['TEST-both', []], ['TEST-new', []]]);
  });
  it('says that the chosen image\'s list is not known', () => {
    expect(imageModels(options(unknown), generated)).toBe(unknown);
  });
});
