import { throwResponse } from './api';
import { apiFetch } from './auth';

// The dashboard's read (/api/dashboard): one period's use, for the whole deployment or one repository. The caps and
// each seat's limits are /api/usage (usageApi.ts), read beside it.

export type DashboardPeriod = '24h' | '7d' | '30d' | '90d';
export const PERIODS: readonly DashboardPeriod[] = ['24h', '7d', '30d', '90d'];

export interface DashboardScope { providerType: string; workspace: string; slug: string }

/**
 * Money with what it leaves out: `unpriced` API calls came back with no price and `unlisted` seat calls with no API
 * price, so a zero beside either is unknown, never verified (costDisplay.ts `apiCost`, `seatCost`).
 */
export interface Money { apiMillicents: number; listMillicents: number; unpriced: number; unlisted: number }

export interface RepositoryUse extends DashboardScope, Money { tokens: number; reviews: number; rounds: number }

export interface DashboardTotals {
  reviews: number; rounds: number; tokens: number; apiMillicents: number; listMillicents: number;
  seatCalls: number; apiCalls: number; unpricedApiCalls: number; unlistedSeatCalls: number;
}

export interface TokenPoint { at: string; tokenType: string; tokens: number }
export interface ModelUse extends Money { model: string; tokens: number; calls: number }
export interface KindUse { kind: string; tokenType: string; tokens: number }

/** `kind` comes from how the ledger says the call was paid; `label` is null when no pool member paid it. */
export interface CredentialUse extends Money {
  label: string | null; kind: 'seat' | 'key' | null; calls: number; tokens: number;
}

export interface DayCount { day: string; rounds: number }
/** `key` is the forge and stable author id; `author` is only the name to show. */
export interface AuthorUse { key: string; author: string; pullRequests: number; rounds: number }
/** Each finding is in one disposition: resolved, dismissed (declined), superseded (closed) or open. */
export interface SeverityCount {
  severity: string; raised: number; resolved: number; dismissed: number; superseded: number; open: number;
}
export interface FileFindings extends DashboardScope { path: string; blockerOrMajor: number; minor: number; infoOrNit: number }

export interface PullRequestUse extends Money {
  reviewId: string; prId: number; title: string | null; htmlUrl: string | null; status: string; verdict: string | null;
  rounds: number; tokens: number; lastAt: string;
}

export interface Dashboard {
  asOf: string;
  period: { name: DashboardPeriod; from: string; to: string; bucket: 'HOUR' | 'DAY' };
  scope: DashboardScope | null;
  repositories: RepositoryUse[];
  totals: DashboardTotals;
  previous: DashboardTotals;
  tokens: TokenPoint[];
  models: ModelUse[];
  kinds: KindUse[];
  credentials: CredentialUse[];
  calendar: { from: string; to: string; days: DayCount[] };
  roundsPerReview: number[];
  authors: AuthorUse[];
  severities: SeverityCount[];
  files: FileFindings[];
  pullRequests: PullRequestUse[];
}

/** Every dashboard read starts with this, so one notice re-reads every period and scope. */
export const dashboardKeys = {
  all: ['dashboard'] as const,
  read: (period: DashboardPeriod, scope: DashboardScope | null) =>
    ['dashboard', period, scope ? scopeParam(scope) : 'all'] as const,
};

/**
 * `github:acme/app`: the forge, the workspace, then the slug. Each part is encoded on its own, so a `/` inside a
 * GitLab workspace or slug (`group` and `sub/project`) never moves the boundary between them.
 */
export function scopeParam(scope: DashboardScope): string {
  return `${scope.providerType}:${encodeURIComponent(scope.workspace)}/${encodeURIComponent(scope.slug)}`;
}

export function parseScope(value: string | null): DashboardScope | null {
  if (!value) return null;
  const colon = value.indexOf(':');
  const slash = value.indexOf('/', colon + 1);
  if (colon <= 0 || slash <= colon + 1 || slash === value.length - 1 || value.indexOf('/', slash + 1) !== -1) return null;
  try {
    return { providerType: value.slice(0, colon), workspace: decodeURIComponent(value.slice(colon + 1, slash)),
      slug: decodeURIComponent(value.slice(slash + 1)) };
  } catch {
    return null;
  }
}

export function sameScope(a: DashboardScope | null, b: DashboardScope | null): boolean {
  if (!a || !b) return a === b;
  return a.providerType === b.providerType && a.workspace === b.workspace && a.slug === b.slug;
}

export async function fetchDashboard(period: DashboardPeriod, scope: DashboardScope | null): Promise<Dashboard> {
  const params = new URLSearchParams({ period });
  if (scope) {
    params.set('provider', scope.providerType);
    params.set('workspace', scope.workspace);
    params.set('slug', scope.slug);
  }
  const res = await apiFetch(`/api/dashboard?${params.toString()}`);
  if (!res.ok) return throwResponse(res, 'Failed to load the dashboard');
  return res.json();
}
