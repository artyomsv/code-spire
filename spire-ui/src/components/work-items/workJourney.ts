import type { WorkItemDetail, WorkItemSummary } from '../../api';
import { actorLabel } from '../actorsApi';
import { queueHint, queuePlace } from './workQueue';
import { FIX_STOP_CAUSES } from './reviewFixReasons';
import { landReason, workReason } from './workReasons';

/**
 * Where a work item stands, in the terms the list and the detail both draw.
 *
 * The backend reports a phase and a workflow status; a reader needs "which phases are done, where
 * did it stop, what comes next and who decides it". Kept free of React so the rules are tested once
 * and every screen draws the same answer.
 */
export const JOURNEY = ['intake', 'spec', 'plan', 'build', 'verify', 'deliver', 'review', 'land'] as const;
export type JourneyPhase = typeof JOURNEY[number];

/** Stopping a deleted or transferred issue leaves its original identity retired. */
export function retiredSource(item: WorkItemDetail): boolean {
  return item.workflowStatus === 'retired' || item.events.some(event => event.type === 'WORK_ITEM_RETIRED');
}

/** What a list row carries: the summary, plus the parts of the detail view the list endpoint also returns. */
export type WorkItemRow = WorkItemSummary & Partial<Pick<WorkItemDetail, 'effectiveModes' | 'progress' | 'gate' | 'preparationHealth' | 'generated' | 'builds' | 'queue' | 'preparing'>>;

/** How the current phase stands by its status. `ignored` is an item its policy does not run at this phase; `done` is past `land`. */
export type StatusStanding = 'waiting' | 'blocked' | 'running' | 'stopped' | 'failed' | 'ignored' | 'done';

/** `queued` is an active item whose work waits in the line for a build slot (`queuePlace`). */
export type Standing = StatusStanding | 'queued';

export type Cell = 'done' | `now-${Standing}` | 'later-auto' | 'later-ask' | 'later-off' | 'later-unknown';

export interface Filter {
  id: string;
  label: string;
  /** Empty selects All, which excludes not_eligible. */
  statuses: string[];
}

/**
 * The groups a reader triages by. "Needs you" is every status that waits on a person. The server files an item that waits
 * for the factory's own next step under `preparing`, so it is never among them.
 */
export const FILTERS: Filter[] = [
  { id: 'all', label: 'All', statuses: [] },
  { id: 'needs-you', label: 'Needs you', statuses: ['waiting_approval', 'awaiting_input', 'suspended'] },
  { id: 'running', label: 'Running', statuses: ['active', 'preparing'] },
  { id: 'stopped', label: 'Stopped', statuses: ['stopped', 'failed', 'capability_unavailable'] },
  { id: 'ignored', label: 'Not eligible', statuses: ['not_eligible'] },
  { id: 'finished', label: 'Finished', statuses: ['completed', 'retired'] },
];

export function filterById(id: string | null): Filter {
  return FILTERS.find(filter => filter.id === id) ?? FILTERS[0];
}

export function standing(status: string): StatusStanding {
  switch (status) {
    case 'waiting_approval': return 'waiting';
    case 'awaiting_input': case 'suspended': return 'blocked';
    case 'active': return 'running';
    case 'stopped': case 'capability_unavailable': return 'stopped';
    case 'failed': return 'failed';
    case 'not_eligible': return 'ignored';
    case 'completed': return 'done';
    // A retired item stopped wherever it was when its ticket was deleted or moved; it did not finish.
    case 'retired': return 'stopped';
    // An unknown status stops the strip rather than painting it as progress.
    default: return 'stopped';
  }
}

/** The status a person reads: `preparing` where the workflow says "awaiting input" and the factory itself gives that input. */
export function shownStatus(item: Pick<WorkItemRow, 'workflowStatus' | 'preparing'>): string {
  return item.preparing ? 'preparing' : item.workflowStatus;
}

/** How an item stands: its status, unless it waits for a build slot. Such an item is active and nothing of it runs. */
export function itemStanding(item: Pick<WorkItemRow, 'workflowStatus' | 'queue' | 'preparing'>): Standing {
  if (item.preparing) return 'running';
  return queuePlace(item) ? 'queued' : standing(item.workflowStatus);
}

/** The hand-offs of a review fix at a limit. One on a commit that had its repair writes no round, so nothing else names the limit. */
const REVIEW_LIMIT_REASONS = new Set(['review_fix_item_limit_reached', 'review_fix_conflict_limit_reached']);

/** The workflow reason as a sentence. While the factory prepares the task from its ticket, that sentence asks a person for nothing. */
export function itemReason(item: Pick<WorkItemRow, 'reason' | 'preparing'> & Pick<WorkItemDetail, 'limitStop'>): string {
  if (item.preparing && item.reason === 'specification_required') return 'The factory is preparing this task from its ticket.';
  const limit = REVIEW_LIMIT_REASONS.has(item.reason) ? item.limitStop?.limit : null;
  if (limit) return `${workReason(item.reason)} ${landNote(limit)}`;
  return workReason(item.reason);
}

/**
 * Why the item stands where it does, for the list. The health of the automatic preparation is more specific than the
 * workflow reason it sits under: "a specification is required" is true of an empty ticket and of a repository with no
 * build setup alike.
 */
export function rowReason(item: Pick<WorkItemRow, 'workflowStatus' | 'queue' | 'reason' | 'preparationHealth' | 'preparing'>): string {
  const place = queuePlace(item);
  if (place) return queueHint(place);
  return itemReason({ ...item, reason: item.preparationHealth?.reason ?? item.reason });
}

/** The position of a phase in the journey; `complete` is past the last phase. */
export function phaseIndex(phase: string): number {
  if (phase === 'complete') return JOURNEY.length;
  const index = JOURNEY.indexOf(phase as JourneyPhase);
  return index < 0 ? 0 : index;
}

function later(mode: string | undefined): Cell {
  if (mode === undefined) return 'later-unknown';
  if (mode === 'off') return 'later-off';
  return mode === 'approve' ? 'later-ask' : 'later-auto';
}

/** One cell per phase: done before the current one, the current one with its standing, then who decides the rest. */
export function journeyCells(item: Pick<WorkItemRow, 'phase' | 'workflowStatus' | 'effectiveModes' | 'queue' | 'preparing'>): Cell[] {
  const current = phaseIndex(item.phase);
  const state = itemStanding(item);
  return JOURNEY.map((phase, index): Cell => {
    if (index < current || state === 'done' && item.workflowStatus === 'completed') return 'done';
    if (index === current) return `now-${state}`;
    return later(item.effectiveModes?.[phase.toUpperCase()]);
  });
}

export interface ActionLink {
  label: string;
  to: string;
}

export interface NextAction {
  label: string;
  /** A route inside the dashboard. */
  to: string;
  /** The same decision on the item page, for a person who wants the whole item beside it. */
  page?: ActionLink;
}

/** An item's page, open on the step whose decision waits. */
export function decisionPage(id: string, phase: string): ActionLink {
  const label = phase === 'plan' ? 'Open the plan' : phase === 'spec' ? 'Open the specification' : 'Open the item';
  return { label, to: `/work-items/${encodeURIComponent(id)}?step=${encodeURIComponent(phase)}` };
}

/** The factory writes these drafts itself (M4 slice 3), so they ask a person for nothing until a try has failed. */
const FACTORY_WRITES = new Set(['specification_to_write', 'plan_to_write']);

const PREPARATION_REASONS = new Set(['specification_required', 'artifacts_changed', 'artifacts_unavailable', 'single_step_plan_required',
  'artifacts_changed_requires_new_decision']);

/**
 * The one thing a person can do next, or null when the item waits on nobody. An open decision opens
 * in a dialog over the list itself, so approving never needs a second page; the list behind it keeps `repo` and the
 * search `q`.
 */
export function nextAction(item: WorkItemRow, repo = '', q = ''): NextAction | null {
  // A search found it by its row alone. Its page cannot be read either, so there is nothing to lead to.
  if (item.preparing || item.reason === 'history_unreadable') return null;
  if (item.workflowStatus === 'waiting_approval' && item.gate?.state === 'OPEN') {
    const params = new URLSearchParams({ filter: 'needs-you', decide: item.id });
    if (repo) params.set('repo', repo);
    if (q) params.set('q', q);
    return { label: `Review the ${item.gate.phase} decision`, to: `/work-items?${params}`, page: decisionPage(item.id, item.gate.phase) };
  }
  // Unknown usage is a missing price or a missing measurement; the row cannot tell which, so it sends
  // the reader to the item, whose build step links the run and the model prices.
  if (item.workflowStatus === 'awaiting_input' && item.reason === 'run_usage_unknown')
    return { label: 'Check the run cost', to: `/work-items/${encodeURIComponent(item.id)}` };
  // Registration is refused for generated drafts and once this generation has attempted a build.
  // List rows can lack both facts. Let the detail view choose the available recovery actions.
  if (item.workflowStatus === 'awaiting_input' && item.reason === 'artifacts_changed_requires_new_decision'
    && (item.generated !== false || !item.builds || item.builds.some(build => build.generation === item.generation)))
    return { label: 'View item', to: `/work-items/${encodeURIComponent(item.id)}` };
  if (item.workflowStatus === 'awaiting_input' && PREPARATION_REASONS.has(item.reason))
    return { label: 'Prepare the task', to: `/work-items/${encodeURIComponent(item.id)}` };
  if (item.workflowStatus === 'suspended') return { label: 'Resume', to: `/work-items/${encodeURIComponent(item.id)}` };
  // Every plan step finished empty (M4 slice 3, §6.7): the item offers Stop and Readmit.
  if (item.reason === 'plan_produced_no_change') return { label: 'Stop or readmit', to: `/work-items/${encodeURIComponent(item.id)}` };
  // Every other wait for input is counted under "Needs you" too, so the row and the banner lead to its cause.
  if (item.workflowStatus === 'awaiting_input' && (item.preparationHealth || !FACTORY_WRITES.has(item.reason)))
    return { label: 'View item', to: `/work-items/${encodeURIComponent(item.id)}` };
  return null;
}

/** What the land step reads from. */
export type LandItem = Pick<WorkItemDetail, 'phase' | 'workflowStatus' | 'reason' | 'gate' | 'land' | 'progress' | 'people' | 'queue'>;

/** What a land fix is fixing, in the words the Land step uses. */
const FIXING: Record<string, string> = {
  land_checks_failed: 'a failed check', land_conflict: 'a conflict with the base branch', land_branch_behind: 'the branch is behind its base',
};

/** The limits of an item in words, as the backend names them (WorkProgress.limitReached and repairLimitReached, WorkLimitRaise.Numbers). */
export const LIMITS: Record<string, string> = {
  usage_unknown: 'the usage of an earlier run is unknown', maxRunsPerItem: 'builds of the plan', maxRepairsPerItem: 'repairs per item', maxStepsPerPlan: 'steps per plan',
  maxWallClockSeconds: 'wall-clock time', maxCostMillicents: 'cost', maxCallsPerItem: 'calls per item',
  gateTtlSeconds: 'approval lifetime',
};

/**
 * The land row's note in words: a Jira ticket left open, a branch that would not delete, the limit a fix would have
 * crossed, what the spent fix attempts were fixing, or why the fix stopped. Null when the row has none.
 */
export function landNote(note: string | null | undefined): string | null {
  if (!note) return null;
  if (LIMITS[note]) return `Limit reached: ${LIMITS[note]}.`;
  if (FIXING[note]) return `It was fixing ${FIXING[note]}.`;
  return FIX_STOP_CAUSES.get(note) ?? workReason(note);
}

/** What became of the branch after the merge; null while the delete has not finished. */
function branchWords(branchDeleted: boolean | null | undefined): string {
  if (branchDeleted === true) return ', branch deleted';
  if (branchDeleted === false) return ', branch not deleted';
  return ', deleting the branch';
}

function merger(item: LandItem, mergedBy: string): string {
  if (mergedBy === 'factory') return 'the factory';
  const person = item.people?.find(candidate => candidate.providerUserId === mergedBy);
  return person ? actorLabel(person) : `GitHub user ${mergedBy}`;
}

/**
 * What the Land step says (spec §7.10): waiting for approval, checking, waiting for checks, merging, merged by whom,
 * fixing, or needs you with GitHub's reason. Null when land has nothing to say yet.
 */
export function landProgress(item: LandItem): string | null {
  const land = item.land ?? null;
  const landing = item.progress?.execution?.landing;
  if (landing) {
    const branch = item.workflowStatus === 'stopped' ? ', branch kept' : branchWords(land?.branchDeleted);
    return `Merged ${landing.mergeCommit.slice(0, 7)} by ${merger(item, landing.mergedBy)}${branch}`;
  }
  if (land?.fixInProgress) {
    const what = FIXING[land.reason ?? ''] ?? workReason(land.reason ?? '');
    // The fix's own build waits for a slot. Its check comes later, in the verify phase, and the fix is made by then.
    const doing = item.phase === 'build' && queuePlace(item) ? 'Waiting to fix' : 'Fixing';
    return land.reason === 'land_branch_behind' ? `${doing}: ${what}, not counted as an attempt` : `${doing}: ${what}, attempt ${land.attempt} of ${land.attemptsAllowed}`;
  }
  if (item.phase !== 'land') return null;
  if (item.workflowStatus === 'waiting_approval' && item.gate?.state === 'OPEN' && item.gate.phase === 'land') return 'Waiting for your approval';
  if (land?.handedOver) return `Needs you: ${landReason(item.reason, land.message)}`;
  if (item.workflowStatus !== 'active' || !land) return null;
  switch (land.state) {
    case 'pending': case 'checking': return 'Checking GitHub';
    case 'waiting_checks': return land.checks ? `Waiting for checks (${land.checks.done} of ${land.checks.total} done)` : 'Waiting for checks';
    case 'merging': case 'uncertain': return 'Merging';
    default: return null;
  }
}
