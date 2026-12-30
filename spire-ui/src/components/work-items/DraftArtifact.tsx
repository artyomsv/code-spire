import { Check } from 'lucide-react';
import { formatShortTime } from '../../format';
import PlanSteps from './PlanSteps';
import { OperatorActions, PlanWarnings } from './PlanView';
import SoftPill from './SoftPill';
import SpecificationView from './SpecificationView';
import type { StepItem } from './StepEvidence';
import { planApprovalOf } from './approvalOf';
import { personName } from './personName';
import { useDraft } from './useDraft';
import { usePlanRows } from './usePlanRows';
import WritingCost from './WritingCost';
import type { WorkDraftView, WrittenPlan } from './workDraftApi';
import { queuePlace } from './workQueue';

function PlanFacts({ item, plan }: { item: StepItem; plan: WrittenPlan }) {
  const approval = planApprovalOf(item, plan.sha256);
  return <div className="plan-facts">
    {approval && <>
      <SoftPill tone="good" icon={<Check size={12} aria-hidden="true" />}>Approved</SoftPill>
      <span>by {personName(item, approval.resolver)} · {formatShortTime(approval.occurredAt)}</span>
    </>}
    <span>Written by the factory</span>
    <WritingCost item={item} kind="PLAN" />
    <span className="plan-digest">digest <code>{plan.sha256.slice(0, 12)}</code></span>
  </div>;
}

/** The plan for a reader: one step at a time, with what was built for it. While it is being approved, {@link DecisionTexts} stands here. */
function ReadPlan({ item, plan }: { item: StepItem; plan: WrittenPlan }) {
  const { rows, problem } = usePlanRows(item);
  return <>
    <PlanFacts item={item} plan={plan} />
    {plan.review && !planApprovalOf(item, plan.sha256) && <PlanWarnings review={plan.review} />}
    <PlanSteps steps={plan.steps} rows={rows} problem={problem} isWaiting={queuePlace(item) !== null} />
    <OperatorActions actions={plan.operatorActions} trackerUrl={item.trackerUrl} />
  </>;
}

function ReadSpecification({ item, view }: { item: StepItem; view: WorkDraftView }) {
  if (!view.specification) return null;
  const ticket = `${/^\d+$/.test(item.issueKey) ? '#' : ''}${item.issueKey}`;
  return <SpecificationView specification={view.specification} ticketLink={view.ticketLink}
    origin={<>Written by the factory from <a href={item.trackerUrl} target="_blank" rel="noreferrer">{ticket}</a> <WritingCost item={item} kind="SPEC" /></>} />;
}

const unreadable = (error: Error, name: string) => error.message.startsWith('403')
  ? `Only an administrator can read the ${name}.`
  : `The ${name} could not be read: ${error.message}`;

/** The specification or plan the factory wrote for a generated item. A registered draft stays readable here. */
export default function DraftArtifact({ item, part }: { item: StepItem; part: 'spec' | 'plan' }) {
  const { view, error } = useDraft(item);
  if (error) return <p className="factory-note">{unreadable(error, part === 'spec' ? 'specification' : 'plan')}</p>;
  if (!view) return null;
  if (part === 'spec') return <ReadSpecification item={item} view={view} />;
  return view.plan ? <ReadPlan item={item} plan={view.plan} /> : null;
}
