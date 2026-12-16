import { throwResponse } from './api';
import { apiFetch } from './auth';

// The dashboard's read (/api/dashboard): one period's use, for the whole deployment or one repository. The caps and
// each seat's limits are /api/usage (usageApi.ts), read beside it.

export type DashboardPeriod = '24h' | '7d' | '30d' | '90d';
export const PERIODS: readonly DashboardPeriod[] = ['24h', '7d', '30d', '90d'];

/**
 * A repository. A registered one is its `repositoryId` (two forges can each hold `group/app`, told apart by
 * `forgeOrigin`); one recorded before registration has no id and is its coordinates. A scope read from the address by
 * id has empty coordinates until the response names them.
 */
export interface DashboardScope {
  repositoryId: string | null; forgeOrigin?: string | null; providerType: string; workspace: string; slug: string;
}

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

/**
 * One payer. `ref` is the pool member (null when none paid); `label` its name, which an erased (`retired`) member may
 * have handed to a new one; `kind` how the ledger says the call was paid.
 */
export interface CredentialUse extends Money {
  ref: string | null; label: string | null; retired: boolean; kind: 'seat' | 'key' | null; calls: number; tokens: number;
}

export interface DayCount { day: string; rounds: number }
/** `key` is the forge and stable author id; `author` is only the name to show. */
export interface AuthorUse { key: string; author: string; pullRequests: number; rounds: number }
/** Each finding is in one disposition: resolved, dismissed (declined), superseded (closed), suppressed (hidden by a
 * learned preference), unposted (never on the forge, mostly a repeat at a posted finding's anchor) or open. */
export interface SeverityCount {
  severity: string; raised: number; resolved: number; dismissed: number; superseded: number; suppressed: number;
  unposted: number; open: number;
}
export interface FileFindings extends DashboardScope { path: string; blockerOrMajor: number; minor: number; infoOrNit: number }

export interface PullRequestUse extends Money {
  reviewId: string; prId: number; title: string | null; status: string; verdict: string | null;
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
  /** Null for a viewer: per-author activity is an admin's to read (ADR-027). */
  authors: AuthorUse[] | null;
  severities: SeverityCount[];
  files: FileFindings[];
  pullRequests: PullRequestUse[];
}

/**
 * Every dashboard read starts with this, so one notice re-reads every period and scope. A read is keyed by who asked
 * too: an admin's response carries the author ranking, and a viewer signed in afterwards must never be shown it.
 */
export const dashboardKeys = {
  all: ['dashboard'] as const,
  read: (period: DashboardPeriod, scope: DashboardScope | null, user: string | null = null) =>
    ['dashboard', period, scope ? scopeParam(scope) : 'all', user ?? ''] as const,
};

const ID_PREFIX = 'id:';
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * `id:<uuid>` for a registered repository. Otherwise `github:acme/app`: the forge, the workspace, then the slug, each
 * part encoded on its own, so a `/` inside a GitLab workspace or slug never moves the boundary between them.
 */
export function scopeParam(scope: DashboardScope): string {
  if (scope.repositoryId) return ID_PREFIX + scope.repositoryId;
  const name = `${scope.providerType}:${encodeURIComponent(scope.workspace)}/${encodeURIComponent(scope.slug)}`;
  // An unregistered repository's forge, when known: two forges can each hold the same name. `@` is encoded inside the
  // parts, so the first raw one ends the slug.
  return scope.forgeOrigin ? `${name}@${encodeURIComponent(scope.forgeOrigin)}` : name;
}

function parseCoordinates(address: string): DashboardScope | null {
  const at = address.indexOf('@');
  const value = at === -1 ? address : address.slice(0, at);
  const scope = parseName(value);
  if (!scope || at === -1) return scope;
  try {
    const origin = decodeURIComponent(address.slice(at + 1));
    return origin.trim() === '' ? null : { ...scope, forgeOrigin: origin };
  } catch {
    return null;
  }
}

function parseName(value: string): DashboardScope | null {
  const colon = value.indexOf(':');
  const slash = value.indexOf('/', colon + 1);
  if (colon <= 0 || slash <= colon + 1 || slash === value.length - 1 || value.indexOf('/', slash + 1) !== -1) return null;
  try {
    const scope = { repositoryId: null, providerType: value.slice(0, colon),
      workspace: decodeURIComponent(value.slice(colon + 1, slash)), slug: decodeURIComponent(value.slice(slash + 1)) };
    // The server refuses a blank part; such an address falls back to the whole deployment instead.
    return [scope.providerType, scope.workspace, scope.slug].every(part => part.trim() !== '') ? scope : null;
  } catch {
    return null;
  }
}

/** An address the server would refuse reads as the whole deployment. */
export function parseScope(value: string | null): DashboardScope | null {
  if (!value) return null;
  if (!value.startsWith(ID_PREFIX)) return parseCoordinates(value);
  const id = value.slice(ID_PREFIX.length);
  return UUID.test(id) ? { repositoryId: id.toLowerCase(), providerType: '', workspace: '', slug: '' } : null;
}

export function sameScope(a: DashboardScope | null, b: DashboardScope | null): boolean {
  if (!a || !b) return a === b;
  if (a.repositoryId || b.repositoryId) return a.repositoryId === b.repositoryId;
  return a.providerType === b.providerType && a.workspace === b.workspace && a.slug === b.slug
    && (a.forgeOrigin ?? null) === (b.forgeOrigin ?? null);
}

/** What a row shows: two forges of different kinds can each hold `north/app`, and the label does not say which. */
const coordinates = (s: DashboardScope): string => `${s.workspace}/${s.slug}`;

function originHost(origin: string | null | undefined): string {
  if (!origin) return 'unregistered';
  try {
    return new URL(origin).host;
  } catch {
    return origin;
  }
}

/**
 * Names repositories for one list: the slug, plus the forge's host when another listed repository has the same
 * coordinates (two self-hosted forges can each hold `group/app`), or the whole origin when the hosts match too (they
 * differ by scheme or port). The collisions are counted once per list, so naming a row is a lookup.
 */
export function repositoryNamer(listed: readonly DashboardScope[]): (scope: DashboardScope) => string {
  const byCoordinates = new Map<string, number>();
  const byHost = new Map<string, number>();
  for (const s of listed) {
    byCoordinates.set(coordinates(s), (byCoordinates.get(coordinates(s)) ?? 0) + 1);
    const host = `${coordinates(s)} ${originHost(s.forgeOrigin)}`;
    byHost.set(host, (byHost.get(host) ?? 0) + 1);
  }
  return scope => {
    if ((byCoordinates.get(coordinates(scope)) ?? 0) < 2) return scope.slug;
    const host = originHost(scope.forgeOrigin);
    const hostTwins = byHost.get(`${coordinates(scope)} ${host}`) ?? 0;
    return `${scope.slug} · ${hostTwins > 1 ? scope.forgeOrigin ?? host : host}`;
  };
}

export async function fetchDashboard(period: DashboardPeriod, scope: DashboardScope | null): Promise<Dashboard> {
  const params = new URLSearchParams({ period });
  if (scope?.repositoryId) {
    params.set('repository', scope.repositoryId);
  } else if (scope) {
    params.set('provider', scope.providerType);
    params.set('workspace', scope.workspace);
    params.set('slug', scope.slug);
    if (scope.forgeOrigin) params.set('origin', scope.forgeOrigin);
  }
  const res = await apiFetch(`/api/dashboard?${params.toString()}`);
  if (!res.ok) return throwResponse(res, 'Failed to load the dashboard');
  return res.json();
}
