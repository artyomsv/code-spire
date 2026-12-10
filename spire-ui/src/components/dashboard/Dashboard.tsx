import { LayoutDashboard, RefreshCw } from 'lucide-react';
import { canAdminister } from '../../auth';
import { PERIODS, sameScope, type Dashboard as DashboardView, type DashboardScope } from '../../dashboardApi';
import { useMe } from '../../hooks/useMe';
import DashboardLimits from './DashboardLimits';
import DashboardRepoRail from './DashboardRepoRail';
import { CalendarCard, RoundsCard, SeverityCard } from './DashboardReviewCards';
import { Authors, PaidWith, TopFiles } from './DashboardSide';
import DashboardTable from './DashboardTable';
import DashboardTiles from './DashboardTiles';
import { KindsCard, MixCard, ModelsCard, TokensCard } from './DashboardUsageCards';
import { useDashboardData, useDashboardParams } from './useDashboardData';

const message = (e: unknown): string => (e ? String(e instanceof Error ? e.message : e) : '');

interface DashboardBodyProps {
  data: DashboardView;
  /** Whether the signed-in person may see the author ranking now, whatever an earlier response carried. */
  isAdmin: boolean;
  picked: DashboardScope | null;
  onPick: (scope: DashboardScope | null) => void;
}

/**
 * One response's panels. Every panel reads `data` and its own `data.scope`, never the scope just asked for: while the
 * next read runs the last response stays on screen, and a heading or a link built from the new scope would name rows
 * that belong to the old one.
 */
function DashboardBody({ data, isAdmin, picked, onPick }: DashboardBodyProps) {
  // An address names a registered repository by id alone; once the response names it, the rail shows that name.
  const railScope = picked && sameScope(picked, data.scope) ? data.scope : picked;
  return (
    <div className="db-body">
      <DashboardRepoRail repositories={data.repositories} scope={railScope} onPick={onPick} />
      <div className="db-main">
        <DashboardTiles totals={data.totals} previous={data.previous} severities={data.severities} />
        <div className="db-row db-row-2-1"><TokensCard data={data} /><ModelsCard models={data.models} /></div>
        <div className="db-row db-row-3-2"><CalendarCard data={data} /><RoundsCard rounds={data.roundsPerReview} /></div>
        <div className="db-row db-row-1-1"><MixCard data={data} /><KindsCard kinds={data.kinds} /></div>
        <div className="db-row db-row-1-2">
          <SeverityCard severities={data.severities} />
          <DashboardTable scope={data.scope} repositories={data.repositories} pullRequests={data.pullRequests}
            onPick={onPick} />
        </div>
      </div>
      <aside className="db-side" aria-label="Who and what">
        <PaidWith credentials={data.credentials} />
        {isAdmin && data.authors && <Authors authors={data.authors} />}
        <TopFiles files={data.files} showRepository={data.scope === null} />
      </aside>
    </div>
  );
}

/** The dashboard: the deployment's limits, then one period's use for the whole deployment or one repository. */
export default function Dashboard() {
  const { me, loading } = useMe();
  const { period, scope, update } = useDashboardParams();
  const { usage, read, refresh, isFetching } = useDashboardData(period, scope, { user: me?.user ?? null, known: !loading });
  const data = read.data;
  return (
    <section className="content db">
      <div className="db-head">
        <h2 className="prov-title"><LayoutDashboard size={15} className="an-title-icon" /> Dashboard</h2>
        {data && <span className="prov-sub" aria-live="polite">{read.isFetching ? 'Updating…' : `As of ${new Date(data.asOf).toLocaleString()}`}</span>}
        <div className="db-spacer" />
        {canAdminister(me) && <a className="prov-sub" href="#/settings/general">Change the caps</a>}
        <button className="btn-ghost" type="button" disabled={isFetching} onClick={refresh}>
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
      {data && <DashboardBody data={data} isAdmin={canAdminister(me)} picked={scope} onPick={s => update({ scope: s })} />}
    </section>
  );
}
