import { useQuery } from '@tanstack/react-query';
import { getRuns, runsForReviewKey, type RunListEntry } from '../api';
import { isReviewRoundKind } from '../components/Runs';

/** The kinds `isReviewRoundKind` accepts. The server picks them, so any number of replies cannot push the run out of the page. */
const ROUND_KINDS = 'REVIEW,RECONCILE';

/**
 * The run of a review's current round on a harness, or undefined for a review with none. A change notice naming the review
 * re-reads this (`useReviewChanges`): a run's progress changes its review.
 */
export function useReviewRoundRun(reviewId: string): RunListEntry | undefined {
  const read = useQuery({ queryKey: runsForReviewKey(reviewId), queryFn: () => getRuns({ reviewId, kind: ROUND_KINDS, limit: 1 }) });
  // The server lists a review's runs newest first, so the first review-round run is the current round's. The kind is
  // checked again here: a fix run of the same review is never the review's own run. An answer that is not a list is no run: a link and a card beside the
  // review must never take its page down with them.
  const items = read.data?.items;
  return Array.isArray(items) ? items.find(candidate => isReviewRoundKind(candidate.kind)) : undefined;
}
