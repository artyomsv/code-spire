// The OBJECT payloads App.routes.test.tsx answers its screens' reads with; the list fallback must not answer them.

/** The usage read: an OBJECT, so the list fallback must not answer it. */
export const emptyUsage = {
  asOf: '1970-01-01T00:00:00Z',
  caps: { windowMinutes: 1, ledgerReadable: true, calls: { used: 0, cap: null }, spendMillicents: { used: 0, cap: null }, returnsNotBefore: null },
  spend: { api: { millicents: 0, calls: 0, unknownCostCalls: 0 }, seats: { calls: 0 } },
  seats: [],
};

/** Nothing measured yet: zeroes for counts, null for every rate — the state a new deployment is in. */
export const emptyLens = {
  linked: true,
  identities: [],
  totals: {
    findings: 0,
    judged: 0,
    dismissed: 0,
    resolved: 0,
    dismissalRate: null,
    medianRoundsToResolve: null,
    reviews: 0,
    suppressed: 0,
  },
  breakdown: [],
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
