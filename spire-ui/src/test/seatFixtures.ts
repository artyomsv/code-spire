import type { HarnessCredentialView } from '../api';

/** A signed-in Codex seat of the pool, ready to pay. */
export const poolSeat = (over: Partial<HarnessCredentialView> = {}): HarnessCredentialView => ({
  id: 'TEST-seat-1', label: 'TEST-seat', type: 'codex', baseUrl: '', authMode: 'SUBSCRIPTION', identified: true,
  enabled: true, rateLimitedUntil: null, rejectedAt: null, lastUsedAt: '1970-01-01T00:00:00Z', ...over,
});
