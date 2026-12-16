import type { DayCount } from '../../dashboardApi';
import { largest } from '../../dashboardFormat';

interface ReviewCalendarProps {
  from: string;
  to: string;
  days: DayCount[];
}

const DAY = 86_400_000;
const LEVELS = 5;
const WEEKDAYS = ['Mon', '', 'Wed', '', 'Fri', '', 'Sun'];

/** 0 for an idle day, else 1..4 by quarters of the busiest day. */
export function level(rounds: number, max: number): number {
  if (rounds <= 0 || max <= 0) return 0;
  return Math.min(LEVELS - 1, Math.ceil((rounds / max) * (LEVELS - 1)));
}

/**
 * Review rounds per UTC day, one square each, weeks as columns starting on Monday. Every square names its date and
 * count on hover; the legend gives the scale.
 */
export default function ReviewCalendar({ from, to, days }: ReviewCalendarProps) {
  const counts = new Map(days.map(d => [d.day, d.rounds]));
  const max = largest(days.map(d => d.rounds), 0);
  const start = Date.parse(`${from}T00:00:00Z`);
  const end = Date.parse(`${to}T00:00:00Z`);
  const lead = (new Date(start).getUTCDay() + 6) % 7;
  const cells: { key: string; day: string | null; rounds: number }[] = [];
  for (let i = 0; i < lead; i++) cells.push({ key: `lead-${i}`, day: null, rounds: 0 });
  for (let t = start; t <= end; t += DAY) {
    const day = new Date(t).toISOString().slice(0, 10);
    cells.push({ key: day, day, rounds: counts.get(day) ?? 0 });
  }
  const total = days.reduce((sum, d) => sum + d.rounds, 0);
  return (
    <div className="db-cal-wrap">
      <div className="db-cal" role="img" aria-label={`${total} review rounds from ${from} to ${to}; busiest day ${max}`}>
        <div className="db-cal-days mono" aria-hidden="true">{WEEKDAYS.map((w, i) => <span key={i}>{w}</span>)}</div>
        <div className="db-cal-grid">
          {cells.map(c => c.day === null
            ? <span key={c.key} className="db-cal-cell db-cal-blank" />
            : <span key={c.key} className={`db-cal-cell db-l${level(c.rounds, max)}`}
              title={`${c.day}: ${c.rounds} review round${c.rounds === 1 ? '' : 's'}`} />)}
        </div>
      </div>
      <div className="db-cal-legend" aria-hidden="true">
        less {Array.from({ length: LEVELS }, (_, i) => <span key={i} className={`db-cal-cell db-l${i}`} />)} more
      </div>
    </div>
  );
}
