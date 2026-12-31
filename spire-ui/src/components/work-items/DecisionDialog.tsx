import { useRef, type ReactNode } from 'react';
import { X } from 'lucide-react';
import { Link } from 'react-router';
import { useDialogFocus } from '../../hooks/useDialogFocus';
import DecisionAnswers, { DecisionNote } from './DecisionAnswers';
import DecisionFreshness from './DecisionFreshness';
import DecisionFindings, { DecisionProblems } from './DecisionFindings';
import DecisionReplaced, { isDecisionOver } from './DecisionReplaced';
import DecisionTerms, { DecisionTracker } from './DecisionTerms';
import DecisionTexts from './DecisionTexts';
import { landRestriction } from './landReasons';
import { useDecision, type Decision, type DecisionProps } from './useDecision';
import { decisionPage } from './workNavigation';

function headingOf(decision: Decision): string {
  const { closed, replacement, isRefusal, isResult, gate } = decision;
  if (closed) return 'Decision closed';
  if (replacement) return 'Decision replaced';
  if (gate?.phase === 'land' && decision.needsLandRefresh) return 'Land decision changed';
  if (isRefusal) return 'Push refused';
  if (isResult) return 'Verification did not pass';
  return gate ? `Approve the ${gate.phase}` : 'Decision';
}

interface FrameProps extends DecisionProps {
  title: string | null;
  onClose: () => void;
  footer: ReactNode;
  children: ReactNode;
}

/** A click beside it does not close it: that would throw away a note. */
function Frame({ decision, title, onClose, footer, children }: FrameProps) {
  const { item, gate, answering, texts } = decision;
  const heading = headingOf(decision);
  const dialog = useRef<HTMLDivElement>(null), close = useRef<HTMLButtonElement>(null);
  useDialogFocus(dialog, close);
  const isSmall = gate !== null && texts.phase === null && texts.shownIn === null;
  const page = item && gate ? decisionPage(item.id, gate.phase) : null;
  return <div className="modal-overlay">
    <div ref={dialog} className={isSmall ? 'modal decision-dialog small' : 'modal decision-dialog'} role="dialog" aria-modal="true" aria-label={heading}>
      <div className="modal-head">
        <div className="grow">
          <h3>{heading}</h3>
          {item && <p className="prov-sub">{title && `${title} · `}{item.issueKey} · {item.repository}</p>}
        </div>
        {page && answering === null && <Link className="work-btn" to={page.to}>{page.label}</Link>}
        <button ref={close} className="iconbtn" type="button" onClick={onClose} aria-label="Close" disabled={answering !== null}><X size={15} aria-hidden="true" /></button>
      </div>
      <div className="modal-body">{children}</div>
      <div className="decision-foot">{footer}</div>
    </div>
  </div>;
}

/** Nothing to answer yet, or nothing any more. */
function Waiting({ decision, itemId }: DecisionProps & { itemId: string }) {
  const { apart, reading, error, isLoaded, answering } = decision;
  const item = decision.item;
  const restriction = item?.land?.handedOver && item.reason === 'land_policy_changed'
    ? landRestriction(item.policyReason, item.effectiveModes.LAND) : null;
  return <>
    {!isLoaded && !error && !apart && <p className="prov-note" role="status" aria-busy="true">Loading the decision…</p>}
    {apart && <p className="prov-note" role="status" aria-busy={reading}>The decision and the item were read at different moments and name
      different gates, so no answer is offered. {reading ? 'Reading both again…' : 'Close the dialog and open it again.'}</p>}
    {/* Leaving now would hide what the server says about the answer. */}
    {answering !== null && <p className="prov-note" role="status">Recording your decision. The dialog unlocks when the server answers.</p>}
    {isLoaded && answering === null && restriction && <p className="prov-note">{restriction}</p>}
    {isLoaded && answering === null && <p className="prov-note">{decision.item?.land?.handedOver
      ? 'Land is waiting for you. Open the item to check the restriction, Retry land or Stop land.'
      : 'This item has no open decision.'} <Link to={`/work-items/${encodeURIComponent(itemId)}`}>View the item and its available actions</Link>.</p>}
  </>;
}

interface Props {
  itemId: string;
  onClose: () => void;
  onDecided: (notice: string) => void;
}

/**
 * One open decision over the list, for a person who wants to stay there. It shows what the gate binds before it offers
 * Approve, because an approval is a promise to spend within those limits. The item page has the same decision in place.
 */
export default function DecisionDialog({ itemId, onClose, onDecided }: Props) {
  const decision = useDecision(itemId, { onDecided });
  const { gate, error, answering, storedTitle } = decision;
  const isBusy = answering !== null;
  const frame = { decision, title: storedTitle, onClose };
  const leave = (label: string) => <button className="btn-ghost" type="button" disabled={isBusy} onClick={onClose}>{label}</button>;
  if (isDecisionOver(decision) || !gate) return <Frame {...frame} footer={<div className="prov-actions">{leave('Close')}</div>}>
    {isDecisionOver(decision) ? <DecisionReplaced decision={decision} /> : <>
      <Waiting decision={decision} itemId={itemId} />
      {error && <p className="prov-error" role="alert">{error}</p>}
    </>}
  </Frame>;
  return <Frame {...frame} footer={<>
    <DecisionFreshness decision={decision} />
    <DecisionTerms decision={decision} />
    <DecisionProblems decision={decision} />
    {error && <p className="prov-error" role="alert">{error}</p>}
    <DecisionNote decision={decision} />
    <div className="prov-actions"><DecisionAnswers decision={decision} />{leave('Cancel')}</div>
    {isBusy && <p className="prov-note" role="status">Recording your decision. The dialog unlocks when the server answers.</p>}
  </>}>
    <DecisionFindings decision={decision} />
    <DecisionTexts decision={decision} />
    <DecisionTracker decision={decision} />
  </Frame>;
}
