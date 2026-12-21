import type { WorkItemDetail } from '../../api';
import { formatEventTime } from '../../format';
import { formatCost } from '../../money';
import CopyField from '../CopyField';
import { harnessLabel } from '../harnessLabels';
import { agentInternetLabel } from './agentInternet';
import type { Approval } from './approvalsApi';
import type { Artifact } from './workPreparationApi';
import { workRefusal } from './workReasons';
import { isVerifyResultGate, noChecksOutcome, retryCannotChangeResult } from './VerifyResult';
import { STEPS_BINDING } from './workPreparationApi';
import { isDraftResultGate } from './useDecisionEvidence';
import type { Preparation, PreparationEvidence } from './workPreparationApi';

interface Props {
  item: WorkItemDetail;
  approval: Approval;
  /** What the gate binds: a written draft, or a prepared task and its ticket texts. */
  evidenceKind: 'draft' | 'preparation';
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

/** `registered-build-setup` leaves out the specification and plan, which the written draft above shows. */
type FactsDisplay = 'complete-preparation' | 'registered-build-setup';

function ExecutionFacts({ preparation, display }: { preparation: Preparation; display: FactsDisplay }) {
  const complete = display === 'complete-preparation';
  return <dl className="panel-grid decision-facts">
    {complete && <div><dt>Specification</dt><dd className="v"><ArtifactRef artifact={preparation.specification} /></dd></div>}
    <div><dt>Starts from</dt><dd className="v mono">{preparation.baseBranch} @ {preparation.baseCommit.slice(0, 7)}</dd></div>
    <div><dt>Agent</dt><dd className="v">{harnessLabel(preparation.harness)} · {preparation.model}</dd></div>
    {complete && <div><dt>Plan</dt><dd className="v"><ArtifactRef artifact={preparation.plan} /> · one step</dd></div>}
    <div><dt>Pays with</dt><dd className="v">{preparation.payWith === 'SUBSCRIPTION' ? 'a subscription seat' : 'an API key'}</dd></div>
    <div><dt>Agent may open</dt><dd className="v">{agentInternetLabel(preparation.agentInternet)}</dd></div>
    <div><dt>Checks</dt><dd className="v mono">{preparation.verifyCommands?.length ? preparation.verifyCommands.join(' → ') : 'none'}</dd></div>
  </dl>;
}

/** What Retry build does, by why the build was not verified (M4; plan steps, M4 slice 3 decisions 7 and 11). */
function retryCopy(item: WorkItemDetail): string {
  const reason = item.progress?.execution?.verification?.reason;
  if (retryCannotChangeResult(item.progress?.execution?.verification))
    return 'Retry build is not offered: this item has no check commands, so a new build would not be checked either.';
  if (reason === 'step_run_failed') return "The step's run failed before it was verified; Retry builds this step again from where it started.";
  if (reason === 'checkpoint_missing' && item.preparation?.bindingVersion === STEPS_BINDING)
    return "The earlier steps' commits are gone; Readmit builds the plan again from step 1.";
  if (reason === 'checkpoint_missing') return "A new build starts again from the base, because this build's commits could not be read. The failure goes in its prompt.";
  return "A new build starts from this build's last commit, with the failure in its prompt.";
}

export default function DecisionEvidence({ item, approval, evidenceKind, evidence, evidenceError }: Props) {
  const { gate } = approval;
  const preparation = evidenceKind === 'preparation' ? item.preparation : null;
  // A readmitted plan's permission gate builds with the preparation it kept, not with today's repository settings.
  const retained = evidenceKind === 'draft' && gate.phase === 'plan' && !isDraftResultGate(item, gate) ? item.preparation : null;
  const limits = item.effectiveLimits;
  const expiry = expiresIn(gate.expiresAt, Date.now());
  return <div className="decision">
    {preparation && <section className="decision-sec" aria-label="What you approve">
      <h4>What you approve</h4>
      {evidenceError && <p className="prov-error" role="alert">The tickets could not be read: {evidenceError}</p>}
      {evidence?.reason && <p className="prov-error" role="alert">{workRefusal(evidence.reason, evidence.detail)}</p>}
      <ExecutionFacts preparation={preparation} display="complete-preparation" />
      {evidence?.specification && <>
        <p className="prov-sub">Specification — the ticket text, as it was prepared</p>
        <blockquote className="decision-quote" aria-label="Specification text">{evidence.specification}</blockquote></>}
      {evidence?.instruction && <>
        <p className="prov-sub">Plan — the one step the build runs</p>
        <blockquote className="decision-quote step" aria-label="The step the build runs">{evidence.instruction}</blockquote></>}
    </section>}
    <section className="decision-sec" aria-label="If you approve">
      <h4>If you approve</h4>
      {retained && <>
        <p className="prov-sub">Registered build setup</p>
        <ExecutionFacts preparation={retained} display="registered-build-setup" />
      </>}
      {isVerifyResultGate(item)
        ? <p>{retryCopy(item)}{retryCannotChangeResult(item.progress?.execution?.verification) ? '' : " It counts against this item's run limit."}</p>
        : gate.phase === 'plan' && limits
        ? <p>One build starts. It stops at <b>{formatCost(limits.maxCostMillicents)}</b> or after <b>{hours(limits.maxWallClockSeconds)}</b>, and this item may use up to <b>{limits.maxRunsPerItem}</b> runs.</p>
        : <p>The {gate.phase} phase continues within this item's limits.</p>}
      {!isVerifyResultGate(item) && (gate.phase === 'plan' || gate.phase === 'build') && preparation && !preparation.verifyCommands?.length
        && <p className="prov-note">No check commands are set for this item. {noChecksOutcome(item.effectiveModes)}</p>}
      {retained && !retained.verifyCommands?.length
        && <p className="prov-note">No check commands are set in this item's registered build setup. {noChecksOutcome(item.effectiveModes)}</p>}
    </section>
    <section className="decision-sec" aria-label="Time">
      <h4>Time</h4>
      <p>Opened {formatEventTime(gate.openedAt)} · <span className={expiry === 'expired' || expiry.endsWith('min') ? 'chip warn' : 'chip'}>{expiry === 'expired' ? 'expired' : `expires ${expiry}`}</span></p>
    </section>
    {approval.trackerCommand && <section className="decision-sec" aria-label="Other ways to answer">
      <h4>Or answer on the ticket</h4>
      <CopyField label="Tracker command" value={approval.trackerCommand} hint="Allowed people can post this on the ticket. Use /reject with the same values to refuse." />
      {gate.phase === 'land' && <p className="prov-note">{approval.prReviewAvailable ? 'Approving the pull request review also answers this decision.' : approval.prReviewDetail}</p>}
    </section>}
  </div>;
}
