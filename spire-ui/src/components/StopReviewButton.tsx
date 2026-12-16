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

/** What the button and its dialog say: a review in progress is stopped, a failed one's scheduled restart cancelled. */
interface Wording {
  label: string;
  title: string;
  busy: string;
  effect: string;
}

const STOP: Wording = {
  label: 'Stop review',
  title: 'Stop this review?',
  busy: 'Stopping…',
  effect:
    'now: its runs are cancelled and nothing more is posted for this round. A re-run starts it again while the pull request is open.',
};

const CANCEL_RESTART: Wording = {
  label: 'Cancel restart',
  title: 'Cancel the automatic restart?',
  busy: 'Cancelling…',
  effect: 'stays failed and does not start again by itself. A re-run starts it while the pull request is open.',
};

function wordingFor(review: ReviewDetail): Wording | null {
  if (IN_PROGRESS.has(review.status)) return STOP;
  return review.status === 'failed' && review.restart?.state === 'scheduled' ? CANCEL_RESTART : null;
}

/**
 * Stop review (spired.dev #468): the way out of a review stuck in progress, a merged pull request's included. Admin
 * only; the caller decides that. It confirms in the page first, as Archive does.
 */
export default function StopReviewButton({ review, onChanged }: Props) {
  const [confirming, setConfirming] = useState(false);
  const wording = wordingFor(review);
  if (!wording) return null;

  const stop = async () => {
    await stopReview(review.workspace, review.slug, review.pr);
    onChanged();
  };

  return (
    <>
      <Tooltip label={wording.label}>
        <button className="icon-btn" aria-label={wording.label} onClick={() => setConfirming(true)}>
          <CircleStop size={16} />
        </button>
      </Tooltip>
      {confirming && (
        <ConfirmDialog
          title={wording.title}
          message={
            <p>
              {wording === STOP ? 'Stops the review of' : 'The review of'}{' '}
              <span className="mono">
                {review.repo}#{review.pr}
              </span>{' '}
              {wording.effect}
            </p>
          }
          confirmLabel={wording.label}
          busyLabel={wording.busy}
          danger
          onConfirm={stop}
          onClose={() => setConfirming(false)}
        />
      )}
    </>
  );
}
