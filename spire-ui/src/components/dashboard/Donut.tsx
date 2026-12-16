export interface Slice { key: string; label: string; value: number; color: string; detail: string }

interface DonutProps {
  slices: Slice[];
  centre: string;
  caption: string;
  label: string;
}

const GAP = 0.8;

/** Shares of one whole, each slice with its words in a `<title>` for hover and in the legend beside it. */
export default function Donut({ slices, centre, caption, label }: DonutProps) {
  const total = slices.reduce((sum, s) => sum + s.value, 0);
  let offset = 0;
  return (
    <svg className="db-donut" viewBox="0 0 120 120" role="img" aria-label={label}>
      <g transform="rotate(-90 60 60)">
        <circle cx="60" cy="60" r="44" className="db-donut-track" />
        {total > 0 && slices.map(s => {
          const pct = (s.value / total) * 100;
          // The gap never takes more than half a slice, so a small model keeps a mark to see and hover.
          const gap = slices.length > 1 ? Math.min(GAP, pct / 2) : 0;
          const dash = pct - gap;
          const node = (
            <circle key={s.key} cx="60" cy="60" r="44" pathLength={100} className="db-donut-slice" stroke={s.color}
              strokeDasharray={`${dash} ${100 - dash}`} strokeDashoffset={-offset}>
              <title>{`${s.label}: ${s.detail}`}</title>
            </circle>
          );
          offset += pct;
          return node;
        })}
      </g>
      <text x="60" y="60" textAnchor="middle" className="db-donut-value">{centre}</text>
      <text x="60" y="75" textAnchor="middle" className="db-donut-caption">{caption}</text>
    </svg>
  );
}
