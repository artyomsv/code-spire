import type { ReviewDetail } from '../api';
import { statusCell } from '../render';
import { CONFLICT_WAIT, waitsOnConflict } from './checkCounts';
import { RespondingIcon } from './ReviewIcons';

/** The review header's status: the outcome's badge, or the conflict in place of checks that cannot start. */
export default function ReviewHeaderStatus({ review: r }: { review: ReviewDetail }) {
  if (waitsOnConflict(r)) {
    return (
      <>
        <span className={`pill ${r.status}`}>{CONFLICT_WAIT}</span>
        {r.answering && <RespondingIcon tabIndex={0} />}
      </>
    );
  }
  // The count the verdict was decided on; an older server without it still has the blocker count.
  const blockerCount = r.openBlocking ?? r.openBlockers;
  return statusCell({ status: r.status, findings: r.openFindings, blockerCount, answering: r.answering, degraded: r.degraded }, 0);
}
