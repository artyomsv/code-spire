import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { KeyRound } from 'lucide-react';
import { fetchHarnessCredentials, harnessCredentialsKey, type HarnessCredentialView } from '../../api';
import { useClockTick } from '../../hooks/useClockTick';
import { fetchUsage, usageKey, type UsageSeat } from '../../usageApi';
import ConfirmDialog from '../ConfirmDialog';
import HarnessSubscriptionSignIn from '../HarnessSubscriptionSignIn';
import SidePanel from '../SidePanel';
import { failureText } from './aiProvidersApi';
import SeatRow from './SeatRow';
import { useSeatActions, type SeatActions } from './useSeatActions';

/** The one harness a subscription can pay for, so the screen offers no choice. */
const SUBSCRIPTION_HARNESS = 'codex';

/** A failed read, with a retry. It never looks like an empty answer. */
function ReadError({ what, error, onRetry }: { what: string; error: unknown; onRetry: () => void }) {
  return (
    <p className="prov-error ai-line" role="alert">
      Could not load {what}: {failureText(error)}{' '}
      <button className="btn-ghost sm" type="button" aria-label={`Retry loading ${what}`} onClick={onRetry}>Retry</button>
    </p>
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

/** The subscription seats of the harnesses, each with what its vendor last reported, and the sign-in of a new one. */
export default function HarnessesTab() {
  const seatsRead = useQuery({ queryKey: harnessCredentialsKey, queryFn: () => fetchHarnessCredentials() });
  const usageRead = useQuery({ queryKey: usageKey, queryFn: () => fetchUsage() });
  const actions = useSeatActions();
  // The seat to sign in again, or 'new'; null while the panel is closed.
  const [signIn, setSignIn] = useState<'new' | HarnessCredentialView | null>(null);
  const [deleting, setDeleting] = useState<HarnessCredentialView | null>(null);
  // The pool's API keys are on their provider's card.
  const seats = seatsRead.data?.filter(member => member.authMode === 'SUBSCRIPTION');
  // A cached list is shown at once but may be out of date, so Delete waits for this visit's read.
  const current = seatsRead.isFetchedAfterMount && seatsRead.isSuccess;
  const { outcome } = actions;

  return (
    <section className="card" aria-label="Subscription seats">
      <div className="prov-head ai-card-head">
        <h2 className="prov-title"><KeyRound size={15} className="an-title-icon" aria-hidden="true" /> Subscription seats</h2>
        <div className="prov-actions">
          <button className="btn" type="button" disabled={actions.busy} onClick={() => setSignIn('new')}>Sign in a seat</button>
        </div>
      </div>
      <p className="prov-note">
        A signed-in Codex subscription pays for the reviews and builds that are set to pay with a subscription. They share
        it, within its own limits. A run on it costs nothing per token; its tokens are still counted. The usage is what
        Codex reported on the last run.
      </p>

      {outcome && (outcome.bad
        ? <p className="prov-error ai-line" role="alert">{outcome.text}</p>
        : <p className="prov-note" role="status">{outcome.text}</p>)}
      {seatsRead.error && <ReadError what="the seats" error={seatsRead.error} onRetry={() => void seatsRead.refetch()} />}
      {seats === undefined && !seatsRead.error && (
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
      {seats !== undefined && seats.length > 0 && (
        <>
          {usageRead.error && (
            <ReadError what="the usage" error={usageRead.error} onRetry={() => void usageRead.refetch()} />
          )}
          {usageRead.data === undefined && !usageRead.error && (
            <p className="prov-note" role="status" aria-busy="true">Loading the usage…</p>
          )}
          <SeatsTable seats={seats} usage={usageRead.data?.seats} current={current} actions={actions}
            onSignInAgain={setSignIn} onDelete={setDeleting} />
        </>
      )}

      {signIn && (
        <SidePanel title="Sign in with a Codex subscription" busy={false} onClose={() => setSignIn(null)}
          actions={<button className="btn-ghost" type="button" onClick={() => setSignIn(null)}>Close</button>}>
          {signIn !== 'new' && <p className="prov-note">{signInAgainNote(signIn)}</p>}
          <HarnessSubscriptionSignIn harness={SUBSCRIPTION_HARNESS} done={(label, seatId) => {
            setSignIn(null);
            void actions.signedIn(label, seatId, seats);
          }} />
        </SidePanel>
      )}
      {deleting && (
        // A refusal is said above the table, where every other action of a seat says what happened.
        <ConfirmDialog title={`Delete “${deleting.label}”?`} danger confirmLabel="Delete" busyLabel="Deleting…"
          message="This cannot be undone. Its stored sign-in is erased for good."
          onConfirm={() => actions.remove(deleting)} onClose={() => setDeleting(null)} />
      )}
    </section>
  );
}
