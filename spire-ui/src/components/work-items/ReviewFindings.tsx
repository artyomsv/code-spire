import { useQuery } from '@tanstack/react-query';
import { ExternalLink } from 'lucide-react';
import { Link } from 'react-router';
import { BLOCK_APPROVAL_AT_LABEL, type WorkItemDetail } from '../../api';
import { POSTED_LABEL } from '../../postedVerdict';
import { STATUS_LABEL, safeHttpUrl } from '../../render';
import { workKeys } from './workQueries';
import { deliveredPullRequest, recordedReviewPage, reviewPage, workItemReview, type ItemReview, type ReviewFindingLine, type ReviewFindingState } from './workReviewApi';

type Item = Pick<WorkItemDetail, 'id' | 'generation' | 'progress' | 'pullRequest'>;

const STATE_WORDS: Record<ReviewFindingState, string> = { new: 'new', still_open: 'still open', fixed: 'fixed', declined: 'declined',
  acknowledged: 'acknowledged', superseded: 'superseded', not_posted: 'not posted' };

/** The colours the review page gives the same states. */
const STATE_CLASS: Record<ReviewFindingState, string> = { new: 'recon-new', still_open: 'recon-still-open', fixed: 'recon-resolved',
  declined: 'recon-acknowledged', acknowledged: 'recon-acknowledged', superseded: 'recon-superseded', not_posted: 'recon-unchanged' };

const isOpen = (finding: ReviewFindingLine) => finding.state === 'new' || finding.state === 'still_open';

/**
 * The newest review of the item's pull request (artyomsv/code-spire#624): its verdict and round, what blocks approval,
 * and each finding with a link to its comment when it has one. Re-read on the item's change notice and on the review's. The texts come
 * from the review at each read and are never part of the item, because they may quote source.
 */
export default function ReviewFindings({ item }: { item: Item }) {
  const pullRequest = deliveredPullRequest(item);
  const read = useQuery({ queryKey: workKeys.reviewOf(item.id, item.generation, pullRequest?.number ?? null),
    queryFn: () => workItemReview(item.id), enabled: pullRequest !== null });
  if (!pullRequest) return null;
  if (!read.data) {
    return read.error ? <Unavailable item={item} error={read.error} />
      : <p className="prov-note" role="status" aria-busy="true">Loading the review…</p>;
  }
  const { review } = read.data;
  // The server reads the item again, so it can already answer for a pull request this page does not show yet.
  if (review && review.pr !== pullRequest.number) {
    return <p className="factory-note" role="status">The newest review is of pull request #{review.pr}. Refresh the workflow to see it.</p>;
  }
  return <>
    {read.error && <p className="prov-error" role="alert">These findings may be out of date: {String(read.error)}</p>}
    {review ? <Review review={review} /> : <p className="factory-note">The reviewer has not seen this pull request yet.</p>}
  </>;
}

/** No answer, from an older server for example: the review this build recorded still has its page. */
function Unavailable({ item, error }: { item: Item; error: Error }) {
  const page = recordedReviewPage(item);
  return <>
    <p className="prov-error" role="alert">Review findings unavailable: {String(error)}</p>
    {page && <p className="factory-note"><Link to={page}>Review page</Link></p>}
  </>;
}

function Review({ review }: { review: ItemReview }) {
  const open = review.findings.filter(isOpen);
  const kept = review.findings.filter(finding => finding.state === 'not_posted');
  const closed = review.findings.filter(finding => !isOpen(finding) && finding.state !== 'not_posted');
  const url = safeHttpUrl(review.url ?? undefined);
  return <section aria-label="Newest review">
    <p className="factory-note">
      <strong>{review.verdict ? POSTED_LABEL[review.verdict] : STATUS_LABEL[review.status] ?? review.status}</strong>
      {review.round !== null && <> · round {review.round}</>}
      {open.length > 0 && <> · {open.length} open, {review.blocking} blocking ({BLOCK_APPROVAL_AT_LABEL[review.blockApprovalAt]})</>}
      {url && <> · <a href={url} target="_blank" rel="noreferrer">Open the review</a></>}
      {' · '}<Link to={reviewPage(review.workspace, review.slug, review.pr)}>Review page</Link>
    </p>
    {review.unreadable && <p className="prov-error" role="alert">The stored findings of this review cannot be read, so it is not known what is open.</p>}
    <Standing review={review} />
    {open.length > 0 ? <Findings label="Open findings" findings={open} />
      : !review.unreadable && (review.status === 'completed' || review.round !== null) && <p className="factory-note">No open findings.</p>}
    {closed.length > 0 && <details className="resolved-group"><summary>Closed ({closed.length})</summary>
      <div className="resolved-group-body"><Findings label="Closed findings" findings={closed} /></div>
    </details>}
    {kept.length > 0 && <details className="resolved-group"><summary>Not posted ({kept.length})</summary>
      <div className="resolved-group-body">
        <p className="prov-sub">These findings do not block and have no comment. A later commit may have fixed them.</p>
        <Findings label="Findings not posted" findings={kept} />
      </div>
    </details>}
  </section>;
}

/** Why the list may not be about the newest commit, or not be whole. */
function Standing({ review }: { review: ItemReview }) {
  if (review.status === 'reviewing' || review.status === 'waiting_for_checks') {
    return <p className="factory-note">{review.status === 'reviewing' ? 'A review is running.' : 'The next review waits for the checks.'}
      {' '}Findings may be from the review before it, and the list changes when it finishes.</p>;
  }
  if (review.status !== 'completed') {
    return <p className="factory-note">The newest review has no posted result: {STATUS_LABEL[review.status] ?? review.status}. Findings may come from this attempt or an earlier review.</p>;
  }
  return review.degraded ? <p className="factory-note">The review did not finish completely, so findings may be missing.</p> : null;
}

function Findings({ label, findings }: { label: string; findings: ReviewFindingLine[] }) {
  return <div role="list" aria-label={label}>
    {findings.map((finding, index) => <Finding key={`${finding.state}:${finding.loc}:${index}`} finding={finding} />)}
  </div>;
}

function Finding({ finding }: { finding: ReviewFindingLine }) {
  const url = safeHttpUrl(finding.url ?? undefined);
  const text = finding.message || 'No text recorded';
  return <div role="listitem" className={`finding recon-item ${STATE_CLASS[finding.state] ?? ''} ${finding.sev}`}>
    <div className="stripe"></div>
    <div className="fbody">
      <div className="frow">
        <span className="sev">{finding.sev}</span>
        {finding.blocking && <span className="chip warn">blocks approval</span>}
        <span className="loc">{finding.loc}</span>
        <span className="recon-verdict">{STATE_WORDS[finding.state] ?? finding.state}{finding.round !== null && ` in round ${finding.round}`}</span>
      </div>
      <div className="msg">{url
        ? <a href={url} target="_blank" rel="noreferrer">{text} <ExternalLink size={12} aria-hidden="true" /></a>
        : text}</div>
    </div>
  </div>;
}
