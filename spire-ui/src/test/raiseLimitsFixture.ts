import type { WorkItemDetail } from '../api';
import type { LimitNumbers, LimitRaisePreview } from '../components/work-items/raiseLimitsApi';
import { item } from './decisionPanelFixture';

/** An item that stopped at review because its repairs are used up, and what the server answers about raising its limits. */
export const numbers: LimitNumbers = { gateTtlSeconds: 3600, maxRunsPerItem: 15, maxRepairsPerItem: 15, maxStepsPerPlan: 20, maxWallClockSeconds: 7200, maxCostMillicents: 2_000_000, maxCallsPerItem: 40 };
export const used = { runs: 15, repairs: 15, steps: 9, wallSeconds: 60, costMillicents: 100_000, calls: 4 };
export const preview = (overrides: Partial<LimitRaisePreview> = {}): LimitRaisePreview => ({ revision: 141, phase: 'review', limit: 'maxRepairsPerItem', repairs: true, extraRuns: 0, extraRepairs: 0, stepsLeft: 0,
  profiles: [{ name: 'TEST-large', version: 4 }], ceiling: { name: 'TEST-team', version: 2 }, admitted: { name: 'TEST-small', version: 3 },
  used, now: numbers, adopted: numbers, ...overrides });
/** The same for a plan that used all its builds. */
export const planPreview = (overrides: Partial<LimitRaisePreview> = {}): LimitRaisePreview => preview({ phase: 'build', limit: 'maxRunsPerItem', repairs: false,
  used: { ...used, repairs: 0 }, ...overrides });
export const stopped: WorkItemDetail = { ...item, gate: null, phase: 'review', workflowStatus: 'awaiting_input', reason: 'review_fix_item_limit_reached',
  limitStop: { limit: 'maxRepairsPerItem', buildKeptUntil: null } };
