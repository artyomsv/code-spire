import type { WorkItemDetail } from '../../api';

/**
 * The newest decision of this attempt at a phase, when it is an approval. An event that names no attempt proves nothing,
 * and the approval of a plan does not count for a text that was written after it.
 */
export function approvalOf(item: Pick<WorkItemDetail, 'generation' | 'events'>, phase: string) {
  const decisions = item.events.filter(event => event.type === 'GATE_RESOLVED' && event.phase === phase && event.generation === item.generation);
  const newest = decisions.sort((left, right) => right.sequence - left.sequence)[0];
  if (newest?.gateState !== 'APPROVED') return null;
  const isReplaced = phase === 'plan' && item.events.some(event => event.type === 'DRAFT_ARTIFACT_WRITTEN' && event.generation === item.generation && event.sequence > newest.sequence);
  return isReplaced ? null : newest;
}
