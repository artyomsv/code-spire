import { throwResponse } from './api';
import { apiFetch } from './auth';
import type { DashboardPeriod } from './dashboardApi';

// The forge API usage read (/api/usage/forge-api): how many requests each account sent to a forge API (GitHub
// today), by request type, and the rate-limit numbers the forge last reported for each account.

/**
 * One rate-limit bucket of one account, in the forge's own numbers. `used` and `remaining` are null when the bucket
 * is `stale`: its reset time has passed and no request has brought new numbers.
 */
export interface ForgeApiBucket {
  resource: string;
  limit: number;
  used: number | null;
  remaining: number | null;
  resetAt: string;
  observedAt: string;
  stale: boolean;
}

/** `accountIds` are the Settings → Accounts rows this source belongs to; empty for a context source. */
export interface ForgeApiAccount {
  source: string;
  label: string;
  kind: 'scm' | 'context' | 'unidentified';
  accountIds: string[];
  buckets: ForgeApiBucket[];
  calls: number;
  limitedCalls: number;
}

export interface ForgeApiRequestType {
  method: string;
  pathTemplate: string;
  callsBySource: Record<string, number>;
  limitedCalls: number;
}

export interface ForgeApiUsage {
  asOf: string;
  period: string;
  accounts: ForgeApiAccount[];
  requestTypes: ForgeApiRequestType[];
}

export const forgeApiUsageKeys = {
  all: ['forge-api-usage'] as const,
  read: (period: DashboardPeriod) => ['forge-api-usage', period] as const,
};

export async function fetchForgeApiUsage(period: DashboardPeriod): Promise<ForgeApiUsage> {
  const res = await apiFetch(`/api/usage/forge-api?period=${encodeURIComponent(period)}`);
  if (!res.ok) return throwResponse(res, 'Failed to load GitHub requests');
  return res.json();
}

/** The bucket's name as an operator knows it. */
export function bucketName(resource: string): string {
  if (resource === 'core') return 'REST';
  if (resource === 'graphql') return 'GraphQL';
  return resource;
}

/** A whole number with thousands separators, the same in every locale so a screenshot reads the same anywhere. */
export const wholeNumber = (n: number): string => n.toLocaleString('en-US');
