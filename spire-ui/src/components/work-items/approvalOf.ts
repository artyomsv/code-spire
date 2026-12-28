import type { WorkItemDetail } from '../../api';

/** The newest decision of this attempt at a phase, when it is an approval. An event that names no attempt proves nothing. */
export function approvalOf(item: Pick<WorkItemDetail, 'generation' | 'events'>, phase: string) {
  const decisions = item.events.filter(event => event.type === 'GATE_RESOLVED' && event.phase === phase && event.generation === item.generation);
  const newest = decisions.sort((left, right) => right.sequence - left.sequence)[0];
  return newest?.gateState === 'APPROVED' ? newest : null;
}
