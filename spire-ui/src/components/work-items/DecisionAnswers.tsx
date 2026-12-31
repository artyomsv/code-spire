import type { ReactNode } from 'react';
import SettingField from '../SettingField';
import RefusalActions from './RefusalActions';
import { MAX_REVISIONS, type Decision, type DecisionProps } from './useDecision';

/** The note every answer takes with it, and how many revisions are left for a text that the factory wrote. */
export function DecisionNote({ decision, isLocked = false }: DecisionProps & { isLocked?: boolean }) {
  const { isAdmin, gate, isRefusal, isAcceptOffered, note, setNote, answering, texts } = decision;
  if (!gate) return null;
  if (!isAdmin) return <p className="prov-note">Only an administrator can answer this decision.</p>;
  return <>
    <SettingField label="Decision note" scope="approval" hint={isAcceptOffered ? 'Required to accept unverified, optional otherwise. Recorded with the decision and shown in the item\'s history.' : "Optional. Recorded with the decision and shown in the item's history."}>
      <textarea aria-label="Decision note" value={note} disabled={isLocked || answering !== null} onChange={event => setNote(event.target.value)}
        placeholder={isRefusal ? 'Why you chose this action' : 'Why you approve or reject'} /></SettingField>
    {texts.written && <p className="prov-note">{texts.revisionsUsed >= MAX_REVISIONS
      ? `All ${MAX_REVISIONS} revisions are used. Approve or reject this decision.`
      : <><span>{texts.revisionsUsed} of {MAX_REVISIONS} revisions used</span>. Revise sends the decision note to a new run.</>}</p>}
  </>;
}

/** The answers that go on with the texts on screen. */
function ForwardAnswers({ decision, isBusy }: { decision: Decision; isBusy: boolean }) {
  const { note, answering, words, texts, isApproveOffered, isAcceptOffered, isReviseOffered } = decision;
  const hasNote = note.trim() !== '';
  return <>
    {isApproveOffered && <button className="btn" type="button" disabled={isBusy || !texts.isBound} onClick={decision.approve}>{answering === true ? words.yesBusy : words.yes}</button>}
    {isAcceptOffered && <button className={isApproveOffered ? 'btn-ghost' : 'btn'} type="button" disabled={isBusy || !hasNote} onClick={decision.acceptUnverified}>{answering === 'accept' ? 'Accepting…' : 'Accept unverified'}</button>}
    {isReviseOffered && <button className="btn-ghost" type="button" disabled={isBusy || !hasNote} onClick={decision.revise}>{answering === 'revise' ? 'Revising…' : 'Revise with a note'}</button>}
  </>;
}

interface Props extends DecisionProps {
  /** Another request holds the item, so no answer may start. */
  isLocked?: boolean;
  /** The way to the texts, while they are not on screen. It stands in place of every answer that goes on with them. */
  toTexts?: ReactNode;
}

/** The buttons of a decision. Rejecting and stopping need no text on screen and are always offered. */
export default function DecisionAnswers({ decision, isLocked = false, toTexts = null }: Props) {
  const { isAdmin, gate, item, note, answering, send, words, isRefusal } = decision;
  if (!isAdmin || !gate || !item) return null;
  const isBusy = isLocked || answering !== null;
  if (isRefusal) return <RefusalActions gate={gate} item={item} note={note} answering={answering} isLocked={isLocked} send={send} />;
  return <>
    {decision.needsLandRefresh
      ? <button className="btn" type="button" disabled={isBusy} onClick={decision.refreshLand}>
        {answering === true ? 'Requesting…' : 'Request new land decision'}</button>
      : toTexts ?? <ForwardAnswers decision={decision} isBusy={isBusy} />}
    <button className="btn-ghost danger" type="button" disabled={isBusy} onClick={decision.reject}>{answering === false ? words.noBusy : words.no}</button>
  </>;
}
