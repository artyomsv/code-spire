import { formatExactCost } from '../../money';
import type { LimitNumbers, LimitRaisePreview, LimitUse } from './raiseLimitsApi';
import { LIMITS } from './workJourney';

export type Limit = keyof LimitNumbers;

export const LIMIT_ROWS: readonly Limit[] = ['gateTtlSeconds', 'maxRunsPerItem', 'maxRepairsPerItem', 'maxStepsPerPlan', 'maxWallClockSeconds', 'maxCostMillicents', 'maxCallsPerItem'];
export const MAX_EXTRA_RUNS = 50;
const SUGGESTED_BUILDS = 5;
/** An approval lifetime is not used up, so it has no count. */
const USED: Partial<Record<Limit, keyof LimitUse>> = {
  maxRunsPerItem: 'runs', maxRepairsPerItem: 'repairs', maxStepsPerPlan: 'steps', maxWallClockSeconds: 'wallSeconds', maxCostMillicents: 'costMillicents', maxCallsPerItem: 'calls',
};

export function usedOf(preview: LimitRaisePreview, limit: Limit): number | null {
  const field = USED[limit];
  return field ? preview.used[field] : null;
}

/** One of the numbers as text. A cost keeps every millicent, because the admin confirms exactly this number. */
export function limitValue(limit: Limit, value: number): string {
  if (limit === 'maxCostMillicents') return formatExactCost(value);
  return limit === 'gateTtlSeconds' || limit === 'maxWallClockSeconds' ? `${value} seconds` : String(value);
}

/** The numbers that a raise changed, for the history: "repairs per item 15 to 20". */
export function limitChanges(from: LimitNumbers, to: LimitNumbers): string {
  return LIMIT_ROWS.filter(limit => from[limit] !== to[limit])
    .map(limit => `${LIMITS[limit]} ${limitValue(limit, from[limit])} to ${limitValue(limit, to[limit])}`).join(', ');
}

/**
 * The numbers after the raise, as the server computes them: N more are N free ones. They are repairs when a repair comes
 * next, else builds of the plan, whose maximum of 0 stays 0.
 * The server sends and compares no number above the largest exact one of a browser, so the sum stops there too.
 */
export function numbersAfter(base: LimitNumbers, { used, repairs }: Pick<LimitRaisePreview, 'used' | 'repairs'>, builds: number): LimitNumbers {
  if (builds === 0) return base;
  const raised = (limit: number, spent: number) => Math.min(Number.MAX_SAFE_INTEGER, Math.max(limit, spent) + builds);
  if (repairs) return { ...base, maxRepairsPerItem: raised(base.maxRepairsPerItem, used.repairs) };
  return base.maxRunsPerItem === 0 ? base : { ...base, maxRunsPerItem: raised(base.maxRunsPerItem, used.runs) };
}

/**
 * The limits that would still hold the item. Builds of the plan and its steps count only where the server named them or such
 * a build comes next, and repairs only where a repair comes next; a maximum of 0 builds holds a repair too. A limit missed
 * here is refused by the server with its name.
 */
function stillReached(preview: LimitRaisePreview, after: LimitNumbers): Limit[] {
  return LIMIT_ROWS.filter(limit => {
    const used = usedOf(preview, limit);
    if (used === null || used < after[limit]) return false;
    if (limit === 'maxRepairsPerItem') return preview.repairs;
    if (limit !== 'maxRunsPerItem' && limit !== 'maxStepsPerPlan') return true;
    if (preview.repairs) return limit === 'maxRunsPerItem' && after.maxRunsPerItem === 0;
    return preview.limit === limit || preview.phase === 'build';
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
  /** More builds of the plan, or more repairs when a repair comes next. */
  builds: number;
  hasValidBuilds: boolean;
  after: LimitNumbers;
  blocked: Limit[];
  /** The builds of the plan that may still start. */
  freeBuilds: number;
}

/** Whether more builds, or more repairs, free the limit reached. They cannot free another limit, nor a maximum of 0 builds. */
function canGrant({ limit, now }: LimitRaisePreview): boolean {
  return (limit === 'maxRunsPerItem' || limit === 'maxRepairsPerItem') && now.maxRunsPerItem > 0;
}

/** The steps that still need a build of the plan; a repair is no step. */
export const stepsLeftOf = (preview: LimitRaisePreview) => preview.repairs ? 0 : preview.stepsLeft;

function suggestedBuilds(preview: LimitRaisePreview): number {
  return canGrant(preview) ? Math.min(MAX_EXTRA_RUNS, Math.max(SUGGESTED_BUILDS, stepsLeftOf(preview))) : 0;
}

export function raiseDecision(preview: LimitRaisePreview, choice: RaiseChoice): RaiseDecision {
  const isFree = preview.limit === null;
  const canAdopt = LIMIT_ROWS.some(limit => preview.adopted[limit] !== preview.now[limit]);
  // Where more builds cannot help, the profile's numbers are the way on.
  const isAdopted = isFree || canAdopt && (choice.adoptChoice ?? !canGrant(preview));
  const buildsText = choice.typedBuilds ?? String(suggestedBuilds(preview));
  const builds = Number(buildsText);
  const hasValidBuilds = buildsText.trim() !== '' && Number.isInteger(builds) && builds >= 0 && builds <= MAX_EXTRA_RUNS;
  const after = numbersAfter(isAdopted ? preview.adopted : preview.now, preview, hasValidBuilds ? builds : 0);
  return {
    isFree, canAdopt, isAdopted, buildsText, builds, hasValidBuilds, after,
    blocked: stillReached(preview, after),
    freeBuilds: Math.max(0, after.maxRunsPerItem - preview.used.runs),
  };
}
