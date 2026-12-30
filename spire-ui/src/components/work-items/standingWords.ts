import type { ReviewStatus } from '../../api';
import { externallyClosed } from './externalClosure';
import { itemStanding, type WorkItemRow } from './workJourney';

type Standing = Pick<WorkItemRow, 'phase' | 'reason' | 'workflowStatus' | 'queue' | 'preparing'>;

const RUNNING: Record<string, string> = {
  intake: 'The factory reads the ticket', spec: 'The factory writes the specification', plan: 'The factory writes the plan',
  build: 'The factory builds', verify: 'The checks run', deliver: 'The pull request opens', review: 'The review runs', land: 'The pull request lands',
};

/** Where the item stands, in a few words. The sentence below it says why. `reviewStatus` is that of the review it waits for, when known. */
export function standingTitle(item: Standing, reviewStatus?: ReviewStatus): string {
  if (externallyClosed(item)) return 'Completed';
  if (item.preparing) return 'The factory prepares the task';
  if (item.workflowStatus === 'suspended') return 'The work is paused';
  if (item.workflowStatus === 'retired') return 'The ticket is gone';
  if (item.workflowStatus === 'capability_unavailable') return 'The factory cannot do this step';
  switch (itemStanding(item)) {
    case 'waiting': return 'Your decision is needed';
    case 'blocked': return 'The factory needs you';
    case 'queued': return 'The work waits for its turn';
    case 'failed': return 'The work failed';
    case 'ignored': return 'The ticket is not eligible';
    case 'done': return 'The work is complete';
    case 'running': return reviewStatus === 'waiting_for_checks' ? 'The review waits for CI' : RUNNING[item.phase] ?? 'The factory works';
    default: return 'The work stopped';
  }
}
