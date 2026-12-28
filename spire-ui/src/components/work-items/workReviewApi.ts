import { throwResponse, type BlockApprovalAt, type PostedVerdict, type ReviewStatus, type WorkItemDetail } from '../../api';
import { apiFetch } from '../../auth';
import type { FindingSeverity } from '../findingSeverities';

/** What became of a finding. `new` and `still_open` are open; a newer server may send another state, which is not. */
export type ReviewFindingState = 'new' | 'still_open' | 'fixed' | 'declined' | 'acknowledged' | 'superseded' | 'not_posted';

/** One finding of the newest review, in one line. The review page has the whole text. */
export interface ReviewFindingLine {
  state: ReviewFindingState;
  sev: FindingSeverity;
  /** `path:line`, or a path alone. */
  loc: string;
  message: string;
  /** Open, and the repository's rule blocks on it. */
  blocking: boolean;
  /** Its comment on the forge; null when it has none, or the forge's threads have no address. */
  url: string | null;
  /** The round that did not post it; null for every other state. */
  round: number | null;
}

/** The newest review of the pull request an item delivered. The server sorts the findings, blocking first. */
export interface ItemReview {
  id: string;
  workspace: string;
  slug: string;
  pr: number;
  status: ReviewStatus;
  degraded: boolean;
  verdict: PostedVerdict | null;
  /** Null while no review is posted, or when the round cannot be read. */
  round: number | null;
  /** The posted review on the forge; null when the forge reported none. */
  url: string | null;
  blockApprovalAt: BlockApprovalAt;
  /** The stored findings are damaged or missing: what is open is not known, and `findings` is empty. */
  unreadable: boolean;
  /** Null when unreadable. */
  blocking: number | null;
  findings: ReviewFindingLine[];
}

export const isOpenFinding = ({ state }: ReviewFindingLine) => state === 'new' || state === 'still_open';

/** The dashboard's page of a review. */
export const reviewPage = (workspace: string, slug: string, pr: number) =>
  `/r/${encodeURIComponent(workspace)}/${encodeURIComponent(slug)}/${pr}`;

/** `review` is null before the item has a pull request, and before the reviewer has seen it. */
export interface ItemReviewView { review: ItemReview | null }

export async function workItemReview(id: string): Promise<ItemReviewView> {
  const response = await apiFetch(`/api/work-items/${encodeURIComponent(id)}/review`);
  if (!response.ok) return throwResponse(response, 'Failed to load the review');
  return response.json();
}

/**
 * The pull request of the item's current attempt. The server names it also while a later build runs, which starts with
 * no execution; an older server does not, and then the current execution says it.
 */
export function deliveredPullRequest(item: Pick<WorkItemDetail, 'generation' | 'progress' | 'pullRequest'>) {
  if (item.pullRequest) return item.pullRequest;
  const execution = item.progress?.execution;
  return execution?.pullRequest && execution.build.generation === item.generation ? execution.pullRequest : null;
}

/**
 * The page of the review that the current execution recorded for this pull request, for when the review itself cannot be
 * read. The id is `review::<workspace>/<slug>#<pr>`, and a GitLab workspace can hold `/`; null for any other form.
 */
export function recordedReviewPage(item: Pick<WorkItemDetail, 'generation' | 'progress' | 'pullRequest'>): string | null {
  const execution = item.progress?.execution;
  if (!execution?.reviewId || execution.build.generation !== item.generation) return null;
  const id = /^review::(.+)\/([^/#]+)#(\d+)$/.exec(execution.reviewId);
  return id && Number(id[3]) === deliveredPullRequest(item)?.number ? reviewPage(id[1], id[2], Number(id[3])) : null;
}
