import { formatCost } from '../../money';
import { otherNumbers, resetsIn, seatWindows } from '../../seatWindows';
import type { UsageCap, UsageSeat, UsageView } from '../../usageApi';
import { memberState } from '../harnessCredentialState';
import Tooltip from '../Tooltip';
import Gauge from './Gauge';

const at = (value: string | number | Date): string => new Date(value).toLocaleString();
const plural = (n: number, singular: string): string => `${n} ${singular}${n === 1 ? '' : 's'}`;

function capFraction(cap: UsageCap): number | null {
  if (cap.used === null || cap.cap === null || cap.cap <= 0) return null;
  return cap.used / cap.cap;
}

interface CapCardProps {
  label: string;
  cap: UsageCap;
  format: (n: number) => string;
  windowText: string;
  color: string;
}

/** One cap: the gauge, then what it counts. An unreadable ledger reads "—", an unset cap "No cap"; never zero. */
function CapCard({ label, cap, format, windowText, color }: CapCardProps) {
  const used = cap.used === null ? '—' : format(cap.used);
  const value = cap.cap === null ? used : `${used} / ${format(cap.cap)}`;
  return (
    <div className="card db-limit">
      <Gauge fraction={capFraction(cap)} value={value} label={label} color={color} />
      <div className="db-limit-text">
        <span className="db-label">{label}</span>
        <span className="prov-sub">{cap.cap === null ? 'No cap' : `cap ${format(cap.cap)}`}</span>
        <span className="prov-sub">{windowText} · API keys only</span>
      </div>
    </div>
  );
}

function seatChip(seat: UsageSeat): { label: string; tone: string } {
  const shown = memberState({
    authMode: 'SUBSCRIPTION', enabled: seat.enabled, identified: seat.identified,
    rateLimitedUntil: seat.restingUntil, rejectedAt: seat.rejectedAt,
  });
  // The rule's own order: a refused seat is not "resting", whatever its rest says.
  const resting = !seat.rejectedAt && seat.restingUntil !== null && new Date(seat.restingUntil) > new Date();
  return resting ? { label: `Resting until ${at(seat.restingUntil as string)}`, tone: shown.tone } : shown;
}

/** One seat: a gauge per reported window, its state chip, and any number this page has no name for. */
function SeatCard({ seat }: { seat: UsageSeat }) {
  const windows = seatWindows(seat.usage);
  const others = otherNumbers(seat.usage);
  const chip = seatChip(seat);
  return (
    <div className="card db-limit db-seat">
      <div className="db-seat-head">
        <span className="db-label" title={seat.harness}>{seat.label}</span>
        <span className={chip.tone}>{chip.label}</span>
      </div>
      {windows.length === 0 ? (
        <p className="prov-note">No limits reported yet</p>
      ) : (
        <div className="db-seat-windows">
          {windows.map(w => (
            <div key={w.name} className="db-seat-window">
              <Gauge fraction={w.usedPercent / 100} value={`${w.usedPercent} %`} label={`${seat.label} ${w.label}`}
                color="var(--series-7)" />
              <span className="prov-sub">{w.label}</span>
              <span className="prov-sub">{w.resetsAt ? `resets ${resetsIn(w.resetsAt)}` : 'reset not reported'}</span>
            </div>
          ))}
        </div>
      )}
      <div className="prov-sub">
        {seat.usage ? `reported ${at(seat.usage.observedAt)}` : '—'}
        {others.length > 0 && (
          <> · <Tooltip label={others.join(', ')}><span tabIndex={0}>{plural(others.length, 'other value')}</span></Tooltip></>
        )}
      </div>
    </div>
  );
}

interface DashboardLimitsProps {
  usage: UsageView | undefined;
  error: string;
}

/**
 * The deployment's limits, whatever repository is picked: the two API-key caps over their rolling window, then every
 * signed-in seat. Seats are not counted against the caps (operator decision 2026-12-02).
 */
export default function DashboardLimits({ usage, error }: DashboardLimitsProps) {
  if (error) return <div className="modal-msg modal-error" role="alert">{error}</div>;
  if (!usage) return <p className="prov-note" aria-busy="true">Loading limits…</p>;
  const windowText = `last ${plural(usage.caps.windowMinutes, 'minute')}`;
  return (
    <section className="db-limits" aria-label="Limits">
      {usage.caps.ledgerReadable ? (
        <>
          <CapCard label="API calls" cap={usage.caps.calls} format={String} windowText={windowText} color="var(--series-1)" />
          <CapCard label="API spend" cap={usage.caps.spendMillicents} format={formatCost} windowText={windowText}
            color="var(--series-6)" />
        </>
      ) : (
        <div className="card db-limit"><p className="prov-note">The ledger could not be read</p></div>
      )}
      {usage.seats.map(seat => <SeatCard key={seat.id} seat={seat} />)}
      {usage.seats.length === 0 && (
        <div className="card db-limit wh-empty">
          <div className="wh-empty-title">No seats signed in</div>
          <div className="wh-empty-text">
            A signed-in subscription seat shows its reported limits here.{' '}
            <a href="#/settings/harness-credentials">Sign in a seat</a>
          </div>
        </div>
      )}
      {usage.caps.returnsNotBefore && (
        <p className="prov-note db-limits-note">Capacity returns no earlier than {at(usage.caps.returnsNotBefore)}</p>
      )}
    </section>
  );
}
