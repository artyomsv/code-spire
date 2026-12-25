import { protectedPathRefusal } from './workReasons';
import type { WorkItemDetail } from '../../api';

export default function RefusalEvidence({ item }: { item: WorkItemDetail }) {
  const refusal = item.gate?.refusal, decision = item.refusalDecision;
  if (!refusal || !decision) return null;
  const { acceptedSteps, remainingBuildRuns } = decision;
  return <section className="decision-sec" aria-label="Protected changes">
    <h4>Step {refusal.step} of {decision.totalSteps} touched protected paths</h4>
    <ul>{refusal.blocked.map(({ path, kind }, index) =>
      <li key={index}><code>{path}</code> · {kind}</li>)}</ul>
    <p>Nothing from run <code>{refusal.runId}</code> was pushed.</p>
    <p>Accepted steps — {acceptedSteps.length ? acceptedSteps.join(', ') : 'none'}</p>
    <p>{remainingBuildRuns} build {remainingBuildRuns === 1 ? 'run' : 'runs'} remaining.
      {remainingBuildRuns === 0 && ' No retry is available.'}</p>
    {decision.actions.includes('retry') && <p>Retry spends one build run on this step and excludes the blocked paths.</p>}
    {remainingBuildRuns > 0 && decision.retryUnavailableReason && <p>Retry is unavailable. {
      decision.retryUnavailableReason === 'step_checkpoint_lost'
        ? 'The required checkpoint is unavailable. This step cannot restart from the base.'
        : decision.retryUnavailableReason === 'retry_exclusions_too_long'
          ? 'The blocked paths exceed the space available in the retry prompt.'
          : protectedPathRefusal(decision.retryUnavailableReason, null)}</p>}
    {decision.actions.includes('deliver')
      ? <p>Delivery uses the accepted changes without another build. It omits this step and all later steps.</p>
      : decision.deliveryUnavailableReason && <p>Delivery is unavailable. {
        decision.deliveryUnavailableReason === 'no_accepted_changes'
          ? 'No accepted step has made changes.'
          : decision.deliveryUnavailableReason === 'step_checkpoint_lost'
            ? 'The bundle containing the accepted changes is unavailable.'
            : protectedPathRefusal(decision.deliveryUnavailableReason, null)}</p>}
    <p>This decision has no deadline. Stop ends the item and releases held work without publishing.</p>
  </section>;
}
