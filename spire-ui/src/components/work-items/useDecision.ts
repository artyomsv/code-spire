import { canAdminister } from '../../auth';
import { useMe } from '../../hooks/useMe';
import * as approvalsApi from './approvalsApi';
import { useDecisionAnswers } from './useDecisionAnswers';
import { useDecisionReads } from './useDecisionReads';
import { useDecisionTexts } from './useDecisionTexts';
import { isAcceptableUnverified, isVerifyResultGate, retryCannotChangeResult } from './VerifyResult';

/** Revisions a person may ask for per phase (§6.5); then only Approve or Reject remain. */
export const MAX_REVISIONS = 3;

/** What the two answer buttons say, and what is reported after each: a verify result gate asks about a result, not permission. */
interface AnswerWords { yes: string; yesBusy: string; no: string; noBusy: string; done: (approve: boolean, phase: string) => string }
const RESULT_WORDS: AnswerWords = {
  yes: 'Retry build', yesBusy: 'Retrying…', no: 'Stop', noBusy: 'Stopping…',
  done: (approve) => (approve ? 'Retrying the build.' : 'Stopped after verification.'),
};
const PERMISSION_WORDS: AnswerWords = {
  yes: 'Approve', yesBusy: 'Approving…', no: 'Reject', noBusy: 'Rejecting…',
  done: (approve, phase) => (approve ? `Approved the ${phase} decision. The item continues.` : `Rejected the ${phase} decision. The item stops here.`),
};

interface Options {
  /** Off while the item waits for no decision: nothing is read and nothing is offered. */
  isEnabled?: boolean;
  onDecided: (notice: string) => void;
}

/**
 * One open decision, for every screen that can answer it: the item page and the dialog on the list. The checks are here
 * and not in a screen, so no screen can offer Approve for a text that it does not show.
 */
export function useDecision(itemId: string, { isEnabled = true, onDecided }: Options) {
  const isAdmin = canAdminister(useMe().me);
  const { loaded, apart, reading, itemGate, readFailure, storedTitle } = useDecisionReads(itemId, isEnabled);
  const gate = loaded?.approval?.gate ?? null;
  const gateKey = gate ? `${gate.id}:${gate.version}` : null;
  const answers = useDecisionAnswers(itemId, { gateKey, isOpen: isEnabled, onDecided });
  const { note, send } = answers;
  const texts = useDecisionTexts({ itemId, isAdmin, loaded, gateKey, isRefusal: !!itemGate?.refusal });

  const item = loaded?.item ?? null;
  const isResult = !!item && isVerifyResultGate(item);
  const isRefusal = !!gate?.refusal;
  const words = isResult || isRefusal ? RESULT_WORDS : PERMISSION_WORDS;

  function decide(approve: boolean) {
    if (gate) void send({ kind: approve, bind: `${gate.id}:${gate.version}`, approve, done: words.done(approve, gate.phase),
      run: key => approvalsApi.answer(gate, key, approve, note) });
  }

  // Revise is a rejection that keeps the item going (decision 8): the note is what the next run is given.
  function revise() {
    if (gate) void send({ kind: 'revise', bind: `${gate.id}:${gate.version}:revise`, approve: false,
      done: `Asked for a new ${texts.draftName}. The factory writes it with your note.`,
      run: key => approvalsApi.revise(gate, key, note) });
  }

  // Accept unverified goes on with the build that waits (artyomsv/code-spire#615). The note is required: it is the only
  // record of why a build was delivered without its checks.
  function acceptUnverified() {
    if (gate) void send({ kind: 'accept', bind: `${gate.id}:${gate.version}:accept`, approve: true,
      done: 'Accepted the build unverified. The item continues.', run: key => approvalsApi.acceptUnverified(gate, key, note.trim()) });
  }

  return {
    ...answers,
    replacement: answers.replaced ? gate : null,
    isAdmin, item, gate, approval: loaded?.approval ?? null, isLoaded: !!loaded, apart, reading, storedTitle,
    readError: readFailure ? String(readFailure) : '',
    error: answers.answerError || (readFailure ? String(readFailure) : ''),
    texts, isResult, isRefusal, words, decide, revise, acceptUnverified,
    // With no check commands a new build is unverified again, so Retry build would only spend a run.
    isApproveOffered: !isRefusal && !(isResult && retryCannotChangeResult(item?.progress?.execution?.verification)),
    isAcceptOffered: isAdmin && !!item && isAcceptableUnverified(item),
    isReviseOffered: isAdmin && !!texts.written && texts.revisionsUsed < MAX_REVISIONS,
  };
}

export type Decision = ReturnType<typeof useDecision>;

export interface DecisionProps {
  decision: Decision;
}
