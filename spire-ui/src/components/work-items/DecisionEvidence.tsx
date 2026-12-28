import { useQuery } from '@tanstack/react-query';
import type { WorkItemDetail } from '../../api';
import { formatEventTime } from '../../format';
import { formatCost } from '../../money';
import FactoryDocument, { SourceToggle } from './FactoryDocument';
import PlanView, { PlanWarnings } from './PlanView';
import CopyField from '../CopyField';
import { harnessLabel } from '../harnessLabels';
import { agentInternetLabel } from './agentInternet';
import type { Approval } from './approvalsApi';
import type { Artifact } from './workPreparationApi';
import { workRefusal } from './workReasons';
import { isVerifyResultGate, noChecksOutcome, resultReason, retryCannotChangeResult } from './VerifyResult';
import { STEPS_BINDING, workReviewFixes } from './workPreparationApi';
import type { PreparationEvidence } from './workPreparationApi';
import { REVIEW_FIX_EVENTS } from './useReviewFixes';
import { workKeys } from './workQueries';

interface Props {
  item: WorkItemDetail;
  approval: Approval;
  evidence: PreparationEvidence | null;
  evidenceError: string;
}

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

/**
 * The parts of a decision an approver has to read before answering: what is bound, what approving
 * starts, how long it stays open and where else it can be answered. Every value is the recorded one;
 * a ticket that moved since registration is named instead of shown, so its unapproved text never
 * reads as the evidence.
 */
/**
 * Where an approved text lives. A STORED artifact is not another ticket: it is the snapshot this
 * deployment composed from the ticket it links to, and an edit to that ticket does not change it.
 */
function ArtifactRef({ artifact }: { artifact: Artifact }) {
  if (artifact.origin !== 'STORED') return <a href={artifact.location.link} target="_blank" rel="noreferrer">#{artifact.location.issueKey}</a>;
  return <>composed from <a href={artifact.location.link} target="_blank" rel="noreferrer">#{artifact.location.issueKey}</a></>;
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
  const reviewFix = useQuery({ queryKey: workKeys.reviewFixesOf(item.id, item.generation), queryFn: () => workReviewFixes(item.id), enabled: fixedReview });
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

/** A merge after a takeover is approved with the complete command only, and the screen cannot tell which merge is one. */
function shortForm(phase: string): string {
  return phase === 'land'
    ? '/reject alone also works while this is the only open decision, from 30 seconds after it opened. To approve, post the complete command.'
    : 'While this is the only open decision, /approve or /reject alone also works, from 30 seconds after it opened.';
}

export default function DecisionEvidence({ item, approval, evidence, evidenceError }: Props) {
  const isRepair = useIsRepair(item);
  const { gate } = approval;
  const preparation = item.preparation;
  const limits = item.effectiveLimits;
  const reused = gate.phase === 'plan' && !!evidence?.steps?.length;
  if (gate.refusal || !gate.expiresAt) return null;
  const expiry = expiresIn(gate.expiresAt, Date.now());
  return <div className="decision">
    {preparation && <section className="decision-sec" aria-label="What you approve">
      <h4>What you approve</h4>
      {evidenceError && <p className="prov-error" role="alert">The tickets could not be read: {evidenceError}</p>}
      {evidence?.reason && <p className="prov-error" role="alert">{workRefusal(evidence.reason, evidence.detail)}</p>}
      <dl className="panel-grid decision-facts">
        <div><dt>Specification</dt><dd className="v"><ArtifactRef artifact={preparation.specification} /></dd></div>
        <div><dt>Starts from</dt><dd className="v mono">{preparation.baseBranch} @ {preparation.baseCommit.slice(0, 7)}</dd></div>
        <div><dt>Agent</dt><dd className="v">{harnessLabel(preparation.harness)} · {preparation.model}</dd></div>
        {preparation.toolchain && <div><dt>Agent image</dt><dd className="v">{preparation.toolchain}</dd></div>}
        <div><dt>Plan</dt><dd className="v"><ArtifactRef artifact={preparation.plan} /> {preparation.bindingVersion !== STEPS_BINDING && '· one step'}</dd></div>
        <div><dt>Pays with</dt><dd className="v">{preparation.payWith === 'SUBSCRIPTION' ? 'a subscription seat' : 'an API key'}</dd></div>
        <div><dt>Agent may open</dt><dd className="v">{agentInternetLabel(preparation.agentInternet)}</dd></div>
        <div><dt>Checks</dt><dd className="v mono">{preparation.verifyCommands?.length ? preparation.verifyCommands.join(' → ') : 'none'}</dd></div>
      </dl>
      {evidence?.specification && <>
        <p className="prov-sub">Specification — the ticket text, as it was prepared</p>
        <SourceToggle text={evidence.specification} label="Specification text" isDecision><FactoryDocument text={evidence.specification} isDecision /></SourceToggle></>}
      {reused && evidence?.steps
        ? <PlanView plan={{ sha256: preparation.plan.sha256, steps: evidence.steps, operatorActions: evidence.operatorActions, review: evidence.review }} />
        : gate.phase === 'plan' && evidence?.review && <PlanWarnings review={evidence.review} />}
      {!reused && evidence?.instruction && <>
        <p className="prov-sub">Plan — the one step the build runs</p>
        <blockquote className="decision-quote step" aria-label="The step the build runs">{evidence.instruction}</blockquote></>}
    </section>}
    <section className="decision-sec" aria-label="If you approve">
      <h4>If you approve</h4>
      {isVerifyResultGate(item)
        ? <p>{retryText(item, isRepair)}</p>
        : gate.phase === 'plan' && limits
        ? <p>One build starts. It stops at <b>{formatCost(limits.maxCostMillicents)}</b> or after <b>{hours(limits.maxWallClockSeconds)}</b>, and the plan may use up to <b>{limits.maxRunsPerItem}</b> builds. Repairs of the pull request have a limit of their own.</p>
        : <p>The {gate.phase} phase continues within this item's limits.</p>}
      {!isVerifyResultGate(item) && (gate.phase === 'plan' || gate.phase === 'build') && preparation && !preparation.verifyCommands?.length
        && <p className="prov-note">No check commands are set for this item. {noChecksOutcome(item.effectiveModes)}</p>}
    </section>
    <section className="decision-sec" aria-label="Time">
      <h4>Time</h4>
      <p>Opened {formatEventTime(gate.openedAt)} · <span className={expiry === 'expired' || expiry.endsWith('min') ? 'chip warn' : 'chip'}>{expiry === 'expired' ? 'expired' : `expires ${expiry}`}</span></p>
    </section>
    {approval.trackerCommand && <section className="decision-sec" aria-label="Other ways to answer">
      <h4>Or answer on the ticket</h4>
      <CopyField label="Tracker command" value={approval.trackerCommand} hint={`Allowed people can post this on the ticket. Use /reject with the same values to refuse. ${shortForm(gate.phase)} Other comments on the ticket change nothing.`} />
      {gate.phase === 'land' && <p className="prov-note">{approval.prReviewAvailable ? 'Approving the pull request review also answers this decision.' : approval.prReviewDetail}</p>}
    </section>}
  </div>;
}
