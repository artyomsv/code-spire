import type { Decision, DecisionProps } from './useDecision';

/** Whether the decision on screen ended while a person read it, so that nothing of it may be answered. */
export const isDecisionOver = (decision: Decision) => decision.closed || decision.replacement !== null;

/**
 * The decision on screen was answered, expired or replaced. A new one opens only on request, with an empty form: nobody
 * may answer a question that changed under their hand.
 */
export default function DecisionReplaced({ decision }: DecisionProps) {
  const { closed, replacement, error, readError, reading, answering, reviewReplacement } = decision;
  const unconfirmed = 'Could not confirm the current decision. Load this page again.';
  return <>
    {error && <p className="prov-error" role="alert">{error}</p>}
    {closed && <p className="prov-note">{reading || answering !== null ? 'Checking for a new decision…' : unconfirmed}</p>}
    {!closed && replacement && <>
      <p className="prov-note">{readError ? unconfirmed
        : 'A new decision is available. Review it separately. Your previous answer does not carry over.'}</p>
      {!readError && <div className="prov-actions"><button className="btn sm" type="button" disabled={answering !== null || reading} onClick={reviewReplacement}>
        Review the new {replacement.phase} decision</button></div>}
    </>}
  </>;
}
