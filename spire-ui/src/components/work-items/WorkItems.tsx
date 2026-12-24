import { useEffect, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Link, useSearchParams } from 'react-router';
import { AlertTriangle, ListTodo } from 'lucide-react';
import { getWorkItemRepositories, getWorkItems, type WorkItemPage, type WorkWorkflowStatus } from '../../api';
import { canAdminister } from '../../auth';
import { formatEventTime } from '../../format';
import { useMe } from '../../hooks/useMe';
import { PAGE_SIZE, useListParams, type ListParams } from '../../hooks/useListParams';
import Pager from '../Pager';
import RepositoryFilter from '../RepositoryFilter';
import { fetchWorkSources, rescanWorkSource } from './workSourcesApi';
import { workReason } from './workReasons';
import { FILTERS, filterById, nextAction, type NextAction } from './workJourney';
import { useTicketTitles } from './useTicketTitles';
import { useWorkItemChanges } from './useWorkItemChanges';
import type { QueuePlace } from './factoryQueueApi';
import { queueText } from './workQueue';
import { workKeys } from './workQueries';
import BuildSlots from './BuildSlots';
import WorkItemTable from './WorkItemTable';
import DecisionPanel from './DecisionPanel';
import PastDecisions from './PastDecisions';

// Re-exported so the screens that already import it from here keep one import path.
export { workReason };

const FILTER_IDS = FILTERS.map(entry => entry.id);

const STATES = new Map(Object.entries({
  not_eligible: { label: 'Not eligible', tone: 'refused' },
  awaiting_input: { label: 'Awaiting input', tone: 'refused' },
  capability_unavailable: { label: 'Capability unavailable', tone: 'refused' },
  active: { label: 'Active', tone: 'reviewing' },
  preparing: { label: 'Preparing', tone: 'reviewing' },
  waiting_approval: { label: 'Waiting for approval', tone: 'refused' },
  stopped: { label: 'Stopped', tone: 'cancelled' },
  suspended: { label: 'Suspended', tone: 'refused' },
  retired: { label: 'Retired', tone: 'cancelled' },
  completed: { label: 'Completed', tone: 'completed' },
  failed: { label: 'Failed', tone: 'failed' },
} satisfies Record<WorkWorkflowStatus | 'preparing', { label: string; tone: string }>));

interface WorkflowStatusProps {
  /** `shownStatus` of the item. */
  status: string;
  /** The place of an item that waits for a build slot (`queuePlace`); it says more than "Active". */
  queue: QueuePlace | null;
}

export function WorkflowStatus({ status, queue }: WorkflowStatusProps) {
  if (queue) return <span className={`pill ${queue.reason === 'waiting_for_slot' ? 'cancelled' : 'refused'}`}>{queueText(queue)}</span>;
  const state = STATES.get(status) ?? { label: `Unknown (${status})`, tone: 'refused' };
  return <span className={`pill ${state.tone}`}>{state.label}</span>;
}

function countOf(page: WorkItemPage | null, statuses: string[]): number | null {
  if (!page?.counts) return null;
  const counts = page.counts;
  return (statuses.length ? statuses : Object.keys(counts)).reduce((sum, status) => sum + (counts[status] ?? 0), 0);
}

function useWorkItemPage(list: ListParams<string>) {
  const { offset, repo, clampTo } = list;
  const filter = filterById(list.filter);
  const query = useQuery({
    queryKey: workKeys.list(filter.id, offset, repo),
    queryFn: () => getWorkItems({ offset, limit: PAGE_SIZE, statuses: filter.statuses, repo }),
  });
  const total = query.data?.total;
  useEffect(() => { if (total !== undefined) clampTo(total); }, [total, clampTo]);
  return query;
}

async function requestScans(): Promise<string> {
  const sources = (await fetchWorkSources()).filter(source => source.enabled);
  const results = await Promise.allSettled(sources.map(source => rescanWorkSource(source.id)));
  const failed = sources.filter((_source, index) => results[index].status === 'rejected').map(source => source.name);
  if (failed.length) return `Could not request a tracker scan of ${failed.join(', ')}. The list was re-read anyway.`;
  return sources.length ? 'Tracker scan requested. New tickets appear within about a minute.' : 'No enabled work source to scan.';
}

function useRefresh() {
  const client = useQueryClient();
  const [notice, setNotice] = useState(''), [scanning, setScanning] = useState(false);
  const admin = canAdminister(useMe().me);
  function reread() {
    void client.invalidateQueries({ queryKey: workKeys.lists() });
    void client.invalidateQueries({ queryKey: workKeys.queue() });
  }

  // A source is re-read every 5 minutes unless a scan is requested, so Refresh asks for one first.
  // The request only sets a flag; the scanner reads the tracker on its next sweep, about 30 seconds
  // later, and the feed shows what it admitted. A failed request never stops the list re-reading.
  // Only an admin may request a scan, so for a viewer Refresh re-reads the list alone.
  async function refreshNow() {
    if (admin) {
      setScanning(true);
      try { setNotice(await requestScans()); }
      catch (failure) { setNotice(`Could not request a tracker scan: ${String(failure)}. The list was re-read anyway.`); }
      finally { setScanning(false); }
    }
    reread();
    // The menu's own read may have failed; no change notice follows when the endpoint recovers.
    void client.invalidateQueries({ queryKey: workKeys.repositories() });
  }
  return { admin, notice, setNotice, scanning, refreshNow, reread };
}

interface HeaderProps {
  query: ReturnType<typeof useWorkItemPage>;
  refresh: ReturnType<typeof useRefresh>;
}

function WorkItemsHeader({ query, refresh }: HeaderProps) {
  const [params, setParams] = useSearchParams();
  const feed = useWorkItemChanges();
  const { admin, notice, scanning, refreshNow } = refresh;
  const error = query.error ? String(query.error) : null;
  const loading = query.isFetching;
  const updatedAt = query.dataUpdatedAt ? new Date(query.dataUpdatedAt).toISOString() : null;
  return <>
    <div className="prov-head">
      <h2 className="prov-title">Work items</h2>
      {updatedAt && <span className={error ? 'chip warn' : 'prov-sub'}>{error ? `Not updated since ${formatEventTime(updatedAt)}` : `Updated ${formatEventTime(updatedAt)}`}</span>}
      <BuildSlots />
      {feed.status === 'down' && <span className="chip warn">Live updates paused</span>}
      <div className="prov-actions">
        <button className="btn-ghost" type="button" onClick={() => setParams({ ...Object.fromEntries(params), history: '1' })}>Past decisions</button>
        <button className="btn" type="button" disabled={loading || scanning} onClick={() => void refreshNow()}>{loading || scanning ? 'Refreshing…' : 'Refresh work items'}</button>
      </div>
    </div>
    {notice && <p className="prov-note" role="status">{notice}</p>}
    <p className="prov-note">{admin
      ? 'A labelled ticket is read from the tracker every 5 minutes, or within about 30 seconds when you press Refresh, then prepared. It can take a minute to appear here.'
      : 'A labelled ticket is read from the tracker every 5 minutes, then prepared. It can take a few minutes to appear here.'} This list refreshes by itself.</p>
  </>;
}

interface ListProps {
  list: ListParams<string>;
  page: WorkItemPage | null;
  titles: ReadonlyMap<string, string>;
}

interface WaitingTicketProps {
  issueKey: string;
  /** Two repositories can have the same ticket number, so both the text and the button's name carry it. */
  repository: string;
  /** Absent until the tracker answers. */
  title?: string;
  action: NextAction;
}

/**
 * One ticket of the banner. The ticket and what to do about it are separate elements: written as one sentence, a ticket
 * titled as a fault read as a fault the dashboard reported (artyomsv/code-spire#613).
 */
function WaitingTicket({ issueKey, repository, title, action }: WaitingTicketProps) {
  return <li>
    <span className="attn-ticket"><span className="prov-sub">Ticket {issueKey} · {repository}</span>{title && <q>{title}</q>}</span>
    <Link className="btn sm" to={action.to} aria-label={`${action.label}, ticket ${issueKey} in ${repository}`}>{action.label}</Link>
  </li>;
}

function WorkFilters({ list, page, titles }: ListProps) {
  const { filter, setFilter } = list;
  const repositories = useQuery({
    queryKey: workKeys.repositories(),
    queryFn: getWorkItemRepositories,
  });
  const needs = countOf(page, filterById('needs-you').statuses);
  const actions = page?.items.flatMap(row => {
    const action = nextAction(row, list.repo);
    return action ? [<WaitingTicket key={row.id} issueKey={row.issueKey} repository={row.repository}
      title={titles.get(row.id)} action={action} />] : [];
  });
  return <>
    {needs !== null && needs > 0 && <div className="attn" role="region" aria-label="Needs you">
      <AlertTriangle size={17} aria-hidden="true" />
      <div className="grow">
        <b>{needs === 1 ? '1 item needs you' : `${needs} items need you`}</b>
        {actions && actions.length > 0 && <ul className="attn-items">{actions.slice(0, 3)}</ul>}
      </div>
      {filter !== 'needs-you' && <button className="btn sm" type="button" onClick={() => setFilter('needs-you')}>Show them</button>}
    </div>}
    <div className="chips work-filters" role="group" aria-label="Filter work items">
      <RepositoryFilter listed={repositories.data ?? []} chosen={list.repo} onChoose={list.setRepo} />
      {FILTERS.map(entry => { const count = countOf(page, entry.statuses);
        return <button key={entry.id} type="button" className={entry.id === filter ? 'chip on' : 'chip'} aria-pressed={entry.id === filter} onClick={() => setFilter(entry.id)}>
          {entry.label}{count !== null && <span className="n">{count}</span>}</button>; })}
    </div>
    {repositories.error && <p className="prov-error" role="alert">{String(repositories.error)}</p>}
  </>;
}

interface ResultsProps extends ListProps {
  loading: boolean;
  error: Error | null;
}

function WorkResults({ list, page, titles, loading, error }: ResultsProps) {
  if (!page && !error) return <p className="prov-note" role="status" aria-busy="true">Loading work items…</p>;
  const rows = page?.items ?? [];
  return <>
    {error && <p className="prov-error" role="alert">{String(error)}</p>}
    {page && <>
      {rows.length === 0 ? <div className="wh-empty">
        <div className="wh-empty-icon"><ListTodo size={22} aria-hidden="true" /></div>
        <div className="wh-empty-title">{list.filter === 'all' ? 'No work items yet.' : 'No work items match this filter.'}</div>
        <p className="wh-empty-text">{list.filter === 'all' ? 'Registered sources admit tickets after a scan or label event.' : 'Choose another filter to see more items.'}</p>
      </div> : <WorkItemTable repo={list.repo} rows={rows} titles={titles} busy={loading} />}
      <Pager offset={page.offset} limit={page.limit} total={page.total} shown={rows.length} onOffset={list.setOffset} />
    </>}
  </>;
}

export default function WorkItems() {
  const [params, setParams] = useSearchParams();
  // A new filter closes the decision panel and past decisions, as it always did.
  const list = useListParams({ filters: FILTER_IDS, fallback: 'all', resetKeys: ['decide', 'history'] });
  const query = useWorkItemPage(list);
  const refresh = useRefresh();
  const page = query.data ?? null;
  const titles = useTicketTitles(page?.items.map(row => row.id) ?? []);
  const deciding = params.get('decide');
  function without(key: string) { const next = new URLSearchParams(params); next.delete(key); setParams(next); }

  return <section className="content"><div className="card">
    <WorkItemsHeader query={query} refresh={refresh} />
    <WorkFilters list={list} page={page} titles={titles} />
    <WorkResults list={list} page={page} titles={titles} loading={query.isFetching} error={query.error} />
    {deciding && <DecisionPanel key={deciding} itemId={deciding} title={titles.get(deciding) ?? null} onClose={() => without('decide')}
      onDecided={message => { refresh.setNotice(message); without('decide'); refresh.reread(); }} />}
    {params.get('history') && <PastDecisions onClose={() => without('history')} />}
  </div></section>;
}
