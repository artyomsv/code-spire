import { runStatusLabel, runStatusPill } from '../Runs';
import type { PillTone } from './SoftPill';
import type { WorkItemRun } from './workItemTypes';
import type { ReviewFixView } from './workPreparationApi';

export interface RunOutcome {
  label: string;
  tone: PillTone;
}

interface Purpose {
  /** The plan step that this run built last is proven. */
  isStepPassed?: boolean;
  round?: Pick<ReviewFixView, 'left'>;
}

const TONES = new Map<string, PillTone>([['completed', 'good'], ['failed', 'crit'], ['cancelled', 'muted'], ['refused', 'warn'], ['reviewing', 'iris']]);

/**
 * How a run ended, for what it was for. A step's run keeps the status of a held build after its checks and its delivery
 * too, so the step says whether it passed. A repair that left something is cancelled by the factory, not by a person.
 */
export function runOutcome({ status }: Pick<WorkItemRun, 'status'>, { isStepPassed = false, round }: Purpose = {}): RunOutcome | null {
  if (!status) return null;
  if (status === 'succeeded') return { label: 'Passed', tone: 'good' };
  if (status === 'awaiting_delivery') return isStepPassed ? { label: 'Passed', tone: 'good' } : { label: 'Built', tone: 'muted' };
  if (status === 'push_gate_refused') return { label: 'Push refused', tone: 'crit' };
  if (status === 'cancelled' && round && round.left.length > 0) return { label: 'Not all fixed', tone: 'warn' };
  return { label: runStatusLabel(status), tone: TONES.get(runStatusPill(status)) ?? 'warn' };
}
