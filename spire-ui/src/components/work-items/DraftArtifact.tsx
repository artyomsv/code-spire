import { useQuery } from '@tanstack/react-query';
import type { WorkItemDetail } from '../../api';
import PlanSteps from './PlanSteps';
import { OperatorActions, PlanWarnings } from './PlanView';
import SpecificationView from './SpecificationView';
import { usePlanRows } from './usePlanRows';
import { workDraft, type WorkDraftView, type WrittenPlan } from './workDraftApi';
import { queuePlace } from './workQueue';
import { draftVersion, reusedDraft, workKeys } from './workQueries';

type DraftItem = Pick<WorkItemDetail, 'id' | 'generation' | 'workflowStatus' | 'events' | 'preparation' | 'queue'>;

/** The plan for a reader: one step at a time, with what was built for it. The decision panel shows it in full instead. */
function ReadPlan({ item, plan }: { item: DraftItem; plan: WrittenPlan }) {
  const { rows, problem } = usePlanRows(item);
  return <div>
    <p className="prov-sub">Plan — written by the factory · {plan.steps.length} {plan.steps.length === 1 ? 'step' : 'steps'} · digest <code>{plan.sha256.slice(0, 12)}</code></p>
    {plan.review && <PlanWarnings review={plan.review} />}
    <PlanSteps steps={plan.steps} rows={rows} problem={problem} isWaiting={queuePlace(item) !== null} />
    <OperatorActions actions={plan.operatorActions} />
  </div>;
}

function DraftView({ item, view, part }: { item: DraftItem; view: WorkDraftView; part: 'spec' | 'plan' }) {
  if (part === 'plan') return view.plan ? <ReadPlan item={item} plan={view.plan} /> : null;
  return view.specification ? <SpecificationView specification={view.specification} ticketLink={view.ticketLink} /> : null;
}

const unreadable = (error: Error, name: string) => error.message.startsWith('403')
  ? `Only an administrator can read the ${name}.`
  : `The ${name} could not be read: ${error.message}`;

/**
 * The specification or plan the factory wrote for a generated item (M4 slice 3, §6.10). Read only once this generation
 * wrote one or took over an approved one (readmit), so an item that never had a draft asks the server nothing. A registered draft stays readable here.
 *
 * Keyed on the generation's newest write (review of PR 287, M-2): keyed on whether any was written, a revised
 * specification kept the first text on screen and a plan written after the specification never appeared. A read is
 * shown only under the write it was made for, so a stale one never stands in, and the specification and plan steps
 * share one read. The item's change notice reads it again, since the ticket comment's state changes on its own.
 */
export default function DraftArtifact({ item, part }: { item: DraftItem; part: 'spec' | 'plan' }) {
  const version = draftVersion(item);
  const draft = useQuery({ queryKey: workKeys.draft(item.id, version ?? ''), queryFn: () => workDraft(item.id), enabled: version !== null });
  if (version === null) return null;
  if (!draft.data) return draft.error ? <p className="factory-note">{unreadable(draft.error, part === 'spec' ? 'specification' : 'plan')}</p> : null;
  // A reused draft has no write of this generation to vouch for it, so its texts must be the registered ones.
  const reused = reusedDraft(item);
  if (reused && (draft.data.specification?.sha256 !== reused.specification.sha256 || draft.data.plan?.sha256 !== reused.plan.sha256)) return null;
  return <DraftView item={item} view={draft.data} part={part} />;
}
