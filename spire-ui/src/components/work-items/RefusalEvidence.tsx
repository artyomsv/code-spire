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
    <p>This decision has no deadline. Stop ends the item and releases held work without publishing.</p>
  </section>;
}
