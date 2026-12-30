import { useQuery } from '@tanstack/react-query';
import { getWorkItemRepositories, type WorkItemPage } from '../../api';
import { useSearchText, type ListParams } from '../../hooks/useListParams';
import AttentionBox from '../AttentionBox';
import RepositoryFilter from '../RepositoryFilter';
import SearchField from '../SearchField';
import NextActionLinks from './NextActionLinks';
import { FILTERS, filterById, nextAction } from './workJourney';
import type { NextAction } from './workNavigation';
import { workKeys } from './workQueries';

interface Props {
  list: ListParams<string>;
  page: WorkItemPage | null;
}

function countOf(page: WorkItemPage | null, statuses: string[]): number | null {
  if (!page?.counts) return null;
  const counts = page.counts;
  if (!statuses.length) return counts.all ?? null;
  return statuses.reduce((sum, status) => sum + (counts[status] ?? 0), 0);
}

interface WaitingTicketProps {
  issueKey: string;
  /** Two repositories can have the same ticket number, so both the text and the button's name carry it. */
  repository: string;
  /** The title the server keeps; absent until a scan or a delivery stores one. */
  title?: string | null;
  action: NextAction;
}

/**
 * One ticket of the banner. The ticket and what to do about it are separate elements: written as one sentence, a ticket
 * titled as a fault read as a fault the dashboard reported (artyomsv/code-spire#613).
 */
function WaitingTicket({ issueKey, repository, title, action }: WaitingTicketProps) {
  return <li>
    <span className="waiting-ticket"><span className="prov-sub">Ticket {issueKey} · {repository}</span>{title && <q>{title}</q>}</span>
    <NextActionLinks action={action} ticket={`ticket ${issueKey} in ${repository}`} />
  </li>;
}

interface NeedsYouBannerProps extends Props {
  onShow: () => void;
}

/** How many items wait for a person, whatever the search, and what to do about the first of them on this page. */
function NeedsYouBanner({ list, page, onShow }: NeedsYouBannerProps) {
  const needs = countOf(page, filterById('needs-you').statuses);
  const actions = page?.items.flatMap(row => {
    const action = nextAction(row, list.repo, list.q);
    return action ? [<WaitingTicket key={row.id} issueKey={row.issueKey} repository={row.repository}
      title={row.title} action={action} />] : [];
  });
  if (needs === null || needs === 0) return null;
  return <AttentionBox label="Needs you" isInset title={needs === 1 ? '1 item needs you' : `${needs} items need you`}
    aside={(list.filter !== 'needs-you' || list.q) && <button className="btn-ghost sm" type="button" onClick={onShow}>Show them</button>}>
    {actions && actions.length > 0 && <ul className="waiting-items">{actions.slice(0, 3)}</ul>}
  </AttentionBox>;
}

/** The head of the list: what needs a person, the search, the repository and the status filters with their counts. */
export default function WorkItemFilters({ list, page }: Props) {
  const { filter, setFilter } = list;
  const [text, setText] = useSearchText(list.q, list.setQuery);
  const repositories = useQuery({
    queryKey: workKeys.repositories(),
    queryFn: getWorkItemRepositories,
  });
  /** The banner counts what waits whatever the search, so its button drops the search, words still being typed included. */
  function showWaiting() { setText(''); list.setFilterOnly('needs-you'); }
  return <>
    <NeedsYouBanner list={list} page={page} onShow={showWaiting} />
    <div className="chips work-filters" role="group" aria-label="Filter work items">
      <SearchField label="Search work items" placeholder="ticket number, title, label…" value={text} onChange={setText} />
      <RepositoryFilter listed={repositories.data ?? []} chosen={list.repo} onChoose={list.setRepo} />
      {FILTERS.map(entry => { const count = countOf(page, entry.statuses);
        return <button key={entry.id} type="button" className={entry.id === filter ? 'chip on' : 'chip'} aria-pressed={entry.id === filter} onClick={() => setFilter(entry.id)}>
          {entry.label}{count !== null && <span className="n">{count}</span>}</button>; })}
    </div>
    {repositories.error && <p className="prov-error" role="alert">{String(repositories.error)}</p>}
  </>;
}
