import type { WorkItemDetail } from '../../api';
import type { Cell, JourneyPhase } from './workJourney';

export const STEP_NAMES: Record<JourneyPhase, string> = {
  intake: 'Picked up', spec: 'Specification', plan: 'Plan', build: 'Build', verify: 'Verify', deliver: 'Deliver', review: 'Review', land: 'Land',
};

/** Who decides a phase, in words: the strip's colours, said out loud for the steps. */
export function modeWords(mode: string | undefined): string {
  switch (mode) {
    case undefined: return 'not set';
    case 'off': return 'off';
    case 'approve': return 'asks a person';
    case 'draft_pr': return 'opens a draft pull request';
    case 'pr': return 'opens a pull request';
    case 'auto_if_green': return 'merges when checks pass';
    default: return 'runs by itself';
  }
}

/** A cell becomes a step state: the factory-step vocabulary plus the three states a run adds. A step that waits for a person is `missing`, in amber. */
export function stepState(cell: Cell): string {
  if (cell === 'done' || cell === 'now-done') return 'done';
  if (cell === 'now-queued' || cell === 'now-running') return 'editing';
  if (cell === 'now-waiting' || cell === 'now-blocked') return 'missing';
  if (cell === 'now-failed') return 'failed';
  if (cell === 'visited' || cell === 'now-stopped' || cell === 'now-ignored') return 'stopped';
  return 'later';
}

/** The state of a step in words, for a reader who does not see its colour. */
export function stateWords(cell: Cell): string {
  switch (cell) {
    case 'done': case 'now-done': return 'done';
    case 'now-waiting': return 'waiting for a decision';
    case 'now-queued': return 'waiting to start';
    case 'now-running': return 'running';
    case 'now-blocked': return 'waiting for input';
    case 'now-failed': return 'failed';
    case 'visited': return 'previously attempted';
    case 'now-stopped': return 'stopped';
    case 'now-ignored': return 'not eligible';
    default: return 'not started';
  }
}

/** Who decides a step that has not started; null for one that has. */
export function laterMode(cell: Cell): string | null {
  switch (cell) {
    case 'later-off': return 'off';
    case 'later-ask': return 'asks a person';
    case 'later-auto': return 'runs by itself';
    default: return null;
  }
}

/** The same beside the title of an open step, where there is room for a sentence. */
export function laterSummary(mode: string | undefined): string {
  if (mode === 'approve') return 'You approve this step';
  const words = modeWords(mode);
  return words[0].toUpperCase() + words.slice(1);
}

type CheckedItem = Partial<Pick<WorkItemDetail, 'generation' | 'events' | 'progress'>>;

/** Whether a check of the newest build of this attempt said no. A check that could not run says nothing, so it is not one. */
export function hasFailedCheck({ generation, progress }: CheckedItem): boolean {
  const execution = progress?.execution;
  return execution?.verification?.outcome === 'FAILED' && execution.build.generation === generation;
}

/** Whether the newest build of this attempt went on although nothing checked it. A tick there would claim a proof that nobody has. */
export function isUnchecked({ generation, events = [], progress }: CheckedItem): boolean {
  const execution = progress?.execution;
  if (execution?.verification && execution.build.generation === generation) return execution.verification.outcome !== 'PASSED';
  return events.some(event => event.generation === generation && (event.type === 'VERIFY_SKIPPED' || event.type === 'VERIFY_ACCEPTED'));
}
