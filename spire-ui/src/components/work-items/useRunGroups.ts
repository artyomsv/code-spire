import { firstRepairAt, groupRuns } from './runGroups';
import type { StepItem } from './StepEvidence';
import { usePlanRows } from './usePlanRows';
import { useReviewFixes } from './useReviewFixes';

/** The runs of the item in groups, for the Build step and for the line beside its title. */
export function useRunGroups(item: StepItem) {
  const { rows } = usePlanRows(item);
  const { data, error } = useReviewFixes(item);
  const groups = groupRuns({ runs: item.costs?.runs ?? [], generation: item.generation, steps: rows, rounds: data?.rounds ?? [],
    repairsFrom: firstRepairAt(item.events, item.generation) });
  return { groups, hasRounds: data !== undefined, error };
}
