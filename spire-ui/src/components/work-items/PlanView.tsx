import type { WrittenPlan } from './workDraftApi';

interface Props {
  plan: WrittenPlan;
  /** What approving it lets the agent open; left out once the plan is registered, which binds its own. */
  internet?: string;
  /** Set when the build setup has no check command: what then happens to each build of this plan. */
  noChecks?: string;
}

/**
 * The plan the factory wrote (M4 slice 3, §6.10): its steps in order, each with how anyone can tell it is done. A step
 * title is model output from a ticket anyone could write, so every text is shown as written, never set as HTML.
 */
export default function PlanView({ plan, internet, noChecks }: Props) {
  return <div>
    <p className="prov-sub">Plan — written by the factory · {plan.steps.length === 1 ? '1 step' : `${plan.steps.length} steps`} · digest <code>{plan.sha256.slice(0, 12)}</code></p>
    <ol aria-label="Plan steps">
      {plan.steps.map(step => <li key={step.id}>
        <strong>{step.title}</strong>
        <p className="prov-note">Done when: {step.doneWhen}</p>
      </li>)}
    </ol>
    {!!plan.operatorActions?.length && <section>
      <strong>Operator actions</strong>
      <p className="prov-note">These actions require a person. The factory won’t run them.</p>
      <ul aria-label="Operator actions">
        {plan.operatorActions.map((action, index) => <li key={index}>{action}</li>)}
      </ul>
    </section>}
    {internet && <p className="prov-note">If you approve, the agent may open: <b>{internet}</b>. The check commands may open the same sites, and never the model.</p>}
    {noChecks && <p className="prov-note">No check commands are set for this repository. {noChecks}</p>}
  </div>;
}
