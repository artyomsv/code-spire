import type { WorkItemDetail } from '../../api';
import type { PullRequestState } from './workItemDetailTypes';
import { deliveredPullRequest } from './workReviewApi';

/** The server names no more failed checks than this, so with this many there may be more. */
const MOST_FAILED = 20;
const OLD_AFTER_MS = 10 * 60_000;

export interface Standing {
  label: string;
  pill: string;
  /** The forge can still change it, so its conflict, its checks and the time of the read matter. */
  isOpen: boolean;
}

const MERGED: Standing = { label: 'Merged', pill: 'completed', isOpen: false };
const CLOSED: Standing = { label: 'Closed', pill: 'superseded', isOpen: false };

/**
 * How the pull request stands. What the item recorded wins: after a merge or a close the server reads it no more, so its last
 * read can still say open. Null when nothing says it; the draft state of the first delivery is never used.
 */
export function standingOf(item: Pick<WorkItemDetail, 'generation' | 'progress' | 'pullRequest' | 'pullRequestState' | 'reason'>): Standing | null {
  const read = item.pullRequestState;
  const landing = item.progress?.execution?.landing;
  if (read?.merged || (landing && landing.pullRequest.number === deliveredPullRequest(item)?.number)) return MERGED;
  if (item.reason === 'pr_closed_by_human' || read?.state === 'closed') return CLOSED;
  if (!read) return null;
  if (read.draft === null) return { label: 'Open', pill: 'observed', isOpen: true };
  return read.draft ? { label: 'Draft', pill: 'cancelled', isOpen: true } : { label: 'Ready for review', pill: 'observed', isOpen: true };
}

/** The checks of the head in numbers that add up to the total. */
export function checksWords({ state, done, total, failed, inconclusive }: NonNullable<PullRequestState['checks']>): string {
  if (state === 'INCOMPLETE') return `Not all checks could be read${failed > 0 ? `, ${failed} or more failed` : ''}`;
  if (failed >= MOST_FAILED) return `${failed} or more of ${total} checks failed`;
  const running = total - done;
  const rest = [[failed, 'failed'], [inconclusive, 'skipped'], [running, 'running']].filter(([count]) => count !== 0).map(([count, word]) => `${count} ${word}`);
  if (total === 0) return 'No checks';
  return [`${done - failed - inconclusive} of ${total} checks passed`, ...rest].join(', ');
}

/** Whether a read is so old that the pull request may have changed since. */
export const isOldRead = (readAt: string, now: number) => now - Date.parse(readAt) > OLD_AFTER_MS;
