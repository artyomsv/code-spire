import { formatCost } from '../../money';
import { isPastReset, type KeyBudget } from './aiProvidersApi';

/** The amount's name, on the column and on the meter: the vendor may have counted more than this app saw. */
export const SPENT_LABEL = 'Spent by this app';

/** A budget starts again at midnight UTC, so the day is read in UTC and says so. */
export function utcDay(iso: string): string {
  const day = new Date(iso).toLocaleDateString(undefined, {
    timeZone: 'UTC', day: 'numeric', month: 'short', year: 'numeric',
  });
  return `${day} UTC`;
}

function unpricedText(calls: number): string {
  return calls === 1 ? '1 call without a price is not counted' : `${calls} calls without a price are not counted`;
}

/** The bar. The amount beside it says the same in numbers, so the colour is never the only sign. */
function Meter({ spent, limit, text }: { spent: number; limit: number; text: string }) {
  const shown = Math.min(spent, limit);
  return (
    <div className={spent >= limit ? 'key-meter full' : 'key-meter'} role="meter" aria-label={SPENT_LABEL}
      aria-valuemin={0} aria-valuemax={limit} aria-valuenow={shown} aria-valuetext={text}>
      <span style={{ width: `${(shown / limit) * 100}%` }} />
    </div>
  );
}

/** What a key spent in its current period, against its budget when it has one. */
export default function KeyBudgetMeter({ budget }: { budget: KeyBudget }) {
  if (isPastReset(budget)) {
    return (
      <>
        <span>—</span>
        <div className="prov-sub">A new period started on {utcDay(budget.resetsAt)}. Reload the page to see it.</div>
      </>
    );
  }
  const spent = formatCost(budget.spentMillicents);
  const limit = budget.limitMillicents;
  const text = limit === null ? spent : `${spent} of ${formatCost(limit)}`;
  return (
    <>
      <span>{text}</span>
      {limit !== null && <Meter spent={budget.spentMillicents} limit={limit} text={text} />}
      <div className="prov-sub">
        {limit === null ? `No budget. Counted since ${utcDay(budget.periodStart)}` : `Resets ${utcDay(budget.resetsAt)}`}
      </div>
      {budget.unpricedCalls > 0 && <div className="prov-sub">{unpricedText(budget.unpricedCalls)}</div>}
    </>
  );
}
