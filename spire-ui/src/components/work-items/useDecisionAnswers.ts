import { useEffect, useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import * as approvalsApi from './approvalsApi';
import { refreshWorkItem } from './useWorkItemChanges';
import { workKeys } from './workQueries';

/** Which answer is on its way: Approve or Retry (true), Reject or Stop (false), Revise, Accept unverified or Deliver. */
export type Answering = boolean | 'revise' | 'accept' | 'deliver' | null;

/** One answer to send: what it is, the gate it binds, and the request that carries its key. */
export interface Send {
  kind: Exclude<Answering, null>;
  /** The gate and version the answer is for, plus the kind when two answers share an approve value. */
  bind: string;
  approve: boolean;
  run: (key: string) => Promise<void>;
  done: string;
}

interface Options {
  /** The gate and version on screen; null while none is known. */
  gateKey: string | null;
  /** False once the item waits for no decision, which ends the form of the last one. */
  isOpen: boolean;
  onDecided: (notice: string) => void;
}

/**
 * The answer state of one decision: the note, the answer identity, the refusal and the replacement. A change
 * notice can arrive before the POST returns, so a refusal stays beside the old decision until the operator explicitly
 * opens the replacement, with an empty form and a new answer key.
 *
 * On the item page the form outlives its decision: an answered gate is locked until the item moves on, and the next
 * decision then opens by itself, because nobody was reading an older one.
 */
export function useDecisionAnswers(itemId: string, { gateKey, isOpen, onDecided }: Options) {
  const client = useQueryClient();
  const [reviewing, setReviewing] = useState<string | null>(null);
  const [closedGate, setClosedGate] = useState<string | null>(null);
  const [settledGate, setSettledGate] = useState<string | null>(null);
  const [answerError, setAnswerError] = useState('');
  const [note, setNote] = useState(''), [answering, setAnswering] = useState<Answering>(null);
  // Reuse an answer identity after a transport failure, but never attach it to a different gate, answer or note.
  const attempt = useRef<{ key: string; gate: string; approve: boolean; note: string } | null>(null);
  const live = useRef(true);
  useEffect(() => { live.current = true; return () => { live.current = false; }; }, []);
  if (gateKey && reviewing !== gateKey && (!reviewing || reviewing === settledGate)) setReviewing(gateKey);
  // Answered elsewhere: the note was about that decision. A refused answer stays, because its reason is not read yet.
  if (!isOpen && reviewing && answering === null && !answerError) {
    setReviewing(null);
    setNote('');
  }

  function reviewReplacement() {
    attempt.current = null;
    setNote('');
    setAnswerError('');
    setReviewing(gateKey);
  }

  // Every refused answer is explained. A conflict also re-reads the item and its decisions: they changed.
  async function refused(failure: unknown) {
    if (live.current) setAnswerError(failure instanceof Error ? failure.message : String(failure));
    if (!(failure instanceof approvalsApi.DecisionConflict)) return;
    if (live.current && failure.superseded) setClosedGate(gateKey);
    void client.invalidateQueries({ queryKey: workKeys.lists() });
    void client.invalidateQueries({ queryKey: workKeys.steps(itemId) });
    void client.invalidateQueries({ queryKey: workKeys.drafts(itemId) });
    await Promise.all([
      client.invalidateQueries({ queryKey: workKeys.allApprovals() }),
      client.invalidateQueries({ queryKey: workKeys.item(itemId), exact: true }),
    ]);
  }

  async function send({ kind, bind, approve, run, done }: Send) {
    const previous = attempt.current;
    const decision = previous && previous.gate === bind && previous.approve === approve && previous.note === note
      ? previous : { key: crypto.randomUUID(), gate: bind, approve, note };
    attempt.current = decision; setAnswering(kind); setAnswerError('');
    try {
      await run(decision.key);
      refreshWorkItem(client, itemId);
      if (live.current) {
        setSettledGate(gateKey);
        setNote('');
        onDecided(done);
      }
    } catch (failure) { await refused(failure); }
    finally { if (live.current) setAnswering(null); }
  }

  return {
    note, setNote, answering, answerError, send, reviewReplacement,
    closed: !!gateKey && gateKey === closedGate,
    /** This gate has its answer; the item has not been read since. */
    settled: !!gateKey && gateKey === settledGate,
    replaced: !!gateKey && !!reviewing && reviewing !== gateKey && reviewing !== settledGate,
  };
}
