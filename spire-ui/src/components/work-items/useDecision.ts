import { canAdminister } from '../../auth';
import { useMe } from '../../hooks/useMe';
import { decisionRequests, PERMISSION_WORDS, RESULT_WORDS } from './decisionRequests';
import { useDecisionAnswers } from './useDecisionAnswers';
import { useDecisionReads } from './useDecisionReads';
import { useDecisionTexts } from './useDecisionTexts';
import { isAcceptableUnverified, isVerifyResultGate, retryCannotChangeResult } from './VerifyResult';

/** Revisions a person may ask for per phase (§6.5); then only Approve or Reject remain. */
export const MAX_REVISIONS = 3;

interface Options {
  /** Off while the item waits for no decision: nothing is read and nothing is offered. */
  isEnabled?: boolean;
  onDecided: (notice: string) => void;
}

/**
 * One open decision, for every screen that can answer it: the item page and the dialog on the list. The gate and the
 * binding of its texts are checked here. Whether the texts are on screen is for the screen to say ({@link DecisionBox}).
 */
export function useDecision(itemId: string, { isEnabled = true, onDecided }: Options) {
  const isAdmin = canAdminister(useMe().me);
  const { loaded, apart, reading, itemGate, freshness, incomplete, recheck, readFailure, storedTitle } = useDecisionReads(itemId, { isEnabled });
  const gate = loaded?.approval?.gate ?? null;
  const gateKey = gate ? `${gate.id}:${gate.version}` : null;
  const answers = useDecisionAnswers(itemId, { gateKey, isOpen: isEnabled, onDecided });
  const texts = useDecisionTexts({ itemId, isAdmin, loaded, gateKey, isRefusal: !!itemGate?.refusal });

  const item = loaded?.item ?? null;
  const isResult = !!item && isVerifyResultGate(item);
  const isRefusal = !!gate?.refusal;
  const words = isResult || isRefusal ? RESULT_WORDS : PERMISSION_WORDS;

  const changes = freshness?.changes ?? [];
  return {
    ...answers, changes, incomplete, recheck,
    needsLandRefresh: gate?.phase === 'land' && changes.length > 0,
    replacement: answers.replaced ? gate : null,
    isAdmin, item, gate, approval: loaded?.approval ?? null, isLoaded: !!loaded, apart, reading, storedTitle,
    readError: readFailure ? String(readFailure) : '',
    error: answers.answerError || (readFailure ? String(readFailure) : ''),
    texts, isResult, isRefusal, words,
    ...decisionRequests({ gate, note: answers.note, words, draftName: texts.draftName, send: answers.send }),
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
