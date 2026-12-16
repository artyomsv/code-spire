export interface Segment { key: string; value: number; color: string; title: string }

interface SegmentBarProps {
  segments: Segment[];
  /** The bar's own length as a share of the longest bar beside it, 0..1. */
  length?: number;
  label: string;
  thin?: boolean;
}

/**
 * One horizontal bar split into parts. Each part names itself on hover, and the bar's accessible name carries the
 * words, so no part is told apart by colour alone.
 */
export default function SegmentBar({ segments, length = 1, label, thin = false }: SegmentBarProps) {
  const total = segments.reduce((sum, s) => sum + s.value, 0);
  return (
    <div className={thin ? 'db-seg db-seg-thin' : 'db-seg'} role="img" aria-label={label}>
      <div className="db-seg-fill" style={{ width: `${Math.max(0, Math.min(1, length)) * 100}%` }}>
        {total > 0 && segments.filter(s => s.value > 0).map(s => (
          <span key={s.key} className="db-seg-part" title={s.title}
            style={{ flexGrow: s.value, background: s.color }} />
        ))}
      </div>
    </div>
  );
}
