import type { RunView } from '../api';
import { INCLUDED, runCost } from '../costDisplay';
import { formatCost } from '../money';
import CostText from './CostText';
import RunCard, { RunFields } from './RunCard';
import { isChargedUnderItsReview } from './Runs';

const TOKENS = [['INPUT', 'Input'], ['CACHED_INPUT', 'Cached input'], ['CACHE_WRITE', 'Cache write'],
  ['OUTPUT', 'Output'], ['REASONING', 'Reasoning'], ['TOTAL', 'Unsplit total']] as const;

export default function RunSpendCard({ run }: { run: RunView }) {
  const seat = run.spend.listCost != null;
  return <RunCard title="Spend">
    <div className="run-cost" aria-label="Total cost"><CostText cost={runCost(run.cost, run.spend.listCost)} /></div>
    {seat && <p className="prov-sub">{INCLUDED}, not billed per token. The price is what an API key would cost.</p>}
    {/* A review run reads its review's one charge: the same money, not a second one. */}
    {isChargedUnderItsReview(run.kind) && <p className="prov-sub">Charged under its review</p>}
    {!seat && run.spend.unpricedLines > 0 && <p className="prov-sub">
      {formatCost(run.spend.priced)} priced · {run.spend.unpricedLines} unpriced charge lines
    </p>}
    <RunFields rows={TOKENS.filter(([key]) => key !== 'TOTAL' || key in run.spend.tokensByType)
      .map(([key, label]) => [label, run.spend.tokensByType[key]?.toLocaleString() ?? '—'])} />
  </RunCard>;
}
