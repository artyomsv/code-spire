import { STEP_NAMES, laterSummary, stepState } from './stepWords';
import StepEvidence, { type StepItem } from './StepEvidence';
import StepSummary from './StepSummary';
import { closureDeliveries, externallyClosed } from './externalClosure';
import { JOURNEY, journeyCells, landProgress, type JourneyPhase } from './workJourney';
import { deliveredPullRequest } from './workReviewApi';
import type { Decision } from './useDecision';

/** A later step that has something to show already. */
function hasEarlyEvidence(item: StepItem, phase: JourneyPhase): boolean {
  if ((phase === 'deliver' || phase === 'land') && closureDeliveries(item).length) return true;
  // A land fix runs in the build, verify, deliver and review steps, but it is land's attempt, so the Land step says so.
  if (phase === 'land') return landProgress(item) !== null;
  // The runs that wrote the specification and the plan, and those of an earlier attempt, are in the Build step's table.
  if (phase === 'build') return (item.costs?.runs.length ?? 0) > 0;
  // A fix or a rebuild moves the item back before Deliver, and its pull request and review are still on the forge.
  return (phase === 'deliver' || phase === 'review') && deliveredPullRequest(item) !== null;
}

interface Props {
  item: StepItem;
  open: JourneyPhase;
  /** The open decision; its step shows the texts it binds. */
  decision?: Decision;
}

/** One step of the item's journey: its proof, or who decides it when it has not started. */
export default function WorkItemSteps({ item, open, decision }: Props) {
  const index = JOURNEY.indexOf(open);
  const cell = journeyCells(item)[index];
  const isEmpty = cell.startsWith('later-') && !hasEarlyEvidence(item, open);
  if (cell === 'later-unknown' && isEmpty && externallyClosed(item)) {
    return <section className="open-step" aria-label={`Step ${index + 1}: ${STEP_NAMES[open]}`}>
      <h3>{STEP_NAMES[open]}</h3>
      <p>The ticket closed before this step started.</p>
    </section>;
  }
  return <section className={`open-step ${stepState(cell)}`} aria-label={`Step ${index + 1}: ${STEP_NAMES[open]}`}>
    <div className="step-head">
      <h3>{STEP_NAMES[open]}</h3>
      <p className="step-sum">{isEmpty ? laterSummary(item.effectiveModes?.[open.toUpperCase()]) : <StepSummary item={item} phase={open} />}</p>
    </div>
    {isEmpty ? <p>Not started. This step comes after {STEP_NAMES[JOURNEY[index - 1]]}.</p> : <StepEvidence item={item} phase={open} decision={decision} />}
  </section>;
}
