import { useState } from 'react';
import { useQuery, type UseQueryResult } from '@tanstack/react-query';
import { KeyRound } from 'lucide-react';
import { fetchHarnessCredentials, harnessCredentialsKey, type HarnessCredentialView } from '../../api';
import { useClockTick } from '../../hooks/useClockTick';
import { fetchUsage, usageKey, type UsageSeat, type UsageView } from '../../usageApi';
import HarnessSubscriptionSignIn from '../HarnessSubscriptionSignIn';
import SidePanel from '../SidePanel';
import ActionOutcome from './ActionOutcome';
import DeleteSecretDialog from './DeleteSecretDialog';
import ReadError from './ReadError';
import SeatRow from './SeatRow';
import { useSeatActions, type SeatActions } from './useSeatActions';

/** The one harness a subscription can pay for, so the screen offers no choice. */
const SUBSCRIPTION_HARNESS = 'codex';

function useSeatReads() {
  const seatsRead = useQuery({ queryKey: harnessCredentialsKey, queryFn: () => fetchHarnessCredentials() });
  const usageRead = useQuery({ queryKey: usageKey, queryFn: () => fetchUsage() });
  return {
    seatsRead,
    usageRead,
    // The pool's API keys are on their provider's card.
    seats: seatsRead.data?.filter(member => member.authMode === 'SUBSCRIPTION'),
    // A cached list is shown at once but may be out of date, so Delete waits for this visit's read.
    current: seatsRead.isFetchedAfterMount && seatsRead.isSuccess,
  };
}

function SeatsHead({ busy, onSignIn }: { busy: boolean; onSignIn: () => void }) {
  return (
    <>
      <div className="prov-head ai-card-head">
        <h2 className="prov-title"><KeyRound size={15} className="an-title-icon" aria-hidden="true" /> Subscription seats</h2>
        <div className="prov-actions">
          <button className="btn" type="button" disabled={busy} onClick={onSignIn}>Sign in a seat</button>
        </div>
      </div>
      <p className="prov-note">
        A signed-in Codex subscription pays for the reviews and builds that are set to pay with a subscription. They share
        it, within its own limits. A run on it costs nothing per token; its tokens are still counted. The usage is what
        Codex reported on the last run.
      </p>
    </>
  );
}

interface SeatsStatusProps {
  read: UseQueryResult<HarnessCredentialView[]>;
  seats: HarnessCredentialView[] | undefined;
}

/** What there is to say about the list itself: it failed, is not read yet, or has no seat. */
function SeatsStatus({ read, seats }: SeatsStatusProps) {
  return (
    <>
      {read.error && <ReadError what="the seats" error={read.error} onRetry={() => void read.refetch()} />}
      {seats === undefined && !read.error && (
        <p className="prov-note" role="status" aria-busy="true">Loading the seats…</p>
      )}
      {seats?.length === 0 && (
        <div className="wh-empty" role="status">
          <div className="wh-empty-icon"><KeyRound size={20} aria-hidden="true" /></div>
          <p className="an-empty-title">No seat yet</p>
          <p className="prov-note">
            Reviews and builds that are set to pay with a subscription are refused until you sign one in, or set them to pay
            with an API key.
          </p>
        </div>
      )}
    </>
  );
}

function UsageStatus({ read }: { read: UseQueryResult<UsageView> }) {
  return (
    <>
      {read.error && <ReadError what="the usage" error={read.error} onRetry={() => void read.refetch()} />}
      {read.data === undefined && !read.error && (
        <p className="prov-note" role="status" aria-busy="true">Loading the usage…</p>
      )}
    </>
  );
}

interface SeatsTableProps {
  seats: HarnessCredentialView[];
  /** Undefined until the usage was read; the seats and their actions do not wait for it. */
  usage: UsageSeat[] | undefined;
  current: boolean;
  actions: SeatActions;
  onSignInAgain: (seat: HarnessCredentialView) => void;
  onDelete: (seat: HarnessCredentialView) => void;
}

function SeatsTable({ seats, usage, current, actions, onSignInAgain, onDelete }: SeatsTableProps) {
  // A rest ends and a window resets by the clock, with no new read to say so.
  useClockTick(true);
  return (
    <div className="prov-scroll">
      <table className="prov-table ai-keys">
        <thead>
          <tr>
            <th scope="col">Seat</th>
            <th scope="col">Harness</th>
            <th scope="col">State</th>
            <th scope="col">Reported usage</th>
            <th scope="col">Last used</th>
            <th scope="col" className="cell-r">Actions</th>
          </tr>
        </thead>
        <tbody>
          {seats.map(seat => (
            <SeatRow key={seat.id} seat={seat} report={usage?.find(reported => reported.id === seat.id)?.usage}
              current={current} actions={actions} onSignInAgain={onSignInAgain} onDelete={onDelete} />
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** What to expect from a second sign-in: the account decides which seat it reaches, not the name typed below it. */
function signInAgainNote(seat: HarnessCredentialView): string {
  return seat.identified === false
    ? `The account of ${seat.label} is unknown, so this sign-in is saved as a new seat. Switch ${seat.label} off after it.`
    : `Sign in to the account of ${seat.label} to renew that seat. It keeps its name, so type any name that is not in use.`;
}

interface SignInPanelProps {
  /** The seat to sign in again, or 'new'. */
  target: 'new' | HarnessCredentialView;
  onSignedIn: (label: string, seatId: string | null) => void;
  onClose: () => void;
}

function SignInPanel({ target, onSignedIn, onClose }: SignInPanelProps) {
  return (
    <SidePanel title="Sign in with a Codex subscription" busy={false} onClose={onClose}
      actions={<button className="btn-ghost" type="button" onClick={onClose}>Close</button>}>
      {target !== 'new' && <p className="prov-note">{signInAgainNote(target)}</p>}
      <HarnessSubscriptionSignIn harness={SUBSCRIPTION_HARNESS} done={(label, seatId) => {
        onClose();
        onSignedIn(label, seatId);
      }} />
    </SidePanel>
  );
}

/** The subscription seats of the harnesses, each with what its vendor last reported, and the sign-in of a new one. */
export default function HarnessesTab() {
  const { seatsRead, usageRead, seats, current } = useSeatReads();
  const actions = useSeatActions();
  // The seat to sign in again, or 'new'; null while the panel is closed.
  const [signIn, setSignIn] = useState<'new' | HarnessCredentialView | null>(null);
  const [deleting, setDeleting] = useState<HarnessCredentialView | null>(null);
  return (
    <section className="card" aria-label="Subscription seats">
      <SeatsHead busy={actions.busy} onSignIn={() => setSignIn('new')} />
      <ActionOutcome outcome={actions.outcome} />
      <SeatsStatus read={seatsRead} seats={seats} />
      {seats !== undefined && seats.length > 0 && (
        <>
          <UsageStatus read={usageRead} />
          <SeatsTable seats={seats} usage={usageRead.data?.seats} current={current} actions={actions}
            onSignInAgain={setSignIn} onDelete={setDeleting} />
        </>
      )}
      {signIn && (
        <SignInPanel target={signIn} onSignedIn={(label, seatId) => void actions.signedIn(label, seatId, seats)}
          onClose={() => setSignIn(null)} />
      )}
      {deleting && (
        <DeleteSecretDialog label={deleting.label} warning="Its stored sign-in is erased for good."
          onDelete={() => actions.remove(deleting)} onClose={() => setDeleting(null)} />
      )}
    </section>
  );
}
