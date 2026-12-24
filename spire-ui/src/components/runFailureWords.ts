import type { RunFailure, RunView } from '../api';
import { formatCost } from '../money';
import { isChargedUnderItsReview } from './Runs';

const SEAT_PAID = 'A subscription paid for this run, so no tokens were billed.';

function pushedWords(pushed: boolean | null): string {
  if (pushed === null) return 'It is not known whether anything was pushed.';
  return pushed ? 'A commit of this run was pushed to its branch.' : 'Nothing was pushed.';
}

/** From the ledger's own lines. With no line, only a cause from before the agent proves that nothing was bought. */
function chargedWords(run: RunView, failure: RunFailure): string {
  const { millicents } = run.cost;
  const hasLines = millicents !== null || run.spend.unpricedLines > 0 || !!run.spend.listCost;
  if (!hasLines && !failure.agentMayHaveSpent) return 'Nothing was charged, because the agent did not start.';
  // Before the seat's words: a line with no amount can be another payer's, and an unknown is never "nothing was billed".
  if (millicents === null || run.spend.unpricedLines > 0) return 'What was charged is not known.';
  // A seat's lines hold an asserted zero. A real amount beside them is another payer's, and it was charged.
  if (millicents === 0 && (run.spend.listCost || run.credentialAuthMode === 'SUBSCRIPTION')) return SEAT_PAID;
  return `${formatCost(millicents)} was charged${isChargedUnderItsReview(run.kind) ? ' under its review' : ''}.`;
}

/** What the failure cost and what it left on the forge, from recorded facts; "not known" where there is none. */
export function failureConsequence(run: RunView, failure: RunFailure): string {
  return `${pushedWords(failure.pushed)} ${chargedWords(run, failure)}`;
}

const CREDENTIAL_CODES = ['CREDENTIAL_REJECTED', 'CREDENTIAL_RATE_LIMITED', 'ALL_CREDENTIALS_EXHAUSTED'];

/**
 * A code of a vendor or a harness that names the account or the sign-in: whole words of it, or an HTTP status of a refused
 * credential. A failed connection or an overloaded model has nothing to change in the settings.
 */
const ACCOUNT_CODE = /(?:^|_)(?:login|auth\w*|api_key|account|billing|quota|credits?|restricted|organization|subscription|permission|usage_limit)(?:_|$)|^40[123]$/i;

/** Where the credential of a run is changed, or null when the cause is neither the credential nor the vendor's account. */
export function credentialSettingsPath(run: RunView, failure: RunFailure): string | null {
  // The vendor refuses an account with an error of its own. It arrives as a model that gave no answer, or, once the agent
  // has said anything, as an agent that stopped. Only a code tells it from another error: a message is free text.
  const canBeRefusal = failure.code === 'MODEL_UNAVAILABLE' || failure.code === 'AGENT_FAILED';
  const isAccountRefused = canBeRefusal && ACCOUNT_CODE.test(failure.reportedCode ?? '');
  if (!isAccountRefused && !CREDENTIAL_CODES.includes(failure.code)) return null;
  return `/settings/ai-providers?tab=${run.credentialAuthMode === 'SUBSCRIPTION' ? 'harnesses' : 'keys'}`;
}
