import type { Dashboard, SeverityCount } from '../../dashboardApi';
import { largest } from '../../dashboardFormat';
import ReviewCalendar from './ReviewCalendar';
import SegmentBar from './SegmentBar';

export function CalendarCard({ data }: { data: Dashboard }) {
  return (
    <div className="card db-card db-scroll">
      <div className="db-card-head">
        <h2 className="db-h2">Reviews per day</h2>
        <span className="prov-sub">review rounds · last 20 weeks · UTC</span>
      </div>
      <ReviewCalendar from={data.calendar.from} to={data.calendar.to} days={data.calendar.days} />
    </div>
  );
}

const ROUND_BUCKETS = ['1', '2', '3', '4', '5+'] as const;

/** How many PRs needed 1, 2, 3, 4, or 5 and more rounds in the period. */
export function roundBuckets(rounds: number[]): number[] {
  const counts = ROUND_BUCKETS.map(() => 0);
  for (const r of rounds) counts[Math.min(ROUND_BUCKETS.length, Math.max(1, r)) - 1] += 1;
  return counts;
}

export function RoundsCard({ rounds }: { rounds: number[] }) {
  const counts = roundBuckets(rounds);
  const most = largest(counts, 1);
  return (
    <div className="card db-card">
      <h2 className="db-h2">Rounds per pull request</h2>
      <p className="prov-sub">How many review rounds each PR needed in the period.</p>
      {rounds.length === 0 ? <p className="prov-note">No reviews in this period.</p> : (
        <div className="db-columns" role="img"
          aria-label={ROUND_BUCKETS.map((b, i) => `${counts[i]} PRs with ${b} round${b === '1' ? '' : 's'}`).join(', ')}>
          {ROUND_BUCKETS.map((b, i) => (
            <div key={b} className="db-column" title={`${counts[i]} PRs with ${b} round${b === '1' ? '' : 's'}`}>
              <span className="mono prov-sub">{counts[i]}</span>
              <span className={`db-column-bar db-round-${i + 1}`} style={{ height: `${(counts[i] / most) * 100}%` }} />
              <span className="mono prov-sub db-column-label">{b}</span>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}

const SEVERITIES = [
  { key: 'BLOCKER', label: 'Blocker', color: 'var(--crit)' },
  { key: 'MAJOR', label: 'Major', color: 'var(--cost-orange)' },
  { key: 'MINOR', label: 'Minor', color: 'var(--warn)' },
  { key: 'INFO', label: 'Info', color: 'var(--blue)' },
  { key: 'NIT', label: 'Nit', color: 'var(--muted)' },
];

/** The stored dispositions in drawing order; open is drawn last, in the severity's own colour. */
const DISPOSITIONS = [
  { key: 'resolved', label: 'resolved', color: 'var(--good)' },
  { key: 'dismissed', label: 'declined', color: 'var(--border-strong)' },
  { key: 'superseded', label: 'superseded', color: 'var(--text-3)' },
  { key: 'suppressed', label: 'hidden by a preference', color: 'var(--muted)' },
  { key: 'unposted', label: 'not posted', color: 'var(--border)' },
] as const;

/**
 * One severity's findings, each in exactly one stored disposition; open is counted by the server, never derived from
 * the rest. A finding a learned preference hid is raised but not open, as on the review page.
 */
function SeverityRow({ label, color, count }: { label: string; color: string; count: SeverityCount | undefined }) {
  const parts = DISPOSITIONS.map(d => ({ ...d, value: count?.[d.key] ?? 0 }));
  const open = count?.open ?? 0;
  const words = [...parts.map(p => `${p.value} ${p.label}`), `${open} open`].join(', ');
  return (
    <div className="db-sev">
      <span className="db-sev-name" style={{ color }}>{label}</span>
      <SegmentBar thin label={`${label}: ${words}`} segments={[
        ...parts.map(p => ({ key: p.key, value: p.value, color: p.color, title: `${p.value} ${p.label}` })),
        { key: 'open', value: open, color, title: `${open} open` },
      ]} />
      <span className="mono prov-sub">{count?.raised ?? 0}</span>
    </div>
  );
}

export function SeverityCard({ severities }: { severities: SeverityCount[] }) {
  return (
    <div className="card db-card">
      <h2 className="db-h2">Findings by severity</h2>
      {SEVERITIES.map(s => (
        <SeverityRow key={s.key} label={s.label} color={s.color} count={severities.find(c => c.severity === s.key)} />
      ))}
      <div className="db-legend">
        {DISPOSITIONS.map(d => <span key={d.key}><i style={{ background: d.color }} />{d.label}</span>)}
        <span>severity colour: still open</span>
      </div>
    </div>
  );
}
