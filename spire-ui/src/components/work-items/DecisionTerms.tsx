import { useQuery } from '@tanstack/react-query';
import type { WorkItemDetail } from '../../api';
import { formatEventTime } from '../../format';
import { formatCost } from '../../money';
import CopyField from '../CopyField';
import type { Decision, DecisionProps } from './useDecision';
import { REVIEW_FIX_EVENTS, reviewFixQuery } from './useReviewFixes';
import { isVerifyResultGate, noChecksOutcome, resultReason, retryCannotChangeResult } from './VerifyResult';
import { STEPS_BINDING } from './workPreparationApi';

const HOUR_MILLISECONDS = 3_600_000;

function hours(seconds: number) {
  const value = seconds / 3600;
  return value === 1 ? '1 hour' : `${Number.isInteger(value) ? value : value.toFixed(1)} hours`;
}

/** "in 23 h", or "expired" — relative, because an absolute timestamp does not say whether to hurry. */
function expiresIn(iso: string, now: number) {
  const left = new Date(iso).getTime() - now;
  if (left <= 0) return 'expired';
  return left < HOUR_MILLISECONDS ? `in ${Math.max(1, Math.round(left / 60_000))} min` : `in ${Math.round(left / HOUR_MILLISECONDS)} h`;
}

/** What Retry build does, by why the build was not verified (M4; plan steps, M4 slice 3 decisions 7 and 11). */
function retryCopy(item: WorkItemDetail): string {
  const reason = resultReason(item);
  if (retryCannotChangeResult(item.progress?.execution?.verification))
    return 'Retry build is not offered: this item has no check commands, so a new build would not be checked either.';
  if (reason === 'host_away') return 'Start the run worker of that host first. Retry builds this step again from where it started, and waits for that host.';
  if (reason === 'step_run_failed') return "The step's run failed before it was verified; Retry builds this step again from where it started.";
  if (reason === 'checkpoint_missing' && item.preparation?.bindingVersion === STEPS_BINDING)
    return "The earlier steps' commits are gone; Readmit builds the plan again from step 1.";
  if (reason === 'checkpoint_missing') return "A new build starts again from the base, because this build's commits could not be read. The failure goes in its prompt.";
  return "A new build starts from this build's last commit, with the failure in its prompt.";
}

/**
 * Whether the build that a retry starts is a repair of the pull request (artyomsv/code-spire#767). The server says whether
 * a fix holds it; undefined until it has answered. Asked only at the gate that offers a retry.
 */
function useIsRepair(item: WorkItemDetail): boolean | undefined {
  const fixedReview = isVerifyResultGate(item)
    && item.events.some(event => REVIEW_FIX_EVENTS.includes(event.type) && event.generation === item.generation);
  const reviewFix = useQuery({ ...reviewFixQuery(item), enabled: fixedReview });
  if (item.land?.fixInProgress) return true;
  return fixedReview ? reviewFix.data?.inProgress : false;
}

/** What approving a failed check does, and the limit that it counts on. While the kind of build is not known, it promises no build. */
function retryText(item: WorkItemDetail, isRepair: boolean | undefined): string {
  if (retryCannotChangeResult(item.progress?.execution?.verification)) return retryCopy(item);
  const { runs = 0, repairs = 0 } = item.progress ?? {};
  const maxBuilds = item.effectiveLimits?.maxRunsPerItem;
  if (maxBuilds === 0) return 'No build starts: the limit for builds of the plan is 0, which stops every build, repairs too.';
  if (isRepair === undefined) return 'Retry build continues this item if its limits still allow a build. Whether that build is a repair is not known yet.';
  const allowed = isRepair ? item.maxRepairs : maxBuilds;
  if (typeof allowed === 'number' && (isRepair ? repairs : runs) >= allowed)
    return `No build starts: this item has no ${isRepair ? 'repairs' : 'builds of the plan'} left. It stops at that limit, and an administrator can raise it.`;
  if (!isRepair) return `${retryCopy(item)} It counts as a build of the plan.`;
  return "A new build starts from the pull request's last commit, with the failure in its prompt. It counts as a repair of this item, not as a build of the plan.";
}

/** What approving starts, and within which limits. A text made for an older build setup starts nothing. */
function Consequence({ item, phase, texts }: { item: WorkItemDetail; phase: string; texts: Decision['texts'] }) {
  const isRepair = useIsRepair(item);
  if (texts.written && texts.view?.setupChanged) return <section aria-label="If you approve">
    <p>Approving starts no build, because the build setup changed after this {texts.draftName} was begun. Answer this decision, then readmit the item.</p>
  </section>;
  if (texts.written && texts.view?.toolsRefusal) return <section aria-label="If you approve">
    <p>Approving starts no build, because the tools of a check are refused.</p>
  </section>;
  const isResult = isVerifyResultGate(item);
  const limits = item.effectiveLimits;
  const hasNoChecks = !isResult && (phase === 'plan' || phase === 'build') && item.preparation && !item.preparation.verifyCommands?.length;
  return <section aria-label="If you approve">
    {isResult && <p>{retryText(item, isRepair)}</p>}
    {!isResult && phase === 'plan' && limits && <p>One build starts. It stops at <b>{formatCost(limits.maxCostMillicents)}</b> or after <b>{hours(limits.maxWallClockSeconds)}</b>, and the plan may use up to <b>{limits.maxRunsPerItem}</b> builds. Repairs of the pull request have a limit of their own.</p>}
    {!isResult && !(phase === 'plan' && limits) && <p>The {phase} phase continues within this item's limits.</p>}
    {hasNoChecks && <p className="prov-note">No check commands are set for this item. {noChecksOutcome(item.effectiveModes)}</p>}
  </section>;
}

/** What an answer starts and how long the question stays open. A refused push has no deadline and says its own terms. */
export default function DecisionTerms({ decision: { item, gate, texts, changes } }: DecisionProps) {
  if (!item || !gate?.expiresAt || gate.refusal) return null;
  const expiry = expiresIn(gate.expiresAt, Date.now());
  return <div className="decision-terms">
    {!changes.length && <Consequence item={item} phase={gate.phase} texts={texts} />}
    <p>Opened {formatEventTime(gate.openedAt)} · <span className={expiry === 'expired' || expiry.endsWith('min') ? 'chip warn' : 'chip'}>{expiry === 'expired' ? 'expired' : `expires ${expiry}`}</span></p>
  </div>;
}

/** A merge after a takeover is approved with the complete command only, and the screen cannot tell which merge is one. */
function shortForm(phase: string): string {
  return phase === 'land'
    ? '/reject alone also works while this is the only open decision, from 30 seconds after it opened. To approve, post the complete command.'
    : 'While this is the only open decision, /approve or /reject alone also works, from 30 seconds after it opened.';
}

/** The other ways to answer, folded: a person who reads this can answer here. */
export function DecisionTracker({ decision: { gate, approval, needsLandRefresh } }: DecisionProps) {
  if (needsLandRefresh || !gate?.expiresAt || gate.refusal || !approval?.trackerCommand) return null;
  return <details className="stop-fold decision-tracker" aria-label="Other ways to answer"><summary>Answer on the ticket</summary>
    <CopyField label="Tracker command" value={approval.trackerCommand} hint={`Allowed people can post this on the ticket. Use /reject with the same values to refuse. ${shortForm(gate.phase)} Other comments on the ticket change nothing.`} />
    {gate.phase === 'land' && <p className="prov-note">{approval.prReviewAvailable ? 'Approving the pull request review also answers this decision.' : approval.prReviewDetail}</p>}
  </details>;
}
