import { describe, expect, it } from 'vitest';
import type { LlmModelView } from './api';
import { profileHint, ratesSummary } from './llmPricing';

describe('ratesSummary', () => {
  const model = (over: Partial<LlmModelView> = {}): LlmModelView => ({
    id: 'x',
    type: 'openai',
    name: 'x',
    label: 'x',
    pricingMode: 'METERED',
    rates: { INPUT: 250_000, OUTPUT: 1_000_000 },
    notBilled: [],
    outputTokenParam: 'MAX_TOKENS',
    supportsTemperature: true,
    reasoningEffort: null,
    extraParams: {},
    enabled: true,
    createdAt: '2026-07-07T00:00:00Z', source: 'MANUAL',
    ...over,
  });

  it('joins each priced dimension for a metered model', () => {
    const summary = ratesSummary(model());
    expect(summary.warn).toBe(false);
    expect(summary.text).toBe('Input $2.500/1M · Output $10.000/1M');
  });

  it('reads "Self-hosted" for an unmetered model, never a price', () => {
    const summary = ratesSummary(model({ pricingMode: 'UNMETERED', rates: {} }));
    expect(summary.warn).toBe(false);
    expect(summary.text).toBe('Self-hosted');
  });

  /**
   * V30 sets pricing_mode='METERED' for every legacy model but migrates rates only where BOTH old
   * prices were > 0 — a model that had any zero price is left with no rates at all. That row must
   * read as a problem, not as an empty cell indistinguishable from "nothing to report".
   */
  it('flags a metered model with no rate at all as needing attention', () => {
    const summary = ratesSummary(model({ rates: {} }));
    expect(summary.warn).toBe(true);
    expect(summary.text).toBe('Not priced');
  });

  it('shows an explicit not-billed dimension, which used to read like an unpriced one', () => {
    expect(ratesSummary(model({ rates: { INPUT: 250_000, OUTPUT: 1_000_000 }, notBilled: ['CACHED_INPUT', 'REASONING'] })).text)
      .toContain('not billed: Cached input, Reasoning');
  });

  it('still flags a model where nobody has said anything at all', () => {
    const summary = ratesSummary(model({ rates: {}, notBilled: [] }));
    expect(summary.text).toBe('Not priced');
    expect(summary.warn).toBe(true);
  });

  it('does not flag a model whose every dimension is an explicit assertion', () => {
    const summary = ratesSummary(model({ rates: {}, notBilled: ['INPUT', 'CACHED_INPUT', 'CACHE_WRITE', 'OUTPUT', 'REASONING'] }));
    expect(summary.warn).toBe(false);
    expect(summary.text).toContain('not billed: Input, Cached input, Cache write, Output, Reasoning');
  });
});

describe('profileHint', () => {
  const base = (): LlmModelView => ({
    id: 'x',
    type: 'openai',
    name: 'x',
    label: 'x',
    pricingMode: 'METERED',
    rates: {},
    notBilled: [],
    outputTokenParam: 'MAX_TOKENS',
    supportsTemperature: true,
    reasoningEffort: null,
    extraParams: {},
    enabled: true,
    createdAt: '2026-07-07T00:00:00Z', source: 'MANUAL',
  });

  it('is empty for the classic chat dialect', () => {
    expect(profileHint(base())).toBe('');
  });

  it('summarizes a reasoning model', () => {
    expect(
      profileHint({ ...base(), outputTokenParam: 'MAX_COMPLETION_TOKENS', supportsTemperature: false, reasoningEffort: 'medium' }),
    ).toBe('max_completion_tokens · no temp · effort: medium');
  });

  it('notes when no output cap is sent', () => {
    expect(profileHint({ ...base(), outputTokenParam: 'NONE' })).toBe('no cap');
  });
});
