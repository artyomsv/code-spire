import { useQuery } from '@tanstack/react-query';
import type { WorkItemDetail } from '../../api';
import { deliveredPullRequest, workItemReview } from './workReviewApi';
import { workKeys } from './workQueries';

export type ReviewedItem = Pick<WorkItemDetail, 'id' | 'generation' | 'progress' | 'pullRequest'>;

/** The newest review of the item's pull request, one read for every place that shows it. Without a pull request it asks nothing. */
export function useItemReview(item: ReviewedItem, { isEnabled = true }: { isEnabled?: boolean } = {}) {
  const pullRequest = deliveredPullRequest(item);
  const read = useQuery({ queryKey: workKeys.reviewOf(item.id, item.generation, pullRequest?.number ?? null),
    queryFn: () => workItemReview(item.id), enabled: isEnabled && pullRequest !== null });
  const review = read.data?.review ?? null;
  // The server reads the item again, so it can already answer for a pull request this page does not show yet.
  return { pullRequest, read, review, own: review?.pr === pullRequest?.number ? review : null };
}
