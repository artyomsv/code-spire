import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { Bot } from 'lucide-react';
import { getRuns, runsForReviewKey } from '../api';
import { isReviewRoundKind, runKindLabel, runStatusLabel, runStatusPill, shortRunId } from './Runs';

interface Props {
  reviewId: string;
}

/**
 * The run reviewing this pull request on a harness (harness reviews, steps 5 and 6), so its transcript is one click
 * away: the current round's run, a first review or a re-review. An API review has no such run, and shows nothing.
 */
export default function HarnessRunLink({ reviewId }: Props) {
  // A change notice naming the review re-reads this (`useReviewChanges`): a run's progress changes its review.
  const read = useQuery({ queryKey: runsForReviewKey(reviewId), queryFn: () => getRuns({ reviewId, limit: 20 }) });
  // The server lists a review's runs newest first, so the first review-round run is the current round's. A fix run of
  // the same review is not the review's own run. An answer that is not a list shows nothing: this link must never take
  // the review page down with it.
  const items = read.data?.items;
  const runs = Array.isArray(items) ? items : [];
  const run = runs.find(candidate => isReviewRoundKind(candidate.kind));
  if (!run) return null;
  return <p className="posted-as">
    <Bot size={12} aria-hidden="true" /> <span>{runKindLabel(run.kind)}</span>{' '}
    <Link to={`/runs/${encodeURIComponent(run.runId)}`} className="mono" title={run.runId}>{shortRunId(run.runId)}</Link>{' '}
    <span className={`pill ${runStatusPill(run.status)}`}>{runStatusLabel(run.status)}</span>
  </p>;
}
