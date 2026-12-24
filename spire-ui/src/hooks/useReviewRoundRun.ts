import { useQuery } from '@tanstack/react-query';
import { getRuns, runsForReviewKey, type RunListEntry } from '../api';
import { isReviewRoundKind } from '../components/Runs';

/**
 * The run of a review's current round on a harness, or undefined for a review with none. A change notice naming the review
 * re-reads this (`useReviewChanges`): a run's progress changes its review.
 */
export function useReviewRoundRun(reviewId: string): RunListEntry | undefined {
  const read = useQuery({ queryKey: runsForReviewKey(reviewId), queryFn: () => getRuns({ reviewId, limit: 20 }) });
  // The server lists a review's runs newest first, so the first review-round run is the current round's. A fix run of
  // the same review is not the review's own run. An answer that is not a list is no run: a link and a card beside the
  // review must never take its page down with them.
  const items = read.data?.items;
  return Array.isArray(items) ? items.find(candidate => isReviewRoundKind(candidate.kind)) : undefined;
}
