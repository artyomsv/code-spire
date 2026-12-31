import type { WorkItemDetail } from './workItemDetailTypes';
import type { Cell, JourneyItem, JourneyPhase } from './workJourney';

export function externallyClosed(item: { workflowStatus: string; reason?: string }): boolean {
  return item.workflowStatus === 'completed' && item.reason === 'ticket_closed_externally';
}

type Completion = Pick<WorkItemDetail, 'workflowStatus' | 'reason' | 'closureDeliveries'>;

export function closureDeliveries(item: Completion) {
  return externallyClosed(item) ? item.closureDeliveries ?? [] : [];
}

export function deliveryOutcome(delivery: { number: number; merged: boolean }) {
  return `Pull request #${delivery.number} ${delivery.merged ? 'was merged outside the factory' : 'was closed without merging'}.`;
}

/** A repair can rewind the item after later steps already ran. Only this generation counts. */
export function closedCells(item: JourneyItem, phases: readonly JourneyPhase[], current: number): Cell[] {
  const visited = new Map<string, Cell>();
  for (const event of item.events ?? []) {
    if (!event.phase || item.generation === undefined || event.generation !== item.generation) continue;
    if (event.type === 'PHASE_COMPLETED' || event.type === 'VERIFY_SKIPPED' || event.type === 'VERIFY_ACCEPTED') {
      visited.set(event.phase, 'done');
    } else if (!visited.has(event.phase)) visited.set(event.phase, 'visited');
  }
  return phases.map((phase, index) => {
    if (index === current) return 'now-stopped';
    return index < current ? 'done' : visited.get(phase) ?? 'later-unknown';
  });
}
