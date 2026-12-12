import { useState } from 'react';
import { RotateCcw } from 'lucide-react';
import type { ReviewDetail } from '../api';
import { rerunFullReview } from '../reviewRerunFullApi';
import ConfirmDialog from './ConfirmDialog';
import Tooltip from './Tooltip';

interface Props {
  review: ReviewDetail;
  /** Reload the detail after the re-run starts; live updates follow. */
  onChanged: () => void;
}

/** The tooltip, word for word: what the operator gets from the button. */
export const RERUN_FULL_TOOLTIP = 'Review the whole pull request again as round 1. Open and declined findings are kept.';

/**
 * Re-run as full review (round-aware re-review slice 4): the round count starts again, so the run reviews the whole
 * pull request with a model call, and the round limit's hold is lifted. Admin only and offered where Re-run is; the
 * caller decides both. It confirms first, as Re-run does, because it spends a model call.
 */
export default function RerunFullReviewButton({ review, onChanged }: Props) {
  const [confirming, setConfirming] = useState(false);

  const rerun = async () => {
    await rerunFullReview(review.workspace, review.slug, review.pr);
    onChanged();
  };

  return (
    <>
      <Tooltip label={RERUN_FULL_TOOLTIP}>
        <button className="icon-btn" aria-label="Re-run as full review" onClick={() => setConfirming(true)}>
          <RotateCcw size={16} />
        </button>
      </Tooltip>
      {confirming && (
        <ConfirmDialog
          title="Re-run as full review?"
          message={
            <>
              <p>
                Reviews the whole of{' '}
                <span className="mono">
                  {review.repo}#{review.pr}
                </span>{' '}
                again as round 1, with a model call. The round count and the round limit start again.
              </p>
              <p>Open and declined findings are kept. Previously posted comments are not removed.</p>
            </>
          }
          confirmLabel="Re-run as full review"
          busyLabel="Starting…"
          onConfirm={rerun}
          onClose={() => setConfirming(false)}
        />
      )}
    </>
  );
}
