import { useQueryClient, type QueryClient } from '@tanstack/react-query';
import {
  clearHarnessCredentialRejection, disableHarnessCredential, enableHarnessCredential,
  harnessCredentialsKey, restHarnessCredential, type HarnessCredentialView,
} from '../../api';
import { invalidateLive } from '../../liveCache';
import { usageKey } from '../../usageApi';
import { failureText } from './aiProvidersApi';
import { deletePoolMember } from './poolMemberActions';
import { done, useActionRunner } from './useActionRunner';

/** A seat's refusals as sentences; the shared ones speak of keys. */
function seatFailureText(failure: unknown): string {
  const text = failureText(failure);
  const reason = failure instanceof Error ? failure.message : text;
  if (reason.includes('subscription_account_taken')) {
    return 'Another seat is already signed in to this account. Switch that one off first.';
  }
  if (reason.includes('harness_credential_still_on')) return 'Switch the seat off before you delete it.';
  return text;
}

/**
 * Names the seat a sign-in reached. `before` is the list from before it; without one, old and new look the same. Only a
 * new seat is said to be usable now: a renewed one may still rest until the vendor's reset.
 */
function signedInText(label: string, seatId: string | null, before: HarnessCredentialView[] | undefined): string {
  if (before === undefined || seatId === null) return 'The sign-in is saved.';
  const renewed = before.find(seat => seat.id === seatId);
  return renewed
    ? `${renewed.label} is renewed.`
    : `Saved ${label}. Reviews and builds set to pay with a subscription can use it now.`;
}

/** Re-reads what a change of one seat can move: the pool and the usage. */
async function invalidateSeats(client: QueryClient): Promise<void> {
  await Promise.all([invalidateLive(client, harnessCredentialsKey), invalidateLive(client, usageKey)]);
}

/** The actions of the seats: one at a time, each with what happened as text. */
export function useSeatActions() {
  const client = useQueryClient();
  const { busy, outcome, run } = useActionRunner(() => invalidateSeats(client), seatFailureText);

  return {
    busy,
    outcome,
    /** A finished sign-in. It renewed the seat its account already had, or added one under the typed name. */
    signedIn: (label: string, seatId: string | null, before: HarnessCredentialView[] | undefined) =>
      run(async () => done(signedInText(label, seatId, before))),
    switchOff: (seat: HarnessCredentialView) => run(async () => {
      await disableHarnessCredential(seat.id);
      return done(`${seat.label} is switched off.`);
    }),
    switchOn: (seat: HarnessCredentialView) => run(async () => {
      await enableHarnessCredential(seat.id);
      return done(`${seat.label} is back in the pool.`);
    }),
    tryAgain: (seat: HarnessCredentialView) => run(async () => {
      await clearHarnessCredentialRejection(seat.id);
      return done(`${seat.label} may be tried again. Sign in again if the vendor revoked it.`);
    }),
    restLonger: (seat: HarnessCredentialView) => run(async () => {
      await restHarnessCredential(seat.id);
      return done(`${seat.label} is resting.`);
    }),
    remove: (seat: HarnessCredentialView) => run(() => deletePoolMember(seat)),
  };
}

export type SeatActions = ReturnType<typeof useSeatActions>;
