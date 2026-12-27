// The OBJECT payloads App.routes.test.tsx answers its screens' reads with; the list fallback must not answer them.
import type { BuildStoreSetting } from '../buildStoreApi';

/** The build storage of a new installation. Typed, so a change of its shape is a type error here. */
export const buildStoreOnDisk: BuildStoreSetting = {
  kind: 'DISK', endpoint: null, region: null, bucket: null, path: null, pathStyle: null, accessKeyEnd: null,
  secretSet: false, revision: 1, earlier: [],
};

/** The forge API usage read: an OBJECT too. The dashboard draws its accounts and its request types. */
export const emptyForgeApiUsage = { asOf: '1970-01-01T00:00:00Z', period: '24h', accounts: [], requestTypes: [] };

/** The usage read: an OBJECT, so the list fallback must not answer it. */
export const emptyUsage = {
  asOf: '1970-01-01T00:00:00Z',
  caps: { windowMinutes: 1, ledgerReadable: true, calls: { used: 0, cap: null }, spendMillicents: { used: 0, cap: null }, returnsNotBefore: null },
  spend: { api: { millicents: 0, calls: 0, unknownCostCalls: 0 }, seats: { calls: 0 } },
  seats: [],
};

export const emptyMemory = { preferences: [], thresholds: { minEvidence: 10, minDismissedPercent: 70 } };

/** No catalog loaded yet: the state of a new database with remote loading off. */
export const emptyCatalog = {
  url: null,
  source: null,
  sha256: null,
  loadedAt: null,
  lastCheckedAt: null,
  lastSuccessAt: null,
  lastError: null,
  lastChange: null,
  rows: [],
};

const noTotals = { reviews: 0, rounds: 0, tokens: 0, apiMillicents: 0, listMillicents: 0, seatCalls: 0, apiCalls: 0, unpricedApiCalls: 0, unlistedSeatCalls: 0 };

/** The dashboard read with nothing in the period: an OBJECT, so the list fallback must not answer it. */
export const emptyDashboard = {
  asOf: '1970-01-01T00:00:00Z',
  period: { name: '30d', from: '1970-01-01T00:00:00Z', to: '1970-01-31T00:00:00Z', bucket: 'DAY' },
  scope: null,
  repositories: [],
  totals: noTotals,
  previous: noTotals,
  tokens: [],
  models: [],
  kinds: [],
  credentials: [],
  calendar: { from: '1970-01-01', to: '1970-01-31', days: [] },
  roundsPerReview: [],
  authors: [],
  severities: [],
  files: [],
  pullRequests: [],
};

/**
 * What the dashboard at `/` reads, by URL: three OBJECTS. One function for every app-level test, so a read the
 * dashboard gains is added here once and no test hands it the list fallback (which unmounts the whole tree).
 */
export function dashboardPayload(url: string): unknown {
  if (/\/api\/usage$/.test(url)) return emptyUsage;
  if (url.startsWith('/api/usage/forge-api?')) return emptyForgeApiUsage;
  if (url.startsWith('/api/dashboard?')) return emptyDashboard;
  return undefined;
}
