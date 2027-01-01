import { Check, CircleHelp, X } from 'lucide-react';
import type { CheckWithTools } from '../repositories/factory/checks/toolRules';
import type { WorkItemDetail } from '../../api';
import type { WorkVerification } from './workPreparationApi';
import VerifyChecks from './VerifyChecks';
import { workReason } from './workReasons';

/** Three looks that cannot be confused: only PASSED ever carries a tick (spec §5). */
const LOOK = {
  PASSED: { label: 'Passed', tone: 'passed', icon: <Check size={14} aria-hidden="true" /> },
  FAILED: { label: 'Failed', tone: 'failed', icon: <X size={14} aria-hidden="true" /> },
  UNVERIFIED: { label: 'Not checked', tone: 'refused', icon: <CircleHelp size={14} aria-hidden="true" /> },
} as const;

/** The reasons an open verify gate carries when it asks about a result rather than permission to run. */
const RESULT_REASONS = ['verify_failed', 'verify_unverified'];

export function isVerifyResultGate(item: { reason: string; gate?: { phase: string; state: string } | null }) {
  return item.gate?.phase === 'verify' && item.gate.state === 'OPEN' && RESULT_REASONS.includes(item.reason);
}

/** The unverified results a person may accept: the build is there and its checks did not run on it. The server decides; this only hides a button it would refuse. */
const ACCEPTABLE_REASONS = ['no_checks_declared', 'tool_missing', 'timed_out', 'verify_could_not_run', 'runtime_quota_full', 'check_image_unavailable'];

/** Whether Accept unverified is offered: an open verify result gate about checks that did not run, never a failed check. */
export function isAcceptableUnverified(item: { reason: string; gate?: { phase: string; state: string } | null;
  progress?: { execution?: { verification?: WorkVerification | null } | null } | null }) {
  const verification = item.progress?.execution?.verification;
  return isVerifyResultGate(item) && item.reason === 'verify_unverified' && verification?.outcome === 'UNVERIFIED'
    && ACCEPTABLE_REASONS.includes(verification.reason ?? '');
}

/** A new build cannot change a result that comes from the item's own setup: with no check commands every build is unverified. */
export function retryCannotChangeResult(verification: WorkVerification | null | undefined) {
  return verification?.reason === 'no_checks_declared';
}

/**
 * Why the result is what it is. A step that waited too long for its host had no run, so its own reason says more than
 * `step_run_failed`. The builds come in the order in which they were made.
 */
export function resultReason(item: Pick<WorkItemDetail, 'generation'> & Partial<Pick<WorkItemDetail, 'builds' | 'progress'>>) {
  const reason = item.progress?.execution?.verification?.reason ?? null;
  if (reason !== 'step_run_failed') return reason;
  const newest = item.builds?.filter(build => build.generation === item.generation).slice(-1)[0];
  return newest?.reason === 'host_away' ? newest.reason : reason;
}

/**
 * What happens to a build with no check commands: verify `auto` goes on with nobody asked, `approve` waits for a
 * person, and `off` (or no mode) ends the item as not eligible before any result.
 */
export function noChecksOutcome(modes: Record<string, string> | null | undefined) {
  const verify = modes?.VERIFY;
  if (verify === 'auto') return 'Each build goes on without verification, and the pull request says so.';
  if (verify === 'approve') return 'Each build stops as unverified and waits for a person to accept it or stop.';
  return 'Verify is off in this profile, so the item ends as not eligible when its build is done.';
}

/** What Accept unverified does, said before the operator answers. */
export function AcceptUnverifiedNote() {
  return <section className="decision-sec" aria-label="If you accept unverified">
    <h4>If you accept unverified</h4>
    <p>The build goes on as it is, without its checks: the next plan step builds, or the pull request opens. No new build runs.
      The result stays "not checked". The item's history and the pull request say that the build was not verified, who accepted it, and your note.</p>
    <p className="prov-note">Accept unverified needs a decision note that says why.</p>
  </section>;
}

interface Props {
  verification: WorkVerification;
  reason: string | null;
  /** The checks that the item's approval bound, never those of the build setup now. */
  bound: CheckWithTools[];
}

/** What a verify found: the outcome, why ({@link resultReason}), and each check with its tools and its output on demand. */
export default function VerifyResult({ verification, reason, bound }: Props) {
  const look = LOOK[verification.outcome];
  return <div>
    <p className="factory-note"><span className={`pill ${look.tone}`} aria-label={look.label}>{look.icon} {look.label}</span>
      {reason && <> {workReason(reason)}</>}</p>
    {/* A new result opens its own failed check. */}
    <VerifyChecks key={verification.attemptId} verification={verification} bound={bound} />
  </div>;
}
