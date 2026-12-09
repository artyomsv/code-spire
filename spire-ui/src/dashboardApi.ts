import { throwResponse } from './api';
import { apiFetch } from './auth';

// The dashboard's read (/api/dashboard): one period's use, for the whole deployment or one repository. The caps and
// each seat's limits are /api/usage (usageApi.ts), read beside it.

export type DashboardPeriod = '24h' | '7d' | '30d' | '90d';
export const PERIODS: readonly DashboardPeriod[] = ['24h', '7d', '30d', '90d'];

export interface DashboardScope { providerType: string; workspace: string; slug: string }

export interface RepositoryUse extends DashboardScope {
  tokens: number; reviews: number; rounds: number; apiMillicents: number; listMillicents: number;
}

export interface DashboardTotals {
  reviews: number; rounds: number; tokens: number; apiMillicents: number; listMillicents: number;
  seatCalls: number; apiCalls: number; unpricedApiCalls: number;
}

export interface TokenPoint { at: string; tokenType: string; tokens: number }
export interface ModelUse { model: string; tokens: number; calls: number; apiMillicents: number; listMillicents: number }
export interface KindUse { kind: string; tokenType: string; tokens: number }

/** `kind` is null, and `label` too, for calls that named no pool member (an API provider's own key). */
export interface CredentialUse {
  label: string | null; kind: 'seat' | 'key' | null; calls: number; tokens: number;
  apiMillicents: number; listMillicents: number;
}

export interface DayCount { day: string; rounds: number }
export interface AuthorUse { author: string; pullRequests: number; rounds: number }
export interface SeverityCount { severity: string; raised: number; resolved: number; dismissed: number }
export interface FileFindings { path: string; blockerOrMajor: number; minor: number; infoOrNit: number }

export interface PullRequestUse {
  reviewId: string; prId: number; title: string | null; htmlUrl: string | null; status: string; verdict: string | null;
  rounds: number; tokens: number; apiMillicents: number; listMillicents: number; lastAt: string;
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

/** `github:acme/app`: the forge, then the workspace (which may hold `/` on GitLab), then the slug after the last `/`. */
export function scopeParam(scope: DashboardScope): string {
  return `${scope.providerType}:${scope.workspace}/${scope.slug}`;
}

export function parseScope(value: string | null): DashboardScope | null {
  if (!value) return null;
  const colon = value.indexOf(':');
  const slash = value.lastIndexOf('/');
  if (colon <= 0 || slash <= colon + 1 || slash === value.length - 1) return null;
  return { providerType: value.slice(0, colon), workspace: value.slice(colon + 1, slash), slug: value.slice(slash + 1) };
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
