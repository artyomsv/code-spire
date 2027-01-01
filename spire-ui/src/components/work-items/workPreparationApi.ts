import { apiFetch } from '../../auth';
import { workRefusal } from './workReasons';

export interface WorkControl {
  operator: string | null;
  note: string | null;
  observedHead: string | null;
  takeover?: { login: string | null; action: string } | null;
}

export interface Artifact {
  /** Where the text came from. A composed artifact keeps the ticket it was composed from. */
  location: { ref: { type: string; origin: string; projectId: string; issueId: string }; issueKey: string; link: string };
  sha256: string;
  /** TRACKER: the live ticket body. STORED: bytes this deployment composed and kept. */
  origin?: 'TRACKER' | 'STORED';
  storedId?: string | null;
}
export interface Preparation {
  specification: Artifact; plan: Artifact; baseBranch: string; baseCommit: string; harness: string; model: string; registeredBy: string;
  /** API_KEY or SUBSCRIPTION. Part of what an approval binds; absent on a preparation older than that. */
  payWith?: 'API_KEY' | 'SUBSCRIPTION';
  /** The checks a verify runs, copied and bound with the preparation (M4). Absent before version 5. */
  verifyCommands?: string[];
  verifyTimeoutSeconds?: number;
  /** The image of each check, in the order of the commands; empty when no check has tools. Absent on an older server. */
  checkImages?: { base: string | null; blocks: { id: string }[] }[];
  /** What the build's agent may open on the internet; bound when it is set. */
  agentInternet?: import('./agentInternet').AgentInternet | null;
  /** The agent image the build and its checks run in, by its listed name; bound when it is set. */
  toolchain?: string | null;
  /** 6 for a plan the factory wrote and builds step by step (M4 slice 3); absent on an older server. */
  bindingVersion?: number;
}
/** The preparation binding of a plan the factory wrote and builds step by step (M4 slice 3, WorkPreparation.STEPS_BINDING). */
export const STEPS_BINDING = 6;
export interface ArtifactReference { artifact: Artifact; title: string }
export interface WorkBuild {
  attemptId: string; state: string; runId: string | null; reason: string | null; generation: number;
  /** Why the delivery of this build waits, or null; absent from an older server. */
  deliveryReason?: string | null;
}
/** One verify attempt's result (M4). Only PASSED ever renders as a pass. */
export interface WorkVerification {
  attemptId: string;
  head: string;
  outcome: 'PASSED' | 'FAILED' | 'UNVERIFIED';
  reason: string | null;
  /** exitCode null: the check never ran to an exit (it did not start, or the time limit stopped it) */
  checks: { command: string; exitCode: number | null; wallMillis: number; outputTail: string }[];
}
/**
 * A build went on although its checks did not run. The result stays UNVERIFIED; this says who accepted it, when and why.
 * `resolver` is an operator's subject. All but `at` are null when nobody was asked: no check commands, verify `auto`.
 */
export interface WorkAcceptance { gateId: string | null; resolver: string | null; note: string | null; at: string }
export interface WorkExecution {
  runId: string;
  build: { workItemId: string; generation: number; buildAttemptId: string; preparationBinding: string };
  head: string;
  verificationAttempt: string | null;
  /** What the verify found (M4); null before a verify reported, absent from an older server. */
  verification?: WorkVerification | null;
  pullRequest: { number: number; url: string; draft: boolean | null } | null;
  reviewId: string | null;
  /** The merge the forge reported (M4 land); null until the item lands, absent from an older server. */
  landing?: WorkLanding | null;
  /** Set when an unverified result was let go on; null otherwise, absent from an older server. */
  acceptance?: WorkAcceptance | null;
}
/**
 * A merge of the item's pull request. `mergedBy` is 'factory' or the person's stable provider id. `method` is what the
 * factory sent; 'unknown' for a merge it did not make, since the forge does not report the method a person used.
 */
export interface WorkLanding {
  pullRequest: { number: number; url: string; draft: boolean | null };
  mergeCommit: string;
  method: 'merge' | 'squash' | 'rebase' | 'unknown';
  mergedBy: string;
  landedAt: string;
}
/**
 * A refusal is answered as `{reason, detail}`. The raw JSON used to reach the screen unchanged, so a
 * registration refused for a raw newline in the plan, for a stale specification digest, or for a
 * second step read the same: `409: {"reason":"single_step_plan_required"}`.
 */
async function read<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await apiFetch(path, init);
  if (!response.ok) {
    const body = await response.text();
    let refusal: { reason?: string; detail?: string } = {};
    try { refusal = JSON.parse(body) as typeof refusal; } catch { /* not a refusal the API shaped */ }
    throw new Error(refusal.reason ? workRefusal(refusal.reason, refusal.detail ?? null) : `${response.status}: ${body}`);
  }
  return response.json();
}
/** The harness names this deployment has an agent image for; anything else is refused at dispatch. */
export interface PreparationOptions {
  harnesses: string[];
  /** The harnesses that may pay with a subscription seat. */
  subscriptionHarnesses: string[];
  /** The harnesses that may run builds. */
  buildHarnesses: string[];
  reportedTypes: Record<string, string[]>;
}
export interface BranchHead { branch: string; commit: string }

export const resolveArtifact = (id: string, key: string) => read<ArtifactReference>(`/api/work-items/${encodeURIComponent(id)}/preparation/reference?key=${encodeURIComponent(key)}`);
/** What an approver is asked to approve, read from the tracker now, or the rule that makes it unusable. */
export interface PreparationEvidence {
  review?: import('./workDraftApi').PlanReview | null;
  reason: string | null; detail: string | null; specification: string | null; instruction: string | null;
  steps?: import('./workDraftApi').PlanStep[];
  operatorActions?: string[];
  /** The preparation binding or, for a reused generated plan decision, the plan digest. */
  binding?: string;
}
export const preparationEvidence = (id: string) => read<PreparationEvidence>(`/api/work-items/${encodeURIComponent(id)}/preparation/evidence`);
export const preparationOptions = (id: string) => read<PreparationOptions>(`/api/work-items/${encodeURIComponent(id)}/preparation/options`);
export const branchHead = (id: string, branch: string) =>
  read<BranchHead>(`/api/work-items/${encodeURIComponent(id)}/preparation/head?branch=${encodeURIComponent(branch)}`);
/** Composes this item's task again from its ticket, superseding an open decision. */
export const composePreparation = (id: string, expectedRevision: number) =>
  read<{ reason: string }>(`/api/work-items/${encodeURIComponent(id)}/preparation/compose?expectedRevision=${expectedRevision}`, { method: 'POST' });
export const registerPreparation = (id: string, input: Omit<Preparation, 'registeredBy'> & { expectedRevision: number }) =>
  read<{ reason: string }>(`/api/work-items/${encodeURIComponent(id)}/preparation`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(input) });

/** What a plan step's agent said it decided (M4 slice 3, §6.8): agent-written text, shown only as text. */
export interface StepSummary { decisions: string[]; alternativesRejected: string[]; deviations: string[] }
/** One plan step as the Build step shows it (§6.10). */
export interface StepRow {
  index: number;
  title: string;
  state: 'waiting' | 'building' | 'verifying' | 'passed' | 'empty' | 'failed' | 'refused' | 'omitted';
  /** The commit the step left; null while it has none. */
  head: string | null;
  /** recorded or summary_missing; null before the step's run was ready. */
  summaryState: string | null;
  summary: StepSummary | null;
}
/** `generation` is the attempt that the rows are of; absent from an older server. */
export interface WorkStepsView { rows: StepRow[]; generation?: number }
export const workSteps = (id: string) => read<WorkStepsView>(`/api/work-items/${encodeURIComponent(id)}/steps`);

/**
 * One finding a review fix batch was asked to fix, numbered as its prompt numbers it (artyomsv/code-spire#623). A batch fixes
 * every open finding; `blocking` says whether the repository's rule blocked on it.
 */
export interface ReviewFixTarget { number: number; key: string; severity: string; location: string; message: string; threadRef: string | null; blocking: boolean }
/** A target the fixer left, with the reason it gave. Agent-written text: shown as text, never as markup. */
export interface ReviewFixLeft { number: number; reason: string }
export interface OutstandingCheck { number: number; name?: string; cause?: string | null; explanation?: string }
/** One review fix batch: one round of the loop on the delivered pull request. */
export interface ReviewFixView {
  id: string;
  round: number;
  pullRequest: number;
  reviewedHead: string;
  fixedHead: string | null;
  state: 'fixing' | 'done' | 'handed' | 'ended' | 'ci_failed' | 'conflicted';
  /** `checks` may hold a merge conflict too: the target whose key is `conflict`. */
  targetKind: 'findings' | 'checks' | 'conflict';
  reason: string | null;
  note: string | null;
  targets: ReviewFixTarget[];
  left: ReviewFixLeft[];
  outstanding?: OutstandingCheck[];
  /** Delivered commit while this round awaits its fresh checks and review. */
  waitingHead?: string | null;
  stillOpen: number | null;
  sameModel: boolean;
  createdAt: string;
  /** The last run of the round. */
  runId: string | null;
  /** Every run of the round, a retried one included; absent from an older server. */
  runIds?: string[];
  verification: string | null;
  /** Set aside, so another round may take its commit; absent from an older server. */
  superseded?: boolean;
}
export interface PushOpportunity { generation: number; fixId: string; parkedAttemptId: string; revision: number }
export const pushAgain = (id: string, offer: PushOpportunity) =>
  read<{ reason: string }>(`/api/work-items/${encodeURIComponent(id)}/review-fixes/push-again`,
    { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(offer) });

/** The item's review fix state and rounds. `stoppable`: Stop (`/stop-land`) ends the item; readmit and resume are refused meanwhile. */
export interface ReviewFixesView { publishedReview?: boolean; inProgress: boolean; handedOver: boolean; stoppable: boolean; rounds: ReviewFixView[];
  /** The attempt that the rounds are of; absent from an older server. */
  generation?: number;
  sequence?: number;
  handoff?: { head: string; checks: OutstandingCheck[] } | null;
  pushAgain?: PushOpportunity | null;
  /** Set when the latest failed checks had logs longer than the CI log limit. */
  logNotice?: CheckLogNotice | null }
/** `largestBytes` is the real size of the largest log; null when GitHub did not say it. */
export interface CheckLogNotice { head: string; limitKib: number; logs: number; oversized: number; largestBytes: number | null }
export const workReviewFixes = (id: string) => read<ReviewFixesView>(`/api/work-items/${encodeURIComponent(id)}/review-fixes`);
