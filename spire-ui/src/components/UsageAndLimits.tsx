import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Gauge, RefreshCw } from 'lucide-react';
import { fetchUsage, usageKey, type UsageCap, type UsageSeat } from '../usageApi';
import { useMe } from '../hooks/useMe';
import { canAdminister } from '../auth';
import { invalidateLive } from '../liveCache';
import { formatCost } from '../money';
import { Stat } from './Analytics';
import { memberState } from './harnessCredentialState';
import Tooltip from './Tooltip';

const WINDOWS = ['primary', 'secondary'] as const;

const at = (value: string | number | Date | null): string => (value === null ? '—' : new Date(value).toLocaleString());
const plural = (n: number, singular: string): string => `${n} ${singular}${n === 1 ? '' : 's'}`;
const count = (value: number | null): string => (value === null ? '—' : String(value));

/** "N of M" where an unreadable use is a dash, never zero, and an unset cap says so. */
function ofCap(used: string, cap: UsageCap, capText: (n: number) => string): string {
  return cap.cap === null ? `${used}, No cap` : `${used} of ${capText(cap.cap)}`;
}

/** The names a window's three numbers use, so the rest can be listed raw. */
const windowKeys = (w: string): string[] =>
  [`x-codex-${w}-used-percent`, `x-codex-${w}-reset-after-seconds`, `x-codex-${w}-reset-at`];

/** One window's line, or null when the vendor did not report its percentage. */
function windowLine(w: string, numbers: Record<string, number>, observedAt: string): string | null {
  const used = numbers[`x-codex-${w}-used-percent`];
  if (used === undefined) return null;
  const after = numbers[`x-codex-${w}-reset-after-seconds`];
  const absolute = numbers[`x-codex-${w}-reset-at`];
  let reset: string | null = null;
  if (after !== undefined) reset = at(new Date(observedAt).getTime() + after * 1000);
  else if (absolute !== undefined) reset = at(absolute * 1000);
  return `${w}: ${used} % used${reset ? `, resets ${reset}` : ''}`;
}

function SeatUsage({ seat }: { seat: UsageSeat }) {
  if (!seat.usage) return <>—</>;
  const { numbers, observedAt } = seat.usage;
  const lines = WINDOWS.map(w => windowLine(w, numbers, observedAt)).filter((line): line is string => line !== null);
  // A window's numbers are shown only with its percentage; any other name is listed raw.
  const shown = new Set(WINDOWS.filter(w => windowLine(w, numbers, observedAt) !== null).flatMap(windowKeys));
  const others = Object.keys(numbers).filter(name => !shown.has(name));
  return (
    <div>
      {lines.map(line => <div key={line}>{line}</div>)}
      {others.length > 0 && (
        <Tooltip label={others.map(name => `${name}: ${numbers[name]}`).join(', ')}>
          <span tabIndex={0} className="prov-sub">{plural(others.length, 'other value')}</span>
        </Tooltip>
      )}
      <div className="prov-sub">reported {at(observedAt)}</div>
    </div>
  );
}

/**
 * Where the deployment stands against its limits: the API-key caps, what was spent in the window, and
 * what each signed-in seat's vendor last reported. Read once; Refresh reads again. No socket and no poll,
 * since the numbers move with calls, not with anything a screen could be told about.
 */
export default function UsageAndLimits() {
  const client = useQueryClient();
  const { me } = useMe();
  const read = useQuery({ queryKey: usageKey, queryFn: fetchUsage });
  const usage = read.data;
  const error = read.error ? String(read.error instanceof Error ? read.error.message : read.error) : '';

  return (
    <section className="content">
      <div className="card">
        <div className="prov-head">
          <h2 className="prov-title"><Gauge size={15} className="an-title-icon" /> Usage and limits</h2>
          <div className="prov-actions">
            {usage && <span className="prov-sub">As of {at(usage.asOf)}</span>}
            <button className="btn-ghost" type="button" disabled={read.isFetching}
              onClick={() => void invalidateLive(client, usageKey)}>
              <RefreshCw size={14} /> Refresh
            </button>
          </div>
        </div>
        {error && <div className="modal-msg modal-error" role="alert">{error}</div>}
        {!usage && !error && <p className="prov-note" aria-busy="true">Loading…</p>}
      </div>

      {usage && (
        <>
          <div className="card">
            <div className="prov-head">
              <h2 className="prov-title">Deployment caps (API keys only)</h2>
              {canAdminister(me) && <div className="prov-actions"><a href="#/settings/general">Change the caps</a></div>}
            </div>
            {usage.caps.ledgerReadable ? (
              <>
                <p className="prov-note">
                  Calls: {ofCap(count(usage.caps.calls.used), usage.caps.calls, String)}
                  {' '}in the last {plural(usage.caps.windowMinutes, 'minute')}
                </p>
                <p className="prov-note">
                  Spend: {ofCap(usage.caps.spendMillicents.used === null ? '—' : formatCost(usage.caps.spendMillicents.used),
                    usage.caps.spendMillicents, formatCost)}
                </p>
                {usage.caps.returnsNotBefore && (
                  <p className="prov-note">Capacity returns no earlier than {at(usage.caps.returnsNotBefore)}</p>
                )}
              </>
            ) : (
              <p className="prov-note">The ledger could not be read</p>
            )}
          </div>

          <div className="card">
            <div className="prov-head"><h2 className="prov-title">Spending in the window</h2></div>
            <div className="an-stats">
              <Stat value={usage.spend.api.millicents === null ? '—' : formatCost(usage.spend.api.millicents)}
                label={`API keys (${count(usage.spend.api.calls)} calls)`} />
              <Stat value={count(usage.spend.seats.calls)} label="Seats (not billed per call)" />
            </div>
            {usage.spend.api.unknownCostCalls !== null && usage.spend.api.unknownCostCalls > 0 && (
              <p className="prov-note">Calls with unknown cost: {usage.spend.api.unknownCostCalls}</p>
            )}
          </div>

          <div className="card">
            <div className="prov-head"><h2 className="prov-title">Seats</h2></div>
            {usage.seats.length === 0 ? (
              <div className="wh-empty">
                <div className="wh-empty-title">No seats signed in</div>
                <div className="wh-empty-text">
                  A signed-in subscription seat shows its reported limits here.{' '}
                  <a href="#/settings/harness-credentials">Sign in a seat</a>
                </div>
              </div>
            ) : (
              <div className="prov-scroll">
                <table className="prov-table">
                  <thead>
                    <tr><th>Seat</th><th>Harness</th><th>State</th><th>Last used</th><th>Usage</th></tr>
                  </thead>
                  <tbody>
                    {usage.seats.map(seat => {
                      const shown = memberState({
                        authMode: 'SUBSCRIPTION', enabled: seat.enabled, identified: seat.identified,
                        rateLimitedUntil: seat.restingUntil, rejectedAt: seat.rejectedAt,
                      });
                      // The rule's own order: a refused seat is not "resting", whatever its rest says.
                      const resting = !seat.rejectedAt && seat.restingUntil !== null && new Date(seat.restingUntil) > new Date();
                      return (
                        <tr key={seat.id}>
                          <td className="prov-name">{seat.label}</td>
                          <td>{seat.harness}</td>
                          <td><span className={shown.tone}>{resting ? `Resting until ${at(seat.restingUntil)}` : shown.label}</span></td>
                          <td className="nowrap">{seat.lastUsedAt ? at(seat.lastUsedAt) : '—'}</td>
                          <td><SeatUsage seat={seat} /></td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        </>
      )}
    </section>
  );
}
