import { useState } from 'react';
import { CircleStop } from 'lucide-react';
import { stopReview, type ReviewDetail, type ReviewStatus } from '../api';
import ConfirmDialog from './ConfirmDialog';
import Tooltip from './Tooltip';

interface Props {
  review: ReviewDetail;
  /** Reload the detail after the stop; the live list then carries the cancelled status. */
  onChanged: () => void;
}

/**
 * The statuses a review is in progress in, so Stop is offered. The API decides from the aggregate, so a stale
 * page that offers Stop on a finished review gets the 409 reason in the dialog.
 */
const IN_PROGRESS: ReadonlySet<ReviewStatus> = new Set<ReviewStatus>(['reviewing', 'waiting_for_checks']);

/**
 * Stop review (spired.dev #468): the way out of a review stuck in progress, a merged pull request's included. Admin
 * only; the caller decides that. It confirms in the page first, as Archive does.
 */
export default function StopReviewButton({ review, onChanged }: Props) {
  const [confirming, setConfirming] = useState(false);
  if (!IN_PROGRESS.has(review.status)) return null;

  const stop = async () => {
    await stopReview(review.workspace, review.slug, review.pr);
    onChanged();
  };

  return (
    <>
      <Tooltip label="Stop review">
        <button className="icon-btn" aria-label="Stop review" onClick={() => setConfirming(true)}>
          <CircleStop size={16} />
        </button>
      </Tooltip>
      {confirming && (
        <ConfirmDialog
          title="Stop this review?"
          message={
            <p>
              Stops the review of{' '}
              <span className="mono">
                {review.repo}#{review.pr}
              </span>{' '}
              now: its runs are cancelled and nothing more is posted for this round. A re-run starts it again while the
              pull request is open.
            </p>
          }
          confirmLabel="Stop review"
          busyLabel="Stopping…"
          danger
          onConfirm={stop}
          onClose={() => setConfirming(false)}
        />
      )}
    </>
  );
}
