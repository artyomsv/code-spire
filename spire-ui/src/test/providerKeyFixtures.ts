import type { KeyBudget, KeyView } from '../components/ai-providers/aiProvidersApi';

/** A budget of $0.03 with $0.01 spent, whose reset never comes during a test. */
export const keyBudget = (over: Partial<KeyBudget> = {}): KeyBudget => ({
  limitMillicents: 3000, resetDay: 1, spentMillicents: 1000, unpricedCalls: 0,
  periodStart: '1970-01-01T00:00:00Z', resetsAt: '2099-01-01T00:00:00Z', reached: false, ...over,
});

export const providerKey = (over: Partial<KeyView> = {}): KeyView => ({
  id: 'TEST-key-1', providerId: 'TEST-provider-1', label: 'TEST-key', enabled: true, rejectedAt: null,
  rateLimitedUntil: null, lastUsedAt: null, keyChangedAt: null, secretVersion: 1, waitsForCheck: false, budget: keyBudget(), ...over,
});
