import { isResetPassed, resetsIn, seatWindows, type SeatWindow } from '../../seatWindows';
import type { UsageSeatReport } from '../../usageApi';
import SeatOtherValues from '../SeatOtherValues';
import Meter from './Meter';

function resetText(limit: SeatWindow): string {
  if (limit.resetsAt === null) return 'reset not reported';
  return isResetPassed(limit) ? 'reset passed' : `resets ${resetsIn(limit.resetsAt)}`;
}

/** One window. Past its reset the old percentage says nothing about the new window, so it is not shown. */
function SeatWindowUse({ limit }: { limit: SeatWindow }) {
  const used = isResetPassed(limit) ? null : `${Math.round(limit.usedPercent)} % used`;
  return (
    <div className="seat-window">
      <div className="seat-window-head"><span>{limit.label}</span><span>{used ?? '—'}</span></div>
      {used && <Meter label={limit.label} value={limit.usedPercent} max={100} text={used} />}
      <div className="prov-sub">{resetText(limit)}</div>
    </div>
  );
}

/**
 * What a seat's vendor last reported, and when: the numbers change only when a run calls the model.
 * `undefined` is a report that could not be read, and null a seat that has reported nothing.
 */
export default function SeatUsageCell({ report }: { report: UsageSeatReport | null | undefined }) {
  if (report === undefined) return <span>—</span>;
  if (report === null) return <span className="prov-sub">No limits reported yet</span>;
  const windows = seatWindows(report);
  return (
    <>
      {windows.length === 0
        ? <div className="prov-sub">No usage window reported</div>
        : <div className="seat-windows">{windows.map(limit => <SeatWindowUse key={limit.name} limit={limit} />)}</div>}
      <div className="prov-sub">As of {new Date(report.observedAt).toLocaleString()}</div>
      <SeatOtherValues report={report} />
    </>
  );
}
