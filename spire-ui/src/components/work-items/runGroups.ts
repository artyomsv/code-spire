import type { RunListEntry, SeatCost } from '../../api';
import { runKindLabel, shortRunId } from '../Runs';
import { runOutcome, type RunOutcome } from './runOutcome';
import { targetsOf } from './roundWords';
import type { WorkItemCosts, WorkItemRun } from './workItemTypes';
import type { ReviewFixView, StepRow } from './workPreparationApi';

export interface RunRow {
  run: WorkItemRun;
  type: string;
  /** What it was for: a plan step or a repair round; empty when nothing says so. */
  purpose: string;
  /** How it ended; null when an older server does not say it. */
  outcome: RunOutcome | null;
}

export interface RunGroup {
  id: 'steps' | 'repairs' | 'drafts' | 'earlier';
  title: string;
  rows: RunRow[];
}

export interface RunFacts {
  runs: WorkItemRun[];
  generation: number;
  steps: StepRow[];
  rounds: ReviewFixView[];
  /** When the first repair of this attempt was asked for; null before one was. */
  repairsFrom: string | null;
}

const GROUPS: { id: RunGroup['id']; title: string }[] = [
  { id: 'steps', title: 'Plan steps' }, { id: 'repairs', title: 'Repairs after review' },
  { id: 'drafts', title: 'Specification and plan' }, { id: 'earlier', title: 'Earlier attempts' },
];

const KIND_WORDS = new Map([['SPEC', 'Specification'], ['PLAN', 'Plan'], ['BUILD', 'Build'], ['FIX', 'Fix']]);
const ROUND_WORDS: Record<ReviewFixView['targetKind'], string> = { findings: 'Fix findings', checks: 'Fix checks', conflict: 'Fix conflict' };

const kindWords = (kind: string) => KIND_WORDS.get(kind) ?? runKindLabel(kind);

function stepWords(index: number, steps: StepRow[]): string {
  const step = steps.find(candidate => candidate.index === index);
  return step ? `${index + 1}. ${step.title}` : `Step ${index + 1}`;
}

const REPAIR_REQUESTS = ['REVIEW_FIX_REQUESTED', 'LAND_FIX_REQUESTED'];

/** Known from the item's own history, so a repair is told from a build also when the rounds cannot be read. */
export const firstRepairAt = (events: { type: string; occurredAt: string; generation?: number }[], generation: number): string | null =>
  events.find(event => event.generation === generation && REPAIR_REQUESTS.includes(event.type))?.occurredAt ?? null;

/** Every run of a round, the oldest first; an older server names the last one only. */
export const runIdsOf = ({ runIds, runId }: ReviewFixView): string[] => runIds ?? (runId ? [runId] : []);

function placeOf(run: WorkItemRun, { runs, generation, steps, rounds, repairsFrom }: RunFacts): { id: RunGroup['id'] } & Omit<RunRow, 'run' | 'outcome'> {
  const step = run.stepIndex ?? null;
  // An older server names no attempt, so its runs count as this one's.
  if (run.generation != null && run.generation !== generation) {
    return { id: 'earlier', type: kindWords(run.kind), purpose: `Attempt ${run.generation}${step === null ? '' : `, step ${step + 1}`}` };
  }
  if (run.kind === 'SPEC' || run.kind === 'PLAN') return { id: 'drafts', type: kindWords(run.kind), purpose: '' };
  const round = rounds.find(candidate => runIdsOf(candidate).includes(run.runId));
  if (round) return { id: 'repairs', type: ROUND_WORDS[round.targetKind] ?? 'Fix', purpose: [`Round ${round.round}`, targetsOf(round)].filter(Boolean).join(': ') };
  if (step !== null) return { id: 'steps', type: 'Build step', purpose: stepWords(step, steps) };
  // A build after the first request for a repair is a repair. So is one without a step where the plan's own runs name theirs.
  const isAfterRequest = repairsFrom !== null && Date.parse(run.startedAt ?? '') >= Date.parse(repairsFrom);
  const isRepair = run.kind !== 'BUILD' || isAfterRequest || runs.some(other => other.generation === run.generation && other.stepIndex != null);
  return isRepair ? { id: 'repairs', type: run.kind === 'BUILD' ? 'Fix' : kindWords(run.kind), purpose: '' }
    : { id: 'steps', type: 'Build', purpose: '' };
}

/** Only the last run of a step can have passed it: the one before it was built again. */
function outcomeOf(run: WorkItemRun, { runs, generation, steps, rounds }: RunFacts): RunOutcome | null {
  const ofStep = runs.filter(other => other.stepIndex != null && other.stepIndex === run.stepIndex && other.generation === generation);
  const isStepPassed = ofStep[ofStep.length - 1] === run && steps.some(step => step.index === run.stepIndex && step.state === 'passed');
  return runOutcome(run, { isStepPassed, round: rounds.find(round => runIdsOf(round).includes(run.runId)) });
}

/** Every run of an item in exactly one group, in the order the runs started. A group without a run is left out. */
export function groupRuns(facts: RunFacts): RunGroup[] {
  const placed = facts.runs.map(run => ({ run, ...placeOf(run, facts), outcome: outcomeOf(run, facts) }));
  const isStepped = placed.some(({ id, run }) => id === 'steps' && run.stepIndex != null);
  return GROUPS.map(({ id, title }) => ({ id, title: id === 'steps' && !isStepped ? 'Builds' : title,
    rows: placed.filter(entry => entry.id === id).map(({ run, type, purpose, outcome }) => ({ run, type, purpose, outcome })) }))
    .filter(group => group.rows.length > 0);
}

/** The cost of some runs by the rules of the item's own: the known parts added up, the calls without a price counted. Undefined when an older server sends no parts. */
export function costsOf(runs: WorkItemRun[]): WorkItemCosts | undefined {
  const parts = runs.flatMap(run => run.paid ?? []);
  if (parts.length < runs.length) return undefined;
  const sum = (key: keyof SeatCost) => parts.reduce((total, { seatCost }) => total + seatCost[key], 0);
  return { runs, costMillicents: parts.reduce((total, part) => total + part.costMillicents, 0), seatCost: {
    seatCalls: sum('seatCalls'), apiCalls: sum('apiCalls'), listCostMillicents: sum('listCostMillicents'),
    unlistedSeatCalls: sum('unlistedSeatCalls'), unpricedApiCalls: sum('unpricedApiCalls') } };
}

/** What the time of a run is made from; an older server sends neither end. */
export const timesOf = ({ startedAt, endedAt }: WorkItemRun): Pick<RunListEntry, 'startedAt' | 'endedAt'> =>
  ({ startedAt: startedAt ?? null, endedAt: endedAt ?? null });

/** The working time of some runs together in minutes, the waits between them left out; a dash while one has not ended. */
export function totalTime(runs: WorkItemRun[]): string {
  const spans = runs.map(({ startedAt, endedAt }) => Date.parse(endedAt ?? '') - Date.parse(startedAt ?? ''));
  const whole = spans.reduce((total, span) => total + span, 0);
  if (runs.length === 0 || Number.isNaN(whole) || spans.some(span => span < 0)) return '—';
  return whole < 60_000 ? 'under 1 min' : `${Math.round(whole / 60_000)} min`;
}

/** The first part of a run's own ID, and its try after the first; the end of the ID when it has another form. */
export function runName(runId: string): string {
  const own = /:(?:[a-z]+-)?([0-9a-f]{8})-[0-9a-f-]{27}:(\d+)$/.exec(runId);
  if (!own) return shortRunId(runId);
  return own[2] === '1' ? own[1] : `${own[1]}:${own[2]}`;
}
