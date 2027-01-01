import type { ReactNode } from 'react';
import AttentionBox from '../AttentionBox';
import type { CheckWithTools } from '../repositories/factory/checks/toolRules';
import DecisionChecks from './DecisionChecks';
import PlanSteps from './PlanSteps';
import ShortText from './ShortText';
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
  /** The checks of the build setup now, while the plan is not registered; the registered task shows its own. */
  checks?: CheckWithTools[];
  /** This version cannot give the checks their tools, so an approval fixes none. */
  isToolsRefused?: boolean;
  /** What was paid to write it, when that is known. */
  cost?: ReactNode;
}

/**
 * The plan as a person approves it (M4 slice 3, §6.10), in the form the plan step always has: every title, and one step
 * open beside them. The warnings and what a person must do are never folded. All of it is model output from a ticket
 * anyone could write: titles are plain text, and each text opens as it is stored, which is what the approval binds.
 */
export default function PlanView({ plan, internet, agentImage, noChecks, checks = [], isToolsRefused = false, cost }: Props) {
  return <div className="decision-plan">
    <div className="plan-facts">
      <span>Written by the factory</span>
      {cost}
      {!plan.review && <span>{plan.steps.length} {plan.steps.length === 1 ? 'step' : 'steps'}</span>}
      <span className="plan-digest">digest <code>{plan.sha256.slice(0, 12)}</code></span>
    </div>
    {plan.review && <PlanWarnings review={plan.review} />}
    <PlanSteps steps={plan.steps} rows={[]} isDecision />
    <OperatorActions actions={plan.operatorActions} isDecision />
    <DecisionChecks checks={checks} note="These are the checks of the build setup now."
      toolsNote={isToolsRefused ? undefined : 'Your approval fixes the exact tools. A later app update does not change them for this ticket.'} />
    {internet && <p className="prov-note">If you approve, the agent may open: <b>{internet}</b>. The check commands may open the same sites, and never the model.</p>}
    {agentImage && <p className="prov-note">Its builds{checks.some(check => check.tools.length > 0) ? ', and the checks without tools,' : ' and their checks'} run in the agent image <b>{agentImage}</b>.</p>}
    {noChecks && <p className="prov-note">No check commands are set for this repository. {noChecks}</p>}
  </div>;
}
