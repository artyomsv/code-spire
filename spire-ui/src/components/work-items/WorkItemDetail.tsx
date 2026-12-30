import { useEffect, useRef, useState } from 'react';
import { ExternalLink, RefreshCw } from 'lucide-react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Link, useParams } from 'react-router';
import { getWorkItem, getWorkItemTracker, type WorkItemDetail as Detail, type WorkItemMilestone } from '../../api';
import { formatEventTime, formatShortTime } from '../../format';
import SidePanel from '../SidePanel';
import AutomaticRetry from './AutomaticRetry';
import DraftRuns from './DraftRuns';
import RefusalEvidence from './RefusalEvidence';
import DecisionBox from './DecisionBox';
import ItemStatusBox from './ItemStatusBox';
import StepNav from './StepNav';
import RaiseLimits from './RaiseLimits';
import { raisedText } from './raiseLimitsText';
import WorkItemActions from './WorkItemActions';
import WorkItemPolicy from './WorkItemPolicy';
import WorkItemPreparation from './WorkItemPreparation';
import WorkItemSteps from './WorkItemSteps';
import { personName } from './personName';
import { useDecision } from './useDecision';
import { useItemPanel } from './useItemPanel';
import { useOpenStep } from './useOpenStep';
import { stoppedByOperator } from './workCommandReasons';
import { useStoppingWorkItem } from './StopWorkItem';
import { refreshWorkItem, workRead, useWorkItemChanges } from './useWorkItemChanges';
import { workKeys } from './workQueries';
import { nextAction, retiredSource } from './workJourney';
import { workReason } from './workReasons';
import { deliveredPullRequest } from './workReviewApi';
import { safeHttpUrl } from '../../render';

function useItemActions(id: string, panel: string | null) {
  // What the last action reported. It survives the re-read that action triggers, and a new action
  // clears it, so a rule from an earlier recheck never sits beside a later, different outcome.
  const [notice, setNotice] = useState('');
  const client = useQueryClient();
  // Every action takes a number. A recheck that answers after a newer action started must not bring
  // its notice back, nor re-read the page under a panel the operator has since opened.
  const action = useRef(0);
  useEffect(() => { setNotice(''); }, [id]);
  useEffect(() => { if (panel) { action.current++; setNotice(''); } }, [panel]);
  function invalidate() {
    refreshWorkItem(client, id);
    void client.invalidateQueries({ queryKey: workKeys.tracker(id), exact: true });
    // No notice reads the ticket texts again, so after a failed read this is the only way back to Approve.
    void client.invalidateQueries({ queryKey: workKeys.allEvidence(id) });
  }
  function reread(message = '') { setNotice(message); invalidate(); }
  function start() { setNotice(''); return ++action.current; }
  return { action, notice, setNotice, invalidate, reread, start };
}

function useDetail() {
  const { id = '' } = useParams();
  const { asked, open, close } = useItemPanel();
  // Each read is keyed on the item, so an older item's answer lands under its own key and never on this page.
  const itemQuery = useQuery({ queryKey: workKeys.item(id), queryFn: workRead(() => getWorkItem(id)) });
  const trackerQuery = useQuery({ queryKey: workKeys.tracker(id), queryFn: () => getWorkItemTracker(id) });
  const blocked = itemQuery.data?.id === id && (itemQuery.data.workflowStatus === 'completed' || retiredSource(itemQuery.data) || stoppedByOperator(itemQuery.data));
  const panel = asked === 'prepare' && blocked ? null : asked;
  const actions = useItemActions(id, panel);
  // Preparation edits need a stable snapshot. A decision follows the feed: it checks both live reads and asks the
  // operator to open a replacement explicitly before it offers any answers.
  const feed = useWorkItemChanges({ enabled: panel !== 'prepare' });
  // The item on screen must be the one the address names; until its own read lands, show none. Each
  // read is keyed on the id, so this guard only matters if the server ever answered for another item.
  const item = itemQuery.data?.id === id ? itemQuery.data : null;
  const error = itemQuery.error ? String(itemQuery.error) : null;
  const tracker = { value: trackerQuery.data ?? null, error: trackerQuery.error ? String(trackerQuery.error) : null };
  // The item a panel opened with. Closing the feed stops new notices, but a read already out still lands, and the
  // preparation form is keyed on the revision: a newer item would remount it under the operator's edits (review of
  // PR 356). Set during render, so the panel never shows the newer item even for one frame.
  const [opened, setOpened] = useState<{ panel: string; item: Detail } | null>(null);
  const reopened = panel && item ? !opened || opened.panel !== panel || opened.item.id !== item.id : opened !== null;
  if (reopened) setOpened(panel && item ? { panel, item } : null);
  const panelItem = opened?.item ?? item;
  return { item, error, tracker, panel, panelItem, open, close, feed, ...actions };
}

type DetailView = ReturnType<typeof useDetail> & { item: Detail };

/** The title the server keeps; an item that no scan observed since V172 has none, so the ticket read below fills in. */
function titleOf(item: Detail, tracker: DetailView['tracker']): string | null {
  return item.title ?? tracker.value?.title ?? null;
}

function ItemHeading({ item, tracker, panel, feed, start, reread }: DetailView) {
  const pullRequest = safeHttpUrl(deliveredPullRequest(item)?.url);
  return <>
    {/* The ticket title names the work; the key alone is a bare number on GitHub. */}
    <div className="work-head">
      <div className="grow">
        <h2>{titleOf(item, tracker) ?? item.issueKey}</h2>
        <p className="work-sub">{/^\d+$/.test(item.issueKey) && '#'}{item.issueKey} · {item.repository} · {item.profile ? `${item.profile.name} v${item.profile.version}` : 'No profile'}
          {' '}· updated {formatShortTime(item.updatedAt)}</p>
      </div>
      <div className="prov-actions">
        <a className="work-btn" href={item.trackerUrl} target="_blank" rel="noreferrer">Ticket <ExternalLink size={15} aria-hidden="true" /></a>
        {pullRequest && <a className="work-btn" href={pullRequest} target="_blank" rel="noreferrer">Pull request <ExternalLink size={15} aria-hidden="true" /></a>}
        <button className="work-btn" type="button" aria-label="Refresh workflow" title="Refresh workflow" onClick={() => { start(); reread(); }}><RefreshCw size={15} aria-hidden="true" /></button>
        {!panel && feed.status === 'down' && <span className="chip warn">Live updates paused</span>}
      </div>
    </div>
    {item.preparationHealth && item.preparing && <p className="factory-note" role="status">{workReason(item.preparationHealth.reason)}</p>}
    {item.workflowStatus !== 'completed' && item.preparationHealth && !item.preparing && <p className="prov-error" role="status">
      The factory could not prepare this task: {workReason(item.preparationHealth.reason)}
      {item.preparationHealth.attempts > 1 ? ` (tried ${item.preparationHealth.attempts} times)` : ''}
    </p>}
  </>;
}

function takenOver(item: Detail) {
  return item.workflowStatus === 'suspended' && item.reason === 'human_takeover';
}

function TakeoverNotice({ item }: { item: Detail }) {
  return <p className="factory-note">
    <strong>{item.control?.takeover?.login || item.control?.operator || 'Unknown actor'}</strong>
    {item.control?.takeover?.action && ` ${item.control.takeover.action}`}
    {item.control?.note && ` · ${item.control.note}`}
  </p>;
}

interface CurrentActionsProps {
  view: DetailView;
  /** An answer or a preparation is on its way. It is kept above these controls, because a new revision remounts them. */
  isLocked: boolean;
  onComposing: (isComposing: boolean) => void;
}

/** What a person can do now. */
function CurrentActions({ view: { item, open, start, action, setNotice }, isLocked, onComposing }: CurrentActionsProps) {
  const client = useQueryClient();
  const stopping = useStoppingWorkItem(item.id);
  // The list asks nobody while the factory prepares the task; here a person may still prepare it by hand first.
  const next = nextAction({ ...item, preparing: false });
  function changed(message: string | undefined, started: number) {
    refreshWorkItem(client, item.id);
    if (started === action.current && message) setNotice(message);
  }
  return <>
    <AutomaticRetry retry={item.automaticRetry} />
    {item.reason === 'run_usage_unknown' && <Link className="btn-ghost sm" to="/settings/ai-providers?tab=models">Model prices</Link>}
    {!retiredSource(item) && !stoppedByOperator(item) && next?.label === 'Prepare the task' && <button className="btn sm" type="button" disabled={stopping} onClick={() => open('prepare')}>Prepare the task</button>}
    {takenOver(item) && <TakeoverNotice item={item} />}
    <WorkItemActions key={`${item.id}:${item.revision}`} item={item} started={start} changed={changed} isLocked={isLocked} onComposing={onComposing} />
    {/* Not keyed by the revision: a live update must not close the panel under a note that is being written. */}
    {item.workflowStatus !== 'completed' && <RaiseLimits key={item.id} item={item} started={start} changed={changed} />}
  </>;
}

/** Keyed by the item, so a note outlives a new revision and never follows a person to another item. */
function Workflow(view: DetailView) {
  const { item, tracker, notice, start, setNotice } = view;
  const step = useOpenStep(item);
  const isStopping = useStoppingWorkItem(item.id);
  const [isComposing, setComposing] = useState(false);
  const isDeciding = item.workflowStatus === 'waiting_approval' && item.gate?.state === 'OPEN';
  const decision = useDecision(item.id, { isEnabled: isDeciding, onDecided: message => { start(); setNotice(message); } });
  return <>
    {/* Generated specifications have no ticket digest to compare. */}
    {item.workflowStatus !== 'completed' && !retiredSource(item) && !stoppedByOperator(item) && !item.generated && item.preparation?.specification.origin === 'STORED' && tracker.value
      && (tracker.value.composedSha256
        ? tracker.value.composedSha256 !== item.preparation.specification.sha256
        : Boolean(tracker.value.composedRefusal))
      && <p className="factory-note" role="status">The ticket changed after it was prepared. What is approved and built is still the
        text that was prepared; prepare it again to use the edit.
        {tracker.value.composedRefusal && <> As it stands now it could not be prepared at all: {workReason(tracker.value.composedRefusal)}</>}</p>}
    {notice && <p className="prov-note work-notice" role="status">{notice}</p>}
    <StepNav item={item} open={step.open} choose={step.choose} />
    <ItemStatusBox item={item} actions={<>
      {isDeciding ? <DecisionBox decision={decision} item={item} step={step} isLocked={isStopping || isComposing} /> : <RefusalEvidence item={item} />}
      {/* The answer that was refused ended its decision, so the reason has no box to stand in. */}
      {!isDeciding && decision.answerError && <p className="prov-error" role="alert">{decision.answerError}{' '}
        <button className="text-btn" type="button" onClick={decision.reviewReplacement}>Dismiss</button></p>}
      <CurrentActions view={view} isLocked={decision.answering !== null || isComposing} onComposing={setComposing} />
    </>} />
    <DraftRuns item={item} />
    <WorkItemSteps item={item} open={step.open} decision={isDeciding ? decision : undefined} />
  </>;
}

/** What happened, in words. A raise of the limits names who, both numbers and, when they were adopted, where they came from. */
function historyText(item: Detail, event: WorkItemMilestone): string {
  if (event.type === 'AUTOMATIC_RETRY') return workReason(event.reason);
  if (event.type !== 'LIMITS_RAISED' || !event.raise) {
    const retired = event.type === 'WORK_ITEM_RETIRED';
    const reason = retired && event.note ? event.note : workReason(event.reason);
    const actor = event.type === 'GATE_RESOLVED' ? event.resolver : event.operator;
    const parts = [reason];
    if (actor) parts.push(personName(item, actor));
    if (event.operator && !retired && event.note) parts.push(event.note);
    return (event.type === 'WorkItemEvent' ? 'Workflow updated' : event.type) + ': ' + parts.join(' · ');
  }
  return `Limits raised by ${personName(item, event.operator)}: ${raisedText(event.raise)}.${event.note ? ` ${event.note}` : ''}`;
}

function ItemHistory({ item, tracker }: Pick<DetailView, 'item' | 'tracker'>) {
  return <>
    <details className="work-more"><summary>Policy and limits</summary><WorkItemPolicy item={item} /></details>
    <details className="work-more" open={tracker.error !== null}><summary>Ticket</summary>
      {tracker.error ? <p className="prov-error" role="alert">Tracker unavailable: {tracker.error}. The workflow above remains available.</p> :
        !tracker.value ? <p className="prov-note" role="status" aria-busy="true">Loading current tracker content…</p> : <>
          <p className="factory-note">Tracker status: {tracker.value.trackerStatus}</p>
          {tracker.value.title !== titleOf(item, tracker) && <p className="factory-note">Title in the tracker now: {tracker.value.title}</p>}
          <p className="work-body">{tracker.value.body}</p>
        </>}
    </details>
    <details className="work-more"><summary>Full history</summary>
      {!takenOver(item) && item.control?.note && <p className="factory-note">Operator: {personName(item, item.control.operator)} · {item.control.note}</p>}
      {item.control?.observedHead && <p className="factory-note mono">Observed head: {item.control.observedHead}</p>}
      <ol className="work-history">{item.events.map(event => <li key={event.sequence}>
        <time className="prov-sub">{formatEventTime(event.occurredAt)}</time>
        <span>{historyText(item, event)}</span>
      </li>)}</ol>
    </details>
  </>;
}

/**
 * One work item, one step at a time. The heading names the ticket, the status box says where it stands and holds every
 * action, one step is open below, and everything else — policy, ticket text, history — folds underneath.
 */
export default function WorkItemDetail() {
  const view = useDetail();
  const { item, error, panel, panelItem, tracker, close, reread } = view;
  return <section className="content"><div className="work-detail">
    <Link to="/work-items">← Work items</Link>
    {error && <p className="prov-error" role="alert">{error}</p>}
    {!item ? !error && <p className="prov-note" role="status" aria-busy="true">Loading work item…</p> : <>
      <ItemHeading {...view} item={item} />
      <Workflow key={item.id} {...view} item={item} />
      <ItemHistory item={item} tracker={tracker} />
      {panel === 'prepare' && panelItem && <SidePanel title="Prepare the task" subtitle={`${item.issueKey} · ${item.repository}`} busy={false} onClose={close}
        actions={<button className="btn-ghost" type="button" onClick={close}>Close</button>}>
        <WorkItemPreparation key={`preparation:${panelItem.id}:${panelItem.revision}`} item={panelItem} changed={() => { close(); reread('The prepared task was registered.'); }} />
      </SidePanel>}
    </>}
  </div></section>;
}
