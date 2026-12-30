import { LIMITS, landNote } from './workJourney';
import { roundReason, workReason } from './workReasons';
import type { PillTone } from './SoftPill';
import type { DeliveredPush } from './workItemDetailTypes';
import type { ReviewFixTarget, ReviewFixView } from './workPreparationApi';

export interface RoundResult {
  label: string;
  tone: PillTone;
}

const RESULTS: Record<ReviewFixView['state'], RoundResult> = {
  fixing: { label: 'Fixing', tone: 'iris' },
  done: { label: 'Reviewed again', tone: 'good' },
  handed: { label: 'Handed to you', tone: 'warn' },
  ended: { label: 'Ended with the item', tone: 'muted' },
  ci_failed: { label: 'Pushed, CI failed', tone: 'crit' },
  conflicted: { label: 'Pushed, then conflicted', tone: 'warn' },
};

export const isConflict = (target: ReviewFixTarget) => target.key === 'conflict';

/** Why the round ended. A hand-off at a limit has the name of the limit as its note. */
function reasonOf(reason: string, note: string | null): string {
  return note && LIMITS[note] ? `${workReason(reason)} ${landNote(note)}` : roundReason(reason, note);
}

/** What the round counts: a round that repairs failed checks and a conflict in one run counts both. */
export function nounOf({ targetKind, targets }: ReviewFixView): string {
  if (targetKind === 'findings') return 'finding';
  if (targetKind === 'conflict') return 'conflict';
  return targets.some(isConflict) ? 'problem' : 'check';
}

export const plural = (count: number, noun: string) => `${count} ${noun}${count === 1 ? '' : 's'}`;

/** What a round had to fix, counted: "4 failed checks", "1 failed check, 1 conflict". Empty when it names no target. */
export function targetsOf({ targetKind, targets }: ReviewFixView): string {
  const conflicts = targets.filter(target => targetKind === 'conflict' || isConflict(target)).length;
  const others = targets.length - conflicts;
  return [others > 0 && plural(others, targetKind === 'findings' ? 'finding' : 'failed check'), conflicts > 0 && plural(conflicts, 'conflict')].filter(Boolean).join(', ');
}

/** The push of this round, by the item's history. The round itself names its commit only once it ended, and a handed one never does. */
export const pushOf = ({ id }: ReviewFixView, pushes: DeliveredPush[] | null | undefined): DeliveredPush | undefined => pushes?.find(push => push.request === id);

/** How the round ended. A round that pushed waits for the checks and the next review. */
export function resultOf(round: ReviewFixView, push?: DeliveredPush): RoundResult {
  if (round.superseded) return { label: 'Superseded by Recheck', tone: 'muted' };
  if (round.state === 'fixing' && round.outstanding?.length && (round.fixedHead || push || round.waitingHead)) return { label: 'Pushed', tone: 'iris' };
  if (round.state === 'fixing' && (round.fixedHead || push)) return { label: 'Pushed, waits for the review', tone: 'iris' };
  return RESULTS[round.state] ?? { label: round.state, tone: 'warn' };
}

/** The targets that the fixer left, by number; null when it left none. */
export function notFixed({ left, targets, targetKind }: ReviewFixView): string | null {
  if (left.length === 0) return null;
  const noun = targetKind === 'findings' ? 'findings' : targetKind === 'conflict' ? 'conflicts' : targets.some(isConflict) ? 'problems' : 'checks';
  return `${left.length} of ${targets.length} ${targets.length === 1 ? noun.slice(0, -1) : noun} not fixed: ${left.map(({ number }) => `T${number}`).join(', ')}`;
}

/** A Recheck also sets a round aside when nothing starts after it, so only a later round of the same commit replaced it. */
export const isReplaced = (round: ReviewFixView, later: ReviewFixView[]) => round.superseded === true && later.some(next => next.reviewedHead === round.reviewedHead);

function roundNote({ reason, note }: ReviewFixView): string | null {
  if (!note) return null;
  if (reason === 'review_fix_stopped' && (note === 'publication_failed' || !/^[a-z][a-z0-9_]*$/.test(note))) return null;
  if (reason !== 'review_fix_forge_refused' && reason !== 'review_fix_publication_failed') return note;
  switch (note) {
    case 'ACCESS': return 'Write access denied';
    case 'POLICY': return 'Branch policy';
    case 'INTERNAL': return 'Internal forge error';
    case 'NON_FAST_FORWARD': return 'Branch moved';
    case 'PUSH_TRANSPORT_FAILED': return 'Connection failed';
    case 'CHECKPOINT_MISSING': return 'The finished repair is no longer available';
    case 'GATE_REFUSED': return 'Publication gate refused';
    default: return null;
  }
}

/** Why the round ended, in words; null while nothing says so. */
export function whyEnded(round: ReviewFixView): string | null {
  if (round.reason === 'review_fix_stopped' && round.note === 'publication_failed') {
    return round.superseded ? 'The forge refused the repair push. Recheck confirmed the branch was still at the reviewed commit.'
      : 'Publication failed. Recheck and resume checks the run and branch before allowing a new repair within the item limits.';
  }
  return round.reason && reasonOf(round.reason, roundNote(round));
}

/** What the next review still held of what the round had to fix; null when nothing says so. */
export function remainingOf(round: ReviewFixView): string | null {
  if (round.state === 'ci_failed') return 'review skipped · remaining count unknown';
  if (round.stillOpen === null) return round.targetKind === 'checks' && round.state === 'done' ? 'remaining check count unknown' : null;
  return round.stillOpen === 0 ? 'every target resolved' : `${round.stillOpen} of ${round.targets.length} still open`;
}
