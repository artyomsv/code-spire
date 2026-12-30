import { useState } from 'react';
import ConfirmDialog from '../ConfirmDialog';
import type { WorkItemDetail } from '../../api';
import type { Gate } from './approvalsApi';
import { resolveRefusal, type RefusalAction } from './refusalApi';
import type { Answering, Send } from './useDecisionAnswers';

interface Props {
  gate: Gate;
  item: WorkItemDetail;
  note: string;
  answering: Answering;
  /** Another request holds the item, so no answer may start. */
  isLocked?: boolean;
  send: (answer: Send) => Promise<void>;
}

const KIND: Record<RefusalAction, Exclude<Answering, null>> = { retry: true, deliver: 'deliver', stop: false };
const DONE: Record<RefusalAction, string> = {
  retry: 'Retrying the refused step.',
  deliver: 'Delivery started for the accepted steps.',
  stop: 'Stopped the plan without publishing.',
};

/**
 * The answers to a protected-path refusal: Retry this step, Deliver accepted steps, Stop. Stop releases the accepted
 * work that waits, so it asks first (the .codespire rule for a destructive action).
 */
export default function RefusalActions({ gate, item, note, answering, isLocked = false, send }: Props) {
  const [confirming, setConfirming] = useState(false);
  const actions = item.refusalDecision?.actions ?? [];
  const accepted = item.refusalDecision?.acceptedSteps ?? [];
  const isHeld = isLocked || answering !== null;
  const busy = isHeld || confirming;

  function answer(action: RefusalAction) {
    return send({ kind: KIND[action], bind: `${gate.id}:${gate.version}:${action}`, approve: action !== 'stop', done: DONE[action],
      run: key => resolveRefusal(action, gate, key, note) });
  }

  // A request that started while the question was open wins; the dialog shows why nothing was stopped.
  async function stop() {
    if (isHeld) throw new Error('Another request is on its way. Try again when it ends.');
    await answer('stop');
  }

  return <>
    <button className="btn" type="button" disabled={busy || !actions.includes('retry')}
      onClick={() => void answer('retry')}>{answering === true ? 'Retrying…' : 'Retry this step'}</button>
    <button className="btn" type="button" disabled={busy || !actions.includes('deliver')}
      onClick={() => void answer('deliver')}>{answering === 'deliver' ? 'Starting delivery…' : 'Deliver accepted steps'}</button>
    {actions.includes('stop') && <button className="btn-ghost danger" type="button" disabled={busy}
      onClick={() => setConfirming(true)}>{answering === false ? 'Stopping…' : 'Stop'}</button>}
    {confirming && <ConfirmDialog title="Stop this plan?" danger confirmLabel="Stop" busyLabel="Stopping…"
      message={accepted.length
        ? `Stop ends the item without publishing. The accepted work of ${accepted.length === 1 ? 'step' : 'steps'} ${accepted.join(', ')} is released and cannot be delivered later.`
        : 'Stop ends the item without publishing. No accepted step has made changes.'}
      onConfirm={stop} onClose={() => setConfirming(false)} />}
  </>;
}
