import type { TokenPoint } from '../../dashboardApi';
import { compactTokens, largest, TOKEN_TYPES, tokenColor } from '../../dashboardFormat';

interface TokenAreaProps {
  points: TokenPoint[];
  from: string;
  to: string;
  bucket: 'HOUR' | 'DAY';
}

const W = 600;
const H = 200;
const HOUR = 3_600_000;
const DAY = 24 * HOUR;

/** Every bucket start (UTC) in the half-open period [from, to), as the server reads it; an idle bucket is drawn as 0. */
export function bucketStarts(from: string, to: string, bucket: 'HOUR' | 'DAY'): number[] {
  const step = bucket === 'HOUR' ? HOUR : DAY;
  const first = Math.floor(Date.parse(from) / step) * step;
  const last = Date.parse(to);
  const starts: number[] = [];
  for (let t = first; t < last; t += step) starts.push(t);
  return starts;
}

function tickLabel(t: number, bucket: 'HOUR' | 'DAY'): string {
  const d = new Date(t);
  if (bucket === 'HOUR') return `${String(d.getUTCHours()).padStart(2, '0')}:00`;
  return d.toLocaleDateString(undefined, { month: 'short', day: 'numeric', timeZone: 'UTC' });
}

/**
 * Tokens per hour or day, stacked by token type in the fixed type order. Each column's totals are in a `<title>` over
 * the whole column, so hovering anywhere in it names every type.
 */
export default function TokenArea({ points, from, to, bucket }: TokenAreaProps) {
  const starts = bucketStarts(from, to, bucket);
  const index = new Map(starts.map((t, i) => [t, i]));
  const types = TOKEN_TYPES.filter(t => points.some(p => p.tokenType === t.type));
  const grid = types.map(() => starts.map(() => 0));
  for (const p of points) {
    const col = index.get(Date.parse(p.at));
    const row = types.findIndex(t => t.type === p.tokenType);
    if (col !== undefined && row >= 0) grid[row][col] += p.tokens;
  }
  const columnTotals = starts.map((_, c) => grid.reduce((sum, row) => sum + row[c], 0));
  const max = largest(columnTotals, 1);
  const x = (c: number) => (starts.length === 1 ? W / 2 : (c * W) / (starts.length - 1));
  const y = (v: number) => H - (v / max) * (H - 8);
  const lower = starts.map(() => 0);
  const areas = types.map((t, r) => {
    const upper = lower.map((v, c) => v + grid[r][c]);
    const top = upper.map((v, c) => `${x(c).toFixed(1)} ${y(v).toFixed(1)}`).join(' L');
    const bottom = lower.map((v, c) => `${x(c).toFixed(1)} ${y(v).toFixed(1)}`).reverse().join(' L');
    upper.forEach((v, c) => { lower[c] = v; });
    return <path key={t.type} d={`M${top} L${bottom} Z`} fill={tokenColor(t.type)} className="db-area" />;
  });
  const colWidth = W / Math.max(1, starts.length);
  const ticks = [0, Math.floor((starts.length - 1) / 2), starts.length - 1].filter((v, i, a) => a.indexOf(v) === i);
  return (
    <div className="db-area-wrap">
      <svg className="db-area-chart" viewBox={`0 0 ${W} ${H}`} preserveAspectRatio="none" role="img"
        aria-label={`Tokens per ${bucket === 'HOUR' ? 'hour' : 'day'}, stacked by token type; highest ${compactTokens(max)}`}>
        {[0.25, 0.5, 0.75].map(f => <line key={f} x1="0" x2={W} y1={H * f} y2={H * f} className="db-gridline" />)}
        {areas}
        {starts.map((t, c) => (
          <rect key={t} x={x(c) - colWidth / 2} y="0" width={colWidth} height={H} className="db-hit">
            <title>{`${tickLabel(t, bucket)}: ${compactTokens(columnTotals[c])} tokens${types.map(ty =>
              `\n${ty.label}: ${compactTokens(grid[types.indexOf(ty)][c])}`).join('')}`}</title>
          </rect>
        ))}
      </svg>
      <div className="db-axis mono">
        {ticks.map(c => <span key={c}>{tickLabel(starts[c], bucket)}</span>)}
      </div>
    </div>
  );
}
