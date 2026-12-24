import { useQuery } from '@tanstack/react-query';
import { getRun, type ReviewDetail } from '../api';
import { runKey } from '../hooks/useRunDetail';
import { useReviewRoundRun } from '../hooks/useReviewRoundRun';
import RunCard from './RunCard';
import RunFailureBody from './RunFailureBody';

/**
 * Why the run of a failed or refused harness review failed, in the words of the run page. Nothing for any other review, for
 * a run of another commit, or when the run cannot be read: the review's own explanation is on the page either way.
 */
export default function ReviewRunFailure({ review }: { review: ReviewDetail }) {
  const newest = useReviewRoundRun(review.id);
  const isUnfinished = review.status === 'failed' || review.status === 'refused';
  const runId = isUnfinished && newest?.status === 'failed' ? newest.runId : null;
  const read = useQuery({ queryKey: runKey(runId ?? ''), queryFn: () => getRun(runId ?? ''), enabled: runId !== null });
  const run = runId ? read.data : null;
  if (!run?.failure || !run.baseCommit.startsWith(review.sha)) return null;
  return <div className="review-run-failure"><RunCard title="Why the run failed"><RunFailureBody run={run} /></RunCard></div>;
}
