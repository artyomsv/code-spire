import { useState } from 'react';

/** Which answer is on its way: Approve or Retry (true), Reject or Stop (false), Revise, Accept unverified or Deliver. */
export type Answering = boolean | 'revise' | 'accept' | 'deliver' | null;

export interface FormOptions {
  /** The gate and version on screen; null while none is known. */
  gateKey: string | null;
  /** False once the item waits for no decision, which ends the form of the last one. */
  isOpen: boolean;
}

/**
 * The form of one decision and which gate it belongs to. A change notice can arrive before the answer returns, so a
 * refusal stays beside the old decision until the operator explicitly opens the replacement, with an empty form.
 *
 * On the item page the form outlives its decision: an answered gate is locked until the item moves on, and the next
 * decision then opens by itself, because nobody was reading an older one.
 */
export function useDecisionForm({ gateKey, isOpen }: FormOptions) {
  const [reviewing, setReviewing] = useState<string | null>(null);
  const [closedGate, setClosedGate] = useState<string | null>(null);
  const [settledGate, setSettledGate] = useState<string | null>(null);
  const [answerError, setAnswerError] = useState('');
  const [note, setNote] = useState(''), [answering, setAnswering] = useState<Answering>(null);
  if (gateKey && reviewing !== gateKey && (!reviewing || reviewing === settledGate)) setReviewing(gateKey);
  // Answered elsewhere: the note was about that decision. A refused answer stays, because its reason is not read yet.
  if (!isOpen && reviewing && answering === null && !answerError) {
    setReviewing(null);
    setNote('');
  }
  return {
    note, setNote, answering, setAnswering, answerError, setAnswerError,
    openCurrent() { setNote(''); setAnswerError(''); setReviewing(gateKey); },
    close() { setClosedGate(gateKey); },
    settle() { setSettledGate(gateKey); setNote(''); },
    closed: !!gateKey && gateKey === closedGate,
    /** This gate has its answer; the item has not been read since. */
    settled: !!gateKey && gateKey === settledGate,
    replaced: !!gateKey && !!reviewing && reviewing !== gateKey && reviewing !== settledGate,
  };
}
