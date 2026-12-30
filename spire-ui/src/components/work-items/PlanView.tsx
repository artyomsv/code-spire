import AttentionBox from '../AttentionBox';
import ShortText from './ShortText';
import StepText from './StepText';
import { sentences } from './sentences';
import type { PlanReview, WrittenPlan } from './workDraftApi';

/** What a person must know before the plan is approved. */
export function PlanWarnings({ review }: { review: PlanReview }) {
  return <>
    <p className="prov-sub">Executable steps: {review.executableSteps} · Remaining build runs: {review.remainingBuildRuns}</p>
    {review.noRetry && <p className="prov-error" role="alert">
      First attempts will use every remaining build run. No retry will be available.
    </p>}
    {review.findings.length > 0 && <AttentionBox label="Protected paths" title="Protected paths require manual review"
      summary="The factory cannot change these paths. Assign any required edits to a person before approving.">
      <ul>
        {review.findings.map(({ step, path }) => <li key={step + ':' + path}>Step {step} — <code>{path}</code></li>)}
      </ul>
    </AttentionBox>}
  </>;
}

/** One action with its first sentence in bold, so a reader sees what to do before the details. */
function Action({ text, trackerUrl }: { text: string; trackerUrl?: string }) {
  const [first, ...rest] = sentences(text);
  return <li><strong><ShortText text={first ?? text} trackerUrl={trackerUrl} /></strong>{rest.length > 0 && <> <ShortText text={rest.join(' ')} trackerUrl={trackerUrl} /></>}</li>;
}

interface ActionsProps {
  actions: string[] | undefined;
  /** The text is being approved, so each action is shown exactly as it is stored. */
  isDecision?: boolean;
  trackerUrl?: string;
}

/** What the factory will not do. It is the one part of a plan that asks something of the reader. */
export function OperatorActions({ actions, isDecision = false, trackerUrl }: ActionsProps) {
  if (!actions?.length) return null;
  return <AttentionBox label="You must do this" title="You must do this" note="The factory does not run these actions.">
    <ul aria-label="Operator actions">
      {actions.map((action, index) => isDecision ? <li key={index}>{action}</li> : <Action key={index} text={action} trackerUrl={trackerUrl} />)}
    </ul>
  </AttentionBox>;
}

interface Props {
  plan: Pick<WrittenPlan, 'sha256' | 'steps' | 'operatorActions' | 'review'>;
  /** What approving it lets the agent open; left out once the plan is registered, which binds its own. */
  internet?: string;
  /** The agent image its builds and checks run in; left out for the harness's own, and once the plan is registered. */
  agentImage?: string | null;
  /** Set when the build setup has no check command: what then happens to each build of this plan. */
  noChecks?: string;
}

/**
 * The plan as a person approves it (M4 slice 3, §6.10): every step in full, one below the other, so nobody approves a text
 * that was folded away. {@link PlanSteps} is the form for reading it later. All of it is model output from a ticket anyone
 * could write: titles are plain text, instructions are shown as stored, or drawn by {@link FactoryDocument} on request.
 */
export default function PlanView({ plan, internet, agentImage, noChecks }: Props) {
  return <div>
    <p className="prov-sub">
      Plan — written by the factory · {!plan.review && <>{plan.steps.length} {plan.steps.length === 1 ? 'step' : 'steps'} · </>}
      digest <code>{plan.sha256.slice(0, 12)}</code>
    </p>
    {plan.review && <PlanWarnings review={plan.review} />}
    <ol aria-label="Plan steps">
      {plan.steps.map(step => <li key={step.id}>
        <strong>{step.title}</strong>
        {/* Approving the plan approves the text each build is given, not only its title. */}
        <StepText text={step.instruction} label={`Step ${step.id} instruction`} isDecision />
        <p className="prov-note">Done when: {step.doneWhen}</p>
      </li>)}
    </ol>
    <OperatorActions actions={plan.operatorActions} isDecision />
    {internet && <p className="prov-note">If you approve, the agent may open: <b>{internet}</b>. The check commands may open the same sites, and never the model.</p>}
    {agentImage && <p className="prov-note">Its builds and their checks run in the agent image <b>{agentImage}</b>.</p>}
    {noChecks && <p className="prov-note">No check commands are set for this repository. {noChecks}</p>}
  </div>;
}
