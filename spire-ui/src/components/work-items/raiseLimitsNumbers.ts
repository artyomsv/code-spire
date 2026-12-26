import { formatExactCost } from '../../money';
import type { LimitNumbers, LimitRaisePreview, LimitUse } from './raiseLimitsApi';
import { LIMITS } from './workJourney';

export type Limit = keyof LimitNumbers;

export const LIMIT_ROWS: readonly Limit[] = ['gateTtlSeconds', 'maxRunsPerItem', 'maxStepsPerPlan', 'maxWallClockSeconds', 'maxCostMillicents', 'maxCallsPerItem'];
export const MAX_EXTRA_RUNS = 50;
const SUGGESTED_BUILDS = 5;
/** An approval lifetime is not used up, so it has no count. */
const USED: Partial<Record<Limit, keyof LimitUse>> = {
  maxRunsPerItem: 'runs', maxStepsPerPlan: 'steps', maxWallClockSeconds: 'wallSeconds', maxCostMillicents: 'costMillicents', maxCallsPerItem: 'calls',
};

export function usedOf(preview: LimitRaisePreview, limit: Limit): number | null {
  const field = USED[limit];
  return field ? preview.used[field] : null;
}

/** One of the six numbers as text. A cost keeps every millicent, because the admin confirms exactly this number. */
export function limitValue(limit: Limit, value: number): string {
  if (limit === 'maxCostMillicents') return formatExactCost(value);
  return limit === 'gateTtlSeconds' || limit === 'maxWallClockSeconds' ? `${value} seconds` : String(value);
}

/** The numbers that a raise changed, for the history: "runs per item 15 to 20". */
export function limitChanges(from: LimitNumbers, to: LimitNumbers): string {
  return LIMIT_ROWS.filter(limit => from[limit] !== to[limit])
    .map(limit => `${LIMITS[limit]} ${limitValue(limit, from[limit])} to ${limitValue(limit, to[limit])}`).join(', ');
}

/**
 * The numbers after the raise, as the server computes them: N more builds are N free builds, and a maximum of 0 stays 0.
 * The server sends and compares no number above the largest exact one of a browser, so the sum stops there too.
 */
export function numbersAfter(base: LimitNumbers, usedRuns: number, builds: number): LimitNumbers {
  if (builds === 0 || base.maxRunsPerItem === 0) return base;
  return { ...base, maxRunsPerItem: Math.min(Number.MAX_SAFE_INTEGER, Math.max(base.maxRunsPerItem, usedRuns) + builds) };
}

/**
 * The limits that would still hold the item. Runs and steps count only where the server named them or a build comes
 * next; a limit missed here is refused by the server with its name.
 */
function stillReached(preview: LimitRaisePreview, after: LimitNumbers): Limit[] {
  return LIMIT_ROWS.filter(limit => {
    const used = usedOf(preview, limit);
    if (used === null || used < after[limit]) return false;
    if (limit === 'maxStepsPerPlan') return preview.limit === limit;
    return limit !== 'maxRunsPerItem' || preview.limit === limit || preview.phase === 'build';
  });
}

/** What the admin chose in the form; null while a field still shows its suggestion. */
export interface RaiseChoice { adoptChoice: boolean | null; typedBuilds: string | null }

/** What the raise would do with that choice. */
export interface RaiseDecision {
  /** The limits already allow the item to go on. */
  isFree: boolean;
  /** The profile and the ceiling would change a number. */
  canAdopt: boolean;
  isAdopted: boolean;
  buildsText: string;
  builds: number;
  hasValidBuilds: boolean;
  after: LimitNumbers;
  blocked: Limit[];
  freeBuilds: number;
}

function suggestedBuilds(preview: LimitRaisePreview): number {
  return preview.limit === 'maxRunsPerItem' ? Math.min(MAX_EXTRA_RUNS, Math.max(SUGGESTED_BUILDS, preview.stepsLeft)) : 0;
}

export function raiseDecision(preview: LimitRaisePreview, choice: RaiseChoice): RaiseDecision {
  const isFree = preview.limit === null;
  const canAdopt = LIMIT_ROWS.some(limit => preview.adopted[limit] !== preview.now[limit]);
  // More builds cannot free any other limit, so there the profile's numbers are the way on.
  const isAdopted = isFree || canAdopt && (choice.adoptChoice ?? preview.limit !== 'maxRunsPerItem');
  const buildsText = choice.typedBuilds ?? String(suggestedBuilds(preview));
  const builds = Number(buildsText);
  const hasValidBuilds = buildsText.trim() !== '' && Number.isInteger(builds) && builds >= 0 && builds <= MAX_EXTRA_RUNS;
  const after = numbersAfter(isAdopted ? preview.adopted : preview.now, preview.used.runs, hasValidBuilds ? builds : 0);
  return {
    isFree, canAdopt, isAdopted, buildsText, builds, hasValidBuilds, after,
    blocked: stillReached(preview, after),
    freeBuilds: Math.max(0, after.maxRunsPerItem - preview.used.runs),
  };
}
