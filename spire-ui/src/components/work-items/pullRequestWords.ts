import type { PillTone } from './SoftPill';
import type { StepItem } from './StepEvidence';
import type { PullRequestState } from './workItemDetailTypes';
import { closureDeliveries } from './externalClosure';
import { deliveredPullRequest } from './workReviewApi';

/** The server names no more failed checks than this, so with this many there may be more. */
const MOST_FAILED = 20;

export interface Standing {
  label: 'Open' | 'Draft' | 'Merged' | 'Closed';
  tone: PillTone;
  /** The forge can still change it, so its conflict, its checks and the time of the read matter. */
  isOpen: boolean;
}

const MERGED: Standing = { label: 'Merged', tone: 'iris', isOpen: false };
const CLOSED: Standing = { label: 'Closed', tone: 'crit', isOpen: false };

/**
 * How the pull request stands. What the item recorded wins: after a merge or a close the server reads it no more, so its last
 * read can still say open. Null when nothing says it; the draft state of the first delivery is never used.
 */
export function standingOf(item: StepItem): Standing | null {
  const pull = deliveredPullRequest(item);
  const outcome = closureDeliveries(item).find(d => d.number === pull?.number && d.url === pull.url);
  if (outcome) return outcome.merged ? MERGED : CLOSED;
  const read = item.pullRequestState;
  const landing = item.progress?.execution?.landing;
  if (read?.merged || (landing && landing.pullRequest.number === pull?.number)) return MERGED;
  // The event and not the reason: a stop keeps its own reason when the close is found later.
  const isClosed = item.events.some(event => event.type === 'PULL_REQUEST_CLOSED' && event.generation === item.generation);
  if (isClosed || read?.state === 'closed') return CLOSED;
  if (!read) return null;
  return read.draft ? { label: 'Draft', tone: 'muted', isOpen: true } : { label: 'Open', tone: 'good', isOpen: true };
}

type Checks = NonNullable<PullRequestState['checks']>;

export interface CheckPart {
  kind: 'passed' | 'inconclusive' | 'failed' | 'running';
  count: number;
}

/** The checks of the head, in parts that add up to the total. Null when the parts are not known: not all were read, or more failed than the server names. */
export function checkParts({ state, done, total, failed, inconclusive }: Checks): CheckPart[] | null {
  if (state === 'INCOMPLETE' || failed >= MOST_FAILED || total === 0) return null;
  const parts: CheckPart[] = [{ kind: 'passed', count: done - failed - inconclusive }, { kind: 'inconclusive', count: inconclusive },
    { kind: 'failed', count: failed }, { kind: 'running', count: total - done }];
  return parts.filter(({ count }) => count > 0);
}

/** The checks in a few words, for a pill: what failed, else what passed. */
export function shortChecks(checks: Checks): { label: string; tone: PillTone } {
  const { state, done, total, failed, inconclusive } = checks;
  if (state === 'INCOMPLETE' || failed >= MOST_FAILED || total === 0) return { label: checksWords(checks), tone: failed > 0 ? 'crit' : 'muted' };
  if (failed > 0) return { label: `${failed} of ${total} checks failed`, tone: 'crit' };
  return { label: `${done - inconclusive} of ${total} checks passed`, tone: done < total ? 'iris' : state === 'PASSED' && done > inconclusive ? 'good' : 'muted' };
}

/** The checks of the head in numbers that add up to the total. */
export function checksWords({ state, done, total, failed, inconclusive }: Checks): string {
  if (state === 'INCOMPLETE') return `Not all checks could be read${failed > 0 ? `, ${failed} or more failed` : ''}`;
  if (failed >= MOST_FAILED) return `${failed} or more of ${total} checks failed`;
  const running = total - done;
  const rest = [[failed, 'failed'], [inconclusive, 'inconclusive'], [running, 'running']].filter(([count]) => count !== 0).map(([count, word]) => `${count} ${word}`);
  if (total === 0) return 'No checks';
  return [`${done - failed - inconclusive} of ${total} checks passed`, ...rest].join(', ');
}
