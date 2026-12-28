import { useSearchParams } from 'react-router';
import type { WorkItemDetail } from '../../api';
import { JOURNEY, journeyCells, type JourneyPhase, type WorkItemRow } from './workJourney';

export type SteppedItem = Pick<WorkItemRow, 'phase' | 'workflowStatus' | 'effectiveModes' | 'queue' | 'preparing'>
  & Partial<Pick<WorkItemDetail, 'generation' | 'events' | 'progress'>>;

export interface OpenStep {
  open: JourneyPhase;
  /** The step the item stands at; null after the last one. */
  active: JourneyPhase | null;
  choose: (phase: JourneyPhase) => void;
}

/**
 * The one open step. The address names it, so a link opens the same step and a live update never moves a reader who
 * chose one. With no name, or an unknown one, it is the active step and follows the item.
 */
export function useOpenStep(item: SteppedItem): OpenStep {
  const [params, setParams] = useSearchParams();
  const active = JOURNEY[journeyCells(item).findIndex(cell => cell.startsWith('now-'))] ?? null;
  const named = JOURNEY.find(phase => phase === params.get('step'));
  function choose(phase: JourneyPhase) {
    const next = new URLSearchParams(params);
    next.set('step', phase);
    // Reading the steps is not a way through the site: Back leaves the page.
    setParams(next, { replace: true });
  }
  return { open: named ?? active ?? 'land', active, choose };
}
