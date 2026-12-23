<<<<<<< HEAD
import { useEffect, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Link, useParams, useSearchParams } from 'react-router';
import { getWorkItem, getWorkItemTracker, type WorkItemDetail as Detail } from '../../api';
import { formatEventTime } from '../../format';
import SidePanel from '../SidePanel';
import RefusalEvidence from './RefusalEvidence';
import DecisionPanel from './DecisionPanel';
import JourneyStrip from './JourneyStrip';
import WorkItemActions from './WorkItemActions';
import WorkItemPolicy from './WorkItemPolicy';
import WorkItemPreparation from './WorkItemPreparation';
import WorkItemSteps from './WorkItemSteps';
import { useWorkItemChanges } from './useWorkItemChanges';
import { workKeys } from './workQueries';
import { nextAction } from './workJourney';
import { queuePlace } from './workQueue';
import { workReason } from './workReasons';
import { WorkflowStatus } from './WorkItems';

/**
 * One work item as its journey. The heading names the ticket, the steps say where it is and what a
 * person can do there, and everything else — policy, ticket text, history — folds underneath.
 */
export default function WorkItemDetail() {
  const { id = '' } = useParams();
  const [params, setParams] = useSearchParams();
  // What the last action reported. It survives the re-read that action triggers, and a new action
  // clears it, so a rule from an earlier recheck never sits beside a later, different outcome.
  const [notice, setNotice] = useState('');
  const client = useQueryClient();
  // Each read is keyed on the item, so an older item's answer lands under its own key and never on this page.
  const itemQuery = useQuery({ queryKey: workKeys.item(id), queryFn: () => getWorkItem(id) });
  const trackerQuery = useQuery({ queryKey: workKeys.tracker(id), queryFn: () => getWorkItemTracker(id) });
  // Every action takes a number. A recheck that answers after a newer action started must not bring
  // its notice back, nor re-read the page under a panel the operator has since opened.
  const action = useRef(0);
  const panel = params.get('decide') ? 'decide' : params.get('prepare') ? 'prepare' : null;
  useEffect(() => { setNotice(''); }, [id]);
  useEffect(() => { if (panel) { action.current++; setNotice(''); } }, [panel]);
  // Preparation edits need a stable snapshot. The decision panel checks both live reads and asks
  // the operator to open a replacement explicitly before it offers any answers.
  const feed = useWorkItemChanges({ enabled: panel !== 'prepare' });

  /**
   * Reads the item, its ticket, its draft and its plan steps again, leaving the notice as it is. The draft and the steps
   * are keyed apart from the item, so without them a Refresh with the feed down would leave a step building for ever.
   * The decisions too: the decision panel reads this item under the same key, so a Refresh under it re-reads the item
   * and its gate as a pair, never a newer item beside an older gate.
   */
  function invalidate() {
    void client.invalidateQueries({ queryKey: workKeys.item(id), exact: true });
    void client.invalidateQueries({ queryKey: workKeys.tracker(id), exact: true });
    void client.invalidateQueries({ queryKey: workKeys.drafts(id) });
    void client.invalidateQueries({ queryKey: workKeys.steps(id), exact: true });
    void client.invalidateQueries({ queryKey: workKeys.reviewFixes(id), exact: true });
    void client.invalidateQueries({ queryKey: workKeys.allApprovals() });
  }
  function reread(message = '') { setNotice(message); invalidate(); }
  function start() { setNotice(''); return ++action.current; }
  function open(name: 'decide' | 'prepare') { setParams({ [name]: '1' }); }
  function close() { setParams({}); }
  // The item on screen must be the one the address names; until its own read lands, show none. Each
  // read is keyed on the id, so this guard only matters if the server ever answered for another item.
  const item = itemQuery.data?.id === id ? itemQuery.data : null;
  const error = itemQuery.error ? String(itemQuery.error) : null;
  const tracker = { value: trackerQuery.data ?? null, error: trackerQuery.error ? String(trackerQuery.error) : null };
  const takenOver = item?.workflowStatus === 'suspended' && item.reason === 'human_takeover';
  const next = item ? nextAction(item) : null;
  // The item a panel opened with. Closing the feed stops new notices, but a read already out still lands, and the
  // preparation form is keyed on the revision: a newer item would remount it under the operator's edits (review of
  // PR 356). Set during render, so the panel never shows the newer item even for one frame.
  const [opened, setOpened] = useState<{ panel: string; item: Detail } | null>(null);
  const reopened = panel && item ? !opened || opened.panel !== panel || opened.item.id !== item.id : opened !== null;
  if (reopened) setOpened(panel && item ? { panel, item } : null);
  const panelItem = opened?.item ?? item;

  return <section className="content"><div className="card work-detail">
    <Link to="/work-items">← Work items</Link>
    {error && <p className="prov-error" role="alert">{error}</p>}
    {!item ? !error && <p className="prov-note" role="status" aria-busy="true">Loading work item…</p> : <>
      {/* The ticket title names the work; the key alone is a bare number on GitHub. The title comes
          from the separate tracker read, which may fail on its own, so the key heads until it lands. */}
      <div className="work-head">
        <div className="grow">
          <h2>{tracker.value ? tracker.value.title : item.issueKey}</h2>
          <p className="prov-sub">{item.issueKey} · {item.repository}</p>
        </div>
        <div className="prov-actions">
          <a className="btn-ghost sm" href={item.trackerUrl} target="_blank" rel="noreferrer">Open ticket in tracker</a>
          <button className="btn-ghost sm" type="button" onClick={() => { start(); reread(); }}>Refresh workflow</button>
          {!panel && feed.status === 'down' && <span className="chip warn">Live updates paused</span>}
        </div>
      </div>
      {item.preparationHealth && <p className="prov-error" role="status">
        The factory could not prepare this task: {workReason(item.preparationHealth.reason)}
        {item.preparationHealth.attempts > 1 ? ` (tried ${item.preparationHealth.attempts} times)` : ''}
      </p>}
{/* The prepared specification is a snapshot. Saying when the ticket has moved on is the whole
          reason an operator would press "Prepare again" — and never changes the approved bytes.
          A ticket that can no longer compose counts as changed too: emptying or over-filling it used to
          remove the notice rather than raise it, which is the drift that matters most.
          Composed preparations only: a generated specification is the factory's text, never the ticket's composition,
          so the digests always differ, and no source-ticket digest is kept to compare instead (review of PR 287, M-3). */}
      {!item.generated && item.preparation?.specification.origin === 'STORED' && tracker.value
        && (tracker.value.composedSha256
          ? tracker.value.composedSha256 !== item.preparation.specification.sha256
          : Boolean(tracker.value.composedRefusal))
        && <p className="factory-note" role="status">The ticket changed after it was prepared. What is approved and built is still the
          text that was prepared; prepare it again to use the edit.
          {tracker.value.composedRefusal && <> As it stands now it could not be prepared at all: {workReason(tracker.value.composedRefusal)}</>}</p>}
      <div className="work-status">
        <WorkflowStatus status={item.workflowStatus} queue={queuePlace(item)} /><JourneyStrip item={item} />
        <span className="prov-sub">{item.profile ? `${item.profile.name} v${item.profile.version}` : 'No profile'} · updated {formatEventTime(item.updatedAt)}</span>
      </div>
      {notice && <p className="prov-note work-notice" role="status">{notice}</p>}
      <RefusalEvidence item={item} />
      <WorkItemSteps item={item} current={<>
        {item.reason === 'run_usage_unknown' && <Link className="btn-ghost sm" to="/settings/ai-providers?tab=models">Model prices</Link>}
        {next?.label === 'Prepare the task' && <button className="btn sm" type="button" onClick={() => open('prepare')}>Prepare the task</button>}
        {item.workflowStatus === 'waiting_approval' && item.gate?.state === 'OPEN' && <button className="btn sm" type="button" onClick={() => open('decide')}>Review the {item.gate.phase} decision</button>}
        {takenOver && <p className="factory-note">
          <strong>{item.control?.takeover?.login || item.control?.operator || 'Unknown actor'}</strong>
          {item.control?.takeover?.action && ` ${item.control.takeover.action}`}
          {item.control?.note && ` · ${item.control.note}`}
        </p>}
        <WorkItemActions key={`${item.id}:${item.revision}`} item={item} started={start}
          changed={(message, started) => started === action.current ? reread(message) : invalidate()} />
      </>} />
      <details className="work-more"><summary>Policy and limits</summary><WorkItemPolicy item={item} /></details>
      <details className="work-more" open={tracker.error !== null}><summary>Ticket</summary>
        {tracker.error ? <p className="prov-error" role="alert">Tracker unavailable: {tracker.error}. The workflow above remains available.</p> :
          !tracker.value ? <p className="prov-note" role="status" aria-busy="true">Loading current tracker content…</p> : <>
            <p className="factory-note">Tracker status: {tracker.value.trackerStatus}</p>
            <p className="work-body">{tracker.value.body}</p>
          </>}
      </details>
      <details className="work-more"><summary>Full history</summary>
        {!takenOver && item.control?.note && <p className="factory-note">Operator: {item.control.operator ?? 'Unknown actor'} · {item.control.note}</p>}
        {item.control?.observedHead && <p className="factory-note mono">Observed head: {item.control.observedHead}</p>}
        <ol className="work-history">{item.events.map(event => <li key={event.sequence}>
          <time className="prov-sub">{formatEventTime(event.occurredAt)}</time>
          <span>{event.type === 'WorkItemEvent' ? 'Workflow updated' : event.type}: {workReason(event.reason)}</span>
        </li>)}</ol>
      </details>
      {panel === 'decide' && <DecisionPanel key={item.id} itemId={item.id} title={tracker.value?.title ?? null} onClose={close}
        onDecided={message => { close(); reread(message); }} />}
      {panel === 'prepare' && panelItem && <SidePanel title="Prepare the task" subtitle={`${item.issueKey} · ${item.repository}`} busy={false} onClose={close}
        actions={<button className="btn-ghost" type="button" onClick={close}>Close</button>}>
        <WorkItemPreparation key={`preparation:${panelItem.id}:${panelItem.revision}`} item={panelItem} changed={() => { close(); reread('The prepared task was registered.'); }} />
      </SidePanel>}
    </>}
  </div></section>;
}
=======
import { useEffect, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Link, useParams, useSearchParams } from 'react-router';
import { getWorkItem, getWorkItemTracker, type WorkItemDetail as Detail } from '../../api';
import { formatEventTime } from '../../format';
import SidePanel from '../SidePanel';
import RefusalEvidence from './RefusalEvidence';
import DecisionPanel from './DecisionPanel';
import JourneyStrip from './JourneyStrip';
import WorkItemCost from './WorkItemCost';
import WorkItemActions from './WorkItemActions';
import WorkItemPolicy from './WorkItemPolicy';
import WorkItemPreparation from './WorkItemPreparation';
import WorkItemRuns from './WorkItemRuns';
import WorkItemSteps from './WorkItemSteps';
import { useWorkItemChanges } from './useWorkItemChanges';
import { workKeys } from './workQueries';
import { nextAction } from './workJourney';
import { queuePlace } from './workQueue';
import { workReason } from './workReasons';
import { WorkflowStatus } from './WorkItems';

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
    void client.invalidateQueries({ queryKey: workKeys.item(id), exact: true });
    void client.invalidateQueries({ queryKey: workKeys.tracker(id), exact: true });
    void client.invalidateQueries({ queryKey: workKeys.drafts(id) });
    void client.invalidateQueries({ queryKey: workKeys.steps(id), exact: true });
    void client.invalidateQueries({ queryKey: workKeys.reviewFixes(id), exact: true });
    void client.invalidateQueries({ queryKey: workKeys.allApprovals() });
  }
  function reread(message = '') { setNotice(message); invalidate(); }
  function start() { setNotice(''); return ++action.current; }
  return { action, notice, invalidate, reread, start };
}

function useDetail() {
  const { id = '' } = useParams();
  const [params, setParams] = useSearchParams();
  // Each read is keyed on the item, so an older item's answer lands under its own key and never on this page.
  const itemQuery = useQuery({ queryKey: workKeys.item(id), queryFn: () => getWorkItem(id) });
  const trackerQuery = useQuery({ queryKey: workKeys.tracker(id), queryFn: () => getWorkItemTracker(id) });
  const panel = params.get('decide') ? 'decide' : params.get('prepare') ? 'prepare' : null;
  const actions = useItemActions(id, panel);
  // Preparation edits need a stable snapshot. The decision panel checks both live reads and asks
  // the operator to open a replacement explicitly before it offers any answers.
  const feed = useWorkItemChanges({ enabled: panel !== 'prepare' });
  function open(name: 'decide' | 'prepare') { setParams({ [name]: '1' }); }
  function close() { setParams({}); }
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

function ItemHeading({ item, tracker, panel, feed, start, reread }: DetailView) {
  return <>
    {/* The ticket title names the work; the key alone is a bare number on GitHub. The title comes
        from the separate tracker read, which may fail on its own, so the key heads until it lands. */}
    <div className="work-head">
      <div className="grow">
        <h2>{tracker.value ? tracker.value.title : item.issueKey}</h2>
        <p className="prov-sub">{item.issueKey} · {item.repository}</p>
      </div>
      <div className="prov-actions">
        <a className="btn-ghost sm" href={item.trackerUrl} target="_blank" rel="noreferrer">Open ticket in tracker</a>
        <button className="btn-ghost sm" type="button" onClick={() => { start(); reread(); }}>Refresh workflow</button>
        {!panel && feed.status === 'down' && <span className="chip warn">Live updates paused</span>}
      </div>
    </div>
    {item.preparationHealth && <p className="prov-error" role="status">
      The factory could not prepare this task: {workReason(item.preparationHealth.reason)}
      {item.preparationHealth.attempts > 1 ? ` (tried ${item.preparationHealth.attempts} times)` : ''}
    </p>}
  </>;
}

function Workflow({ item, tracker, notice, open, start, action, reread, invalidate }: DetailView) {
  const next = nextAction(item);
  return <>
    {/* Generated specifications have no ticket digest to compare. */}
    {!item.generated && item.preparation?.specification.origin === 'STORED' && tracker.value
      && (tracker.value.composedSha256
        ? tracker.value.composedSha256 !== item.preparation.specification.sha256
        : Boolean(tracker.value.composedRefusal))
      && <p className="factory-note" role="status">The ticket changed after it was prepared. What is approved and built is still the
        text that was prepared; prepare it again to use the edit.
        {tracker.value.composedRefusal && <> As it stands now it could not be prepared at all: {workReason(tracker.value.composedRefusal)}</>}</p>}
    <div className="work-status">
      <WorkflowStatus status={item.workflowStatus} queue={queuePlace(item)} /><JourneyStrip item={item} />
      <span>Total cost <WorkItemCost item={item} /></span>
      <span className="prov-sub">{item.profile ? `${item.profile.name} v${item.profile.version}` : 'No profile'} · updated {formatEventTime(item.updatedAt)}</span>
    </div>
    {notice && <p className="prov-note work-notice" role="status">{notice}</p>}
    <RefusalEvidence item={item} />
    <WorkItemSteps item={item} current={<>
      {item.reason === 'run_usage_unknown' && <Link className="btn-ghost sm" to="/settings/ai-providers?tab=models">Model prices</Link>}
      {next?.label === 'Prepare the task' && <button className="btn sm" type="button" onClick={() => open('prepare')}>Prepare the task</button>}
      {item.workflowStatus === 'waiting_approval' && item.gate?.state === 'OPEN' && <button className="btn sm" type="button" onClick={() => open('decide')}>Review the {item.gate.phase} decision</button>}
      <WorkItemActions key={`${item.id}:${item.revision}`} item={item} started={start}
        changed={(message, started) => started === action.current ? reread(message) : invalidate()} />
    </>} />
  </>;
}

function ItemHistory({ item, tracker }: Pick<DetailView, 'item' | 'tracker'>) {
  return <>
    <WorkItemRuns runs={item.costs?.runs} />
    <details className="work-more"><summary>Policy and limits</summary><WorkItemPolicy item={item} /></details>
    <details className="work-more" open={tracker.error !== null}><summary>Ticket</summary>
      {tracker.error ? <p className="prov-error" role="alert">Tracker unavailable: {tracker.error}. The workflow above remains available.</p> :
        !tracker.value ? <p className="prov-note" role="status" aria-busy="true">Loading current tracker content…</p> : <>
          <p className="factory-note">Tracker status: {tracker.value.trackerStatus}</p>
          <p className="work-body">{tracker.value.body}</p>
        </>}
    </details>
    <details className="work-more"><summary>Full history</summary>
      {item.control?.note && <p className="factory-note">Operator: {item.control.operator ?? 'Unknown actor'} · {item.control.note}</p>}
      {item.control?.observedHead && <p className="factory-note mono">Observed head: {item.control.observedHead}</p>}
      <ol className="work-history">{item.events.map(event => <li key={event.sequence}>
        <time className="prov-sub">{formatEventTime(event.occurredAt)}</time>
        <span>{event.type === 'WorkItemEvent' ? 'Workflow updated' : event.type}: {workReason(event.reason)}</span>
      </li>)}</ol>
    </details>
  </>;
}

/**
 * One work item as its journey. The heading names the ticket, the steps say where it is and what a
 * person can do there, and everything else — policy, ticket text, history — folds underneath.
 */
export default function WorkItemDetail() {
  const view = useDetail();
  const { item, error, panel, panelItem, tracker, close, reread } = view;
  return <section className="content"><div className="card work-detail">
    <Link to="/work-items">← Work items</Link>
    {error && <p className="prov-error" role="alert">{error}</p>}
    {!item ? !error && <p className="prov-note" role="status" aria-busy="true">Loading work item…</p> : <>
      <ItemHeading {...view} item={item} />
      <Workflow {...view} item={item} />
      <ItemHistory item={item} tracker={tracker} />
      {panel === 'decide' && <DecisionPanel key={item.id} itemId={item.id} title={tracker.value?.title ?? null} onClose={close}
        onDecided={message => { close(); reread(message); }} />}
      {panel === 'prepare' && panelItem && <SidePanel title="Prepare the task" subtitle={`${item.issueKey} · ${item.repository}`} busy={false} onClose={close}
        actions={<button className="btn-ghost" type="button" onClick={close}>Close</button>}>
        <WorkItemPreparation key={`preparation:${panelItem.id}:${panelItem.revision}`} item={panelItem} changed={() => { close(); reread('The prepared task was registered.'); }} />
      </SidePanel>}
    </>}
  </div></section>;
}
>>>>>>> spire-base-8ff70dce25229a19c7c54121768f1aa2d65fc090
