import { throwResponse } from './api';
import { apiFetch } from './auth';

// The usage page's read (/api/usage): caps, spend and every seat's reported limits. Its own module rather than
// another section of api.ts.

/** One cap's reading: `used` is null when the ledger could not be read, `cap` null when no cap is set. */
export interface UsageCap { used: number | null; cap: number | null }

export interface UsageCaps {
  windowMinutes: number;
  ledgerReadable: boolean;
  calls: UsageCap;
  spendMillicents: UsageCap;
  returnsNotBefore: string | null;
}

export interface UsageSpend {
  api: { millicents: number | null; calls: number | null; unknownCostCalls: number | null };
  seats: { calls: number | null };
}

/** The limits a seat's vendor reported, as named numbers (percent used, reset times); null when it reported none. */
export interface UsageSeatReport { observedAt: string; numbers: Record<string, number> }

export interface UsageSeat {
  id: string;
  label: string;
  harness: string;
  enabled: boolean;
  identified: boolean;
  restingUntil: string | null;
  rejectedAt: string | null;
  lastUsedAt: string | null;
  usage: UsageSeatReport | null;
}

export interface UsageView { asOf: string; caps: UsageCaps; spend: UsageSpend; seats: UsageSeat[] }

export const usageKey = ['usage'] as const;

export async function fetchUsage(): Promise<UsageView> {
  const res = await apiFetch('/api/usage');
  if (!res.ok) return throwResponse(res, 'Failed to load usage');
  return res.json();
}
