import { useState } from 'react';
import { useMutation } from '@tanstack/react-query';
import { Archive, ArchiveRestore, ExternalLink, RotateCw } from 'lucide-react';
import { archiveReview, rerunReview, retryPosting, unarchiveReview, type PostingRetry, type ReviewDetail, type ReviewStatus } from '../api';
import { openInLabel, safeHttpUrl } from '../render';
import { canAdminister } from '../auth';
import { useMe } from '../hooks/useMe';
import ConfirmDialog from './ConfirmDialog';
import StopReviewButton from './StopReviewButton';
import RerunFullReviewButton from './RerunFullReviewButton';
import Tooltip from './Tooltip';

interface Props {
  review: ReviewDetail;
  /** Reload the detail after an action changes it — the buttons below then reflect the new state. */
  onChanged: () => void;
}

/**
 * Which statuses offer Re-run, as a total map rather than a boolean expression.
 *
 * <p>`ReviewRerunService.rerun()` gates on nothing but `archived` and an open pull request, so every answer here is a UI
 * judgement about spending money, not a mirror of what the API permits. `refused` was missing, and
 * that omission worked against the operator: a cap refusal's recovery path is *raise the limit, then
 * re-run*, which is what the refusal note on the same page tells them to do — so the only way to act
 * on the advice was to push a commit to a pull request that may be perfectly finished.
 *
 * <p>A `Record` over the declared union does nothing about a status the backend has and `api.ts`
 * does not (`techdebt/spire-ui/3-3-…`); an unknown one reads as `undefined` and hides the button,
 * which is the conservative direction given that pressing it spends money. What it does buy is a
 * build failure the moment the union grows, so the next status added is a decision rather than
 * whichever way a `||` chain happened to fall.
 */
const OFFERS_RERUN: Record<ReviewStatus, boolean> = {
  reviewing: false, // a run is already in flight; re-running drops its claims and pays for a second
  completed: true,
  failed: true,
  refused: true, // the cap was raised or the window rolled — this IS the retry
  cancelled: true, // a stopped review restarts; a closed pull request's is withheld by the open check below
  superseded: false, // a newer commit took over, and that run is the one an operator wants
  observed: false, // observe mode posts nothing, so a re-run buys the same silence twice
  waiting_for_checks: false, // the review starts by itself when the checks finish
  skipped: true, // the checks were re-run green, or the setting changed: this reviews the head
};

/**
 * The detail page's action bar.
 *
 * <p>Everything except the link out is admin: a re-run spends money on a fresh model call, and
 * archiving retires the pull request so no future push bills the operator again. Hidden from a
 * viewer rather than disabled — the API refuses them either way, so a control that can only fail is
 * noise.
 */
export default function ReviewActions({ review, onChanged }: Props) {
  const [confirmArchive, setConfirmArchive] = useState(false);
  const [confirmUnarchive, setConfirmUnarchive] = useState(false);
  const [confirmRerun, setConfirmRerun] = useState(false);
  const admin = canAdminister(useMe().me);

  const prUrl = safeHttpUrl(review.htmlUrl);
  const archived = review.archivedAt !== null && review.archivedAt !== undefined;
  // `?? false` is unreachable by the types and deliberate at runtime: the status is JSON, so it can
  // be a value the union above has never heard of.
  // A merged or closed pull request is never reviewed again: the API answers 409 (spired.dev #468, where a
  // re-run of a merged pull request sat "reviewing" for good). Missing reads as open, as the column defaults.
  const prOpen = (review.prState ?? 'OPEN') === 'OPEN';
  const failure = review.postingRetry;
  const rerunnable = prOpen && (OFFERS_RERUN[review.status] ?? false);

  return (
    <>
      <div className="actions">
        {prUrl && (
          <Tooltip label={openInLabel(review)}>
            <a className="icon-btn" href={prUrl} target="_blank" rel="noreferrer" aria-label={openInLabel(review)}>
              <ExternalLink size={16} />
            </a>
          </Tooltip>
        )}
        {admin && !archived && prOpen && review.status === 'failed' && failure &&
          failure.reviewId === review.id && failure.head === review.sha && (
            <RetryPosting key={JSON.stringify(failure)} review={review} failure={failure} onChanged={onChanged} />
          )}
        {/* Withdrawn while archived: the pull request is retired, so the API answers 409. */}
        {admin && !archived && rerunnable && (
          <Tooltip label="Re-run review on the same commit">
            <button className="icon-btn rerun" aria-label="Re-run review" onClick={() => setConfirmRerun(true)}>
              <RotateCw size={16} />
            </button>
          </Tooltip>
        )}
        {admin && !archived && rerunnable && <RerunFullReviewButton review={review} onChanged={onChanged} />}
        {admin && !archived && <StopReviewButton review={review} onChanged={onChanged} />}
        {admin && !archived && (
          <Tooltip label="Archive review">
            <button className="icon-btn" aria-label="Archive review" onClick={() => setConfirmArchive(true)}>
              <Archive size={16} />
            </button>
          </Tooltip>
        )}
        {admin && archived && (
          <Tooltip label="Unarchive review">
            <button className="icon-btn" aria-label="Unarchive review" onClick={() => setConfirmUnarchive(true)}>
              <ArchiveRestore size={16} />
            </button>
          </Tooltip>
        )}
      </div>

      {review.status === 'failed' && review.postingUnavailable && <p>{review.postingUnavailable}</p>}

      {confirmRerun && (
        <ConfirmDialog
          title="Re-run this review?"
          message={
            <>
              <p>
                Re-runs the model on{' '}
                <span className="mono">
                  {review.repo}#{review.pr}
                </span>{' '}
                at the same commit and posts fresh comments.
              </p>
              {/* A refusal made no model call, so there is no previous result to replace — what the
                  operator needs instead is that pressing this before raising the limit changes
                  nothing. Added rather than substituted: an earlier round may well have posted
                  comments before a later one was refused, so the line below stays true either way. */}
              {review.status === 'refused' && (
                <p>
                  This run was refused by a cap, so nothing was sent to the model. Unless the limit
                  has been raised under <em>Settings → General</em>, or enough usage has aged out of
                  the window, it will be refused again.
                </p>
              )}
              <p>Previously posted comments on the pull request are not removed.</p>
            </>
          }
          confirmLabel="Re-run"
          busyLabel="Starting…"
          onConfirm={async () => {
            await rerunReview(review.workspace, review.slug, review.pr);
            onChanged(); // reflect the in-progress state immediately (live updates follow)
          }}
          onClose={() => setConfirmRerun(false)}
        />
      )}

      {confirmArchive && (
        <ConfirmDialog
          title="Archive this review?"
          message={
            <>
              <p>
                Removes{' '}
                <span className="mono">
                  {review.repo}#{review.pr}
                </span>{' '}
                from the reviews list. Its findings, timeline and recorded model spend are kept, and
                this page keeps working — tick <em>Show archived</em> to find it again.
              </p>
              <p>
                The pull request is retired: no further reviews run for it, and a push, a re-run or a{' '}
                <span className="mono">/review</span> comment will not start one. Unarchive to undo.
              </p>
            </>
          }
          confirmLabel="Archive review"
          busyLabel="Archiving…"
          onConfirm={async () => {
            await archiveReview(review.workspace, review.slug, review.pr);
            onChanged();
          }}
          onClose={() => setConfirmArchive(false)}
        />
      )}

      {confirmUnarchive && (
        <ConfirmDialog
          title="Unarchive this review?"
          message={
            <p>
              Returns{' '}
              <span className="mono">
                {review.repo}#{review.pr}
              </span>{' '}
              to the reviews list and lifts its retirement, so a push or a re-run will start a paid
              review again.
            </p>
          }
          confirmLabel="Unarchive review"
          busyLabel="Restoring…"
          onConfirm={async () => {
            await unarchiveReview(review.workspace, review.slug, review.pr);
            onChanged();
          }}
          onClose={() => setConfirmUnarchive(false)}
        />
      )}
    </>
  );
}

function RetryPosting({ review, failure, onChanged }: Props & { failure: PostingRetry }) {
  const retry = useMutation({
    mutationFn: () => retryPosting(review, failure),
    onSettled: () => onChanged(),
    retry: false,
  });
  return (
    <>
      <button type="button" className="btn" disabled={retry.isPending || retry.isSuccess}
        title="Post the saved review without starting another paid review" onClick={() => retry.mutate()}>
        {retry.isPending ? 'Scheduling…' : retry.isSuccess ? 'Posting scheduled' : 'Retry posting'}
      </button>
      {retry.error && <span role="alert">{retry.error.message}</span>}
    </>
  );
}
