import type { RunListEntry } from '../../api';
import { runKindLabel, runStatusLabel, runStatusPill } from '../Runs';
import type { WorkItemCosts, WorkItemRun } from './workItemTypes';
import type { ReviewFixView, StepRow } from './workPreparationApi';

export interface RunRow {
  run: WorkItemRun;
  type: string;
  /** What it was for: a plan step or a repair round; empty when nothing says so. */
  purpose: string;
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
}

const GROUPS: { id: RunGroup['id']; title: string }[] = [
  { id: 'steps', title: 'Plan steps' }, { id: 'repairs', title: 'Repairs after the build' },
  { id: 'drafts', title: 'Specification and plan' }, { id: 'earlier', title: 'Earlier attempts' },
];

const KIND_WORDS = new Map([['SPEC', 'Specification'], ['PLAN', 'Plan'], ['BUILD', 'Build'], ['FIX', 'Fix']]);
const ROUND_WORDS: Record<ReviewFixView['targetKind'], string> = { findings: 'Fix findings', checks: 'Fix checks', conflict: 'Fix conflict' };

const kindWords = (kind: string) => KIND_WORDS.get(kind) ?? runKindLabel(kind);

function stepWords(index: number, steps: StepRow[]): string {
  const step = steps.find(candidate => candidate.index === index);
  return step ? `${index + 1}. ${step.title}` : `Step ${index + 1}`;
}

function placeOf(run: WorkItemRun, { runs, generation, steps, rounds }: RunFacts): { id: RunGroup['id'] } & Omit<RunRow, 'run'> {
  const step = run.stepIndex ?? null;
  // An older server names no attempt, so its runs count as this one's.
  if (run.generation != null && run.generation !== generation) {
    return { id: 'earlier', type: kindWords(run.kind), purpose: `Attempt ${run.generation}${step === null ? '' : `, step ${step + 1}`}` };
  }
  if (run.kind === 'SPEC' || run.kind === 'PLAN') return { id: 'drafts', type: kindWords(run.kind), purpose: '' };
  const round = rounds.find(candidate => candidate.runId === run.runId);
  if (round) return { id: 'repairs', type: ROUND_WORDS[round.targetKind] ?? 'Fix', purpose: `Round ${round.round}` };
  if (step !== null) return { id: 'steps', type: 'Build', purpose: stepWords(step, steps) };
  // Where the runs of plan steps name their step, a build that names none repaired what they built.
  const isRepair = run.kind !== 'BUILD' || runs.some(other => other.generation === run.generation && other.stepIndex != null);
  return isRepair ? { id: 'repairs', type: run.kind === 'BUILD' ? 'Fix' : kindWords(run.kind), purpose: '' }
    : { id: 'steps', type: 'Build', purpose: '' };
}

/** Every run of an item in exactly one group, in the order the runs started. A group without a run is left out. */
export function groupRuns(facts: RunFacts): RunGroup[] {
  const placed = facts.runs.map(run => ({ run, ...placeOf(run, facts) }));
  const isStepped = placed.some(({ id, run }) => id === 'steps' && run.stepIndex != null);
  return GROUPS.map(({ id, title }) => ({ id, title: id === 'steps' && !isStepped ? 'Builds' : title,
    rows: placed.filter(entry => entry.id === id).map(({ run, type, purpose }) => ({ run, type, purpose })) }))
    .filter(group => group.rows.length > 0);
}

const isUncharged = ({ cost, listCost, charged, status }: WorkItemRun) =>
  cost.millicents === null && !listCost && !(charged ?? (status !== 'queued' && status !== 'running'));

/** The cost of some runs in the shape of the item's own, so both are shown by the same rules. A price that is not known stays unknown. */
export function costsOf(all: WorkItemRun[]): WorkItemCosts {
  // Work that still runs, or ended before the agent, has no charge. That is not a missing price.
  const runs = all.filter(run => !isUncharged(run));
  const onSeat = runs.filter(run => run.listCost);
  const onKey = runs.filter(run => (!run.listCost && run.cost.millicents !== null) || (run.cost.millicents ?? 0) > 0);
  const unknown = runs.filter(run => !run.listCost && run.cost.millicents === null).length;
  // Nothing names the payer of a run without a price. Beside seats alone it was a seat's.
  const isSeatOnly = onSeat.length > 0 && onKey.length === 0;
  const sum = (amounts: (number | null | undefined)[]) => amounts.reduce<number>((total, amount) => total + (amount ?? 0), 0);
  return { runs, costMillicents: sum(runs.map(run => run.cost.millicents)), seatCost: {
    seatCalls: onSeat.length + (isSeatOnly ? unknown : 0), apiCalls: onKey.length + (isSeatOnly ? 0 : unknown),
    listCostMillicents: sum(onSeat.map(run => run.listCost?.millicents)),
    unlistedSeatCalls: onSeat.filter(run => run.listCost?.millicents == null).length + (isSeatOnly ? unknown : 0),
    unpricedApiCalls: isSeatOnly ? 0 : unknown,
  } };
}

export interface RunState {
  label: string;
  pill: string;
}

/** The words of the Runs page, but a finished build says "Built": a step's run keeps that status after the delivery too. */
export function runState(status: string | null | undefined): RunState | null {
  if (!status) return null;
  return status === 'awaiting_delivery' ? { label: 'Built', pill: 'completed' } : { label: runStatusLabel(status), pill: runStatusPill(status) };
}

/** What the time of a run is made from; an older server sends neither end. */
export const timesOf = ({ startedAt, endedAt }: WorkItemRun): Pick<RunListEntry, 'startedAt' | 'endedAt'> =>
  ({ startedAt: startedAt ?? null, endedAt: endedAt ?? null });
