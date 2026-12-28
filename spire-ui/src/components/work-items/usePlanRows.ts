import { useQuery } from '@tanstack/react-query';
import type { WorkItemDetail } from '../../api';
import { STEPS_BINDING, workSteps, type StepRow } from './workPreparationApi';
import { workKeys } from './workQueries';

export interface PlanRows {
  rows: StepRow[];
  /** Why the rows are not known, in words; null when they are. */
  problem: string | null;
}

/**
 * How each step of the plan was built (M4 slice 3, §6.10), read only for a plan built step by step, so a one-step item
 * asks the server nothing. Read again on the item's change notice: a step's summary is written without an item event.
 */
export function usePlanRows(item: Pick<WorkItemDetail, 'id' | 'preparation'>): PlanRows {
  const isStepped = item.preparation?.bindingVersion === STEPS_BINDING;
  const steps = useQuery({ queryKey: workKeys.steps(item.id), queryFn: () => workSteps(item.id), enabled: isStepped });
  if (!isStepped) return { rows: [], problem: null };
  const isRefused = steps.error?.message.startsWith('403') ?? false;
  const problem = steps.error && (isRefused ? 'Only an administrator can read this.' : `The build results could not be read: ${steps.error.message}`);
  if (steps.isPending) return { rows: [], problem: 'Reading the build results…' };
  return { rows: steps.data?.rows ?? [], problem: problem || null };
}
