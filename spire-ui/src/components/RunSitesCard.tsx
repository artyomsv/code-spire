import { useQuery } from '@tanstack/react-query';
import RunCard from './RunCard';
import { getRunSites, runSitesKey, type RunSite } from './runSitesApi';

const OUTCOME: Record<RunSite['outcome'], string> = { opened: 'opened', refused: 'refused', unreached: 'not reached' };

/**
 * The sites an ended run asked for, so an operator sees what to add to the repository's list. The record arrives with the
 * run's result, so it is read once, after the end. A run without one, such as a run with no proxy, shows no card.
 */
export default function RunSitesCard({ runId }: { runId: string }) {
  const read = useQuery({ queryKey: runSitesKey(runId), queryFn: () => getRunSites(runId) });
  if (read.isError) return <RunCard title="Sites"><p>The sites this run asked for could not be read.</p></RunCard>;
  if (!read.data || read.data.sites.length === 0) return null;
  return <RunCard title="Sites">
    <ul>{read.data.sites.map(site => <li key={`${site.source}:${site.host}:${site.port}`}>
      <code>{site.host}{site.port === 443 ? '' : `:${site.port}`}</code>{' '}
      <span className="prov-sub">{OUTCOME[site.outcome]}{site.source === 'model' ? ' · the agent’s own service' : ''}</span>
    </li>)}</ul>
    {read.data.cut && <p className="prov-note">Only the first 256 sites of a proxy are kept, so this list may not be complete.</p>}
    {read.data.sites.some(site => site.source === 'web' && site.outcome === 'refused')
      && <p className="prov-note">A refused site is opened by adding it under Repositories → Factory → What it may open.</p>}
  </RunCard>;
}
