import { useEffect, useRef } from 'react';
import { Check } from 'lucide-react';
import { STEP_NAMES, laterMode, stateWords, stepState } from './stepWords';
import type { SteppedItem } from './useOpenStep';
import { JOURNEY, journeyCells, type JourneyPhase } from './workJourney';

interface Props {
  item: SteppedItem;
  open: JourneyPhase;
  choose: (phase: JourneyPhase) => void;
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
      const state = stepState(cell);
      const isActive = cell.startsWith('now-');
      const mode = laterMode(cell);
      return <button key={phase} type="button" className={`step-tab ${state}`} aria-current={phase === open ? 'true' : undefined}
        aria-label={`Step ${index + 1}: ${STEP_NAMES[phase]}, ${stateWords(cell)}${mode ? `, ${mode.long}` : ''}${isActive ? ', active' : ''}`} onClick={() => choose(phase)}>
        <span className="step-mark" aria-hidden="true">{state === 'done' ? <Check size={13} /> : index + 1}</span>
        <span aria-hidden="true">{STEP_NAMES[phase]}</span>
        {mode && <span className="step-mode" aria-hidden="true">{mode.short}</span>}
      </button>;
    })}
  </nav>;
}
