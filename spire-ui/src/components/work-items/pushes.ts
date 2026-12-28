import type { DeliveredPush } from './workItemDetailTypes';
import type { ReviewFixView } from './workPreparationApi';

export interface Push {
  head: string;
  what: string;
  at: string;
  /** How it ended; null while nothing says it. */
  result: string | null;
}

const OF_STATE: Partial<Record<ReviewFixView['state'], string>> = { done: 'Reviewed', ci_failed: 'CI failed', conflicted: 'Conflicted with its base' };
/** What a later round had to repair says how the push before it ended. */
const OF_TARGET: Record<ReviewFixView['targetKind'], string> = { findings: 'Reviewed', checks: 'CI failed', conflict: 'Conflicted with its base' };
/** Why a land fix was needed says how the head before it ended. */
const OF_LAND_FIX: Record<string, string> = { land_checks_failed: 'CI failed', land_conflict: 'Conflicted with its base', land_branch_behind: 'Behind its base' };
const ROUND_WORDS: Record<ReviewFixView['targetKind'], string> = { findings: 'findings', checks: 'checks', conflict: 'conflict' };

function whatOf(push: DeliveredPush, own: ReviewFixView | undefined): string {
  if (push.kind === 'BUILD') return 'Build';
  if (push.kind === 'LAND_FIX') return 'Land fix';
  return own ? `Round ${own.round}: ${ROUND_WORDS[own.targetKind] ?? 'repair'}` : 'Repair';
}

/** The round that repaired this head: the one that still counts, else the newest that was set aside. */
function roundAfter(head: string, rounds: ReviewFixView[]): ReviewFixView | undefined {
  const ofHead = rounds.filter(round => round.reviewedHead === head);
  return ofHead.find(round => !round.superseded) ?? ofHead[ofHead.length - 1];
}

/** The pushes that the server names, with the number and the outcome that the repair rounds give them. */
export function pushesOf(delivered: DeliveredPush[], rounds: ReviewFixView[]): Push[] {
  return delivered.map(push => {
    const own = push.request === null ? undefined : rounds.find(round => round.id === push.request);
    const next = roundAfter(push.head, rounds);
    return { head: push.head, what: whatOf(push, own), at: push.at,
      result: (push.landFix && OF_LAND_FIX[push.landFix]) ||
        ((own && OF_STATE[own.state]) ?? (next && OF_TARGET[next.targetKind]) ?? null) };
  });
}
