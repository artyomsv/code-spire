import { otherNumbers } from '../seatWindows';
import type { UsageSeatReport } from '../usageApi';
import Tooltip from './Tooltip';

/** The reported numbers that no shown window explains (credits among them), raw in a tooltip; nothing without any. */
export default function SeatOtherValues({ report }: { report: UsageSeatReport | null }) {
  const others = otherNumbers(report);
  if (others.length === 0) return null;
  return (
    <span className="prov-sub">
      <Tooltip label={others.join(', ')}>
        <span tabIndex={0}>{others.length === 1 ? '1 other value' : `${others.length} other values`}</span>
      </Tooltip>
    </span>
  );
}
