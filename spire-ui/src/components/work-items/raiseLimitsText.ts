import type { LimitNumbers, LimitRaisePreview, LimitRef } from './raiseLimitsApi';
import { LIMIT_ROWS, limitChanges, limitValue, usedOf, type Limit } from './raiseLimitsNumbers';
import type { WorkItemRaise } from './workItemDetailTypes';
import { LIMITS } from './workJourney';

/** A limit is the lowest of these three, so the screen cannot say which one holds it. */
const HOLDERS = 'A profile, the ceiling or the limits at admission can hold';

export const NOTHING_TO_ADOPT = `The current profile and ceiling would not change the limits of this item. ${HOLDERS} a limit. `
  + 'Save a new version of each profile and ceiling that is too low, select it in the repository\'s Factory tab, then open this panel again.';

export const capital = (text: string) => text.charAt(0).toUpperCase() + text.slice(1);
export const stepCount = (count: number) => count === 1 ? '1 step' : `${count} steps`;
const named = (ref: LimitRef) => `${ref.name} v${ref.version}`;

const ZERO_BUILDS = 'limit for builds of the plan is 0, which stops every build, repairs too.';
const SINGULAR = new Set<Limit>(['maxWallClockSeconds', 'maxCostMillicents']);

/** Why `limit` still holds the item with the numbers `after` the raise, and what frees it. */
export function blockedText(limit: Limit, preview: LimitRaisePreview, after: LimitNumbers): string {
  const isZero = limit === 'maxRunsPerItem' && after.maxRunsPerItem === 0;
  const start = isZero ? `The ${ZERO_BUILDS}`
    : `${capital(LIMITS[limit])} ${SINGULAR.has(limit) ? 'is' : 'are'} ${limit === preview.limit ? '' : 'also '}used up.`;
  if (limit === 'maxRepairsPerItem') return `${start} Add more repairs.`;
  const spent = isZero ? 0 : usedOf(preview, limit) ?? 0;
  if (spent < preview.adopted[limit]) return `${start} Use the limits of the profile and the ceiling above.`;
  if (limit === 'maxRunsPerItem' && !isZero) return `${start} Add more builds.`;
  return `${start} ${HOLDERS} it. Raise it in each profile and ceiling that is too low first.`;
}

/** Where adopted numbers come from: every profile that gave one, and the ceiling. */
function limitSource(profiles: LimitRef[], ceiling: LimitRef | null): string {
  const names = profiles.map(named);
  if (names.length > 1) {
    const all = `profiles ${names.slice(0, -1).join(', ')} and ${names[names.length - 1]}`;
    return `the lowest limits of ${all}${ceiling ? `, and of ceiling ${named(ceiling)}` : ''}`;
  }
  const sources = [...names.map(name => `profile ${name}`), ...(ceiling ? [`ceiling ${named(ceiling)}`] : [])];
  return `the limits of ${sources.join(' and ')}`;
}

export function adoptLabel({ profiles, ceiling, admitted }: LimitRaisePreview): string {
  const isSame = !admitted || profiles.length === 1 && named(profiles[0]) === named(admitted);
  return `Use ${limitSource(profiles, ceiling)}.${isSame ? '' : ` This item was admitted with ${named(admitted)}.`}`;
}

/** A recorded raise for the history: the changed numbers and, when they were adopted, where they came from. */
export function raisedText(raise: WorkItemRaise): string {
  const changes = limitChanges(raise.from, raise.to) || 'no number changed';
  const hasSource = raise.profiles.length > 0 || raise.ceiling !== null;
  return raise.adopted && hasSource ? `${changes}, with ${limitSource(raise.profiles, raise.ceiling)}` : changes;
}

export function raiseSubtitle(preview: LimitRaisePreview | undefined): string {
  const limit = LIMIT_ROWS.find(row => row === preview?.limit);
  const used = preview && limit ? usedOf(preview, limit) : null;
  if (!preview || !limit || used === null) return 'This item stopped at a limit.';
  if (limit === 'maxRunsPerItem' && preview.now.maxRunsPerItem === 0) return `This item stopped: the ${ZERO_BUILDS}`;
  return `This item stopped: ${LIMITS[limit]}, ${limitValue(limit, used)} of ${limitValue(limit, preview.now[limit])} used.`;
}

export function successText(phase: string): string {
  if (phase === 'review') return 'Limits raised. The review is read again, and a repair starts if it is still needed.';
  if (phase === 'land') return 'Limits raised. Land waits for your decision.';
  return 'Limits raised. The item goes on.';
}

export function keptUntil(instant: string): string {
  const at = new Date(instant);
  return `${at.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit', hour12: false })} on ${at.toLocaleDateString(undefined, { day: 'numeric', month: 'short' })}`;
}
