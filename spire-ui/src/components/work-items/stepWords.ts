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

/** A cell becomes a step state: the factory-step vocabulary plus the three states a run adds. */
export function stepState(cell: Cell): string {
  if (cell === 'done' || cell === 'now-done') return 'done';
  if (cell === 'now-waiting' || cell === 'now-queued' || cell === 'now-running') return 'editing';
  if (cell === 'now-blocked') return 'missing';
  if (cell === 'now-failed') return 'failed';
  if (cell === 'now-stopped' || cell === 'now-ignored') return 'stopped';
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
    case 'now-stopped': return 'stopped';
    case 'now-ignored': return 'not eligible';
    default: return 'not started';
  }
}

/** Who decides a step that has not started: one short word for the row, and the full words for a screen reader. */
export function laterMode(cell: Cell): { short: string; long: string } | null {
  switch (cell) {
    case 'later-off': return { short: 'off', long: 'off' };
    case 'later-ask': return { short: 'asks', long: 'asks a person' };
    case 'later-auto': return { short: 'auto', long: 'runs by itself' };
    default: return null;
  }
}
