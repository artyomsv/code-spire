import { useEffect, useRef } from 'react';
import { Check, Minus } from 'lucide-react';
import { STEP_NAMES, hasFailedCheck, isUnchecked, laterMode, stateWords, stepState } from './stepWords';
import type { SteppedItem } from './useOpenStep';
import { JOURNEY, journeyCells, type Cell, type JourneyPhase } from './workJourney';

/** Where the Verify step stays while its failed check has no new build. */
const HELD_CELLS: Cell[] = ['now-waiting', 'now-blocked', 'now-stopped', 'now-ignored'];

interface Props {
  item: SteppedItem;
  open: JourneyPhase;
  choose: (phase: JourneyPhase) => void;
}

function mark(state: string, number: number) {
  if (state === 'done') return <Check size={14} />;
  return state === 'skipped' ? <Minus size={14} /> : number;
}

/** The eight steps across the page. Each one says how it stands; a click opens it below. */
export default function StepNav({ item, open, choose }: Props) {
  const row = useRef<HTMLElement>(null);
  useEffect(() => {
    // Only the row scrolls, never the page: a live update can open the next step while a person reads further down.
    const nav = row.current;
    const button = nav?.querySelector<HTMLElement>('[aria-current]');
    if (nav && button) nav.scrollLeft = button.offsetLeft - (nav.clientWidth - button.offsetWidth) / 2;
  }, [open]);
  return <nav ref={row} className="step-nav" aria-label="Steps">
    {journeyCells(item).map((cell, index) => {
      const phase = JOURNEY[index];
      const isSkipped = phase === 'verify' && cell === 'done' && isUnchecked(item);
      // The decision about a failed check is open, but the step has failed: red, and never the amber of a question.
      const isFailed = phase === 'verify' && HELD_CELLS.includes(cell) && hasFailedCheck(item);
      const state = isSkipped ? 'skipped' : isFailed ? 'failed' : stepState(cell);
      const mode = laterMode(cell);
      const words = [`Step ${index + 1}: ${STEP_NAMES[phase]}`, isFailed && 'a check failed', isSkipped ? 'done without checks' : stateWords(cell), mode, cell.startsWith('now-') && item.workflowStatus !== 'completed' && 'active'];
      return <button key={phase} type="button" className={`step-tab ${state}`} aria-current={phase === open ? 'true' : undefined}
        aria-label={words.filter(Boolean).join(', ')} onClick={() => choose(phase)}>
        <span className="step-mark" aria-hidden="true">{mark(state, index + 1)}</span>
        <span aria-hidden="true">{STEP_NAMES[phase]}</span>
      </button>;
    })}
  </nav>;
}
