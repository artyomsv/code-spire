import { useEffect, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useSearchParams } from 'react-router';
import { ListTodo } from 'lucide-react';
import { getWorkItems, type WorkItemPage, type WorkWorkflowStatus } from '../../api';
import { canAdminister } from '../../auth';
import { formatEventTime } from '../../format';
import { useMe } from '../../hooks/useMe';
import { PAGE_SIZE, useListParams, type ListParams } from '../../hooks/useListParams';
import Pager from '../Pager';
import { fetchWorkSources, rescanWorkSource } from './workSourcesApi';
import { workReason } from './workReasons';
<<<<<<< HEAD
import { FILTERS, filterById, nextAction } from './workJourney';
import { useTicketTitles } from './useTicketTitles';
import { useWorkItemChanges, workRead } from './useWorkItemChanges';
=======
import { FILTERS, filterById } from './workJourney';
import { useWorkItemChanges } from './useWorkItemChanges';
import type { QueuePlace } from './factoryQueueApi';
import { queueText } from './workQueue';
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
import { workKeys } from './workQueries';
import BuildSlots from './BuildSlots';
import WorkItemFilters from './WorkItemFilters';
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

function useWorkItemPage(list: ListParams<string>) {
  const { offset, repo, q, clampTo } = list;
  const filter = filterById(list.filter);
  const query = useQuery({
    queryKey: workKeys.list({ filterId: filter.id, offset, repo, q }),
    queryFn: () => getWorkItems({ offset, limit: PAGE_SIZE, statuses: filter.statuses, repo, q: q || undefined }),
    // While only the words change, the last page stays: without its banner the search box would move under the typing.
    placeholderData: (last, lastQuery) => {
      const key = lastQuery?.queryKey;
      return key && key[2] === filter.id && key[4] === repo && key[5] !== q ? last : undefined;
    },
  });
  const total = query.isPlaceholderData ? undefined : query.data?.total;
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
<<<<<<< HEAD
  const client = useQueryClient();
  // A page is keyed on the filter and offset it answers, so a new filter never shows the old rows, and a read for
  // another filter can never land here.
  const query = useQuery({ queryKey: workKeys.list(filter.id, offset), queryFn: workRead(() => getWorkItems(offset, PAGE_SIZE, filter.statuses)) });
  const feed = useWorkItemChanges();
  const page = query.data ?? null;
  const total = page?.total;
  // A page left past the end (its last rows finished or were filtered away) moves back onto the list.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { if (total !== undefined) list.clampTo(total); }, [total]);
  const error = query.error ? String(query.error) : null;
  const loading = query.isFetching;
  const updatedAt = query.dataUpdatedAt ? new Date(query.dataUpdatedAt).toISOString() : null;
  const reread = () => void client.invalidateQueries({ queryKey: workKeys.lists() });
=======
  function reread() {
    void client.invalidateQueries({ queryKey: workKeys.lists() });
    void client.invalidateQueries({ queryKey: workKeys.queue() });
  }
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e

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
}

interface ResultsProps extends ListProps {
  loading: boolean;
  /** The page on screen answers the words before these, so it cannot say that nothing matches. */
  outdated: boolean;
  error: Error | null;
  onRetry: () => void;
}

function emptyWords({ q, filter }: ListParams<string>) {
  if (q) return { title: 'No work items match this search.', text: 'The search covers ticket numbers, titles and labels, within the chosen filter and repository.' };
  if (filter !== 'all') return { title: 'No work items match this filter.', text: 'Choose another filter to see more items.' };
  return { title: 'No work items yet.', text: 'Registered sources admit tickets after a scan or label event.' };
}

function WorkResults({ list, page, loading, outdated, error, onRetry }: ResultsProps) {
  if ((!page && !error) || (outdated && page?.items.length === 0)) return <p className="prov-note" role="status" aria-busy="true">Loading work items…</p>;
  const rows = page?.items ?? [];
  const empty = emptyWords(list);
  return <>
    {error && <p className="prov-error" role="alert">
      {String(error)}{' '}
      <button className="btn-ghost sm" type="button" disabled={loading} onClick={onRetry}>Try again</button>
    </p>}
    {page && <>
      {rows.length === 0 ? <div className="wh-empty">
        <div className="wh-empty-icon"><ListTodo size={22} aria-hidden="true" /></div>
        <div className="wh-empty-title">{empty.title}</div>
        <p className="wh-empty-text">{empty.text}</p>
      </div> : <WorkItemTable repo={list.repo} q={list.q} rows={rows} busy={loading} />}
      {/* The last page of other words: its total and its offset say nothing about the pages of these. */}
      {!outdated && <Pager offset={page.offset} limit={page.limit} total={page.total} shown={rows.length} onOffset={list.setOffset} />}
    </>}
<<<<<<< HEAD
    {deciding && <DecisionPanel key={deciding} itemId={deciding} title={titles.get(deciding) ?? null} onClose={() => without('decide')}
      onDecided={message => { setNotice(message); without('decide'); }} />}
=======
  </>;
}

export default function WorkItems() {
  const [params, setParams] = useSearchParams();
  // A new filter closes the decision panel and past decisions, as it always did; a search leaves them open.
  const list = useListParams({ filters: FILTER_IDS, fallback: 'all', resetKeys: ['decide', 'history'] });
  const query = useWorkItemPage(list);
  const refresh = useRefresh();
  const page = query.data ?? null;
  const deciding = params.get('decide');
  function without(key: string) { const next = new URLSearchParams(params); next.delete(key); setParams(next); }

  return <section className="content"><div className="card">
    <WorkItemsHeader query={query} refresh={refresh} />
    <WorkItemFilters list={list} page={page} />
    <WorkResults list={list} page={page} loading={query.isFetching} outdated={query.isPlaceholderData} error={query.error}
      onRetry={() => void query.refetch()} />
    {deciding && <DecisionPanel key={deciding} itemId={deciding} title={null} onClose={() => without('decide')}
      onDecided={message => { refresh.setNotice(message); without('decide'); refresh.reread(); }} />}
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    {params.get('history') && <PastDecisions onClose={() => without('history')} />}
  </div></section>;
}
