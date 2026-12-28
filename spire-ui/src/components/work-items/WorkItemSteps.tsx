import { STEP_NAMES, modeWords, stepState } from './stepWords';
import StepEvidence, { type StepItem } from './StepEvidence';
import { JOURNEY, journeyCells, landProgress, type JourneyPhase } from './workJourney';
import { deliveredPullRequest } from './workReviewApi';

/** A later step that has something to show already. */
function hasEarlyEvidence(item: StepItem, phase: JourneyPhase): boolean {
  // A land fix runs in the build, verify, deliver and review steps, but it is land's attempt, so the Land step says so.
  if (phase === 'land') return landProgress(item) !== null;
  // The runs that wrote the specification and the plan, and those of an earlier attempt, are in the Build step's table.
  if (phase === 'build') return (item.costs?.runs.length ?? 0) > 0;
  // A fix or a rebuild moves the item back before Deliver, and its pull request and review are still on the forge.
  return (phase === 'deliver' || phase === 'review') && deliveredPullRequest(item) !== null;
}

/** One step of the item's journey: its proof, or who decides it when it has not started. */
export default function WorkItemSteps({ item, open }: { item: StepItem; open: JourneyPhase }) {
  const index = JOURNEY.indexOf(open);
  const cell = journeyCells(item)[index];
  const mode = modeWords(item.effectiveModes?.[open.toUpperCase()]);
  const isEmpty = cell.startsWith('later-') && !hasEarlyEvidence(item, open);
  return <section className={`open-step ${stepState(cell)}`} aria-label={`Step ${index + 1}: ${STEP_NAMES[open]}`}>
    <div className="factory-top">
      <h3>{STEP_NAMES[open]}</h3>
      <span className="factory-k">{open} · {mode}</span>
    </div>
    <div className="factory-body">
      {isEmpty ? <p className="factory-note">Not started</p> : <StepEvidence item={item} phase={open} />}
    </div>
  </section>;
}
