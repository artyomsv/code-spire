import type { WorkItemSummary } from './workItemTypes';
import type { LimitNumbers, LimitRef } from './raiseLimitsApi';
import type { Preparation, WorkBuild, WorkControl, WorkExecution } from './workPreparationApi';

export interface WorkItemDetail extends WorkItemSummary {
  /** All deliveries verified at external closure, including earlier attempts. */
  closureDeliveries?: { number: number; url: string; merged: boolean }[] | null;
  /** History proves a stale land stop. The command also checks live evidence. */
  landRecoverable?: boolean;
  control?: WorkControl | null;
  preparation?: Preparation | null;
  /** The short names of the tools that the preparation bound, by id. Null in lists, absent from an older server. */
  toolNames?: Record<string, string> | null;
  /** The factory writes this item's specification and plan (M4 slice 3): readmit may regenerate them. */
  generated?: boolean;
  pushObservedAfterStop?: boolean;
  builds?: WorkBuild[];
  /** The newest pull request of this attempt, also while a later build runs; absent from an older server. */
  pullRequest?: WorkExecution['pullRequest'];
  /** What the server read of it last; null before the first read, absent from an older server. */
  pullRequestState?: PullRequestState | null;
  /** What the factory pushed to it in this attempt, the oldest first; absent from an older server. */
  pushes?: DeliveredPush[] | null;
  /** The factory takes the next step by itself, so no person is asked for anything. The server decides; absent from an older one. */
  preparing?: boolean;
  /**
   * Set while the item is stopped at a limit that an admin can raise. `limit` is null when the limits allow it to go on
   * again; `buildKeptUntil` is when its finished build is given up at the latest; the read of the raise says
   * whether it was ended already. Absent from an older server.
   */
  limitStop?: { limit: string | null; buildKeptUntil: string | null } | null;
  /** What the factory does by itself with an item it handed over; null in every other state, absent from an older server. */
  automaticRetry?: AutomaticRetryView | null;
  /** Draft starts in this generation, ordered within each phase. Older servers omit this. */
  draftRetries?: DraftRetryPhase[] | null;
  /** Null when the item does not wait for a build slot; absent from an older server. */
  queue?: import('./factoryQueueApi').QueuePlace | null;
  /** `runs` counts the builds of the plan, `repairs` those that change its open pull request. `repairs` is absent from an older server. */
  progress?: { execution?: WorkExecution | null; runs?: number; repairs?: number; wallSeconds?: number; costMillicents?: number; calls?: number; usageUnknown?: boolean };
  /** The repairs this item may have, granted ones included; null when its history cannot be read, absent from an older server. */
  maxRepairs?: number | null;
  effectiveLimits?: import('./workPolicyApi').Limits;
  admittedLimits?: import('./workPolicyApi').Limits;
  gate?: import('./approvalsApi').Gate | null;
  refusalDecision?: import('./refusalApi').RefusalDecision | null;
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
   * channel its resolver answered on; a command (Stop, Retry land) carries its operator and note.
   */
  events: WorkItemMilestone[];
  /** The operators this item names, as they last signed in: never an email (live land acceptance, issue #62). */
  operators?: WorkOperator[];
}

/** `request` is the id of the review fix round that it belongs to; null for the other kinds. `landFix` is why it needed a land fix later. */
export interface DeliveredPush { head: string; runId: string; kind: 'BUILD' | 'REVIEW_FIX' | 'LAND_FIX'; request: string | null; at: string; landFix: string | null;
  /** The steps of the plan that a build holds. Absent from an older server, and null for a repair or a plan built as one step. */
  planSteps?: number | null }

/**
 * A pull request as the forge had it at `readAt`. The server reads it every 2 minutes while the item delivers, waits for its
 * review or lands, so it can be old. `draft`, `conflict`, `checks` and `size` are null when the read did not say.
 */
export interface PullRequestState {
  number: number; state: 'open' | 'closed'; merged: boolean; draft: boolean | null;
  headSha: string; headBranch: string; baseBranch: string; conflict: boolean | null;
  /** `failed` stops at 20. `inconclusive` ended without a verdict, a skipped or a neutral check. Both are part of `done`.
   *  With the state `INCOMPLETE` there are more checks than were read. */
  checks: { state: string; done: number; total: number; failed: number; inconclusive: number } | null;
  size: { additions: number; deletions: number; changedFiles: number; commits: number; openedAt: string | null } | null;
  readAt: string;
  /** Absent from an older server, and null when the read did not say or the stored title cannot be opened. */
  title?: string | null;
  mergedAt?: string | null;
}

/** `waitsFor` holds `conflict`, `status`, `base_files`, `review` or `land`. `change` and `at` are of the repair that was made, for `used`. */
export interface AutomaticRetryView { state: 'waiting' | 'used' | 'limit' | 'person'; waitsFor: string[]; change: string | null; at: string | null; busy?: boolean }

export interface WorkItemMilestone {
  sequence: number; type: string; reason: string; occurredAt: string; phase?: string; workflowStatus?: string;
  attemptId?: string | null; gateId?: string | null; gateState?: string | null; resolver?: string | null; generation?: number;
  gateArtifact?: string | null; gateChannel?: string | null; operator?: string | null; note?: string | null;
  /** What a raise of the limits changed; only on LIMITS_RAISED. */
  raise?: WorkItemRaise | null;
}

/** `extraRuns` is the total of all builds of the plan granted to the item, `extraRepairs` of all repairs. `profiles` are all that the labels selected then; it may be empty. */
export interface WorkItemRaise {
  from: LimitNumbers; to: LimitNumbers; adopted: boolean; extraRuns: number; extraRepairs: number; profiles: LimitRef[]; ceiling: LimitRef | null;
}

/** A signed-in operator: the stable OIDC subject and the names they last signed in with. */
export interface WorkOperator { subject: string; username: string; displayName: string }

/** One failed or not-code check, as GitHub reported it. */
export interface LandFailedCheck { name: string; conclusion: string; title: string; summary: string; annotations: string[] }

/** The head's checks reduced to one verdict; `done` of `total` have finished. */
export interface LandChecks { state: 'PASSED' | 'PENDING' | 'FAILED' | 'NOT_CODE'; done: number; total: number; failed: LandFailedCheck[] }

/** A review thread that approving land resolves. `document` says that its finding does not block because it is in a document. */
export interface LandThread { ref: string; loc: string; severity: string; document: boolean }

export type LandBlockRule = 'UNRESOLVED_THREADS' | 'CHANGES_REQUESTED' | 'MISSING_APPROVAL' | 'CODE_OWNER' | 'REQUIRED_CHECK' | 'BRANCH_RULES';

/** One rule that holds the merge. `required` is false when GitHub did not say that the branch demands it. */
export interface LandBlock { rule: LandBlockRule; required: boolean; have: number | null; need: number | null; items: { name: string; url: string | null }[] }

/** What blocks the merge on GitHub, and the rules that could not be read: those are unknown, never met. */
export interface LandBlocks { found: LandBlock[]; unread: LandBlockRule[] }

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
  /** The counted fixes and those that may still start: the repository's fix attempts, held to the repairs this item has left. */
  attemptsAllowed: number;
  /** A land fix is building, verifying, delivering or being reviewed; readmit would open a second pull request. */
  fixInProgress: boolean;
  /** Land handed the item to the operator: Retry land is available. The server decides, from its own reasons. */
  handedOver: boolean;
  /** Legacy land-specific flag. Work-item Stop depends on workflow status. */
  stoppable: boolean;
  /**
   * The reviewer's open threads that approving here resolves: of the open land decision, else of the attempt shown. Null when
   * none were recorded or the approval did not show them; none is resolved then.
   */
  threads?: LandThread[] | null;
  /** How many of them this attempt resolved. */
  threadsResolved?: number;
  /** Why GitHub blocked the merge; null when nobody asked. */
  blocks?: LandBlocks | null;
}

export interface DraftRetryPhase {
  phase: 'spec' | 'plan';
  used: number;
  limit: number;
  earliestStart: string | null;
  attempts: {
    attemptId: string;
    runId: string | null;
    origin: 'original' | 'validation' | 'transient';
    outcome: string;
    cause: string | null;
  }[];
}
