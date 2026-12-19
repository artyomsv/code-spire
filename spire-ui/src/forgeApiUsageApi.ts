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

/**
 * Whether the bucket's numbers are from before its reset. The server says so at read time, and the clock says so for
 * an answer that stays on screen: the read is repeated only when a review changes, and a refused account changes none.
 */
export const isPastReset = (bucket: ForgeApiBucket): boolean =>
  bucket.stale || new Date(bucket.resetAt).getTime() <= Date.now();

const hostOf = (source: string): string => source.split('|')[1] ?? source;

/**
 * What each source is called on screen, by source. A label is not unique: every unidentified source is "Unidentified"
 * whatever its host, and a context source may carry an account's name. Sources that share a label get their API host,
 * and their kind too when the host is the same, so no two columns or cards read alike.
 */
export function accountNames(accounts: ForgeApiAccount[]): Map<string, string> {
  const withHost = (a: ForgeApiAccount): string => `${a.label} (${hostOf(a.source)})`;
  const sharing = (name: string, of: (a: ForgeApiAccount) => string): number =>
    accounts.filter(a => of(a) === name).length;
  const nameOf = (a: ForgeApiAccount): string => {
    if (sharing(a.label, other => other.label) === 1) return a.label;
    if (sharing(withHost(a), withHost) === 1) return withHost(a);
    return `${a.label} (${a.kind}, ${hostOf(a.source)})`;
  };
  return new Map(accounts.map(a => [a.source, nameOf(a)]));
}

/** The bucket's name as an operator knows it. */
export function bucketName(resource: string): string {
  if (resource === 'core') return 'REST';
  if (resource === 'graphql') return 'GraphQL';
  return resource;
}

/** A whole number with thousands separators, the same in every locale so a screenshot reads the same anywhere. */
export const wholeNumber = (n: number): string => n.toLocaleString('en-US');
