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
import { composePreparation, pushAgain, type PushOpportunity } from './workPreparationApi';
import { retiredSource } from './workJourney';
import { REVIEW_FIX_EVENTS, reviewFixQuery } from './useReviewFixes';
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

function useActionState(props: Props) {
  const { item, isLocked } = props;
  const active = useRef(true);
  useEffect(() => { active.current = true; return () => { active.current = false; }; }, []);
  const [action, setAction] = useState<'resume' | 'readmit' | 'compose' | 'retry' | 'push' | null>(null), [error, setError] = useState('');
  const held = action ?? (isLocked ? 'other' : null);
  const busy = useStoppingWorkItem(item.id) ? 'stop' : held;
  return { ...props, active, busy, error, setError, setAction };
}

type Actions = ReturnType<typeof useActionState>;

function useDelivery({ item, started, changed, active, setAction, setError }: Actions) {
  // Whether a review fix holds the pull request is the server's to say (artyomsv/code-spire#623); asked only after one began.
  const fixedReview = item.events.some(event => REVIEW_FIX_EVENTS.includes(event.type) && event.generation === item.generation);
  const reviewFix = useQuery({ ...reviewFixQuery(item), enabled: fixedReview });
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
  return { push, offer, deliver, reviewFix };
}

function useResume({ item, started, changed, active, setAction, setError, onComposing }: Actions) {
  const [dialog, setDialog] = useState(false), [regenerate, setRegenerate] = useState(false);
  async function resume(readmit: boolean) {
    const number = started(); setAction(readmit ? 'readmit' : 'resume'); setError('');
    try {
      const outcome = readmit && regenerate ? await resumeWorkItem(item, true, undefined, true) : await resumeWorkItem(item, readmit);
      if (active.current) changed(outcome.detail ? workRefusal(outcome.reason, outcome.detail) : undefined, number);
    }
    catch (failure) {
      if (active.current) setError(!readmit && failure instanceof Error ? failure.message : String(failure));
    } finally { if (active.current) setAction(null); }
  }
  async function compose() {
    const number = started(); setAction('compose'); onComposing?.(true); setError('');
    try {
      const outcome = await composePreparation(item.id, item.revision);
      if (active.current) changed(workReason(outcome.reason), number);
    }
    catch (failure) { if (active.current) setError(String(failure instanceof Error ? failure.message : failure)); }
    finally { onComposing?.(false); if (active.current) setAction(null); }
  }
  return { dialog, setDialog, regenerate, setRegenerate, resume, compose };
}

function useLandRequest({ item, started, changed, active, setAction, setError }: Actions, { handedAtLand }: ReturnType<typeof availability>) {
  const [landNote, setLandNote] = useState('');
  const landHintId = useId();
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
  const landAction = recoverable ? 'Recover land' : 'Retry land';
  const landHint = (handedAtLand || recoverable) && !landNote.trim() ? `Write a land note to unlock ${landAction}.` : null;
  return { landNote, setLandNote, landHintId, recoverable, requestLand, landHint, landAction };
}

function availability(item: WorkItemDetail, reviewFix: ReturnType<typeof useDelivery>['reviewFix']) {
  const coordinates = item.preparation != null || item.progress?.execution?.pullRequest != null;
  const missingBranch = item.workflowStatus === 'suspended' && !coordinates;
  const stoppable = item.workflowStatus !== 'completed' && item.workflowStatus !== 'stopped';
  const landed = item.progress?.execution?.landing != null;
  const retired = retiredSource(item);
  const handedAtLand = stoppable && !retired && item.land?.handedOver === true;
  const waitingAtLand = item.phase === 'land' && ['awaiting_input', 'capability_unavailable', 'not_eligible'].includes(item.workflowStatus);
  const publicationFailed = item.reason === 'review_fix_forge_refused' || item.reason === 'review_fix_publication_failed';
  const reviewFixOpen = publicationFailed || reviewFix.data?.inProgress === true || reviewFix.data?.handedOver === true;
  const pendingDraft = item.preparing && item.reason === 'draft_retry_pending';
  const canResume = !pendingDraft && !missingBranch && !retired && !handedAtLand && item.reason !== 'plan_produced_no_change'
    && !(item.workflowStatus === 'suspended' && reviewFixOpen
      && item.phase !== 'build' && !(item.phase === 'review' && reviewFix.data?.publishedReview))
    && ['awaiting_input', 'capability_unavailable', 'suspended'].includes(item.workflowStatus);
  const fixing = item.land?.fixInProgress === true;
  const canReadmit = !pendingDraft && !retired && !landed && !waitingAtLand && !fixing && !reviewFixOpen
    && ['not_eligible', 'stopped', 'failed', 'completed', 'awaiting_input', 'capability_unavailable'].includes(item.workflowStatus);
  // Composing again is safe only before the first build of this generation.
  const attempted = (item.builds ?? []).some(build => build.generation === item.generation);
  const canCompose = !pendingDraft && !stoppedByOperator(item) && !retired && !attempted && item.generated !== true
    && ['awaiting_input', 'capability_unavailable', 'not_eligible', 'stopped', 'waiting_approval'].includes(item.workflowStatus);
  return { canResume, canReadmit, canCompose, stoppable, handedAtLand, publicationFailed, missingBranch };
}

interface Controls {
  actions: Actions;
  delivery: ReturnType<typeof useDelivery>;
  plan: ReturnType<typeof useResume>;
  land: ReturnType<typeof useLandRequest>;
  allowed: ReturnType<typeof availability>;
}

function ActionButtons({ actions, delivery, plan, land, allowed }: Controls) {
  const { item, busy } = actions;
  const { offer, push, deliver } = delivery;
  const { canResume, canReadmit, canCompose, handedAtLand } = allowed;
  const { dialog, setDialog, regenerate, setRegenerate, resume, compose } = plan;
  const { recoverable, landNote, landHint, landHintId, requestLand, landAction } = land;
  return <div className="prov-actions">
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
    </div>;
}

function ActionNotes({ actions, plan, land, allowed }: Controls) {
  const { item, busy, started, changed, active } = actions;
  const { dialog, setDialog } = plan;
  const { canResume, missingBranch, publicationFailed, handedAtLand } = allowed;
  const { recoverable, landNote, setLandNote, landHintId, landHint } = land;
  const restriction = handedAtLand && item.reason === 'land_policy_changed'
    ? landRestriction(item.policyReason, item.effectiveModes.LAND) : null;
  return <>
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
  </>;
}

/** Administrator actions for the displayed revision. */
export default function WorkItemActions(props: Props) {
  const { me } = useMe();
  const actions = useActionState(props);
  const { item, busy, started, changed, setError, error } = actions;
  const delivery = useDelivery(actions);
  const plan = useResume(actions);
  const allowed = availability(item, delivery.reviewFix);
  const land = useLandRequest(actions, allowed);
  const { canResume, canReadmit, canCompose, stoppable } = allowed;
  if (!canAdminister(me) || (!land.recoverable && !canResume && !canReadmit && !canCompose && !stoppable)) return null;
  const controls = { actions, delivery, plan, land, allowed };
  return <div className="work-actions">
    <ActionNotes {...controls} />
    <ActionButtons {...controls} />
    {stoppable && <StopWorkItem key={`${item.id}:${item.revision}`} item={item} disabled={busy !== null}
      started={() => { setError(''); return started(); }} changed={changed} />}
    {busy && busy !== 'other' && <p className="factory-note" role="status">Working. The buttons unlock when the server answers.</p>}
    {error && <p className="prov-error" role="alert">{error}</p>}
  </div>;
}
