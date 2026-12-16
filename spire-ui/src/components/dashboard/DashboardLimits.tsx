import type { ReactNode } from 'react';
import { useClockTick } from '../../hooks/useClockTick';
import { formatCost } from '../../money';
import { otherNumbers, resetsIn, seatWindows } from '../../seatWindows';
import type { UsageCap, UsageSeat, UsageView } from '../../usageApi';
import { memberState } from '../harnessCredentialState';
import Tooltip from '../Tooltip';
import Gauge from './Gauge';

const at = (value: string | number | Date): string => new Date(value).toLocaleString();
const fullTime = (value: Date): string =>
  value.toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
const plural = (n: number, singular: string): string => `${n} ${singular}${n === 1 ? '' : 's'}`;

/** "24 h", "7 d", "90 min": a rolling window in the largest whole unit. */
export function spanWords(minutes: number): string {
  if (minutes % (60 * 24) === 0) return `${minutes / (60 * 24)} d`;
  if (minutes % 60 === 0) return `${minutes / 60} h`;
  return `${minutes} min`;
}

function capFraction(cap: UsageCap): number | null {
  if (cap.used === null || cap.cap === null || cap.cap <= 0) return null;
  return cap.used / cap.cap;
}

const percentText = (fraction: number | null): string => (fraction === null ? '—' : `${Math.round(fraction * 100)} %`);

interface LimitCardProps {
  label: string;
  fraction: number | null;
  color: string;
  children: ReactNode;
}

/** One limit: a gauge with its percentage, and beside it what it counts. */
function LimitCard({ label, fraction, color, children }: LimitCardProps) {
  return (
    <div className="card db-limit">
      <Gauge fraction={fraction} value={percentText(fraction)} label={label} color={color} />
      <div className="db-limit-text">
        <span className="db-label">{label}</span>
        {children}
      </div>
    </div>
  );
}

interface CapCardProps {
  label: string;
  cap: UsageCap;
  format: (n: number) => string;
  windowText: string;
  color: string;
  /** Calls in the window the cap could not price: the gauge shows what the cap enforces, this says what it misses. */
  unpriced?: number | null;
}

/** An unreadable ledger reads "—", an unset cap "No cap"; never zero. */
function CapCard({ label, cap, format, windowText, color, unpriced }: CapCardProps) {
  const used = cap.used === null ? '—' : format(cap.used);
  return (
    <LimitCard label={label} fraction={capFraction(cap)} color={color}>
      <span className="db-limit-value">{cap.cap === null ? used : `${used} of ${format(cap.cap)}`}</span>
      <span className="prov-sub">{cap.cap === null ? 'No cap' : `cap ${format(cap.cap)}`}</span>
      {unpriced ? <span className="prov-sub db-state-warn">{unpriced} call(s) not priced, not counted</span> : null}
      <span className="prov-sub">{windowText} · API keys only</span>
    </LimitCard>
  );
}

/** The seat's state in words, coloured only when it needs a person or is resting; null when it is ready. */
function SeatState({ seat }: { seat: UsageSeat }) {
  const shown = memberState({
    authMode: 'SUBSCRIPTION', enabled: seat.enabled, identified: seat.identified,
    rateLimitedUntil: seat.restingUntil, rejectedAt: seat.rejectedAt,
  });
  if (shown.tone === 'chip ok') return null;
  const tone = shown.tone.includes('danger') ? 'db-state db-state-crit' : 'db-state db-state-warn';
  // The rule's own order: a refused seat is not "resting", whatever its rest says.
  const resting = !seat.rejectedAt && seat.restingUntil !== null && new Date(seat.restingUntil) > new Date();
  return <span className={tone}>{resting ? `Resting until ${at(seat.restingUntil as string)}` : shown.label}</span>;
}

function OtherValues({ seat }: { seat: UsageSeat }) {
  const others = otherNumbers(seat.usage);
  if (others.length === 0) return null;
  return (
    <span className="prov-sub">
      <Tooltip label={others.join(', ')}><span tabIndex={0}>{plural(others.length, 'other value')}</span></Tooltip>
    </span>
  );
}

/**
 * One card per reported window of a seat; a seat that reported nothing still gets one card that says so. A window shows
 * its reset as a countdown and as a time, and when the vendor reported it, so an old reading looks old. The countdown
 * re-renders each minute (presentation only; nothing is read again).
 */
function SeatCards({ seat }: { seat: UsageSeat }) {
  const windows = seatWindows(seat.usage);
  useClockTick(windows.length > 0);
  if (windows.length === 0) {
    return (
      <LimitCard label="Seat" fraction={null} color="var(--series-7)">
        <span className="db-limit-value" title={seat.harness}>{seat.label}</span>
        <span className="prov-sub">{seat.usage ? `reported ${at(seat.usage.observedAt)}` : 'No limits reported yet'}</span>
        <SeatState seat={seat} />
        <OtherValues seat={seat} />
      </LimitCard>
    );
  }
  return (
    <>
      {windows.map((w, i) => (
        <LimitCard key={w.name} label={`Seat · ${w.label}`} fraction={w.usedPercent / 100} color="var(--series-7)">
          <span className="db-limit-value" title={seat.harness}>{seat.label}</span>
          <span className="prov-sub">{w.resetsAt ? `resets ${resetsIn(w.resetsAt)}` : 'reset not reported'}</span>
          {w.resetsAt && <span className="prov-sub db-limit-wrap">at {fullTime(w.resetsAt)}</span>}
          {seat.usage && <span className="prov-sub">reported {at(seat.usage.observedAt)}</span>}
          <SeatState seat={seat} />
          {i === 0 && <OtherValues seat={seat} />}
        </LimitCard>
      ))}
    </>
  );
}

interface DashboardLimitsProps {
  usage: UsageView | undefined;
  error: string;
}

/**
 * The deployment's limits, whatever repository is picked: the two API-key caps over their rolling window, then every
 * signed-in seat's windows. Seats are not counted against the caps (operator decision 2026-12-02).
 */
export default function DashboardLimits({ usage, error }: DashboardLimitsProps) {
  if (error) return <div className="modal-msg modal-error" role="alert">{error}</div>;
  if (!usage) return <p className="prov-note" aria-busy="true">Loading limits…</p>;
  const windowText = `last ${spanWords(usage.caps.windowMinutes)}`;
  return (
    <section className="db-limits" aria-label="Limits">
      {usage.caps.ledgerReadable ? (
        <>
          <CapCard label="API calls" cap={usage.caps.calls} format={String} windowText={windowText} color="var(--series-1)" />
          <CapCard label="API spend" cap={usage.caps.spendMillicents} format={formatCost} windowText={windowText}
            color="var(--series-6)" unpriced={usage.spend.api.unknownCostCalls} />
        </>
      ) : (
        <div className="card db-limit"><p className="prov-note">The ledger could not be read</p></div>
      )}
      {usage.seats.map(seat => <SeatCards key={seat.id} seat={seat} />)}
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
