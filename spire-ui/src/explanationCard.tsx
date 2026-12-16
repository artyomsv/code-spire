import type { ReviewDetail, ReviewStatus } from './api';
import { restartSentence } from './reviewRestart';

/** How a status that has no findings to list explains itself instead. */
interface StatusExplanation {
  heading: string;
  /** Severity class behind the card's stripe: an operator has something to do, or hasn't. */
  tone: 'warning' | 'nit';
}

/**
 * The statuses whose card says what happened rather than listing findings — a lookup, so a status
 * missing from it is the *absence* of an explanation card rather than a silent fall-through into
 * the branches below.
 *
 * <p>`refused` is here because it is the case that fall-through got wrong: a cap declined to spend
 * on the diff, and with no findings and no reconciliation the card told the operator it was clean.
 * Its own heading, because nothing stalled and nothing stopped — the review never ran. This is also
 * the only place in the UI that renders `r.note`, which for a refusal is the actionable half (raise
 * the cap, or split the pull request).
 */
const STATUS_EXPLANATIONS: Partial<Record<ReviewStatus, StatusExplanation>> = {
  failed: { heading: 'Why it stalled', tone: 'warning' },
  cancelled: { heading: 'Why it stopped', tone: 'nit' },
  refused: { heading: 'Why it was refused', tone: 'warning' },
  skipped: { heading: 'Why it was skipped', tone: 'warning' },
};

/** Not a status, so it cannot live in the record above — see {@link findingsCard}. */
const DEGRADED_EXPLANATION: StatusExplanation = { heading: 'Why there is no result', tone: 'warning' };

/** Shown when a status that owes an explanation carries no note — an empty card reads as
 *  "nothing to see here", which is the reassurance these branches exist to withhold. */
const NO_NOTE_RECORDED = 'No explanation was recorded.';

/** The card of a review that has no findings to list and owes an explanation, or null when it owes none. */
export function explanationCard(r: ReviewDetail) {
  // Keyed by status, so it can only ever describe a condition that IS one. `degraded` is a separate
  // dimension on purpose (like `truncated` and `archivedAt`), which means a run that produced
  // nothing fell straight past this to the empty-findings branch and told the operator the diff was
  // reviewed and clean — the identical failure `refused` had, for the identical reason. The note is
  // rendered ONLY inside this branch, so it was also written, stored, sent over the wire and shown
  // nowhere.
  const explanation = r.degraded && r.status === 'completed'
    ? DEGRADED_EXPLANATION
    : STATUS_EXPLANATIONS[r.status];
  if (!explanation) return null;
  const restart = r.status === 'failed' ? restartSentence(r.restart) : null;
  return (
    <div className="card">
      <div className="head">
        <span className="k">//</span>
        <h3>{explanation.heading}</h3>
      </div>
      <div className="body">
        <div className={`finding ${explanation.tone}`}>
          <div className="stripe"></div>
          <div className="fbody">
            <div className="msg" style={{ marginTop: 0 }}>{r.note?.trim() ? r.note : NO_NOTE_RECORDED}</div>
            {restart && <div className="msg">{restart}</div>}
          </div>
        </div>
        {r.errorDetail && (
          <details className="error-detail" open>
            <summary>Error detail</summary>
            <pre className="mono">{r.errorDetail}</pre>
          </details>
        )}
      </div>
    </div>
  );
}
