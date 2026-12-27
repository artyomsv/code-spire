import type { HarnessCredentialView } from '../../api';
import type { UsageSeatReport } from '../../usageApi';
import { memberState, type MemberState } from '../harnessCredentialState';
import { harnessLabel } from '../harnessLabels';
import SeatUsageCell from './SeatUsageCell';
import type { SeatActions } from './useSeatActions';

const when = (value: string | null) => (value ? new Date(value).toLocaleString() : '—');

interface SeatRowProps {
  seat: HarnessCredentialView;
  /** Null when the seat reported nothing; undefined when its usage could not be read. */
  report: UsageSeatReport | null | undefined;
  /** This visit's read of the seats answered, so the seat may be deleted. */
  current: boolean;
  actions: SeatActions;
  onSignInAgain: (seat: HarnessCredentialView) => void;
  onDelete: (seat: HarnessCredentialView) => void;
}

/** What a switched-off seat offers instead of "Switch off". */
function OffSeatActions({ seat, current, actions, onDelete }: Omit<SeatRowProps, 'report' | 'onSignInAgain'>) {
  const { label } = seat;
  return (
    <>
      <button className="btn-ghost sm" type="button" disabled={actions.busy} aria-label={`Switch on ${label}`}
        onClick={() => void actions.switchOn(seat)}>Switch on</button>
      <button className="btn-ghost sm danger" type="button" disabled={actions.busy || !current}
        aria-label={`Delete ${label}`} onClick={() => onDelete(seat)}>Delete</button>
    </>
  );
}

type SeatButtonsProps = Omit<SeatRowProps, 'report'> & { state: MemberState };

function SeatButtons({ seat, state, current, actions, onSignInAgain, onDelete }: SeatButtonsProps) {
  const { label } = seat;
  const { busy } = actions;
  return (
    <div className="prov-actions">
      {/* A sign-in renews a seat only while the seat is on; for one that is off the server would add a second seat. */}
      {seat.enabled && (
        <button className="btn-ghost sm" type="button" disabled={busy} aria-label={`Sign in again: ${label}`}
          onClick={() => onSignInAgain(seat)}>Sign in again</button>
      )}
      {seat.rejectedAt && (
        <button className="btn-ghost sm" type="button" disabled={busy} aria-label={`Try again: ${label}`}
          onClick={() => void actions.tryAgain(seat)}>Try again</button>
      )}
      {state.until && (
        <button className="btn-ghost sm" type="button" disabled={busy} aria-label={`Rest longer: ${label}`}
          onClick={() => void actions.restLonger(seat)}>Rest longer</button>
      )}
      {seat.enabled ? (
        <button className="btn-ghost sm" type="button" disabled={busy} aria-label={`Switch off ${label}`}
          onClick={() => void actions.switchOff(seat)}>Switch off</button>
      ) : (
        <OffSeatActions seat={seat} current={current} actions={actions} onDelete={onDelete} />
      )}
    </div>
  );
}

/** One seat: its state, what its vendor last reported, and only the actions its state allows. */
export default function SeatRow({ seat, report, ...rest }: SeatRowProps) {
  const state = memberState(seat);
  return (
    <tr>
      <th scope="row">{seat.label}</th>
      <td>{harnessLabel(seat.type)}</td>
      <td>
        <span className={state.tone}>{state.until ? `${state.label} until ${when(state.until)}` : state.label}</span>
        {seat.rejectedAt && <div className="prov-sub">since {when(seat.rejectedAt)}</div>}
        {seat.rejectedAt && !seat.enabled && <div className="prov-sub">Switch it on first</div>}
      </td>
      <td><SeatUsageCell report={report} /></td>
      <td className="nowrap">{when(seat.lastUsedAt)}</td>
      <td className="cell-r"><SeatButtons seat={seat} state={state} {...rest} /></td>
    </tr>
  );
}
