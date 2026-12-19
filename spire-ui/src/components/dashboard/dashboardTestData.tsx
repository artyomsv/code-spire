import { MemoryRouter } from 'react-router';
import { vi } from 'vitest';
import * as dashboardApi from '../../dashboardApi';
import type { Dashboard as DashboardView, DashboardTotals } from '../../dashboardApi';
import * as forgeApiUsageApi from '../../forgeApiUsageApi';
import type { ForgeApiUsage } from '../../forgeApiUsageApi';
import * as usageApi from '../../usageApi';
import type { UsageSeat, UsageView } from '../../usageApi';
import { renderWithQuery } from '../../test/queryWrapper';
import Dashboard from './Dashboard';

// Self-labelling fixtures (TEST-*, 1970 dates) shared by the dashboard's test files.

export const seat = (over: Partial<UsageSeat> = {}): UsageSeat => ({
  id: 'TEST-seat-1', label: 'TEST-seat-1', harness: 'codex', enabled: true, identified: true,
  restingUntil: null, rejectedAt: null, lastUsedAt: null, usage: null, ...over,
});

export const usage = (over: Partial<UsageView> = {}): UsageView => ({
  asOf: '1970-01-01T00:00:00Z',
  caps: {
    windowMinutes: 1, ledgerReadable: true, calls: { used: 0, cap: 1 },
    spendMillicents: { used: 0, cap: 1 }, returnsNotBefore: null,
  },
  spend: { api: { millicents: 0, calls: 0, unknownCostCalls: 0 }, seats: { calls: 0 } },
  seats: [seat()],
  ...over,
});

export const totals = (over: Partial<DashboardTotals> = {}): DashboardTotals => ({
  reviews: 0, rounds: 0, tokens: 0, apiMillicents: 0, listMillicents: 0, seatCalls: 0, apiCalls: 0, unpricedApiCalls: 0,
  unlistedSeatCalls: 0, ...over,
});

export const REPO = { repositoryId: null, providerType: 'github', workspace: 'TEST-WS', slug: 'TEST-REPO' };
export const PRICED = { apiMillicents: 0, listMillicents: 0, unpriced: 0, unlisted: 0 };

export const view = (over: Partial<DashboardView> = {}): DashboardView => ({
  asOf: '1970-01-01T00:00:00Z',
  period: { name: '30d', from: '1970-01-01T00:00:00Z', to: '1970-01-31T00:00:00Z', bucket: 'DAY' },
  scope: null,
  repositories: [{ ...REPO, ...PRICED, reviews: 1, rounds: 2, tokens: 1 }],
  totals: totals({ reviews: 1, rounds: 2, tokens: 1 }),
  previous: totals(),
  tokens: [{ at: '1970-01-01T00:00:00Z', tokenType: 'INPUT', tokens: 1 }],
  models: [{ ...PRICED, model: 'TEST-MODEL', calls: 1, tokens: 1 }],
  kinds: [{ kind: 'REVIEW', tokenType: 'INPUT', tokens: 1 }],
  credentials: [{ ...PRICED, ref: 'TEST-ref-1', label: 'TEST-seat-1', retired: false, kind: 'seat', calls: 1, tokens: 1,
    listMillicents: 1 }],
  calendar: { from: '1970-01-01', to: '1970-01-31', days: [{ day: '1970-01-01', rounds: 2 }] },
  roundsPerReview: [2],
  authors: [{ key: 'github:TEST-1', author: 'TEST-author', pullRequests: 1, rounds: 2 }],
  severities: [{ severity: 'BLOCKER', raised: 1, resolved: 1, dismissed: 0, superseded: 0, suppressed: 0, unposted: 0,
    open: 0 }],
  files: [{ ...REPO, path: 'TEST/a.ts', blockerOrMajor: 1, minor: 0, infoOrNit: 0 }],
  pullRequests: [],
  ...over,
});

export const serveUsage = (value: UsageView) => vi.spyOn(usageApi, 'fetchUsage').mockResolvedValue(value);

export const forgeRequests = (over: Partial<ForgeApiUsage> = {}): ForgeApiUsage => ({
  asOf: '1970-01-01T00:00:00Z', period: '30d', accounts: [], requestTypes: [], ...over,
});
export const serveForgeRequests = (value: ForgeApiUsage) =>
  vi.spyOn(forgeApiUsageApi, 'fetchForgeApiUsage').mockResolvedValue(value);
export const serveDashboard = (value: DashboardView) => vi.spyOn(dashboardApi, 'fetchDashboard').mockResolvedValue(value);

export function show(path = '/') {
  return renderWithQuery(<MemoryRouter initialEntries={[path]}><Dashboard /></MemoryRouter>);
}
