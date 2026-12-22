import { useQueryClient } from '@tanstack/react-query';
import {
  clearHarnessCredentialRejection, disableHarnessCredential, enableHarnessCredential,
} from '../../api';
import { checkProviderKey, failureText, invalidateProviderKeys, type KeyView } from './aiProvidersApi';
import { deletePoolMember } from './poolMemberActions';
import { done, useActionRunner, type Outcome } from './useActionRunner';

/** Asks the vendor about one key, and calls `onPassed` only when it answered yes. */
async function checkKey(providerId: string, key: KeyView, onPassed: (keyId: string) => void): Promise<Outcome> {
  const answer = await checkProviderKey(providerId, key.id);
  if (!answer.ok) {
    // Also the answer when the vendor was never reached, so it does not count as a test of the key.
    return { text: `${key.label} did not pass the check: ${answer.detail ?? 'no reason was given'}`, bad: true };
  }
  onPassed(key.id);
  return done(`${key.label} passed the check.`);
}

/**
 * The actions of one provider's keys: one at a time, each with what happened as text.
 *
 * @param onPassed the vendor accepted this key. A check calls the one it started with, which knows the address it asked
 */
export function useKeyActions(providerId: string, onPassed: (keyId: string) => void) {
  const client = useQueryClient();
  const { busy, waitingFor, outcome, run } = useActionRunner(() => invalidateProviderKeys(client, providerId), failureText);

  return {
    busy,
    /** The key being checked: it waits for the vendor, so its button says so. */
    checking: waitingFor,
    outcome,
    check: (key: KeyView) => run(() => checkKey(providerId, key, onPassed), key.id),
    switchOff: (key: KeyView) => run(async () => {
      await disableHarnessCredential(key.id);
      return done(`${key.label} is switched off.`);
    }),
    switchOn: (key: KeyView) => run(async () => {
      await enableHarnessCredential(key.id);
      return done(`${key.label} is switched on.`);
    }),
    clearRejection: (key: KeyView) => run(async () => {
      await clearHarnessCredentialRejection(key.id);
      return done(`${key.label} may be used again. Replace the key first if the vendor revoked it.`);
    }),
    remove: (key: KeyView) => run(() => deletePoolMember(key)),
  };
}

export type KeyActions = ReturnType<typeof useKeyActions>;
