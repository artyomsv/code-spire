import type { DashboardTotals, SeverityCount } from '../../dashboardApi';
import { changeWord, compactTokens, percent, share } from '../../dashboardFormat';
import { formatCost } from '../../money';

interface Tile { label: string; value: string; note: string | null; title: string }

function tiles(now: DashboardTotals, before: DashboardTotals, severities: SeverityCount[]): Tile[] {
  const raised = severities.reduce((sum, s) => sum + s.raised, 0);
  const resolved = severities.reduce((sum, s) => sum + s.resolved, 0);
  const perPr = now.reviews === 0 ? '—' : (now.rounds / now.reviews).toFixed(1);
  const unpriced = now.unpricedApiCalls > 0 ? `${now.unpricedApiCalls} call(s) not priced` : null;
  return [
    { label: 'Reviews', value: String(now.reviews), note: changeWord(now.reviews, before.reviews),
      title: 'Pull requests with at least one review round in the period' },
    { label: 'Review rounds', value: String(now.rounds), note: `${perPr} rounds per PR`,
      title: 'A first review or a re-review of one commit; the agents of one run are one round' },
    { label: 'Tokens', value: compactTokens(now.tokens), note: changeWord(now.tokens, before.tokens),
      title: 'Every token charged: reviews, replies, verifies and factory runs' },
    { label: 'API spend', value: formatCost(now.apiMillicents), note: unpriced ?? `${now.apiCalls} API calls`,
      title: 'What API keys were charged. Seat calls are not in it' },
    { label: 'Seat list value', value: formatCost(now.listMillicents), note: `${now.seatCalls} seat calls, paid $0`,
      title: 'The same seat tokens at the API price. Never part of a total, a cap or a budget' },
    { label: 'Findings', value: String(raised), note: raised === 0 ? null : `${percent(share(resolved, raised))} resolved`,
      title: 'Findings raised in the period on reviews that are not archived' },
  ];
}

interface DashboardTilesProps {
  totals: DashboardTotals;
  previous: DashboardTotals;
  severities: SeverityCount[];
}

/** The period's headline numbers, each compared with the period before it where that means something. */
export default function DashboardTiles({ totals, previous, severities }: DashboardTilesProps) {
  return (
    <div className="db-tiles">
      {tiles(totals, previous, severities).map(t => (
        <div key={t.label} className="card db-tile" title={t.title}>
          <span className="db-label">{t.label}</span>
          <span className={t.label === 'Seat list value' ? 'db-tile-value cost-seat' : 'db-tile-value'}>{t.value}</span>
          <span className="prov-sub">{t.note ?? '—'}</span>
        </div>
      ))}
    </div>
  );
}
