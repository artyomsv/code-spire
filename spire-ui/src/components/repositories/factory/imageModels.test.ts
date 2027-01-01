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
  it('keeps the selected toolchain read times separate from a failed preparation image', () => {
    const chosen = { ...java, observedAt: '2026-12-31T16:26:00Z', failedAt: '2026-12-31T16:36:00Z' };
    const base = { ...own, observedAt: null, failedAt: '2026-12-31T16:37:00Z' };
    expect(imageModels(options(chosen, base), setup)).toBe(chosen);
    const shared = imageModels(options(chosen, base), generated);
    expect(shared).toMatchObject({
      observedAt: chosen.observedAt, failedAt: chosen.failedAt,
      preparationImage: { observedAt: null, failedAt: base.failedAt },
      offered: [{ slug: 'TEST-both', efforts: ['medium'] }],
    });
  });
  it('reports a failure only on the preparation image without changing toolchain eligibility', () => {
    const times = { observedAt: '2026-12-31T16:26:00Z', failedAt: '2026-12-31T16:36:00Z' };
    const shared = imageModels(options(java, { ...own, ...times }), generated);
    expect(shared?.failedAt).toBeUndefined();
    expect(shared?.preparationImage).toEqual(times);
    expect(shared?.offered).toEqual(imageModels(options(java), generated)?.offered);
  });
  it('offers no level when the harness\'s own list is not known', () => {
    expect(imageModels(options(java, unknown), generated)?.offered.map(model => [model.slug, model.efforts])).toEqual([['TEST-both', []], ['TEST-new', []]]);
  });
  it('says that the chosen image\'s list is not known', () => {
    expect(imageModels(options(unknown), generated)).toBe(unknown);
  });
});
