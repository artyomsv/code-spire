import { LIMITS, landNote } from './workJourney';
import { roundReason, workReason } from './workReasons';
import type { ReviewFixTarget, ReviewFixView } from './workPreparationApi';

const STATE_WORDS: Record<ReviewFixView['state'], string> = { fixing: 'fixing', done: 'pushed and reviewed again', handed: 'handed to you',
  ended: 'ended with the item', ci_failed: 'CI failed on the push', conflicted: 'pushed, then the pull request conflicted again' };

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

/** How the round ended, in the words of its state. */
export const resultOf = (round: ReviewFixView) => round.superseded ? 'superseded by Recheck' : STATE_WORDS[round.state] ?? round.state;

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
