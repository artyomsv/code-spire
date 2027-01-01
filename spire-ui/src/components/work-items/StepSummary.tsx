import type { ReactNode } from 'react';
import { formatShortTime } from '../../format';
import type { StepItem } from './StepEvidence';
import SoftPill from './SoftPill';
import { CostAmounts } from './WorkItemCost';
import { planApprovalOf } from './approvalOf';
import { documentSections, listParts, saysNothing, sectionNamed } from './documentSections';
import { personName } from './personName';
import { closureDeliveries, deliveryOutcome } from './externalClosure';
import { shortChecks, standingOf } from './pullRequestWords';
import { plural } from './roundWords';
import { costsOf } from './runGroups';
import { isUnchecked } from './stepWords';
import { useDraft } from './useDraft';
import { useItemReview } from './useItemReview';
import { usePlanRows } from './usePlanRows';
import { useRunGroups } from './useRunGroups';
import type { JourneyPhase } from './workJourney';
import { deliveredPullRequest, isOpenFinding } from './workReviewApi';

/** The parts that are known, with a dot between them. */
function Parts({ parts }: { parts: ReactNode[] }) {
  return <span>{parts.filter(Boolean).map((part, index) => <span key={index}>{index > 0 && ' · '}{part}</span>)}</span>;
}

function IntakeSummary({ item }: { item: StepItem }) {
  return <Parts parts={[...item.appliedLabels.map(label => `Label ${label.label}`), item.profile && `profile ${item.profile.name} v${item.profile.version}`]} />;
}

function SpecSummary({ item }: { item: StepItem }) {
  const text = useDraft(item).view?.specification?.text;
  if (!text) return null;
  const { sections } = documentSections(text);
  const count = (body: string) => saysNothing(body) ? 0 : listParts(body)?.items.length ?? 1;
  const criteria = count(sectionNamed(sections, 'acceptance criteria')?.body ?? '');
  // Each part with this title is shown, so each one counts.
  const questions = sections.filter(section => section.title.toLowerCase() === 'open questions').reduce((total, { body }) => total + count(body), 0);
  return <Parts parts={[criteria > 0 && `${criteria} acceptance ${criteria === 1 ? 'criterion' : 'criteria'}`, questions > 0 && plural(questions, 'open question')]} />;
}

function PlanSummary({ item }: { item: StepItem }) {
  const plan = useDraft(item).view?.plan;
  const steps = plan?.steps.length;
  const approval = planApprovalOf(item, plan?.sha256);
  return <Parts parts={[steps && plural(steps, 'step'),
    approval && `approved by ${personName(item, approval.resolver)}, ${formatShortTime(approval.occurredAt)}`]} />;
}

function BuildSummary({ item }: { item: StepItem }) {
  const { rows } = usePlanRows(item);
  const own = useRunGroups(item).groups.filter(({ id }) => id === 'steps' || id === 'repairs').flatMap(group => group.rows.map(({ run }) => run));
  const passed = rows.filter(row => row.state === 'passed').length;
  return <Parts parts={[rows.length > 0 && `${passed} of ${rows.length} steps passed`, own.length > 0 && plural(own.length, 'run'),
    own.length > 0 && <CostAmounts costs={costsOf(own)} isShort />]} />;
}

/** Which check failed. The first failure stops the checks after it. */
function failedCheck(checks: { exitCode: number | null }[], declared: number) {
  const failed = checks.findIndex(check => check.exitCode !== null && check.exitCode !== 0) + 1;
  if (failed === 0) return 'A check failed';
  return `Check ${failed} failed${failed < Math.max(declared, checks.length) ? ', the rest did not run' : ''}`;
}

function VerifySummary({ item }: { item: StepItem }) {
  const execution = item.progress?.execution;
  const result = execution?.build.generation === item.generation ? execution.verification : null;
  if (result?.outcome === 'PASSED') return `${result.checks.length} of ${plural(result.checks.length, 'check')} passed`;
  if (result?.outcome === 'FAILED') return failedCheck(result.checks, item.preparation?.verifyCommands?.length ?? 0);
  const isUndeclared = result?.reason === 'no_checks_declared';
  // A worker can also say this of an item that has commands. Only the skip, which the server checked, says that it had none.
  const isSkipped = item.events.some(event => event.type === 'VERIFY_SKIPPED' && event.generation === item.generation);
  if (isUndeclared && isSkipped) return 'Not checked, no check commands were set';
  return isUndeclared || isUnchecked(item) ? 'Not checked' : null;
}

const STANDS = { Open: 'is open', Draft: 'is open as a draft', Merged: 'is merged', Closed: 'is closed' };

function DeliverSummary({ item }: { item: StepItem }) {
  const outcomes = closureDeliveries(item);
  if (outcomes.length) return outcomes.map(deliveryOutcome).join(' ');
  const pullRequest = deliveredPullRequest(item);
  const standing = standingOf(item);
  if (!pullRequest || !standing) return null;
  const read = standing.isOpen ? item.pullRequestState : null;
  return <Parts parts={[`Pull request #${pullRequest.number} ${STANDS[standing.label]}${read?.draft === false ? ' and ready for review' : ''}`,
    read?.checks && shortChecks(read.checks).label]} />;
}

function ReviewSummary({ item }: { item: StepItem }) {
  const { own } = useItemReview(item);
  if (!own || own.unreadable) return null;
  const blocking = own.blocking ?? 0;
  const others = own.findings.filter(isOpenFinding).length - blocking;
  const waits = own.status === 'waiting_for_checks' ? 'waits for CI' : own.status === 'reviewing' && 'a review is running';
  const isClear = own.status === 'completed' && blocking + others === 0;
  return <>
    {blocking > 0 && <SoftPill tone="crit">{blocking} {blocking === 1 ? 'blocks' : 'block'} approval</SoftPill>}
    <Parts parts={[others > 0 && `${others}${blocking > 0 ? ' more' : ''} ${others === 1 ? 'finding' : 'findings'}`, isClear && 'No open findings', waits]} />
  </>;
}

/** What a step came to, in one line beside its title. A fact that is not known is left out. */
export default function StepSummary({ item, phase }: { item: StepItem; phase: JourneyPhase }) {
  switch (phase) {
    case 'intake': return <IntakeSummary item={item} />;
    case 'spec': return <SpecSummary item={item} />;
    case 'plan': return <PlanSummary item={item} />;
    case 'build': return <BuildSummary item={item} />;
    case 'verify': return <VerifySummary item={item} />;
    case 'deliver': return <DeliverSummary item={item} />;
    case 'review': return <ReviewSummary item={item} />;
    default: return null;
  }
}
