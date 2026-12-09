import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
import { LayoutDashboard, RefreshCw } from 'lucide-react';
import { useSearchParams } from 'react-router';
import {
  dashboardKeys, fetchDashboard, parseScope, PERIODS, scopeParam,
  type DashboardPeriod, type DashboardScope,
} from '../../dashboardApi';
import { useMe } from '../../hooks/useMe';
import { canAdminister } from '../../auth';
import { invalidateLive } from '../../liveCache';
import { fetchUsage, usageKey } from '../../usageApi';
import DashboardLimits from './DashboardLimits';
import DashboardRepoRail from './DashboardRepoRail';
import { CalendarCard, RoundsCard, SeverityCard } from './DashboardReviewCards';
import { Authors, PaidWith, TopFiles } from './DashboardSide';
import DashboardTable from './DashboardTable';
import DashboardTiles from './DashboardTiles';
import { KindsCard, MixCard, ModelsCard, TokensCard } from './DashboardUsageCards';

const message = (e: unknown): string => (e ? String(e instanceof Error ? e.message : e) : '');

function isPeriod(value: string | null): value is DashboardPeriod {
  return value !== null && (PERIODS as readonly string[]).includes(value);
}

/** Period and repository live in the address, so Back, a reload and a shared link all show the same view. */
function useDashboardParams() {
  const [params, setParams] = useSearchParams();
  const raw = params.get('period');
  const period: DashboardPeriod = isPeriod(raw) ? raw : '30d';
  const scope = parseScope(params.get('repo'));
  const update = (next: { period?: DashboardPeriod; scope?: DashboardScope | null }) => {
    const out = new URLSearchParams(params);
    if (next.period) out.set('period', next.period);
    if (next.scope !== undefined) {
      if (next.scope) out.set('repo', scopeParam(next.scope));
      else out.delete('repo');
    }
    setParams(out);
  };
  return { period, scope, update };
}

/**
 * The dashboard: the deployment's limits, then one period's use for the whole deployment or one repository.
 *
 * <p>Live without polling: `useReviewChanges` (mounted once in App) re-reads both queries when a review changes, which
 * is when charges are written for reviews. A factory run's charge shows at the next review change or reload.
 */
export default function Dashboard() {
  const { me } = useMe();
  const client = useQueryClient();
  const { period, scope, update } = useDashboardParams();
  const usage = useQuery({ queryKey: usageKey, queryFn: fetchUsage });
  const read = useQuery({
    queryKey: dashboardKeys.read(period, scope),
    queryFn: () => fetchDashboard(period, scope),
    placeholderData: keepPreviousData,
  });
  const data = read.data;
  const refresh = () => {
    void invalidateLive(client, usageKey);
    // A prefix: every period and repository read so far, so switching back shows fresh numbers too.
    void client.invalidateQueries({ queryKey: dashboardKeys.all });
  };
  return (
    <section className="content db">
      <div className="db-head">
        <h2 className="prov-title"><LayoutDashboard size={15} className="an-title-icon" /> Dashboard</h2>
        {data && <span className="prov-sub" aria-live="polite">{read.isFetching ? 'Updating…' : `As of ${new Date(data.asOf).toLocaleString()}`}</span>}
        <div className="db-spacer" />
        {canAdminister(me) && <a className="prov-sub" href="#/settings/general">Change the caps</a>}
        <button className="btn-ghost" type="button" disabled={read.isFetching || usage.isFetching} onClick={refresh}>
          <RefreshCw size={14} /> Refresh
        </button>
        <div className="db-periods" role="group" aria-label="Period">
          {PERIODS.map(p => (
            <button key={p} type="button" aria-pressed={p === period} className={p === period ? 'active' : ''}
              onClick={() => update({ period: p })}>{p}</button>
          ))}
        </div>
      </div>

      <DashboardLimits usage={usage.data} error={message(usage.error)} />

      {read.error && <div className="modal-msg modal-error" role="alert">{message(read.error)}</div>}
      {!data && !read.error && <p className="prov-note" aria-busy="true">Loading…</p>}
      {data && (
        <div className="db-body">
          <DashboardRepoRail repositories={data.repositories} scope={scope} onPick={s => update({ scope: s })} />
          <div className="db-main">
            <DashboardTiles totals={data.totals} previous={data.previous} severities={data.severities} />
            <div className="db-row db-row-2-1"><TokensCard data={data} /><ModelsCard models={data.models} /></div>
            <div className="db-row db-row-3-2"><CalendarCard data={data} /><RoundsCard rounds={data.roundsPerReview} /></div>
            <div className="db-row db-row-1-1"><MixCard data={data} /><KindsCard kinds={data.kinds} /></div>
            <div className="db-row db-row-1-2">
              <SeverityCard severities={data.severities} />
              <DashboardTable scope={scope} repositories={data.repositories} pullRequests={data.pullRequests}
                onPick={s => update({ scope: s })} />
            </div>
          </div>
          <aside className="db-side" aria-label="Who and what">
            <PaidWith credentials={data.credentials} />
            <Authors authors={data.authors} />
            <TopFiles files={data.files} />
          </aside>
        </div>
      )}
    </section>
  );
}
