import { Link } from 'react-router';
import { Bot } from 'lucide-react';
import { useReviewRoundRun } from '../hooks/useReviewRoundRun';
import { runKindLabel, runStatusLabel, runStatusPill, shortRunId } from './Runs';

interface Props {
  reviewId: string;
}

/**
 * The run reviewing this pull request on a harness (harness reviews, steps 5 and 6), so its transcript is one click
 * away: the current round's run, a first review or a re-review. An API review has no such run, and shows nothing.
 */
export default function HarnessRunLink({ reviewId }: Props) {
  const run = useReviewRoundRun(reviewId);
  if (!run) return null;
  return <p className="posted-as">
    <Bot size={12} aria-hidden="true" /> <span>{runKindLabel(run.kind)}</span>{' '}
    <Link to={`/runs/${encodeURIComponent(run.runId)}`} className="mono" title={run.runId}>{shortRunId(run.runId)}</Link>{' '}
    <span className={`pill ${runStatusPill(run.status)}`}>{runStatusLabel(run.status)}</span>
  </p>;
}
