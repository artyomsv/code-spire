import { Link } from 'react-router';
import { BLOCK_APPROVAL_AT_LABEL, type WorkItemDetail } from '../../api';
import { POSTED_LABEL } from '../../postedVerdict';
import { STATUS_LABEL, safeHttpUrl } from '../../render';
import BigNumber from './BigNumber';
import FindingRows from './FindingRows';
import Fold from './Fold';
import { plural } from './roundWords';
import { useItemReview } from './useItemReview';
import { isOpenFinding, recordedReviewPage, reviewPage, type ItemReview, type ReviewFindingLine } from './workReviewApi';

type Item = Pick<WorkItemDetail, 'id' | 'generation' | 'progress' | 'pullRequest'>;

/**
 * The newest review of the item's pull request (artyomsv/code-spire#624): its verdict and round, what blocks approval,
 * and each finding with a link to its comment when it has one. Re-read on the item's change notice and on the review's. The texts come
 * from the review at each read and are never part of the item, because they may quote source.
 */
export default function ReviewFindings({ item }: { item: Item }) {
  const { pullRequest, read, review, own } = useItemReview(item);
  if (!pullRequest) return null;
  if (!read.data) {
    return read.error ? <Unavailable item={item} error={read.error} />
      : <p className="prov-note" role="status" aria-busy="true">Loading the review…</p>;
  }
  if (review && !own) {
    return <p className="factory-note" role="status">The newest review is of pull request #{review.pr}. Refresh the workflow to see it.</p>;
  }
  return <>
    {read.error && <p className="prov-error" role="alert">These findings may be out of date: {String(read.error)}</p>}
    {own ? <Review review={own} /> : <p className="factory-note">The reviewer has not seen this pull request yet.</p>}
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

function VerdictLine({ review }: { review: ItemReview }) {
  const url = safeHttpUrl(review.url ?? undefined);
  return <p className="verdict-line">
    <strong>{review.verdict ? POSTED_LABEL[review.verdict] : STATUS_LABEL[review.status] ?? review.status}</strong>
    {review.round !== null && <> · round {review.round}</>}
    {url && <> · <a href={url} target="_blank" rel="noreferrer">Open the review</a></>}
    {' · '}<Link to={reviewPage(review.workspace, review.slug, review.pr)}>Review page</Link>
  </p>;
}

/** "45 suggestions, 2 nits": what the findings that do not block are. */
function kindsOf(others: ReviewFindingLine[]): string {
  const count = (severity: ReviewFindingLine['sev']) => others.filter(({ sev }) => sev === severity).length;
  return (['critical', 'warning', 'suggestion', 'nit'] as const).filter(severity => count(severity) > 0)
    .map(severity => plural(count(severity), severity)).join(', ');
}

/** The two numbers first. What blocks is the server's answer, never the severity's. */
function FindingCounts({ review, open }: { review: ItemReview; open: ReviewFindingLine[] }) {
  const others = open.filter(finding => !finding.blocking);
  const blocking = review.blocking ?? 0;
  return <>
    <BigNumber value={blocking} label={blocking === 1 ? 'finding blocks approval' : 'findings block approval'} note={BLOCK_APPROVAL_AT_LABEL[review.blockApprovalAt]} />
    <BigNumber value={others.length} label={others.length === 1 ? 'does not block' : 'do not block'} note={kindsOf(others)} />
  </>;
}

function Review({ review }: { review: ItemReview }) {
  const open = review.findings.filter(isOpenFinding);
  const others = open.filter(finding => !finding.blocking);
  const isMinor = ({ sev }: ReviewFindingLine) => sev === 'suggestion' || sev === 'nit';
  const isNothingOpen = open.length === 0 && !review.unreadable && (review.status === 'completed' || review.round !== null);
  const kept = review.findings.filter(finding => finding.state === 'not_posted');
  const closed = review.findings.filter(finding => !isOpenFinding(finding) && finding.state !== 'not_posted');
  return <section aria-label="Newest review"><Fold title="Findings" isOpen
    end={open.length > 0 && <>{review.blocking ?? 0} {review.blocking === 1 ? 'blocks' : 'block'} approval · {others.length} more</>}>
    <div className="numbers">
      {open.length > 0 && <FindingCounts review={review} open={open} />}
      {isNothingOpen && <p>No open findings.</p>}
      <div className="numbers-end"><Standing review={review} /></div>
    </div>
    {review.unreadable && <p className="prov-error" role="alert">The stored findings of this review cannot be read, so it is not known what is open.</p>}
    <FindingRows label="Blocks approval" tone="crit" findings={open.filter(finding => finding.blocking)} isOpen />
    <FindingRows label="Does not block" tone="warn" findings={others.filter(finding => !isMinor(finding))} />
    <FindingRows label="Suggestions" tone="blue" findings={others.filter(({ sev }) => sev === 'suggestion')} />
    <FindingRows label="Nits" tone="muted" findings={others.filter(({ sev }) => sev === 'nit')} />
    <FindingRows label="Closed" tone="muted" findings={closed} />
    <FindingRows label="Not posted" tone="muted" findings={kept} note="These findings do not block and have no comment. A later commit may have fixed them." />
    <VerdictLine review={review} />
  </Fold></section>;
}

/** Why the list may not be about the newest commit, or not be whole. */
function Standing({ review }: { review: ItemReview }) {
  if (review.status === 'reviewing' || review.status === 'waiting_for_checks') {
    const next = review.status === 'reviewing' ? 'A review is running.' : 'The next review starts when CI passes.';
    return <p>{review.round !== null && `This list is from round ${review.round}. `}{next} Then the list changes.</p>;
  }
  if (review.status !== 'completed') {
    return <p>The newest review has no posted result: {STATUS_LABEL[review.status] ?? review.status}. Findings may come from this attempt or an earlier review.</p>;
  }
  return review.degraded ? <p>The review did not finish completely, so findings may be missing.</p> : null;
}

