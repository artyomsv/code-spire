import { plural } from './roundWords';
import { runIdsOf } from './runGroups';
import type { WorkItemRun } from './workItemTypes';
import type { ReviewFixView, StepRow, WorkExecution } from './workPreparationApi';

export type PushResult = 'ci_failed' | 'reviewed' | 'conflicted';

export interface Push {
  head: string;
  what: string;
  /** When its last run ended; null when no run says it. */
  at: string | null;
  result: PushResult | null;
}

export interface PushFacts {
  steps: StepRow[];
  rounds: ReviewFixView[];
  runs: WorkItemRun[];
  generation: number;
  execution: WorkExecution | null | undefined;
  /** How many land fixes this attempt asked for. */
  landFixes: number;
}

const OF_STATE: Partial<Record<ReviewFixView['state'], PushResult>> = { done: 'reviewed', ci_failed: 'ci_failed', conflicted: 'conflicted' };
/** What a later round had to repair says how the push before it ended. */
const OF_TARGET: Record<ReviewFixView['targetKind'], PushResult> = { findings: 'reviewed', checks: 'ci_failed', conflict: 'conflicted' };
const ROUND_WORDS: Record<ReviewFixView['targetKind'], string> = { findings: 'findings', checks: 'checks', conflict: 'conflict' };

const endOf = (runs: WorkItemRun[]) => runs.at(-1)?.endedAt ?? null;

/** The newest build, when it is of this attempt and on the pull request. */
const deliveredBuild = ({ execution, generation }: PushFacts) =>
  execution?.pullRequest && execution.build.generation === generation ? execution : null;

/** The build that opened the pull request: the last built step of the plan, or the only build. */
function firstPush(facts: PushFacts): Push | null {
  const { steps, rounds, runs, generation, landFixes } = facts;
  const own = runs.filter(run => run.generation === generation && run.kind === 'BUILD');
  const built = steps.filter(step => step.state === 'passed' && step.head !== null);
  const last = built.at(-1);
  // Without plan steps, a land fix could have pushed the head that a round or the item names.
  const head = last?.head ?? (landFixes > 0 ? null : rounds[0]?.reviewedHead ?? deliveredBuild(facts)?.head ?? null);
  if (!head) return null;
  const next = rounds.find(round => round.reviewedHead === head);
  return { head, what: last ? plural(built.length, 'plan step') : 'First build', result: next ? OF_TARGET[next.targetKind] ?? null : null,
    at: endOf(last ? own.filter(run => run.stepIndex === last.index) : own.slice(0, 1)) };
}

/**
 * What the factory pushed to the pull request in this attempt, the oldest first. A round without a commit pushed nothing. Of the
 * land fixes only the newest build is known, and a person's push is in no record of the item.
 */
export function pushesOf(facts: PushFacts): Push[] {
  const { rounds, runs, landFixes } = facts;
  const first = firstPush(facts);
  const pushes: Push[] = first ? [first] : [];
  for (const round of rounds) {
    if (!round.fixedHead) continue;
    const ids = runIdsOf(round);
    pushes.push({ head: round.fixedHead, what: `Round ${round.round}: ${ROUND_WORDS[round.targetKind] ?? 'repair'}`,
      at: endOf(runs.filter(run => ids.includes(run.runId))), result: OF_STATE[round.state] ?? null });
  }
  const delivered = deliveredBuild(facts);
  if (landFixes > 0 && delivered && !pushes.some(push => push.head === delivered.head)) {
    pushes.push({ head: delivered.head, what: 'Land fix', at: endOf(runs.filter(run => run.runId === delivered.runId)), result: null });
  }
  return pushes;
}
