import { landRestriction } from './landReasons';
import { stoppedByOperator } from './workCommandReasons';
import { useEffect, useId, useRef, useState } from 'react';
import { useMutation, useQuery } from '@tanstack/react-query';
import { recoverLand, resumeWorkItem, retryLand, type WorkItemDetail } from '../../api';
import StopWorkItem, { useStoppingWorkItem } from './StopWorkItem';
import { canAdminister } from '../../auth';
import { useMe } from '../../hooks/useMe';
import ResumeDialog from './ResumeDialog';
import SettingField from '../SettingField';
import { composePreparation, pushAgain, workReviewFixes, type PushOpportunity } from './workPreparationApi';
import { retiredSource } from './workJourney';
import { workKeys } from './workQueries';
import { REVIEW_FIX_EVENTS } from './useReviewFixes';
import { workReason, workRefusal } from './workReasons';

interface Props {
  item: WorkItemDetail;
  /** Starting an action; the page clears what an earlier action said and numbers this one. */
  started: () => number;
  /** The item changed. `notice` names the rule that stopped a recheck; `started` is the number this action was given. */
  changed: (notice: string | undefined, started: number) => void;
  /** An answer, or a preparation that an earlier revision of these controls began, is on its way: nothing else may change the item. */
  isLocked?: boolean;
  /** Preparing again replaces the open decision, so the page locks its answers. A new revision may remount this meanwhile. */
  onComposing?: (isComposing: boolean) => void;
}

/**
 * Administrator actions for the displayed revision. A suspended item needs a note, because resuming
 * after a human took over is a decision someone has to be able to read back.
 */
export default function WorkItemActions({ item, started, changed, isLocked = false, onComposing }: Props) {
  const { me } = useMe();
  const active = useRef(true);
  useEffect(() => { active.current = true; return () => { active.current = false; }; }, []);
  const [action, setAction] = useState<'resume' | 'readmit' | 'compose' | 'retry' | 'push' | null>(null), [error, setError] = useState('');
  const held = action ?? (isLocked ? 'other' : null);
  const busy = useStoppingWorkItem(item.id) ? 'stop' : held;
  const [dialog, setDialog] = useState(false), [landNote, setLandNote] = useState(''), [regenerate, setRegenerate] = useState(false);
  const landHintId = useId();
  // Whether a review fix holds the pull request is the server's to say (artyomsv/code-spire#623); asked only after one began.
  const fixedReview = item.events.some(event => REVIEW_FIX_EVENTS.includes(event.type) && event.generation === item.generation);
  const reviewFix = useQuery({ queryKey: workKeys.reviewFixesOf(item.id, item.generation), queryFn: () => workReviewFixes(item.id), enabled: fixedReview });
  const push = useMutation({ mutationFn: (offer: PushOpportunity) => pushAgain(item.id, offer), retry: false });
  const offer = reviewFix.isSuccess && reviewFix.isFetchedAfterMount && fixedReview
    && item.reason === 'review_fix_forge_refused' && item.workflowStatus === 'awaiting_input'
    && reviewFix.data.pushAgain?.generation === item.generation && reviewFix.data.pushAgain.revision === item.revision
    ? reviewFix.data.pushAgain : null;
  async function deliver(parked: PushOpportunity) {
    const number = started(); setAction('push'); setError('');
    try {
      await push.mutateAsync(parked);
      if (active.current) changed('Delivery requested for the finished repair.', number);
    } catch (failure) {
      if (active.current) {
        setError(failure instanceof Error ? failure.message : String(failure));
        changed(undefined, number);
      }
    } finally { if (active.current) setAction(null); }
  }
  async function resume(readmit: boolean) {
    const number = started(); setAction(readmit ? 'readmit' : 'resume'); setError('');
    try {
      const outcome = readmit && regenerate ? await resumeWorkItem(item, true, undefined, true) : await resumeWorkItem(item, readmit);
      if (active.current) changed(outcome.detail ? workRefusal(outcome.reason, outcome.detail) : undefined, number);
    }
    catch (failure) { if (active.current) setError(String(failure)); } finally { if (active.current) setAction(null); }
  }
  const recoverable = item.landRecoverable === true && item.phase === 'land' && item.workflowStatus === 'stopped' && !retiredSource(item);
  async function requestLand() {
    const number = started(); setAction('retry'); setError('');
    try {
      const outcome = await (recoverable ? recoverLand : retryLand)(item, landNote);
      if (active.current) {
        const notice = outcome.reason === 'approval_required'
          ? 'Review the new land decision separately. The pull request is still open.'
          : workReason(outcome.reason);
        changed(recoverable ? notice : outcome.detail ? workRefusal(outcome.reason, outcome.detail) : undefined, number);
      }
    } catch (failure) {
      if (active.current) {
        const message = failure instanceof Error ? failure.message : String(failure);
        if (recoverable) changed(message, number);
        else setError(message);
      }
    }
    finally { if (active.current) setAction(null); }
  }
  /**
   * The specification is a SNAPSHOT of the ticket. An edit after preparation does not change what was
   * approved — that is the point — so composing again is a deliberate act, and it supersedes an open
   * decision because the texts a new decision binds are new.
   */
  async function compose() {
    const number = started(); setAction('compose'); onComposing?.(true); setError('');
    try {
      const outcome = await composePreparation(item.id, item.revision);
      if (active.current) changed(workReason(outcome.reason), number);
    }
    catch (failure) { if (active.current) setError(String(failure instanceof Error ? failure.message : failure)); }
    finally { onComposing?.(false); if (active.current) setAction(null); }
  }
  if (!canAdminister(me)) return null;
  // A suspended item is resumed by re-observing a branch: the pull request's, or the prepared base.
  // Without either the server can only refuse, so no button is offered for it.
  const coordinates = item.preparation != null || item.progress?.execution?.pullRequest != null;
  // A landed item cannot be built again beside its merged pull request, and an item handed to the operator at
  // land goes on with Retry land or Stop (spec §7.6, §7.9). The server refuses readmit and recheck there, so neither
  // is offered. Waiting at land for any other reason, such as a tracker outage, is still answered by recheck.
  // Readmit is refused at land whenever the item waits, handed or not: its delivered pull request is still open (A8).
  const missingBranch = item.workflowStatus === 'suspended' && !coordinates;
  const stoppable = item.workflowStatus !== 'completed' && item.workflowStatus !== 'stopped';
  const landed = item.progress?.execution?.landing != null;
  const retired = retiredSource(item);
  const handedAtLand = stoppable && !retired && item.land?.handedOver === true;
  const waitingAtLand = item.phase === 'land' && ['awaiting_input', 'capability_unavailable', 'not_eligible'].includes(item.workflowStatus);
  // An open fix blocks readmission. Its interrupted build or its published review can still continue.
  const publicationFailed = item.reason === 'review_fix_forge_refused' || item.reason === 'review_fix_publication_failed';
  const reviewFixOpen = publicationFailed || reviewFix.data?.inProgress === true || reviewFix.data?.handedOver === true;
  // A plan whose every step was empty has nothing left to build (M4 slice 3, §6.7): the server refuses a recheck there.
  const pendingDraft = item.preparing && item.reason === 'draft_retry_pending';
  const canResume = !pendingDraft && !missingBranch && !retired && !handedAtLand && item.reason !== 'plan_produced_no_change'
    && !(item.workflowStatus === 'suspended' && reviewFixOpen
      && item.phase !== 'build' && !(item.phase === 'review' && reviewFix.data?.publishedReview))
    && ['awaiting_input', 'capability_unavailable', 'suspended'].includes(item.workflowStatus);
  // A land fix keeps its pull request open; readmit would build a second one beside it. Only the server sees the history.
  const fixing = item.land?.fixInProgress === true;
  const canReadmit = !pendingDraft && !retired && !landed && !waitingAtLand && !fixing && !reviewFixOpen
    && ['not_eligible', 'stopped', 'failed', 'completed', 'awaiting_input', 'capability_unavailable'].includes(item.workflowStatus);
  // Composing is offered wherever a person could want the ticket read again: before anything is
  // prepared, and after an edit they made on purpose.
  // waiting_approval included on purpose: an assisted item sits at its plan gate, which is exactly when
  // an operator reads the ticket again and edits it. The server refuses anything a build has started.
  // The server refuses a composition once this generation has attempted a phase, because replacing the
  // task under a build that already ran needs an explicit re-admission. Offering the button there means
  // offering one that can only fail. The builds this generation already has are the visible half of that
  // rule — an approximation of work_phase_attempt, and deliberately the conservative one: it hides a
  // button the server might have allowed rather than offering one it must refuse.
  const attempted = (item.builds ?? []).some(build => build.generation === item.generation);
  // A generated item's specification and plan are written by the factory; the server refuses to copy its ticket.
  const canCompose = !pendingDraft && !stoppedByOperator(item) && !retired && !attempted && item.generated !== true
    && ['awaiting_input', 'capability_unavailable', 'not_eligible', 'stopped', 'waiting_approval'].includes(item.workflowStatus);
  if (!recoverable && !canResume && !canReadmit && !canCompose && !stoppable) return null;
  const restriction = handedAtLand && item.reason === 'land_policy_changed'
    ? landRestriction(item.policyReason, item.effectiveModes.LAND) : null;
  const landAction = recoverable ? 'Recover land' : 'Retry land';
  const landHint = (handedAtLand || recoverable) && !landNote.trim() ? `Write a land note to unlock ${landAction}.` : null;
  return <div className="work-actions">
    {publicationFailed && <p className="factory-note">{workReason(item.reason)}</p>}
    {canResume && item.reason === 'review_fix_forge_refused' && <p className="factory-note">
      Recheck and resume releases any retained repair and checks the pull request again. A new repair counts toward the item limits.
    </p>}
    {missingBranch && <p className="factory-note">This item has no branch to re-observe, so it cannot resume. Its prepared task or pull request is missing.</p>}
    {dialog && canResume && item.workflowStatus === 'suspended' &&
      <ResumeDialog id={item.id} revision={item.revision} started={started} cancel={() => setDialog(false)}
        done={number => { if (active.current) { setDialog(false); changed(undefined, number); } }} />}
    {restriction && <p className="factory-note">{restriction}</p>}
    {recoverable && <p className="factory-note">Recover land requests a new decision on the same reviewed commit or hands land back to you if policy prevents it. It cannot approve, merge or rebuild.</p>}
    {(handedAtLand || recoverable) && <SettingField label="Land note" scope="work item" hint="Required. Explain why land may be tried again.">
      <textarea aria-label="Land note" disabled={busy !== null} value={landNote} onChange={event => setLandNote(event.target.value)} /></SettingField>}
    {landHint && <p id={landHintId} className="prov-sub">{landHint}</p>}
    <div className="prov-actions">
      {offer && <button className="btn sm" type="button" disabled={busy !== null || push.data !== undefined && push.variables?.parkedAttemptId === offer.parkedAttemptId}
        onClick={() => void deliver(offer)}>{busy === 'push' ? 'Requesting delivery…' : 'Push again'}</button>}
      {(handedAtLand || recoverable) && <button className="btn sm" type="button" disabled={busy !== null || !landNote.trim()}
        aria-describedby={landHint ? landHintId : undefined} onClick={() => void requestLand()}>
        {busy === 'retry' ? (recoverable ? 'Recovering land…' : 'Retrying land…') : landAction}</button>}
      {canResume && <button className="btn sm" type="button" disabled={busy !== null || dialog}
        onClick={() => item.workflowStatus === 'suspended' ? setDialog(true) : void resume(false)}>
        {busy === 'resume' ? 'Rechecking…' : 'Recheck and resume'}</button>}
      {canReadmit && <button className="btn-ghost sm" type="button" disabled={busy !== null} onClick={() => void resume(true)}>
        {busy === 'readmit' ? 'Re-admitting…' : 'Re-admit under current policy'}</button>}
      {/* Readmit reuses the approved specification and plan of an item the factory writes them for; this writes them again (A7). */}
      {canReadmit && item.generated === true && <label className="field-check">
        <input type="checkbox" disabled={busy !== null} checked={regenerate} onChange={event => setRegenerate(event.target.checked)} />
        <span>Regenerate specification and plan</span></label>}
      {canCompose && <button className="btn-ghost sm" type="button" disabled={busy !== null} onClick={() => void compose()}>
        {busy === 'compose' ? 'Preparing…' : 'Prepare again from the ticket'}</button>}
    </div>
    {stoppable && <StopWorkItem key={`${item.id}:${item.revision}`} item={item} disabled={busy !== null}
      started={() => { setError(''); return started(); }} changed={changed} />}
    {busy && busy !== 'other' && <p className="factory-note" role="status">Working. The buttons unlock when the server answers.</p>}
    {error && <p className="prov-error" role="alert">{error}</p>}
  </div>;
}
