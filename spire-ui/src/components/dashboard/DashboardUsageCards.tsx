import type { Dashboard, KindUse, ModelUse } from '../../dashboardApi';
import {
  compactTokens, KIND_LABEL, largest, percent, seriesColor, share, TOKEN_TYPES, tokenColor, tokenLabel,
} from '../../dashboardFormat';
import { apiCost, seatCost } from '../../costDisplay';
import Donut, { type Slice } from './Donut';
import SegmentBar, { type Segment } from './SegmentBar';
import TokenArea from './TokenArea';

const INPUT_TYPES: ReadonlySet<string> = new Set(['INPUT', 'CACHED_INPUT', 'CACHE_WRITE']);

/** Models past the fifth fold into "Other": a sixth hue would no longer be told apart. */
const MODEL_SLOTS = [1, 2, 3, 4, 5];

function TokenLegend({ types }: { types: readonly string[] }) {
  return (
    <div className="db-legend">
      {types.map(t => <span key={t}><i style={{ background: tokenColor(t) }} />{tokenLabel(t)}</span>)}
    </div>
  );
}

export function TokensCard({ data }: { data: Dashboard }) {
  const types = TOKEN_TYPES.map(t => t.type).filter(t => data.tokens.some(p => p.tokenType === t));
  return (
    <div className="card db-card">
      <div className="db-card-head">
        <h2 className="db-h2">Tokens per {data.period.bucket === 'HOUR' ? 'hour' : 'day'}</h2>
        <span className="prov-sub">stacked by token type · UTC</span>
      </div>
      {data.tokens.length === 0 ? <p className="prov-note">No tokens in this period.</p> : (
        <>
          <TokenArea points={data.tokens} from={data.period.from} to={data.period.to} bucket={data.period.bucket} />
          <TokenLegend types={types} />
        </>
      )}
    </div>
  );
}

function modelSlices(models: ModelUse[]): Slice[] {
  const detail = (m: Omit<ModelUse, 'model'>) =>
    `${compactTokens(m.tokens)} tokens, ${m.calls} calls, ${apiCost(m.apiMillicents, m.unpriced).text} spent` +
    (m.listMillicents > 0 || m.unlisted > 0 ? `, ${seatCost(m.listMillicents, m.unlisted).text} at API price on a seat` : '') +
    (m.unpriced > 0 ? ` (${m.unpriced} call(s) not priced)` : '');
  const named = models.slice(0, MODEL_SLOTS.length).map((m, i) => ({
    key: m.model, label: m.model, value: m.tokens, color: seriesColor(MODEL_SLOTS[i]), detail: detail(m),
  }));
  const rest = models.slice(MODEL_SLOTS.length);
  if (rest.length === 0) return named;
  const sum = (pick: (m: ModelUse) => number) => rest.reduce((s, m) => s + pick(m), 0);
  const other = { tokens: sum(m => m.tokens), calls: sum(m => m.calls), apiMillicents: sum(m => m.apiMillicents),
    listMillicents: sum(m => m.listMillicents), unpriced: sum(m => m.unpriced), unlisted: sum(m => m.unlisted) };
  return [...named, { key: 'other', label: `${rest.length} other models`, value: other.tokens, color: 'var(--muted)', detail: detail(other) }];
}

export function ModelsCard({ models }: { models: ModelUse[] }) {
  const slices = modelSlices(models);
  const total = slices.reduce((s, m) => s + m.value, 0);
  return (
    <div className="card db-card">
      <h2 className="db-h2">Models</h2>
      {slices.length === 0 ? <p className="prov-note">No model was called in this period.</p> : (
        <div className="db-models">
          <Donut slices={slices} centre={compactTokens(total)} caption="TOKENS"
            label={`Token share by model: ${slices.map(s => `${s.label} ${percent(share(s.value, total))}`).join(', ')}`} />
          <ul className="db-model-list">
            {slices.map(s => (
              <li key={s.key} title={s.detail}>
                <i style={{ background: s.color }} /><span className="db-model-name">{s.label}</span>
                <span className="mono prov-sub">{percent(share(s.value, total))}</span>
              </li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );
}

export function MixCard({ data }: { data: Dashboard }) {
  const byType = TOKEN_TYPES.map(t => ({ ...t, tokens: data.kinds.filter(k => k.tokenType === t.type).reduce((s, k) => s + k.tokens, 0) }))
    .filter(t => t.tokens > 0);
  const total = byType.reduce((s, t) => s + t.tokens, 0);
  // Fresh, cached and cache-write input are three disjoint parts of what was sent.
  const input = byType.filter(t => INPUT_TYPES.has(t.type)).reduce((s, t) => s + t.tokens, 0);
  const cached = byType.find(t => t.type === 'CACHED_INPUT')?.tokens ?? 0;
  const segments: Segment[] = byType.map(t => ({ key: t.type, value: t.tokens, color: tokenColor(t.type),
    title: `${t.label}: ${compactTokens(t.tokens)} (${percent(share(t.tokens, total))})` }));
  return (
    <div className="card db-card">
      <h2 className="db-h2">Token mix</h2>
      {total === 0 ? <p className="prov-note">No tokens in this period.</p> : (
        <>
          <SegmentBar segments={segments} label={segments.map(s => s.title).join('; ')} />
          <div className="db-mix">
            {byType.map(t => (
              <div key={t.type}>
                <span className="db-label"><i style={{ background: tokenColor(t.type) }} />{t.label}</span>
                <span className="db-mix-value">{compactTokens(t.tokens)}</span>
                <span className="prov-sub">{percent(share(t.tokens, total))}</span>
              </div>
            ))}
          </div>
          <p className="prov-sub">Cache hit rate {input === 0 ? '—' : percent(share(cached, input))} of input came from the cache.</p>
        </>
      )}
    </div>
  );
}

function kindRows(kinds: KindUse[]) {
  const names = [...new Set(kinds.map(k => k.kind))];
  const rows = names.map(kind => {
    const parts = kinds.filter(k => k.kind === kind);
    return { kind, total: parts.reduce((s, k) => s + k.tokens, 0), parts };
  });
  return rows.sort((a, b) => b.total - a.total);
}

export function KindsCard({ kinds }: { kinds: KindUse[] }) {
  const rows = kindRows(kinds);
  const most = largest(rows.map(r => r.total), 1);
  return (
    <div className="card db-card">
      <h2 className="db-h2">What the tokens did</h2>
      {rows.length === 0 && <p className="prov-note">No tokens in this period.</p>}
      {rows.map(r => (
        <div key={r.kind} className="db-kind">
          <span className="mono prov-sub">{KIND_LABEL[r.kind] ?? r.kind}</span>
          <SegmentBar length={r.total / most} label={`${KIND_LABEL[r.kind] ?? r.kind}: ${compactTokens(r.total)} tokens`}
            segments={TOKEN_TYPES.map(t => {
              const tokens = r.parts.find(p => p.tokenType === t.type)?.tokens ?? 0;
              return { key: t.type, value: tokens, color: tokenColor(t.type), title: `${t.label}: ${compactTokens(tokens)}` };
            })} />
          <span className="mono">{compactTokens(r.total)}</span>
        </div>
      ))}
    </div>
  );
}
