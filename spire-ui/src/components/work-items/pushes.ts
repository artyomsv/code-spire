import { plural, targetsOf } from './roundWords';
import type { PillTone } from './SoftPill';
import type { DeliveredPush } from './workItemDetailTypes';
import type { ReviewFixView } from './workPreparationApi';

export interface Push {
  head: string;
  what: string;
  at: string;
  /** How it ended; null while nothing says it. */
  result: PushResult | null;
}

export interface PushResult {
  label: string;
  tone: PillTone;
}

const REVIEWED: PushResult = { label: 'Reviewed', tone: 'good' };
const CI_FAILED: PushResult = { label: 'CI failed', tone: 'crit' };
const CONFLICTED: PushResult = { label: 'Conflicted with its base', tone: 'warn' };
const BEHIND: PushResult = { label: 'Behind its base', tone: 'warn' };

const OF_STATE: Partial<Record<ReviewFixView['state'], PushResult>> = { done: REVIEWED, ci_failed: CI_FAILED, conflicted: CONFLICTED };
/** What a later round had to repair says how the push before it ended. */
const OF_TARGET: Record<ReviewFixView['targetKind'], PushResult> = { findings: REVIEWED, checks: CI_FAILED, conflict: CONFLICTED };
/** Why a land fix was needed says how the head before it ended. */
const OF_LAND_FIX: Record<string, PushResult> = { land_checks_failed: CI_FAILED, land_conflict: CONFLICTED, land_branch_behind: BEHIND };

/** `planSteps` is how many steps of the plan were built; 0 when that is not known. */
function whatOf(push: DeliveredPush, own: ReviewFixView | undefined, planSteps: number): string {
  if (push.kind === 'BUILD') return planSteps > 0 ? plural(planSteps, 'plan step') : 'Build';
  if (push.kind === 'LAND_FIX') return 'Land fix';
  return own ? [`Repair round ${own.round}`, targetsOf(own)].filter(Boolean).join(': ') : 'Repair';
}

/** The round that repaired this head: the one that still counts, else the newest that was set aside. */
function roundAfter(head: string, rounds: ReviewFixView[]): ReviewFixView | undefined {
  const ofHead = rounds.filter(round => round.reviewedHead === head);
  return ofHead.find(round => !round.superseded) ?? ofHead[ofHead.length - 1];
}

/** The pushes that the server names, with the number and the outcome that the repair rounds give them. */
export function pushesOf(delivered: DeliveredPush[], rounds: ReviewFixView[], planSteps = 0): Push[] {
  return delivered.map(push => {
    const own = push.request === null ? undefined : rounds.find(round => round.id === push.request);
    const next = roundAfter(push.head, rounds);
    return { head: push.head, what: whatOf(push, own, planSteps), at: push.at,
      result: (push.landFix && OF_LAND_FIX[push.landFix]) ||
        ((own && OF_STATE[own.state]) ?? (next && OF_TARGET[next.targetKind]) ?? null) };
  });
}
