import type { WorkItemDetail } from '../../api';
import ApprovedChecks from './ApprovedChecks';
import DecisionAnswers, { DecisionNote } from './DecisionAnswers';
import DecisionFreshness from './DecisionFreshness';
import DecisionFindings, { DecisionProblems } from './DecisionFindings';
import DecisionReplaced, { isDecisionOver } from './DecisionReplaced';
import DecisionTerms, { DecisionTracker } from './DecisionTerms';
import RefusalEvidence from './RefusalEvidence';
import { STEP_NAMES } from './stepWords';
import type { DecisionProps } from './useDecision';
import type { OpenStep } from './useOpenStep';
import type { JourneyPhase } from './workJourney';

const showWords = (phase: JourneyPhase) =>
  phase === 'plan' || phase === 'spec' ? `Show the ${STEP_NAMES[phase].toLowerCase()}` : `Show the ${STEP_NAMES[phase]} step`;

interface Props extends DecisionProps {
  item: WorkItemDetail;
  step: Pick<OpenStep, 'open' | 'choose'>;
  /** Stop or a new preparation is on its way, so no answer may start. */
  isLocked: boolean;
}

/** A decision that cannot be answered now: why, and what is still known about it. */
function Waiting({ decision, item }: Pick<Props, 'decision' | 'item'>) {
  const { apart, reading, error } = decision;
  return <>
    <RefusalEvidence item={item} />
    {!error && !apart && <p className="prov-note" role="status" aria-busy={reading}>{reading ? 'Loading the decision…' : 'This item has no open decision.'}</p>}
    {apart && <p className="prov-note" role="status" aria-busy={reading}>The decision and the item were read at different moments and name
      different gates, so no answer is offered. {reading ? 'Reading both again…' : 'Press Refresh workflow to read them again.'}</p>}
    {error && <p className="prov-error" role="alert">{error}</p>}
  </>;
}

/** The gate has its answer and the item still names it: locked, and never a wait that nothing ends. */
function Settled({ decision: { reading, readError } }: DecisionProps) {
  if (!reading && readError) return <p className="prov-error" role="alert">Your decision is recorded, but the item could not be read again: {readError}. Press Refresh workflow.</p>;
  return <p className="prov-note" role="status">Your decision is recorded. {reading ? 'Reading the item again…' : 'The page changes when the item goes on.'}</p>;
}

/**
 * The open decision on the item page. Its texts are in their own step below, so an answer that goes on with them is
 * offered only while that step is open. A plan decision has its checks here, beside the answer that lets them run.
 */
export default function DecisionBox({ decision, item, step, isLocked }: Props) {
  const { gate, texts, settled, error, answering } = decision;
  if (isDecisionOver(decision)) return <div className="decision-box"><DecisionReplaced decision={decision} /></div>;
  if (settled) return <Settled decision={decision} />;
  if (!gate) return <div className="decision-box"><Waiting decision={decision} item={item} /></div>;
  const { phase } = texts;
  const isHidden = phase !== null && phase !== step.open;
  return <div className="decision-box">
    <DecisionFreshness decision={decision} />
    <DecisionTerms decision={decision} />
    {gate.phase === 'plan' && <ApprovedChecks decision={decision} />}
    <DecisionFindings decision={decision} />
    <DecisionProblems decision={decision} />
    {error && <p className="prov-error" role="alert">{error}</p>}
    <DecisionNote decision={decision} isLocked={isLocked} />
    <div className="prov-actions">
      <DecisionAnswers decision={decision} isLocked={isLocked}
        toTexts={isHidden ? <button className="btn" type="button" onClick={() => step.choose(phase)}>{showWords(phase)}</button> : null} />
    </div>
    {answering !== null && <p className="prov-note" role="status">Recording your decision. The buttons unlock when the server answers.</p>}
    <DecisionTracker decision={decision} />
  </div>;
}
