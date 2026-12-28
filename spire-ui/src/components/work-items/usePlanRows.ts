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
export function usePlanRows(item: Pick<WorkItemDetail, 'id' | 'generation' | 'preparation'>): PlanRows {
  const isStepped = item.preparation?.bindingVersion === STEPS_BINDING;
  const steps = useQuery({ queryKey: workKeys.stepsOf(item.id, item.generation), queryFn: () => workSteps(item.id), enabled: isStepped });
  if (!isStepped) return { rows: [], problem: null };
  if (steps.isPending) return { rows: [], problem: 'Reading the build results…' };
  // The server answers for the item's newest attempt, which this page may not have read yet.
  const isOther = steps.data?.generation !== undefined && steps.data.generation !== item.generation;
  const rows = isOther ? [] : steps.data?.rows ?? [];
  if (!steps.error) return { rows, problem: isOther ? 'The item was started again. Reading its new state…' : null };
  // The last good rows stay, or the plan would jump to another step; the words say that they can be old.
  const again = steps.data ? ' again, so they can be old' : '';
  return { rows, problem: `The build results could not be read${again}: ${steps.error.message}` };
}
