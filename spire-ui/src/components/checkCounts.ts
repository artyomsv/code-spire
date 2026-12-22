import type { ReviewStatus } from '../api';
import type { ReviewChecksState } from '../reviewListTypes';
import { outcomeOf } from '../render';

/** The server names at most this many failed checks (`PullRequestLander.MAX_FAILED_CHECKS`): at it, "or more". */
const FAILED_CAP = 20;

interface CheckedReview extends ReviewChecksState {
  status: ReviewStatus;
}

/** GitHub starts no checks on a pull request that conflicts with its base, so "waiting for checks" would be wrong. */
export const CONFLICT_WAIT = 'Pull request conflicts: checks cannot start';

/** The review waits, and the conflict is why. */
export function waitsOnConflict(r: CheckedReview): boolean {
  return r.status === 'waiting_for_checks' && r.waitsOnConflict === true;
}

interface CheckBadge {
  /** What the list shows beside the status icon: "4/9" passed while waiting, "2" failed when skipped. */
  text: string;
  /** The status with its numbers, in full. */
  words: string;
  /** The numbers alone, for a status that is not this one's words. */
  numbers: string;
}

/** The set the numbers count, as the list names it (V151); empty when the server did not say. */
const SCOPE_WORDS = { REQUIRED: 'Required checks', ALL: 'All checks' } as const;

/** The check numbers of a waiting or skipped review; null when they are not known, so nothing is guessed. */
export function checkBadge({ status, checks }: CheckedReview): CheckBadge | null {
  if (!checks || checks.total === 0) return null;
  const { done, failed, total } = checks;
  const set = checks.scope ? ` (${SCOPE_WORDS[checks.scope]})` : '';
  if (status === 'waiting_for_checks') {
    if (failed >= FAILED_CAP) return null; // more may have failed, so how many passed is not known
    const passed = done - failed;
    const failing = failed > 0 ? `, ${failed} failed` : '';
    const numbers = `${passed} of ${total} passed${failing}`;
    return { text: `${passed}/${total}`, words: `Waiting for checks${set}: ${numbers}`,
      numbers: `${checks.scope ? SCOPE_WORDS[checks.scope] : 'Checks'}: ${numbers}` };
  }
  if (status === 'skipped' && failed > 0) {
    const count = failed >= FAILED_CAP ? `${FAILED_CAP}+` : String(failed);
    const numbers = `${count} of ${total} checks failed`;
    return { text: count, words: `Skipped${set}: ${numbers}`, numbers };
  }
  return null;
}

/** What a list row's status says in words: the outcome, with the check numbers when there are any. */
export function statusWords(r: CheckedReview & { findings: number; blockerCount: number; degraded?: boolean }): string {
  const badge = checkBadge(r);
  if (waitsOnConflict(r)) return badge ? `${CONFLICT_WAIT}. ${badge.numbers}` : CONFLICT_WAIT;
  return badge?.words ?? outcomeOf(r.status, r.findings, r.blockerCount, r.degraded).label;
}
