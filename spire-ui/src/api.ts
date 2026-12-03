import { apiFetch } from './auth';
import { workReason } from './components/work-items/workReasons';
import type { Preparation, WorkBuild, WorkExecution } from './components/work-items/workPreparationApi';
import type { SeverityCounts } from './severityCounts';

export type WorkWorkflowStatus = 'not_eligible' | 'awaiting_input' | 'capability_unavailable' | 'active' | 'waiting_approval' | 'stopped' | 'suspended' | 'retired' | 'completed' | 'failed';
export interface WorkItemSummary {
  id: string;
  sourceId: string;
  repositoryId: string;
  repository: string;
  issueKey: string;
  trackerUrl: string;
  generation: number;
  phase: string;
  workflowStatus: string;
  reason: string;
  profile: { id: string; name: string; version: number } | null;
  revision: number;
  updatedAt: string;
}

export interface WorkItemPage {
  /** The list endpoint returns each row's detail view, so a row can draw its journey and next action. */
  items: (WorkItemSummary & Partial<Pick<WorkItemDetail, 'effectiveModes' | 'progress' | 'gate' | 'preparationHealth'>>)[];
  total: number;
  offset: number;
  limit: number;
  /** Items per workflow status across every page. Absent from an older server. */
  counts?: Record<string, number>;
}

export interface WorkItemDetail extends WorkItemSummary {
  control?: { operator: string | null; note: string | null; observedHead: string | null } | null;
  preparation?: Preparation | null;
  /** The factory writes this item's specification and plan (M4 slice 3): readmit may regenerate them. */
  generated?: boolean;
  builds?: WorkBuild[];
  progress?: { execution?: WorkExecution | null; runs?: number; wallSeconds?: number; costMillicents?: number; calls?: number; usageUnknown?: boolean };
  effectiveLimits?: import('./components/work-items/workPolicyApi').Limits;
  admittedLimits?: import('./components/work-items/workPolicyApi').Limits;
  gate?: import('./components/work-items/approvalsApi').Gate | null;
  effectiveModes: Record<string, string>;
  admittedModes: Record<string, string>;
  policyReason: string;
  ceiling: WorkItemSummary['profile'];
  appliedLabels: { label: string; actorId: string; origin: string; eventId: string; profileId: string; profileVersion: number }[];
  /** The source's allowed people, so a label's stored id can be shown as the handle the tracker knows. */
  people?: { providerUserId: string; handle: string | null; displayName: string | null }[];
  /**
   * Why the factory has not composed this item's task yet, when it has tried. Separate from the
   * workflow reason: an automatic failure written into that would stop the sweep retrying for ever.
   */
  preparationHealth?: { reason: string; attempts: number; lastAt: string; retryAfter: string } | null;
  /** The latest land attempt of this generation (M4 land); absent until land is approved. */
  land?: LandView | null;
  ignoredLabels: { label: string; reason: string; actorId: string | null; origin: string }[];
  /**
   * Each entry of the history. A resolved gate carries what it approved (`gateArtifact`, the head for land) and the
   * channel its resolver answered on; a land command (Stop land, Retry land) carries its operator and note.
   */
  events: WorkItemMilestone[];
  /** The operators this item names, as they last signed in: never an email (live land acceptance, issue #62). */
  operators?: WorkOperator[];
}

export interface WorkItemMilestone {
  sequence: number; type: string; reason: string; occurredAt: string; phase?: string; workflowStatus?: string;
  attemptId?: string | null; gateId?: string | null; gateState?: string | null; resolver?: string | null; generation?: number;
  gateArtifact?: string | null; gateChannel?: string | null; operator?: string | null; note?: string | null;
}

/** A signed-in operator: the stable OIDC subject and the names they last signed in with. */
export interface WorkOperator { subject: string; username: string; displayName: string }

/** One failed or not-code check, as GitHub reported it. */
export interface LandFailedCheck { name: string; conclusion: string; title: string; summary: string; annotations: string[] }

/** The head's checks reduced to one verdict; `done` of `total` have finished. */
export interface LandChecks { state: 'PASSED' | 'PENDING' | 'FAILED' | 'NOT_CODE'; done: number; total: number; failed: LandFailedCheck[] }

/**
 * Where the land of an approved pull request stands. `message` is GitHub's own words when it refused;
 * `branchDeleted` is false once deleting the branch gave up (note `branch_delete_failed`), null before.
 */
export interface LandView {
  state: string;
  reason: string | null;
  message: string | null;
  checks: LandChecks | null;
  method: string;
  ticketRule: string;
  branchDeleted: boolean | null;
  note: string | null;
  /** Counted fix attempts of this generation (a branch behind its base is not counted). */
  attempt: number;
  /** The smaller of the repository's fix attempts and the runs this item has left. */
  attemptsAllowed: number;
  /** A land fix is building, verifying, delivering or being reviewed; readmit would open a second pull request. */
  fixInProgress: boolean;
  /** Land handed the item to the operator: Retry land and Stop land are the ways on. The server decides, from its own reasons. */
  handedOver: boolean;
  /** Stop land may end the item now: handed over, waiting at land with nothing to move it, or a land that has sent no merge yet. */
  stoppable: boolean;
}

/** What a recheck reached. `detail` names the rule when a moved or invalid ticket stopped it. */
export interface WorkItemOutcome { reason: string; detail?: string }

/** `regenerate` with `readmit` writes a generated item's specification and plan again instead of reusing them (M4 slice 3, A7). */
export async function resumeWorkItem(item: WorkItemSummary, readmit: boolean, note?: string, regenerate?: boolean): Promise<WorkItemOutcome> {
  const response = await apiFetch(`/api/work-items/${encodeURIComponent(item.id)}/resume`, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedRevision: item.revision, readmit, note, regenerate }) });
  if (!response.ok) return throwResponse(response, 'The work item could not continue; refresh its current policy');
  return response.json();
}

/**
 * Retry land or Stop on an item land handed to the operator (spec §7.6). Both are audited, so both carry a note,
 * and a refusal such as "the pull request moved" is said in words.
 */
async function landCommand(item: WorkItemSummary, action: 'retry-land' | 'stop-land', note: string): Promise<WorkItemOutcome> {
  const response = await apiFetch(`/api/work-items/${encodeURIComponent(item.id)}/${action}`, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedRevision: item.revision, note }) });
  if (!response.ok) {
    const body = await response.text();
    let reason: string | undefined;
    try { reason = (JSON.parse(body) as { reason?: string }).reason; } catch { /* not a refusal the API shaped */ }
    throw new Error(reason ? workReason(reason) : `${response.status}: ${body}`);
  }
  return response.json();
}

/** A fresh land gate on the head that was verified and reviewed; refused when the pull request moved since. */
export async function retryLand(item: WorkItemSummary, note: string): Promise<WorkItemOutcome> {
  return landCommand(item, 'retry-land', note);
}

/** Ends a handed item. The pull request stays open. */
export async function stopLand(item: WorkItemSummary, note: string): Promise<WorkItemOutcome> {
  return landCommand(item, 'stop-land', note);
}

/** Fetched for the current detail request; these fields are never workflow projection columns. */
export interface WorkItemTracker {
  /**
   * The digest a specification composed from THIS ticket text would carry, so a screen can say the
   * ticket changed after it was prepared. Null when the ticket could not be a specification at all.
   */
  composedSha256?: string | null;
  /**
   * Why it could not, when there is no digest. An emptied or oversized ticket has drifted further from
   * what was prepared than an edited one, and without this it read as no drift at all.
   */
  composedRefusal?: string | null;
  title: string;
  body: string;
  trackerStatus: string;
}

/** `statuses` narrows the page to any of those workflow statuses; empty means every status. */
export async function getWorkItems(offset = 0, limit = 50, statuses: readonly string[] = []): Promise<WorkItemPage> {
  const filter = statuses.length ? `&status=${encodeURIComponent(statuses.join(','))}` : '';
  const response = await apiFetch(`/api/work-items?offset=${offset}&limit=${limit}${filter}`);
  if (!response.ok) return throwResponse(response, 'Failed to load work items');
  return response.json();
}

export async function getWorkItem(id: string): Promise<WorkItemDetail> {
  const response = await apiFetch(`/api/work-items/${encodeURIComponent(id)}`);
  if (!response.ok) return throwResponse(response, 'Failed to load work item');
  return response.json();
}

export async function getWorkItemTracker(id: string): Promise<WorkItemTracker> {
  const response = await apiFetch(`/api/work-items/${encodeURIComponent(id)}/tracker`);
  if (!response.ok) return throwResponse(response, 'Tracker unavailable');
  return response.json();
}

export type ReviewStatus =
  | 'reviewing'
  | 'completed'
  | 'failed'
  | 'cancelled'
  | 'superseded'
  // A spend or diff-size cap declined to run this review (ADR-025). Distinct from 'failed' on purpose: a policy
  // decision is not an outage, and every consumer that treats the two alike undoes the split. Terminal, archivable.
  | 'refused'
  | 'observed'
  // Review waits for CI (V121): nothing has run yet; and the head's checks failed, so no review ran.
  | 'waiting_for_checks'
  | 'skipped';

export type StageState = 'done' | 'active' | 'pending' | 'failed';

/** The pull/merge request's own state — distinct from the review-processing `status`. */
export type PrState = 'OPEN' | 'MERGED' | 'CLOSED';

/** How a review was posted on the forge (ADR-047). */
export type PostedVerdict = 'approved' | 'changes_requested' | 'commented';

/**
 * A repository's "Block approval at" (V115): open findings at this severity or higher make the review Request changes
 * and hold a factory land. Info and nits never block, so they are not levels.
 */
export type BlockApprovalAt = 'BLOCKER' | 'MAJOR' | 'MINOR';

/** How the dashboard names each level; BLOCKER needs no qualifier, it is the open blocker count. */
export const BLOCK_APPROVAL_AT_LABEL: Record<BlockApprovalAt, string> = {
  BLOCKER: 'Blocker',
  MAJOR: 'Major and above',
  MINOR: 'Minor and above',
};

export interface ReviewSummary {
  id: string; // full reviewId, e.g. "review::acme/web#412" (display/metadata only)
  workspace: string; // e.g. "acme"
  slug: string; // repo slug, e.g. "web"
  repo: string; // display repo name = slug
  pr: number;
  title: string;
  author: string; // username
  authorId: string; // stable numeric/provider user id (Bitbucket account_id, GitHub/GitLab numeric id)
  branch: string; // source branch
  base: string; // destination branch
  sha: string; // commit hash (12-char on Bitbucket, 40-char on GitHub)
  htmlUrl: string; // the PR's web URL — provider badge falls back to its host when providerType is empty
  providerType: string; // stored SCM type: 'github' | 'gitlab' | 'bitbucket-cloud' | 'bitbucket-dc' | ''
  prState: PrState; // the PR/MR's own state — rendered as a badge distinct from `status`
  status: ReviewStatus;
  stage: number; // 0..6 index into [Received, Diff, Context, Review, Comments, Done]
  findings: number;
  blockerCount: number; // number of blocker-severity (critical) findings — drives the outcome badge
  carriedOverFindings: number; // how many of `findings` were already open before this run
  // `findings` per severity, carried-over ones included; none from an older server (the cell shows the number).
  openBySeverity?: SeverityCounts | null;
  // Sum of the charge lines that COULD be priced (1/100,000 dollar). 0 means either no charge has
  // landed yet OR every priced charge was an asserted UNMETERED zero — `unpricedCalls` is what tells
  // those apart from "some calls have no known price yet"; never conflate a 0 here with unpriced.
  costMillicents: number;
  model: string; // model that produced the review, e.g. "gemini-3.1-pro-preview" ('' if none yet)
  llmType: string; // LLM vendor from the catalog: 'openai' | 'anthropic' | 'gemini' | '' (uncatalogued)
  updatedAt: string; // ISO-8601
  answering?: boolean; // transient: true while the bot is composing a follow-up reply
  // Distinct calls the ledger could not price — lets the UI tell "zero spend" apart from "some
  // calls have no known price yet" (never conflated into `costMillicents`).
  unpricedCalls: number;
  // Seat-paid calls and their API price, never part of `costMillicents`. Absent from an older server.
  seatCost?: SeatCost | null;
  // ISO-8601 when this review was archived, null while it is live. A third dimension beside `status`
  // and `prState`, not a value of either: an archived review still reports that it completed or
  // failed, which is the statistic the row is retained for.
  archivedAt: string | null;
  // The model produced no usable result — unparseable, or cut off at its output limit. On the LIST
  // row and not only the detail page, because the list is where the symptom shows: a run that
  // reviewed nothing renders as done with no findings, byte-identical to a clean pass.
  degraded: boolean;
  // How the last posted run's verdict reached the forge (ADR-047): a GitHub review's state, or null on
  // the legacy comment path and on forges without native reviews. Optional on the TS side; the Java
  // serialization test is the guard that both records carry it.
  postedVerdict?: PostedVerdict | null;
  // The forge's link to that review, or null.
  reviewUrl?: string | null;
}

export interface Finding {
  sev: 'critical' | 'warning' | 'suggestion' | 'nit';
  loc: string;
  msg: string;
  threadRef?: string; // the SCM thread this finding owns (present when it has a conversation)
  // Absent for a finding the review produced from the diff — which is every row stored before
  // conversation findings existed. 'conversation' means a human filed it with /finding.
  origin?: 'conversation';
}

/**
 * A re-review's verdict on a prior finding, matched back to the original by location/message.
 * `sev` reuses the findings' own display slugs (not enum names). `status` is one of
 * 'resolved' | 'still open' | 'acknowledged' | 'superseded' | 'unchanged' (lower-case with
 * spaces). 'unchanged' means the follow-up commit never touched or affected this finding — no
 * thread interaction ever happened for it, so `resolvedThread` is always falsy for that status.
 * `threadRef` (when present) links back to the finding's SCM conversation thread;
 * `resolvedThread` is whether that thread was actually closed out.
 */
export interface ReconciliationItem {
  sev: Finding['sev'];
  loc: string;
  msg: string;
  status: string;
  note?: string;
  threadRef?: string;
  resolvedThread?: boolean;
  // Carried forward from the prior finding this verdict judges — 'conversation' when a human filed
  // it with /finding, absent for a review-derived one and for every row stored before this existed.
  // A filed finding is a fresh `Finding` for one round and one of these for every round after, so
  // the provenance has to live on both shapes or it survives a single round.
  origin?: 'conversation';
}

/** One message in a re-fetched SCM thread (full text, not the persisted preview). */
export interface ThreadMessage {
  author: string;
  text: string;
  fromBot: boolean;
}

/**
 * Re-fetch a finding's conversation thread from the SCM in full (ADR-011 — the full text is not
 * persisted, only re-fetched by reference). Throws on any non-2xx so callers can fall back to the
 * stored preview.
 */
export async function fetchThreadMessages(
  workspace: string,
  slug: string,
  pr: string | number,
  threadRef: string,
): Promise<ThreadMessage[]> {
  const res = await apiFetch(
    `/api/reviews/${workspace}/${slug}/${pr}/threads/${encodeURIComponent(threadRef)}`,
  );
  if (!res.ok) throw new Error(`Failed to load thread (${res.status})`);
  return res.json();
}

/** The neutral token-billing dimensions. Mirrors the server's TokenType. TOTAL is the degraded
 *  case — an unreconciled call's whole token count — and can never carry a rate. */
export type TokenType = 'INPUT' | 'CACHED_INPUT' | 'CACHE_WRITE' | 'OUTPUT' | 'REASONING' | 'TOTAL';

/** How a model's tokens are costed. UNKNOWN is a runtime outcome, never an operator's choice. */
export type PricingMode = 'METERED' | 'UNMETERED' | 'UNKNOWN';

/** Which paid call a charge belongs to. Mirrors the server's ChargeKind; stored and sent as the name. */
export type ChargeKind = 'REVIEW' | 'RECONCILE' | 'FOLLOWUP';

/**
 * One token dimension of one LLM call, priced. `costMillicents` is null exactly when `pricingMode` is
 * 'UNKNOWN' — never 0, which would be indistinguishable from an UNMETERED model's asserted zero.
 *
 * The per-token rate is not sent: a rate is operator-entered configuration, and configuration reads are
 * admin-only (ADR-022), while this payload is served to viewers. A cost without its rate is still
 * honest — `pricingMode` says which world the model is in — and the rate remains on the ledger row and
 * on the admin-only Models page.
 *
 * `callRef` is the ledger's own call identity — group by it, not by `pricedAt`, which two calls of one
 * review can share.
 */
export interface ChargeLineView {
  callRef: string;
  kind: ChargeKind;
  model: string;
  tokenType: TokenType;
  tokens: number;
  costMillicents: number | null;
  pricingMode: PricingMode;
  pricedAt: string; // ISO-8601
  // A subscription seat paid this line; listCostMillicents is then its API price, null when no rate is known.
  seat?: boolean;
  listCostMillicents?: number | null;
}

/** What a review's seat-paid calls would have cost on an API key. `unlistedSeatCalls` are missing from that sum. */
export interface SeatCost {
  seatCalls: number;
  apiCalls: number;
  listCostMillicents: number;
  unlistedSeatCalls: number;
  // The unpriced calls that are real spend; `unpricedCalls` counts a seat call that reported nothing too.
  unpricedApiCalls: number;
}

export interface ReviewEvent {
  ts: string; // absolute ISO-8601 instant (UTC) — rendered in the viewer's locale
  at: string; // friendly delta from review start, e.g. "+2m 3s", "+23h 57m"
  lane: 'integration' | 'command' | 'domain' | 'result';
  type: string;
  det: string;
  threadRef?: string; // the SCM thread a conversation turn belongs to
  threadKind?: 'finding' | 'summary' | 'mention'; // classification for nesting; absent for non-turns
  // 'path:line' when the thread sits in the diff. A conversation the bot didn't start has no finding
  // to nest under, so this is the only thing that shows it is anchored rather than general.
  loc?: string;
  commentId?: string | null; // the person's reply a conversation event belongs to (V122); absent on older rows
}

// The detail endpoint's Java record omits the list-only ReviewSummary components named below. Omit<> makes reading one
// off a detail payload a compile error, not a silent `undefined` (how `unpricedCalls` once shipped).
export interface ReviewDetail
  extends Omit<ReviewSummary, 'model' | 'llmType' | 'costMillicents' | 'carriedOverFindings' | 'openBySeverity' | 'seatCost'> {
  // findings/blockerCount (from ReviewSummary) stay this RUN's raw counts — the findings card's
  // "+ N more" math depends on that meaning. openFindings/openBlockers are the reconciled
  // currently-open counts (this run's new findings + still-open/unchanged reconciliation,
  // deduped) — the same figures the list row shows, driving the detail HEADER badge instead.
  openFindings: number;
  openBlockers: number;
  // Detail only, so declared here and not on ReviewSummary: the open findings at or above the repository's
  // "Block approval at" (V115) — what makes the review Request changes and holds a factory land. Equals
  // openBlockers at BLOCKER, which is also the level of a review with no known repository.
  openBlocking: number;
  blockApprovalAt: BlockApprovalAt;
  attempt: number; // pipeline run count (1 = first run; bumped by each bounded auto-retry)
  stages: StageState[]; // length 6, aligns to the 6 pipeline steps
  timings: string[]; // length 6, e.g. "0.8s" or ""
  findingsList: Finding[];
  reconciliation?: ReconciliationItem[]; // re-review verdicts against the prior run's findings
  chargeLines: ChargeLineView[]; // every priced token dimension of every LLM call, oldest first
  note: string | null; // observe/stalled/superseded explanation, may be empty
  errorDetail: string | null; // technical error behind a terminal failure (e.g. the LLM provider's message)
  events: ReviewEvent[];
}

/** The reviews list's chips. The server decides which chip a status falls under (`ReviewChip`). */
export type ChipFilter = 'all' | 'reviewing' | 'completed' | 'failed' | 'closed';

/** The figures above the reviews list, over every review the archive choice selects, whatever the chip or search. */
export interface ReviewTiles {
  inFlight: number;
  completedToday: number;
  needsAttention: number;
}

/** One page of the reviews list, with the chip counts and the tiles over the whole list. */
export interface ReviewPage {
  items: ReviewSummary[];
  /** Rows the chip and the search select, on every page together. */
  total: number;
  offset: number;
  limit: number;
  counts: Record<ChipFilter, number>;
  tiles: ReviewTiles;
}

export interface ReviewPageParams {
  offset: number;
  limit: number;
  filter: ChipFilter;
  /** The search, trimmed; empty means none. */
  q: string;
  includeArchived: boolean;
  /** Where "today" starts for the Completed · today tile: the viewer's local midnight. */
  todayFrom: string;
}

/** Every reviews-list read. `sample` is the prompt preview's, which no change notice re-reads. */
export const reviewKeys = {
  all: ['reviews'] as const,
  lists: () => ['reviews', 'list'] as const,
  list: (params: ReviewPageParams) => ['reviews', 'list', params] as const,
  sample: () => ['reviews', 'sample'] as const,
};

/**
 * One page of the reviews list. Archived rows are excluded unless asked for: they are retained work, not current
 * work, and the busiest screen in the app defaults to what is live.
 */
export async function fetchReviewPage(params: ReviewPageParams): Promise<ReviewPage> {
  const query = new URLSearchParams({ offset: String(params.offset), limit: String(params.limit), filter: params.filter });
  if (params.q) query.set('q', params.q);
  if (params.includeArchived) query.set('includeArchived', 'true');
  query.set('todayFrom', params.todayFrom);
  const res = await apiFetch(`/api/reviews?${query}`);
  if (!res.ok) throw new Error(`Failed to load reviews (${res.status})`);
  return res.json();
}

export const reviewDetailKey = (workspace: string, slug: string, pr: string) => ['review', workspace, slug, pr] as const;

export async function fetchReviewDetail(
  workspace: string,
  slug: string,
  pr: string | number,
): Promise<ReviewDetail> {
  const res = await apiFetch(
    `/api/reviews/${encodeURIComponent(workspace)}/${encodeURIComponent(slug)}/${encodeURIComponent(String(pr))}`,
  );
  if (!res.ok) throw new Error(`Failed to load review (${res.status})`);
  return res.json();
}

const reviewPath = (workspace: string, slug: string, pr: string | number) =>
  `/api/reviews/${encodeURIComponent(workspace)}/${encodeURIComponent(slug)}/${encodeURIComponent(String(pr))}`;

/**
 * Archive a review: it leaves the live list and its pull request is retired, but nothing is
 * destroyed — the timeline, the findings and above all the recorded LLM spend all stay readable.
 *
 * <p>Not a DELETE, because it deletes nothing. A refusal (409) carries a sentence saying which of
 * the three refusals it is — already archived, still running — and what to do; `throwResponse`
 * surfaces that body rather than a generic message, which is the whole reason the endpoint builds a
 * response entity instead of a bare status.
 */
export async function archiveReview(
  workspace: string,
  slug: string,
  pr: string | number,
): Promise<void> {
  const res = await apiFetch(`${reviewPath(workspace, slug, pr)}/archive`, { method: 'POST' });
  if (!res.ok) await throwResponse(res, 'Failed to archive review');
}

/** Stop a review in progress: its round is cancelled and its runs are stopped. 409 when nothing is in progress. */
export async function stopReview(
  workspace: string,
  slug: string,
  pr: string | number,
): Promise<void> {
  const res = await apiFetch(`${reviewPath(workspace, slug, pr)}/stop`, { method: 'POST' });
  if (!res.ok) await throwResponse(res, 'Failed to stop review');
}

/** Return an archived review to the live list. One statement server-side; archiving stamped nothing. */
export async function unarchiveReview(
  workspace: string,
  slug: string,
  pr: string | number,
): Promise<void> {
  const res = await apiFetch(`${reviewPath(workspace, slug, pr)}/unarchive`, { method: 'POST' });
  if (!res.ok) await throwResponse(res, 'Failed to unarchive review');
}

/** Re-run a review's pipeline on its stored commit (force restart; re-runs the LLM, re-posts). */
export async function rerunReview(
  workspace: string,
  slug: string,
  pr: string | number,
): Promise<void> {
  const res = await apiFetch(
    `/api/reviews/${encodeURIComponent(workspace)}/${encodeURIComponent(slug)}/${encodeURIComponent(String(pr))}/rerun`,
    { method: 'POST' },
  );
  if (!res.ok) await throwResponse(res, 'Failed to re-run review');
}

export interface RegisterResult {
  reviewId: string;
  workspace: string;
  slug: string;
  pr: number;
}

/** Manually register a PR for review (no webhook). Body is a URL or ws+slug+pr. */
export async function registerPr(body: {
  repositoryId?: string;
  url?: string;
  workspace?: string;
  slug?: string;
  pr?: number;
  // The SCM type resolved from the URL, so a workspace name shared across SCMs
  // resolves the right provider when registering by fields. Omitted when unknown.
  providerType?: string;
}): Promise<RegisterResult> {
  const res = await apiFetch('/api/reviews/register', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
  if (!res.ok) throw new Error(await errorMessage(res, 'Register failed'));
  return res.json();
}

export interface ResolvedUrl {
  repositoryId?: string | null;
  forgeOrigin?: string | null;
  workspace: string;
  slug: string;
  pr: number;
  providerRegistered: boolean;
  providerType: string | null;
  providerName: string | null;
}

/**
 * Parse a PR/MR URL on the backend (single source of truth for the URL shapes)
 * and report which registered provider would handle it. Throws on an
 * unparseable URL (HTTP 400) — callers treat that as "keep typing".
 */
export async function resolvePrUrl(url: string): Promise<ResolvedUrl> {
  const res = await apiFetch('/api/reviews/register/resolve', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ url }),
  });
  if (!res.ok) await throwResponse(res, 'Could not resolve the URL');
  return res.json();
}

// ---- SCM providers ----

export type AuthKind = 'bearer' | 'basic';

/** REVIEWER posts comments and is the subject of the author allowlist; FACTORY pushes (ADR-038). */
export type ProviderRole = 'REVIEWER' | 'FACTORY' | 'CONTEXT';

export interface ProviderView {
  actorDisplays?: import('./components/actorsApi').ActorDisplay[];
  id: string;
  name: string;
  type: string; // 'bitbucket-cloud' | 'github'
  baseUrl: string;
  authKind: AuthKind;
  authUsername: string | null;
  hasSecret: boolean; // whether a token is stored (the token itself is never returned)
  botAccountId: string;
  enabled: boolean;
  authors: string[];
  conversationLevel: string | null; // '' / null = inherit the global default
  // Fixed at registration (a PUT that changes it is refused with 409). Arrives as runtime JSON: read it
  // through roleLabel(), which treats anything outside the union as unknown rather than as a reviewer.
  role: ProviderRole;
  // The login the forge resolved from the token — what a Factory push is authenticated as. The server
  // has always returned it; the type never declared it, so no screen could show it.
  botUsername: string | null;
  createdAt: string;
  lastCheckAt: string | null;
  lastCheckOk: boolean | null;
  lastCheckError: string | null;
  reportedScopes?: string | null;
  scopesCheckedAt?: string | null;
  usedBy?: string[];
}

export interface ProviderInput {
  name: string;
  type: string;
  baseUrl: string;
  authKind: AuthKind;
  authUsername?: string | null;
  secret?: string; // omit/empty on edit = keep the stored token
  botAccountId?: string; // blank = auto-resolved server-side from the token owner
  enabled: boolean;
  authors?: string[];
  conversationLevel?: string; // omit/'' = inherit the global default
  role?: ProviderRole; // sent on create; on edit the stored role, never another — a change is a 409
}

/**
 * Build a concise error message from a failed response. An app error body (plain
 * text / JSON — e.g. "Repository must be owner/repo") is surfaced as-is; an HTML body
 * (a Quarkus dev-error page, a 502 from a down service, a proxy page) is NOT a
 * user-facing message, so it collapses to the fallback + status instead of dumping a
 * wall of markup into the UI.
 */
async function errorMessage(res: Response, fallback: string): Promise<string> {
  const withStatus = `${fallback} (${res.status})`;
  try {
    const contentType = res.headers.get('content-type') ?? '';
    const text = (await res.text()).trim();
    if (!text) return withStatus;
    if (contentType.includes('text/html') || text.startsWith('<')) return withStatus;
    return text.length > 300 ? `${text.slice(0, 300)}…` : text;
  } catch {
    return withStatus;
  }
}

/** Read the response body and throw a concise error (HTML pages collapse to status). */
export async function throwResponse(res: Response, fallback: string): Promise<never> {
  throw new Error(await errorMessage(res, fallback));
}

/** The configured provider accounts. */
export const providersKey = ['providers'] as const;

export async function fetchProviders(): Promise<ProviderView[]> {
  const res = await apiFetch('/api/providers');
  if (!res.ok) return throwResponse(res, 'Failed to load providers');
  return res.json();
}

export async function createProvider(input: ProviderInput, validationRepositoryId?: string): Promise<ProviderView> {
  const query = validationRepositoryId ? `?validationRepositoryId=${encodeURIComponent(validationRepositoryId)}` : '';
  const res = await apiFetch('/api/providers' + query, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
  });
  if (!res.ok) return throwResponse(res, 'Failed to create provider');
  return res.json();
}

export async function updateProvider(id: string, input: ProviderInput, validationRepositoryId?: string): Promise<ProviderView> {
  const query = validationRepositoryId ? `?validationRepositoryId=${encodeURIComponent(validationRepositoryId)}` : '';
  const res = await apiFetch(`/api/providers/${encodeURIComponent(id)}` + query, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
  });
  if (!res.ok) return throwResponse(res, 'Failed to update provider');
  return res.json();
}

export async function deleteProvider(id: string): Promise<void> {
  const res = await apiFetch(`/api/providers/${encodeURIComponent(id)}`, { method: 'DELETE' });
  if (!res.ok) await throwResponse(res, 'Failed to delete provider');
}

export interface ProviderCheck {
  reportedScopes?: string | null;
  scopesCheckedAt?: string | null;
  ok: boolean;
  account: string | null; // token owner's username when ok
  detail: string | null; // safe failure reason when not ok
}

// Live connectivity check: contacts the SCM with the stored token (whoami).
export async function checkProvider(id: string): Promise<ProviderCheck> {
  const res = await apiFetch(`/api/providers/${encodeURIComponent(id)}/check`, { method: 'POST' });
  if (!res.ok) await throwResponse(res, 'Failed to check provider');
  return res.json();
}

export interface RepoCheck {
  ok: boolean;
  detail: string | null;
}

// Live check that a repo exists and is reachable with the provider's token (no webhook is created).
export async function verifyRepo(providerId: string, repo: string): Promise<RepoCheck> {
  const res = await apiFetch(`/api/providers/${encodeURIComponent(providerId)}/verify-repo`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ repo }),
  });
  if (!res.ok) await throwResponse(res, 'Failed to verify repository');
  return res.json();
}

/**
 * Which registration serves one role for a (forge type, workspace). The set is closed on the server
 * and mirrored here; a reader must treat an unlisted value as unknown, never as `ok`.
 */
export type ServingState = 'ok' | 'no-identity' | 'no-login' | 'disabled' | 'missing';

export interface ServingAccount {
  state: ServingState;
  id: string | null; // null only for 'missing'
  name: string | null;
  botUsername: string | null;
  botAccountId: string | null;
}

export interface ServingAccounts {
  type: string;
  workspace: string;
  reviewer: ServingAccount;
  factory: ServingAccount;
}

// Which accounts would review and push for this forge + workspace, decided by the orchestrator's own
// resolvers. Nothing on a repository row stores this; the screen asks rather than infers.
export const servingAccountsKey = (repositoryId: string) => ['serving-accounts', repositoryId] as const;

export async function fetchServingAccounts(repositoryId: string): Promise<ServingAccounts> {
  const query = new URLSearchParams({ repositoryId });
  const res = await apiFetch(`/api/providers/serving?${query.toString()}`);
  if (!res.ok) return throwResponse(res, 'Failed to load the accounts serving this workspace');
  return res.json();
}

// ---- Webhook repositories (per-repo webhook registrations) ----

export type WebhookScope = 'repo' | 'org';
export type WebhookEventKind = 'REVIEWER' | 'FACTORY' | 'ISSUE';

export interface WebhookRepoView {
  id: string;
  repositoryId?: string | null;
  eventKind?: WebhookEventKind;
  sourceId?: string | null;
  forgeOrigin?: string | null; // absent on older gateways; explicit registration evidence when known
  providerType: string; // 'github' | 'gitlab' | 'bitbucket-cloud'
  scope: WebhookScope; // 'repo' (target = owner/repo) | 'org' (target = owner)
  target: string; // owner/repo (repo scope) | owner (org scope)
  webhookKey: string; // the (non-secret) URL path segment
  hasSecret: boolean; // whether a secret is stored (never returned)
  enabled: boolean;
  createdAt: string;
}

export interface WebhookRepoInput {
  repositoryId?: string | null;
  eventKind?: WebhookEventKind;
  sourceId?: string | null;
  forgeOrigin?: string | null; // omitted legacy edits preserve the stored origin
  providerType: string; // 'github' | 'gitlab' | 'bitbucket-cloud'
  scope: WebhookScope;
  target: string; // owner/repo (repo scope) | owner (org scope)
  enabled: boolean;
}

/**
 * Create/rotate response: the saved registration plus its secret in plaintext — shown
 * exactly ONCE. The secret is minted server-side; list/get never return it (hasSecret only).
 */
export interface WebhookRepoSecret {
  repo: WebhookRepoView;
  secret: string;
}

/** The gateway's webhook registrations. */
export const webhookReposKey = ['webhook-repos'] as const;

export async function fetchWebhookRepos(): Promise<WebhookRepoView[]> {
  const res = await apiFetch('/gw/webhook-repos');
  if (!res.ok) return throwResponse(res, 'Failed to load webhook repositories');
  return res.json();
}

export async function createWebhookRepo(input: WebhookRepoInput): Promise<WebhookRepoSecret> {
  const res = await apiFetch('/gw/webhook-repos', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
  });
  if (!res.ok) return throwResponse(res, 'Failed to create webhook repository');
  return res.json();
}

export async function updateWebhookRepo(id: string, input: WebhookRepoInput): Promise<WebhookRepoView> {
  const res = await apiFetch(`/gw/webhook-repos/${encodeURIComponent(id)}`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
  });
  if (!res.ok) return throwResponse(res, 'Failed to update webhook repository');
  return res.json();
}

/** Mint a fresh secret for an existing registration — returned once (never on list/get). */
export async function rotateWebhookSecret(id: string): Promise<WebhookRepoSecret> {
  const res = await apiFetch(`/gw/webhook-repos/${encodeURIComponent(id)}/rotate-secret`, { method: 'POST' });
  if (!res.ok) return throwResponse(res, 'Failed to rotate webhook secret');
  return res.json();
}

export async function deleteWebhookRepo(id: string): Promise<void> {
  const res = await apiFetch(`/gw/webhook-repos/${encodeURIComponent(id)}`, { method: 'DELETE' });
  if (!res.ok) await throwResponse(res, 'Failed to delete webhook repository');
}

// ---- Review mode (global observe/active toggle) ----

export type ReviewMode = 'observe' | 'active';

export interface ReviewModeView {
  mode: ReviewMode;
}

export const reviewModeKey = ['review-mode'] as const;

export async function getReviewMode(): Promise<ReviewModeView> {
  const res = await apiFetch('/api/settings/review-mode');
  if (!res.ok) return throwResponse(res, 'Failed to load review mode');
  return res.json();
}

export async function setReviewMode(mode: ReviewMode): Promise<ReviewModeView> {
  const res = await apiFetch('/api/settings/review-mode', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ mode }),
  });
  if (!res.ok) return throwResponse(res, 'Failed to update review mode');
  return res.json();
}

// ---- conversation settings (global default level + turn cap + retry/backoff) ----

export type ConversationLevel = 'REPORT_ONLY' | 'EXPLAIN' | 'INTERACTIVE';

export interface ConversationSettings {
  level: ConversationLevel;
  turnCap: number;
  maxAttempts: number;
  backoffBaseMs: number;
  backoffFactor: number;
}

export async function getConversationSettings(): Promise<ConversationSettings> {
  const res = await apiFetch('/api/settings/conversation');
  if (!res.ok) return throwResponse(res, 'Failed to load conversation settings');
  return res.json();
}

export async function setConversationSettings(settings: ConversationSettings): Promise<ConversationSettings> {
  const res = await apiFetch('/api/settings/conversation', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(settings),
  });
  if (!res.ok) return throwResponse(res, 'Failed to update conversation settings');
  return res.json();
}

// ---- review settings (the review pipeline's own retry budget) ----

/** Deliberately separate from ConversationSettings: a review that exhausts its attempts ends as a
 *  failed review carrying the provider's error, while a follow-up answer dead-letters for replay. */
export interface ReviewSettings {
  maxAttempts: number;
  backoffBaseMs: number;
  backoffFactor: number;
}

/** Review, conversation and cap settings: one page, one Save, read together. */
export const generalSettingsKey = ['general-settings'] as const;

export async function getReviewSettings(): Promise<ReviewSettings> {
  const res = await apiFetch('/api/settings/review');
  if (!res.ok) return throwResponse(res, 'Failed to load review settings');
  return res.json();
}

export async function setReviewSettings(settings: ReviewSettings): Promise<ReviewSettings> {
  const res = await apiFetch('/api/settings/review', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(settings),
  });
  if (!res.ok) return throwResponse(res, 'Failed to update review settings');
  return res.json();
}

// ---- spend caps (fleet-wide diff-size, spend and call limits) ----

/** Every field optional: `null` means unlimited for the four caps, or "use the default window"
 *  for the window itself. A `null` on write clears a previously stored limit back to that state —
 *  never a `0`, which is precisely how ADR-023's "unknown became zero" bug entered, and here would
 *  turn "no cap" into "cap of zero", refusing every review. */
export interface CapSettings {
  maxChangedFiles: number | null;
  maxDiffBytes: number | null;
  spendCapMillicents: number | null;
  callCap: number | null;
  windowMinutes: number | null;
}

export async function getCapSettings(): Promise<CapSettings> {
  const res = await apiFetch('/api/settings/caps');
  if (!res.ok) return throwResponse(res, 'Failed to load spend limits');
  return res.json();
}

export async function setCapSettings(settings: CapSettings): Promise<CapSettings> {
  const res = await apiFetch('/api/settings/caps', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(settings),
  });
  if (!res.ok) return throwResponse(res, 'Failed to update spend limits');
  return res.json();
}

// ---- LLM providers ----

export type LlmType = 'openai' | 'anthropic' | 'gemini';

export interface LlmProviderView {
  id: string;
  name: string;
  type: LlmType;
  baseUrl: string;
  temperature: number;
  maxTokens: number | null;
  hasApiKey: boolean; // the key is never returned
  enabled: boolean;
  isDefault: boolean;
  createdAt: string;
  lastCheckAt: string | null;
  lastCheckOk: boolean | null;
  lastCheckError: string | null;
}

export interface LlmProviderInput {
  name: string;
  type: LlmType;
  baseUrl: string;
  apiKey?: string; // omit/empty on edit = keep the stored key
  temperature?: number;
  maxTokens?: number | null;
  enabled?: boolean;
  isDefault?: boolean; // create only
  /** The default review model, written with isDefault on create; required when a default provider exists. */
  defaultModel?: string;
}

export async function fetchLlmProviders(): Promise<LlmProviderView[]> {
  const res = await apiFetch('/api/llm-providers');
  if (!res.ok) return throwResponse(res, 'Failed to load LLM providers');
  return res.json();
}

export async function createLlmProvider(input: LlmProviderInput): Promise<LlmProviderView> {
  const res = await apiFetch('/api/llm-providers', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
  });
  if (!res.ok) return throwResponse(res, 'Failed to create LLM provider');
  return res.json();
}

export async function updateLlmProvider(id: string, input: LlmProviderInput): Promise<LlmProviderView> {
  const res = await apiFetch(`/api/llm-providers/${encodeURIComponent(id)}`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
  });
  if (!res.ok) return throwResponse(res, 'Failed to update LLM provider');
  return res.json();
}

/** Makes a provider the default together with its model, in one request: both change, or neither. */
export async function setDefaultLlmProvider(id: string, model: string): Promise<LlmProviderView> {
  const res = await apiFetch(`/api/llm-providers/${encodeURIComponent(id)}/default`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ model }),
  });
  if (!res.ok) return throwResponse(res, 'Failed to set default LLM provider');
  return res.json();
}

/** The enabled default provider's id and the default review model; either may be null. */
export interface LlmDefaultModelView {
  provider: string | null;
  model: string | null;
}

export const llmDefaultModelKey = ['llm-default-model'] as const;

export async function fetchLlmDefaultModel(): Promise<LlmDefaultModelView> {
  const res = await apiFetch('/api/settings/llm-default-model');
  if (!res.ok) return throwResponse(res, 'Failed to load the default review model');
  return res.json();
}

/** Changes only the model, for the current default provider; null clears it. */
export async function putLlmDefaultModel(model: string | null): Promise<LlmDefaultModelView> {
  const res = await apiFetch('/api/settings/llm-default-model', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ model }),
  });
  if (!res.ok) return throwResponse(res, 'Failed to save the default review model');
  return res.json();
}

export async function deleteLlmProvider(id: string): Promise<void> {
  const res = await apiFetch(`/api/llm-providers/${encodeURIComponent(id)}`, { method: 'DELETE' });
  if (!res.ok) await throwResponse(res, 'Failed to delete LLM provider');
}

// Live connectivity check: probes the stored API key against the provider.
export const llmProvidersKey = ['llm-providers'] as const;

export async function checkLlmProvider(id: string): Promise<{ ok: boolean; detail: string | null }> {
  const res = await apiFetch(`/api/llm-providers/${encodeURIComponent(id)}/check`, { method: 'POST' });
  if (!res.ok) throw new Error(`LLM provider check failed: ${res.status}`);
  return res.json();
}

// --- context providers (Jira, Confluence, GitHub Issues, GitLab Issues, repository code) --------

export type ContextType = 'jira' | 'confluence' | 'github-issues' | 'gitlab-issues' | 'code';
export type ContextAuthKind = 'basic' | 'bearer';

export interface ContextProviderView {
  id: string;
  name: string;
  type: ContextType;
  baseUrl: string;
  accountId: string | null;
  accountName: string | null;
  accountEnabled: boolean | null;
  projectKeys: string | null;
  enabled: boolean;
  createdAt: string;
  lastCheckAt: string | null;
  lastCheckOk: boolean | null;
  lastCheckError: string | null;
}

export interface ContextProviderInput {
  name: string;
  type: ContextType;
  baseUrl: string;
  accountId: string;
  projectKeys?: string;
  enabled?: boolean;
}

export interface ContextPreviewItem {
  kind: string;
  title: string;
  body: string;
  uri: string | null;
}

export interface ContextPreviewResult {
  keys: string[]; // the issue keys that resolved from the input
  status: string; // OK | EMPTY | ERROR
  items: ContextPreviewItem[]; // exactly what a review would inject
  detail: string | null; // note when empty/errored
}

// Test the integration: resolve the input to a ticket via the pattern and fetch its context, live.
export async function previewContextProvider(id: string, text: string): Promise<ContextPreviewResult> {
  const res = await apiFetch(`/api/context-providers/${encodeURIComponent(id)}/preview`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ text }),
  });
  if (!res.ok) return throwResponse(res, 'Failed to preview context');
  return res.json();
}

export const contextProvidersKey = ['context-providers'] as const;

export async function fetchContextProviders(): Promise<ContextProviderView[]> {
  const res = await apiFetch('/api/context-providers');
  if (!res.ok) return throwResponse(res, 'Failed to load context providers');
  return res.json();
}

export async function createContextProvider(input: ContextProviderInput): Promise<ContextProviderView> {
  const res = await apiFetch('/api/context-providers', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
  });
  if (!res.ok) return throwResponse(res, 'Failed to create context provider');
  return res.json();
}

export async function updateContextProvider(id: string, input: ContextProviderInput): Promise<ContextProviderView> {
  const res = await apiFetch(`/api/context-providers/${encodeURIComponent(id)}`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
  });
  if (!res.ok) return throwResponse(res, 'Failed to update context provider');
  return res.json();
}

export async function deleteContextProvider(id: string): Promise<void> {
  const res = await apiFetch(`/api/context-providers/${encodeURIComponent(id)}`, { method: 'DELETE' });
  if (!res.ok) await throwResponse(res, 'Failed to delete context provider');
}

export interface ContextProviderCheck {
  ok: boolean;
  account: string | null; // token owner's display name when ok
  detail: string | null; // safe failure reason when not ok
}

// Live connectivity check: contacts the source with the stored credential (/myself).
export async function checkContextProvider(id: string): Promise<ContextProviderCheck> {
  const res = await apiFetch(`/api/context-providers/${encodeURIComponent(id)}/check`, { method: 'POST' });
  if (!res.ok) await throwResponse(res, 'Failed to check context provider');
  return res.json();
}

// ---- LLM model catalog (with token pricing) ----

/** Which OpenAI parameter carries the output-token cap for a model. */
export type OutputTokenParam = 'MAX_TOKENS' | 'MAX_COMPLETION_TOKENS' | 'NONE';

export interface LlmModelView {
  /** Null for a catalog model: it has no row of its own and cannot be edited or deleted. */
  id: string | null;
  type: LlmType;
  name: string; // wire model id, e.g. gpt-4o
  label: string;
  pricingMode: Exclude<PricingMode, 'UNKNOWN'>; // UNKNOWN is a runtime outcome, never a catalog entry
  rates: Partial<Record<Exclude<TokenType, 'TOTAL'>, number>>; // millicents per 1M tokens; empty under UNMETERED
  /** Types the operator asserts this vendor does not charge for. A type in neither list is UNPRICED. */
  notBilled: Exclude<TokenType, 'TOTAL'>[];
  outputTokenParam: OutputTokenParam; // max_tokens (chat) vs max_completion_tokens (reasoning)
  supportsTemperature: boolean; // false = omit temperature (reasoning models)
  reasoningEffort: string | null; // low | medium | high, or null
  extraParams: Record<string, unknown>; // free-form pass-through params
  enabled: boolean;
  createdAt: string | null;
  /** MANUAL: typed in Settings. CATALOG: from the public model catalog, read-only. */
  source: 'MANUAL' | 'CATALOG';
}

export interface LlmModelInput {
  type: LlmType;
  name: string;
  label: string;
  pricingMode: Exclude<PricingMode, 'UNKNOWN'>;
  rates: Partial<Record<Exclude<TokenType, 'TOTAL'>, number>>;
  notBilled?: Exclude<TokenType, 'TOTAL'>[];
  outputTokenParam?: OutputTokenParam;
  supportsTemperature?: boolean;
  reasoningEffort?: string | null;
  extraParams?: Record<string, unknown>;
  enabled?: boolean;
}

export async function fetchLlmModels(): Promise<LlmModelView[]> {
  const res = await apiFetch('/api/llm-models');
  if (!res.ok) return throwResponse(res, 'Failed to load LLM models');
  return res.json();
}

export async function createLlmModel(input: LlmModelInput): Promise<LlmModelView> {
  const res = await apiFetch('/api/llm-models', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
  });
  if (!res.ok) return throwResponse(res, 'Failed to create LLM model');
  return res.json();
}

export async function updateLlmModel(id: string, input: LlmModelInput): Promise<LlmModelView> {
  const res = await apiFetch(`/api/llm-models/${encodeURIComponent(id)}`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
  });
  if (!res.ok) return throwResponse(res, 'Failed to update LLM model');
  return res.json();
}

export async function deleteLlmModel(id: string): Promise<void> {
  const res = await apiFetch(`/api/llm-models/${encodeURIComponent(id)}`, { method: 'DELETE' });
  if (!res.ok) await throwResponse(res, 'Failed to delete LLM model');
}

/** One model of the public catalog, as the file states it (ai-catalog/README.md). Rates in millicents per 1M. */
export interface CatalogModelView {
  modelId: string;
  provider: LlmType;
  displayName: string;
  aliases: string[];
  lifecycle: {
    status: 'ACTIVE' | 'DEPRECATED' | 'RETIRED';
    deprecationDate: string | null;
    retirementDate: string | null;
    successor: string | null;
  } | null;
  contextWindow: number | null;
  maxOutputTokens: number | null;
  capabilities: { tools: boolean; structuredOutput: boolean; imageInput: boolean; promptCache: boolean } | null;
  api: { outputTokenParam: 'MAX_TOKENS' | 'MAX_COMPLETION_TOKENS'; temperature: boolean; reasoningEffort: string | null } | null;
  pricing: {
    input: number | null;
    output: number | null;
    cacheRead: number | null;
    cacheWrite: number | null;
    cacheWrite1h: number | null;
    reasoning: number | null;
    notBilled: string[];
    sourceUrl: string | null;
    observedAt: string | null;
  } | null;
}

/** A catalog entry in Settings; shadowed when a manual model has its id or one of its aliases. */
export interface CatalogRowView {
  model: CatalogModelView;
  shadowed: boolean;
}

/** What the last accepted catalog file changed against the one before it. */
export interface CatalogChangeView {
  oldSha: string | null;
  newSha: string | null;
  added: string[];
  retired: string[];
  rePriced: { modelId: string; before: Record<string, unknown>; after: Record<string, unknown> }[];
}

/** The catalog in use and how the last read of its URL went. `url` is null when remote loading is off. */
export interface LlmCatalogView {
  url: string | null;
  source: 'bundled' | 'remote' | null;
  sha256: string | null;
  loadedAt: string | null;
  lastCheckedAt: string | null;
  lastSuccessAt: string | null;
  lastError: string | null;
  lastChange: CatalogChangeView | null;
  rows: CatalogRowView[];
}

export type CatalogRefreshOutcome = 'DISABLED' | 'NOT_MODIFIED' | 'UNCHANGED' | 'REPLACED' | 'INVALID' | 'FAILED';

export const llmCatalogKey = ['llm-catalog'] as const;

export async function fetchLlmCatalog(): Promise<LlmCatalogView> {
  const res = await apiFetch('/api/llm-catalog');
  if (!res.ok) return throwResponse(res, 'Failed to load the model catalog');
  return res.json();
}

/** "Reload now": reads the catalog URL on this instance; every instance follows a new file. */
export async function refreshLlmCatalog(): Promise<{ outcome: CatalogRefreshOutcome }> {
  const res = await apiFetch('/api/llm-catalog/refresh', { method: 'POST' });
  if (!res.ok) return throwResponse(res, 'Failed to reload the model catalog');
  return res.json();
}

// ---- dead-letter queue (cs.dlq) ----

export interface DlqEntry {
  id: string;
  kafkaKey: string | null;
  messageType: string;
  originalTopic: string;
  reason: string | null;
  payload: string; // may contain long encrypted ciphertext — truncate before rendering
  status: string;
  createdAt: string;
}

/**
 * A factory run's status, matching `factory_run_status_closed` — nine values, not eight.
 *
 * <b>This union is a compile-time claim about runtime JSON:</b> an unlisted `ReviewStatus` once fell into the
 * SUCCESS branch (`refused` as five green segments, a degraded run as "✓ clean"). So every consumer here treats an
 * unrecognised value as UNKNOWN — see `runStatusLabel`, `isRunUnfinished` and the test that drives one.
 */
export type RunStatus =
  | 'queued'
  | 'running'
  | 'succeeded'
  | 'failed'
  | 'cancelled'
  // The push gate refused the diff. Not a failure of the run -- the agent finished and produced
  // work the gate would not publish, which is a different thing an operator acts on differently.
  | 'push_gate_refused'
  // Published and never acknowledged. Deliberately NOT retried: the record may be on the topic.
  | 'dispatch_uncertain'
  | 'awaiting_delivery'
  // Finished, pushed nothing. An honest outcome, not an error.
  | 'delivered_nothing'
  | 'delivered_unfinished';

/** What a run was dispatched to do. `SPEC` and `PLAN` are M4 and are not produced yet. */
export type RunKind = 'BUILD' | 'FIX' | 'SPEC' | 'PLAN' | 'REVIEW' | 'RECONCILE' | 'FOLLOWUP';

/**
 * What a run cost, or the honest statement that nobody knows.
 *
 * `millicents` is null when unknown — not charged yet, not priceable, or no usage reported. The
 * server refuses to collapse that into zero (ADR-023) and `formatCost` renders it as an em dash,
 * so the distinction survives all the way to the screen.
 */
export interface RunCost {
  millicents: number | null;
}

/**
 * One row of the runs list. `reviewId` is set for a fix and for a review run (`REVIEW`, `RECONCILE`, `FOLLOWUP`);
 * `findingRef` only for a fix. Both are null for anything else.
 *
 * `prUrl` and `prError` are what came of proposing the branch. A run that pushed and could not be
 * proposed stays `succeeded` — the work IS on the remote — so without these two the row reads the
 * same whether a pull request opened or the proposal was refused. Both null on a fix run, which
 * proposes nothing because its change is already on one, and on a run that pushed nothing.
 */
export interface RunListEntry {
  runId: string;
  status: RunStatus;
  kind: RunKind;
  harness: string;
  model: string;
  branch: string;
  pushedRef: string | null;
  reviewId: string | null;
  findingRef: string | null;
  failureCause: string | null;
  startedAt: string | null;
  agentStartedAt: string | null;
  endedAt: string | null;
  cost: RunCost;
  prUrl: string | null;
  prError: string | null;
  /** Absent on standalone runs and older servers; these are observed held-build facts. */
  /** stepIndex (0-based) and stepTotal name the plan step a run built (M4 slice 3); null or absent for any other build. */
  publication?: { workItemId: string; checkpointHead: string | null; readyAt: string | null; activeWallSeconds: number | null;
    stepIndex?: number | null; stepTotal?: number | null } | null;
  /** Present exactly when a seat paid: the API price of its tokens, or a null figure when none is known. */
  listCost?: RunCost | null;
}

export interface RunFilter {
  status?: string;
  kind?: string;
  reviewId?: string;
  /** The first run of the page, counted from 0. */
  offset?: number;
  limit?: number;
}

/** One page of the runs list. `counts` holds runs per status over every run, whatever the filter. */
export interface RunPage {
  items: RunListEntry[];
  /** Runs the filter selects, on every page together. */
  total: number;
  offset: number;
  limit: number;
  counts: Record<string, number>;
}

/** What one runs-list page is read for; an empty string is no filter. */
export interface RunPageParams {
  status: string;
  kind: string;
  offset: number;
}

/** Every runs-list page. */
export const runKeys = {
  lists: () => ['runs', 'list'] as const,
  list: (params: RunPageParams) => ['runs', 'list', params] as const,
};

export interface RunSpend {
  priced: number;
  unpricedLines: number;
  tokensByType: Record<string, number>;
  listCost?: RunCost | null;
}

/** Rich detail read model; the list's common fields retain the same names and meaning. */
export interface RunView extends RunListEntry {
  // Which pool member paid for this run. Null on a run dispatched before a credential was recorded.
  credentialLabel: string | null;
  credentialType: string | null;
  // API_KEY or SUBSCRIPTION; absent from a server older than M3.5 part F, which only held API keys.
  credentialAuthMode?: string | null;
  providerType: string;
  workspace: string;
  slug: string;
  subject: string;
  attempt: number;
  baseBranch: string;
  baseCommit: string;
  pushedAs: string | null;
  unitId: string | null;
  taskSummary: string | null;
  blocked: { path: string; kind: string }[];
  failureDetail: string | null;
  spend: RunSpend;
}

export async function getRun(runId: string): Promise<RunView | null> {
  const res = await apiFetch(`/api/runs/${encodeURIComponent(runId)}`);
  if (res.status === 404) return null;
  if (!res.ok) return throwResponse(res, 'Failed to load run');
  return res.json();
}

export interface RunEvent {
  runId: string;
  sequence: number;
  at: string;
  kind: string;
  text: string;
  error: boolean;
}

export async function getRunTranscript(runId: string): Promise<RunEvent[]> {
  const res = await apiFetch(`/api/runs/${encodeURIComponent(runId)}/transcript`);
  if (res.status === 404) throw new Error('No such run');
  if (!res.ok) return throwResponse(res, 'Failed to load transcript');
  return res.json();
}

/** The newest harness review run of one review, read by the review page. Not a `runs` key: the live runs list owns those. */
export const runsForReviewKey = (reviewId: string) => ['review-runs', reviewId] as const;

/**
 * One page of the runs list, newest first. Filters are omitted when blank rather than sent empty — the server treats an
 * empty parameter as absent, and sending one anyway makes a cleared field look like a filter.
 */
export async function getRuns(filter: RunFilter = {}): Promise<RunPage> {
  const query = new URLSearchParams();
  if (filter.status) query.set('status', filter.status);
  if (filter.kind) query.set('kind', filter.kind);
  if (filter.reviewId) query.set('reviewId', filter.reviewId);
  if (filter.offset) query.set('offset', String(filter.offset));
  if (filter.limit) query.set('limit', String(filter.limit));
  const suffix = query.toString();
  const res = await apiFetch(`/api/runs${suffix ? `?${suffix}` : ''}`);
  if (!res.ok) return throwResponse(res, 'Failed to load runs');
  return res.json();
}
/** List dead-letter entries, newest first. `pending = false` returns replayed/discarded ones too. */
export const dlqKey = ['dlq', 'pending'] as const;

export async function getDlqEntries(pending = true): Promise<DlqEntry[]> {
  const res = await apiFetch(`/api/dlq?pending=${pending}`);
  if (!res.ok) return throwResponse(res, 'Failed to load dead-letter entries');
  return res.json();
}

/** Re-publish a dead-lettered message to its original topic and mark it replayed. */
export async function replayDlqEntry(id: string): Promise<DlqEntry> {
  const res = await apiFetch(`/api/dlq/${encodeURIComponent(id)}/replay`, { method: 'POST' });
  if (!res.ok) return throwResponse(res, 'Failed to replay dead-letter entry');
  return res.json();
}

/** Mark a dead-lettered message discarded — it will not be replayed. */
export async function discardDlqEntry(id: string): Promise<void> {
  const res = await apiFetch(`/api/dlq/${encodeURIComponent(id)}`, { method: 'DELETE' });
  if (!res.ok) await throwResponse(res, 'Failed to discard dead-letter entry');
}

// ---- attention (operator-facing conditions needing action) ----

/** One operator-facing condition that is true right now. Mirrors the backend AttentionView. */
export interface AttentionItem {
  code: string;
  severity: 'BLOCKING' | 'WARNING';
  subject: string | null;
  message: string;
  action: string | null;
  /**
   * An API path to POST to acknowledge this row, or null when it is not dismissable. Only rows
   * describing a past event no fix can clear carry one — a condition the operator can actually
   * repair must not be silenceable, or a broken system could be made to look healthy.
   */
  dismiss: string | null;
  /**
   * ISO-8601: the stored time of the newest fact behind the row, never the server's clock at evaluation. Null when
   * nothing stored says when the condition arose (a configuration condition), and absent on a synthesized row.
   */
  since?: string | null;
}

/** Acknowledge one row. The server decides what that means; the UI just posts where it was told. */
export async function dismissAttention(path: string): Promise<void> {
  const res = await apiFetch(path, { method: 'POST' });
  if (!res.ok) throw new Error(`Dismiss failed: ${res.status}`);
}

export async function fetchAttention(): Promise<AttentionItem[]> {
  const res = await apiFetch('/api/attention');
  if (!res.ok) throw new Error(`Attention request failed: ${res.status}`);
  return res.json();
}

/** The gateway's own feed. Served by a different service, so it can fail independently. */
export async function fetchWebhookAttention(): Promise<AttentionItem[]> {
  const res = await apiFetch('/gw/webhook-repos/attention');
  if (!res.ok) throw new Error(`Webhook attention request failed: ${res.status}`);
  return res.json();
}

// ---- prompts (per-kind system/body templates, with a locked suffix + variable palette) ----

/** One `{{name}}` slot the body may reference — clickable in the editor's palette. */
export interface PromptVariable {
  name: string;
  required: boolean;
  fenced: boolean;
  maxTokens: number;
  description: string;
}

// The deployment-wide scope every prompt endpoint defaults to. Mirrors the orchestrator's
// PromptScope.GLOBAL — everything else is a "workspace/slug" repository scope.
export const GLOBAL_SCOPE = '*';

// Which row actually supplied a PromptView's system/body: this scope's own override, a fallback
// to the global override, or the built-in default. Not derivable from `customized` alone once a
// repo scope exists — a repo scope showing global's text is `customized: true` either way.
export type PromptInheritance = 'repo' | 'global' | 'default';

export interface PromptView {
  kind: string;
  scope: string; // the scope this view was resolved at (GLOBAL_SCOPE or "workspace/slug")
  inheritedFrom: PromptInheritance;
  customized: boolean; // false = showing the built-in default (not a stored override)
  system: string;
  body: string;
  updatedAt: string | null;
  palette: PromptVariable[];
  lockedSuffixPreview: string; // always appended server-side — shown read-only, never editable
  // Drift: baseKnown=false means this row predates ancestor tracking, so drift is unknown --
  // never treat that as "up to date". When baseKnown, baseSystem/baseBody are the ancestor
  // recorded at last save and currentDefaultSystem/currentDefaultBody are what ships now.
  baseKnown: boolean;
  defaultDrifted: boolean;
  currentDefaultSystem: string;
  currentDefaultBody: string;
  baseSystem: string | null;
  baseBody: string | null;
}

/** The assembled text a real review call would send, with variable slots annotated. */
export interface PromptPreview {
  system: string;
  user: string;
  errors: string[];
  // The review this was rendered against, or null for the annotated (no-data) preview.
  sampleReviewId: string | null;
  // Why a requested sample could not be rendered — shown beside the annotated fallback so an
  // empty-looking panel is never mistaken for a broken preview.
  unavailableReason: string | null;
}

export const promptsKey = (scope: string) => ['prompts', scope] as const;
export const promptKey = (kind: string, scope: string) => ['prompt', kind, scope] as const;
export const promptScopesKey = ['prompt-scopes'] as const;

export async function fetchPrompts(scope: string = GLOBAL_SCOPE): Promise<PromptView[]> {
  const res = await apiFetch(`/api/prompts?scope=${encodeURIComponent(scope)}`);
  if (!res.ok) return throwResponse(res, 'Failed to load prompts');
  return res.json();
}

export async function fetchPrompt(kind: string, scope: string = GLOBAL_SCOPE): Promise<PromptView> {
  const res = await apiFetch(`/api/prompts/${encodeURIComponent(kind)}?scope=${encodeURIComponent(scope)}`);
  if (!res.ok) return throwResponse(res, 'Failed to load prompt');
  return res.json();
}

/** Repositories this deployment has reviewed -- the scopes a prompt override can be written at. */
export async function fetchPromptScopes(): Promise<string[]> {
  const res = await apiFetch('/api/prompts/scopes');
  if (!res.ok) return throwResponse(res, 'Failed to load prompt scopes');
  return res.json();
}

/**
 * A rejected save's 400 body is a JSON array of validation messages (the orchestrator's
 * `PromptResource#badRequest` sets the raw list as the entity — not wrapped in an object).
 * Join them into one readable message; any other shape (HTML error page, empty body) falls
 * back to the generic single-line message like the rest of this file's error handling.
 */
async function saveErrorMessage(res: Response): Promise<string> {
  const fallback = `Failed to save prompt (${res.status})`;
  try {
    const text = (await res.text()).trim();
    if (!text) return fallback;
    const contentType = res.headers.get('content-type') ?? '';
    if (contentType.includes('text/html') || text.startsWith('<')) return fallback;
    try {
      const parsed = JSON.parse(text);
      if (Array.isArray(parsed) && parsed.length > 0 && parsed.every((m) => typeof m === 'string')) {
        return parsed.join('\n');
      }
    } catch {
      // Not a JSON array of messages — fall through and show the raw text below.
    }
    return text.length > 300 ? `${text.slice(0, 300)}…` : text;
  } catch {
    return fallback;
  }
}

export async function savePrompt(
  kind: string, system: string, body: string, scope: string = GLOBAL_SCOPE,
): Promise<PromptView> {
  const res = await apiFetch(`/api/prompts/${encodeURIComponent(kind)}?scope=${encodeURIComponent(scope)}`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ system, body }),
  });
  if (!res.ok) throw new Error(await saveErrorMessage(res));
  return res.json();
}

/** Reset a kind back to its built-in default. Callers must re-fetch to get the default text. */
export async function resetPrompt(kind: string, scope: string = GLOBAL_SCOPE): Promise<void> {
  const res = await apiFetch(`/api/prompts/${encodeURIComponent(kind)}?scope=${encodeURIComponent(scope)}`, {
    method: 'DELETE',
  });
  if (!res.ok) await throwResponse(res, 'Failed to reset prompt');
}

/**
 * Keep the customization, stop reporting drift: re-stamp the ancestor to what ships now. The
 * operator's saved system/body text is untouched -- callers must re-fetch to see the cleared
 * drift flags. Deliberately not a `resetPrompt` variant -- reset discards the customization,
 * this preserves it.
 */
export async function acceptPromptDefault(kind: string, scope: string = GLOBAL_SCOPE): Promise<void> {
  const res = await apiFetch(
    `/api/prompts/${encodeURIComponent(kind)}/accept-default?scope=${encodeURIComponent(scope)}`,
    { method: 'POST' },
  );
  if (!res.ok) await throwResponse(res, 'Failed to accept current default');
}

export async function previewPrompt(
  kind: string, system: string, body: string, reviewId?: string, scope: string = GLOBAL_SCOPE,
): Promise<PromptPreview> {
  const res = await apiFetch(`/api/prompts/${encodeURIComponent(kind)}/preview?scope=${encodeURIComponent(scope)}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ system, body, reviewId }),
  });
  if (!res.ok) return throwResponse(res, 'Failed to preview prompt');
  return res.json();
}

// ---- review context (assembled context blob + live PR description) ----

export interface ContextItem {
  kind: string;
  title: string;
  body: string;
  uri: string | null;
}

export interface ReviewContext {
  items: ContextItem[];
  contributingSources: string[];
  missingSources: string[];
}

const seg = (s: string) => encodeURIComponent(s);

/** What the model was given for this review — read from the stored blob, never re-resolved. */
export const reviewContextKey = (workspace: string, slug: string, pr: number, sha: string) =>
  ['review-context', workspace, slug, pr, sha] as const;
export const prDescriptionKey = (workspace: string, slug: string, pr: number, sha: string) =>
  ['pr-description', workspace, slug, pr, sha] as const;

export async function fetchReviewContext(
  workspace: string,
  slug: string,
  pr: number,
): Promise<ReviewContext> {
  const res = await apiFetch(`/wk/review-context/${seg(workspace)}/${seg(slug)}/${pr}`);
  if (!res.ok) return throwResponse(res, 'Failed to load context');
  return res.json();
}

/** The pull request's description as it stands NOW — fetched live, so it may have been edited. */
interface DescriptionResponse {
  description: string | null;
}

export async function fetchPrDescription(
  workspace: string,
  slug: string,
  pr: number,
): Promise<string | null> {
  const res = await apiFetch(`/api/reviews/${seg(workspace)}/${seg(slug)}/${pr}/description`);
  if (!res.ok) return throwResponse(res, 'Failed to load the description');
  const body: DescriptionResponse = await res.json();
  return body.description ?? null;
}

// --- Analytics (P4 / FR-11) -------------------------------------------------

/**
 * Headline numbers for one lens.
 *
 * `dismissalRate` and `medianRoundsToResolve` are nullable on purpose: a rate of 0
 * asserts "this team dismisses nothing", which is a claim about them, while null says
 * nothing has been judged yet. The same distinction the nullable verdict rests on.
 */
export interface AnalyticsTotals {
  findings: number;
  judged: number;
  dismissed: number;
  resolved: number;
  dismissalRate: number | null;
  medianRoundsToResolve: number | null;
  reviews: number;
  suppressed: number;
}

/** One severity/category cell. `category` is null for findings the model did not label. */
export interface AnalyticsBreakdown {
  severity: string;
  category: string | null;
  raised: number;
  dismissed: number;
  resolved: number;
  unjudged: number;
}

export interface AnalyticsLens {
  totals: AnalyticsTotals;
  breakdown: AnalyticsBreakdown[];
}

/**
 * The caller's own activity.
 *
 * `linked: false` is a THIRD state beside empty and error — "we do not know who you
 * are", not "you have done nothing". Rendering it as an empty chart would be the
 * ADR-025 `refused` incident again, where a missing case defaulted into the
 * reassuring branch.
 */
export interface MyActivity {
  linked: boolean;
  /**
   * EVERY SCM account the caller owns, not one. A developer is routinely a GitHub id, a
   * GitLab id and a Bitbucket UUID at once, and reporting the first showed an arbitrary
   * slice of their work under the heading 'my activity'.
   */
  identities: OperatorIdentityLink[];
  totals: AnalyticsTotals | null;
  breakdown: AnalyticsBreakdown[];
}

/** An SCM account this deployment has actually reviewed — what an admin picks from. */
export interface ObservedAuthor {
  providerType: string;
  authorId: string;
  displayName: string;
  reviews: number;
}

export interface OperatorIdentityLink {
  oidcSubject: string;
  providerType: string;
  authorId: string;
  /**
   * The login the forge reported when the operator signed in to prove the account (V116). Null for
   * a link an admin made by hand. Shown, never keyed on; the server never sends an email here.
   * Optional because a link the dashboard sends has none.
   */
  authorHandle?: string | null;
}

export const analyticsOverviewKey = ['analytics', 'overview'] as const;
export const analyticsReposKey = ['analytics', 'repos'] as const;
export const analyticsRepoKey = (workspace: string, slug: string) => ['analytics', 'repo', workspace, slug] as const;
export const myActivityKey = ['my-activity'] as const;

export async function fetchAnalyticsOverview(): Promise<AnalyticsLens> {
  const res = await apiFetch('/api/analytics/overview');
  if (!res.ok) throw new Error(`Analytics overview failed: ${res.status}`);
  return res.json();
}

/**
 * A repository with findings, and the two counts that make the name read as a repository.
 *
 * A bare `owner/name` string was read as a pull-request title on a real deployment — there was
 * nothing beside it to say otherwise.
 */
export interface AnalyticsRepository {
  repo: string;
  /** Always sent; the badge is shown only when the list spans more than one platform. */
  providerType: string;
  reviews: number;
  findings: number;
}

export async function fetchAnalyticsRepos(): Promise<AnalyticsRepository[]> {
  const res = await apiFetch('/api/analytics/repos');
  if (!res.ok) throw new Error(`Analytics repositories failed: ${res.status}`);
  return res.json();
}

export async function fetchAnalyticsRepo(workspace: string, slug: string): Promise<AnalyticsLens> {
  const res = await apiFetch(
    `/api/analytics/repos/${encodeURIComponent(workspace)}/${encodeURIComponent(slug)}`,
  );
  if (!res.ok) throw new Error(`Analytics repository failed: ${res.status}`);
  return res.json();
}

export async function fetchMyActivity(): Promise<MyActivity> {
  const res = await apiFetch('/api/analytics/me');
  if (!res.ok) throw new Error(`My activity failed: ${res.status}`);
  return res.json();
}

export async function fetchOperatorCandidates(): Promise<ObservedAuthor[]> {
  const res = await apiFetch('/api/operator-identities/candidates');
  if (!res.ok) throw new Error(`Author candidates failed: ${res.status}`);
  return res.json();
}

/** Operator links, observed authors and seen operators: the People tab reads them together. */
export const operatorsKey = ['operators'] as const;

export async function fetchOperatorIdentities(): Promise<OperatorIdentityLink[]> {
  const res = await apiFetch('/api/operator-identities');
  if (!res.ok) throw new Error(`Operator identities failed: ${res.status}`);
  return res.json();
}

export async function linkOperatorIdentity(link: OperatorIdentityLink): Promise<void> {
  const res = await apiFetch('/api/operator-identities', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(link),
  });
  if (!res.ok) throw new Error((await res.text()) || `Link failed: ${res.status}`);
}

export async function unlinkOperatorIdentity(
  oidcSubject: string,
  providerType: string,
): Promise<void> {
  const res = await apiFetch(
    `/api/operator-identities/${encodeURIComponent(oidcSubject)}/${encodeURIComponent(providerType)}`,
    { method: 'DELETE' },
  );
  if (!res.ok) throw new Error(`Unlink failed: ${res.status}`);
}

/** Someone who has signed in to this dashboard — what an admin picks instead of typing a subject. */
export interface SeenOperator {
  subject: string;
  username: string;
  displayName: string;
}

export async function fetchSeenOperators(): Promise<SeenOperator[]> {
  const res = await apiFetch('/api/operator-identities/operators');
  if (!res.ok) throw new Error(`Operators failed: ${res.status}`);
  return res.json();
}

// --- Proving an SCM account by signing in (FR-11) ---------------------------

/** One platform an operator may prove an account on, and whether they already have. */
export interface ConnectablePlatform {
  providerType: string;
  configured: boolean;
  linked: boolean;
  authorId: string;
}

/**
 * The OAuth application an operator signs into.
 *
 * `redirectUri` is computed by the server from the request, so it is the address an admin must
 * register on the platform — there is nothing for them to work out and nothing to keep in step.
 */
export interface ScmOAuthApp {
  providerType: string;
  webBaseUrl: string | null;
  apiBaseUrl: string | null;
  clientId: string;
  hasSecret: boolean;
  connectable: boolean;
  redirectUri: string;
}

export const connectablePlatformsKey = ['connectable-platforms'] as const;

export async function fetchConnectablePlatforms(): Promise<ConnectablePlatform[]> {
  const res = await apiFetch('/api/operator-connect');
  if (!res.ok) throw new Error(`Connect options failed: ${res.status}`);
  return res.json();
}

/**
 * Where to send the whole window to start a sign-in.
 *
 * Not fetched: the server answers with a redirect to the platform, and a cross-origin redirect is
 * an opaque failure to `fetch`. The same reason the dashboard's own login is a navigation.
 */
export function connectStartUrl(providerType: string): string {
  return `/api/operator-connect/${encodeURIComponent(providerType)}/start`;
}

export const scmOAuthAppsKey = ['scm-oauth-apps'] as const;

export async function fetchScmOAuthApps(): Promise<ScmOAuthApp[]> {
  const res = await apiFetch('/api/scm-oauth-apps');
  if (!res.ok) throw new Error(`OAuth apps failed: ${res.status}`);
  return res.json();
}

/** A blank `clientSecret` keeps the stored one — sending '' would wipe a working credential. */
export async function saveScmOAuthApp(app: {
  providerType: string;
  webBaseUrl: string;
  apiBaseUrl: string;
  clientId: string;
  clientSecret: string;
}): Promise<void> {
  const res = await apiFetch('/api/scm-oauth-apps', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(app),
  });
  if (!res.ok) throw new Error((await res.text()) || `Save failed: ${res.status}`);
}

export async function deleteScmOAuthApp(providerType: string): Promise<void> {
  const res = await apiFetch(`/api/scm-oauth-apps/${encodeURIComponent(providerType)}`, {
    method: 'DELETE',
  });
  if (!res.ok) throw new Error(`Delete failed: ${res.status}`);
}

// --- Learned memory (P4 / FR-10) --------------------------------------------

export interface LearnedPreference {
  id: number;
  scopeType: string;
  scopeValue: string;
  category: string;
  pathGlob: string;
  severity: string;
  state: 'PROPOSED' | 'APPROVED' | 'REJECTED';
  evidenceTotal: number;
  evidenceDismissed: number;
  /**
   * How many distinct reviews the evidence spans. Ten dismissals by one author on one
   * pull request look identical to ten across ten teams without it -- and an ACKNOWLEDGED
   * verdict comes from the model reading that author's own reply, so the evidence is
   * manufacturable by the person it would benefit.
   */
  evidenceReviews: number;
}

/**
 * The bar a proposal had to clear, carried so the card can show it beside the score.
 * A proposal whose threshold is invisible is a conclusion nobody can weigh — the rung-2
 * gate's failure, where a null from a corpus too thin to speak looked like a result.
 */
export interface MemoryThresholds {
  minEvidence: number;
  minDismissedPercent: number;
}

export interface MemoryView {
  preferences: LearnedPreference[];
  thresholds: MemoryThresholds;
}

export const memoryKey = ['memory'] as const;

export async function fetchMemory(): Promise<MemoryView> {
  const res = await apiFetch('/api/memory/preferences');
  if (!res.ok) throw new Error(`Learned memory failed: ${res.status}`);
  return res.json();
}

export async function decidePreference(
  id: number,
  action: 'approve' | 'reject' | 'revoke',
): Promise<void> {
  const res = await apiFetch(`/api/memory/preferences/${id}/${action}`, { method: 'POST' });
  if (!res.ok) throw new Error(`Could not ${action} the preference: ${res.status}`);
}

export async function rescanMemory(): Promise<number> {
  const res = await apiFetch('/api/memory/preferences/rescan', { method: 'POST' });
  if (!res.ok) throw new Error(`Rescan failed: ${res.status}`);
  return (await res.json()).proposed as number;
}

// ---- Harness credential pool (the keys a factory run calls the model with, FR-F12) ----

/** A pool member as the API returns it. There is no field for a key: a read can never carry one. */
export interface HarnessCredentialView {
  id: string;
  label: string;
  type: string;
  baseUrl: string;
  enabled: boolean;
  /** When a rate limit lifts; null when none is in force. */
  rateLimitedUntil: string | null;
  /** When the vendor refused the key. Only an operator clears this. */
  rejectedAt: string | null;
  lastUsedAt: string | null;
  /** How this member pays: an API key, or a signed-in subscription seat. Both are shared by builds. */
  authMode?: 'API_KEY' | 'SUBSCRIPTION';
  /** False for a seat whose account is unknown: it is never used until it is signed in again. */
  identified?: boolean;
}

export interface NewHarnessCredential { label: string; type: string; baseUrl: string; apiKey: string }

export const harnessCredentialsKey = ['harness-credentials'] as const;

export async function fetchHarnessCredentials(): Promise<HarnessCredentialView[]> {
  const res = await apiFetch('/api/harness-credentials');
  if (!res.ok) return throwResponse(res, 'Failed to load the harness credential pool');
  return res.json();
}

/** One cap's reading: `used` is null when the ledger could not be read, `cap` null when no cap is set. */
export interface UsageCap { used: number | null; cap: number | null }

export interface UsageCaps {
  windowMinutes: number;
  ledgerReadable: boolean;
  calls: UsageCap;
  spendMillicents: UsageCap;
  returnsNotBefore: string | null;
}

export interface UsageSpend {
  api: { millicents: number | null; calls: number | null; unknownCostCalls: number | null };
  seats: { calls: number | null };
}

/** The limits a seat's vendor reported, as named numbers (percent used, reset times); null when it reported none. */
export interface UsageSeatReport { observedAt: string; numbers: Record<string, number> }

export interface UsageSeat {
  id: string;
  label: string;
  harness: string;
  enabled: boolean;
  identified: boolean;
  restingUntil: string | null;
  rejectedAt: string | null;
  lastUsedAt: string | null;
  usage: UsageSeatReport | null;
}

export interface UsageView { asOf: string; caps: UsageCaps; spend: UsageSpend; seats: UsageSeat[] }

export const usageKey = ['usage'] as const;

export async function fetchUsage(): Promise<UsageView> {
  const res = await apiFetch('/api/usage');
  if (!res.ok) return throwResponse(res, 'Failed to load usage');
  return res.json();
}

export async function addHarnessCredential(input: NewHarnessCredential): Promise<HarnessCredentialView> {
  const res = await apiFetch('/api/harness-credentials', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
  });
  if (!res.ok) return throwResponse(res, 'Failed to add the harness credential');
  return res.json();
}

async function credentialAction(id: string, path: string, method: string, failure: string): Promise<void> {
  const res = await apiFetch(`/api/harness-credentials/${encodeURIComponent(id)}${path}`, { method });
  if (!res.ok) return throwResponse(res, failure);
}

export const disableHarnessCredential = (id: string) => credentialAction(id, '', 'DELETE', 'Failed to switch the credential off');
export const enableHarnessCredential = (id: string) => credentialAction(id, '/enable', 'POST', 'Failed to switch the credential on');
export const clearHarnessCredentialRejection = (id: string) => credentialAction(id, '/clear-rejection', 'POST', 'Failed to clear the rejection');
export const restHarnessCredential = (id: string) => credentialAction(id, '/rest', 'POST', 'Failed to rest the credential');

/** DELETED: gone. ERASED: a run used it, so its secret is erased and only its name stays, for that run. */
export async function deleteHarnessCredential(id: string): Promise<'DELETED' | 'ERASED'> {
  const res = await apiFetch(`/api/harness-credentials/${encodeURIComponent(id)}/delete`, { method: 'POST' });
  if (!res.ok) return throwResponse(res, 'Failed to delete the credential');
  return (await res.json()).outcome;
}

/**
 * A subscription sign-in in progress (M3.5 part F).
 *
 * <p>None of these fields is a secret. The code authorises nothing on its own — only the account
 * holder can approve it, and only the unit that started the flow can collect the result — which is
 * why it can be shown on a screen at all.
 */
export interface HarnessSignInView {
  id: string;
  label: string;
  harness: string;
  state: 'PENDING' | 'PROMPTED' | 'COMPLETE' | 'FAILED';
  verificationUri: string | null;
  userCode: string | null;
  expiresAt: string | null;
  reason: string | null;
  credentialId: string | null;
  /** The current step token, or null before a worker took the sign-in. */
  step?: string | null;
  /** When the current step began (server time). */
  stepAt?: string | null;
}

export async function startHarnessSignIn(label: string, harness: string): Promise<HarnessSignInView> {
  const res = await apiFetch('/api/harness-credentials/sign-in', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ label, harness }),
  });
  if (!res.ok) {
    // A refusal is a rule with a name, so the screen can say which one rather than showing a status.
    const body = await res.text();
    try { throw new Error((JSON.parse(body) as { reason?: string }).reason ?? body); }
    catch (parsed) { throw parsed instanceof Error ? parsed : new Error(body); }
  }
  return res.json();
}

export async function fetchHarnessSignIn(id: string): Promise<HarnessSignInView> {
  const res = await apiFetch(`/api/harness-credentials/sign-in/${encodeURIComponent(id)}`);
  if (!res.ok) return throwResponse(res, 'Failed to read the sign-in');
  return res.json();
}

/** The one in flight for this harness, or null. A reopened screen finds it instead of starting a second. */
export async function fetchHarnessSignInProgress(harness: string): Promise<HarnessSignInView | null> {
  const res = await apiFetch(`/api/harness-credentials/sign-in?harness=${encodeURIComponent(harness)}`);
  if (res.status === 204) return null;
  if (!res.ok) return throwResponse(res, 'Failed to read the sign-in');
  return res.json();
}

export async function cancelHarnessSignIn(id: string): Promise<void> {
  const res = await apiFetch(`/api/harness-credentials/sign-in/${encodeURIComponent(id)}`, { method: 'DELETE' });
  if (!res.ok) return throwResponse(res, 'Failed to cancel the sign-in');
}
