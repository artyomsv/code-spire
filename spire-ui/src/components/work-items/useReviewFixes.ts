import { useQuery } from '@tanstack/react-query';
import type { WorkItemDetail } from '../../api';
import { workReviewFixes } from './workPreparationApi';
import { workKeys } from './workQueries';

/** The milestones a review fix writes; an attempt without one has no round to show, so the page asks nothing. */
export const REVIEW_FIX_EVENTS = ['REVIEW_FIX_REQUESTED', 'REVIEW_FIX_HANDED'];

/** The repair rounds of this attempt, one read for the Build and the Review step; re-read on the item's change notice. */
export function useReviewFixes(item: Pick<WorkItemDetail, 'id' | 'generation' | 'events'>) {
  const hasRounds = item.events.some(event => REVIEW_FIX_EVENTS.includes(event.type) && event.generation === item.generation);
  const { data, error } = useQuery({ queryKey: workKeys.reviewFixesOf(item.id, item.generation), queryFn: () => workReviewFixes(item.id), enabled: hasRounds });
  // The server answers for the item's newest attempt, which this page may not have read yet.
  const isOther = data?.generation !== undefined && data.generation !== item.generation;
  return { hasRounds, data: hasRounds && !isOther ? data : undefined, error: hasRounds ? error : null };
}
