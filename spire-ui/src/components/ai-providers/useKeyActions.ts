import { useQueryClient } from '@tanstack/react-query';
import {
  clearHarnessCredentialRejection, deleteHarnessCredential, disableHarnessCredential, enableHarnessCredential,
} from '../../api';
import { checkProviderKey, failureText, invalidateProviderKeys, type KeyView } from './aiProvidersApi';
import { done, useActionRunner } from './useActionRunner';

/**
 * The actions of one provider's keys: one at a time, each with what happened as text.
 *
 * @param onPassed the vendor accepted this key. A check calls the one it started with, which knows the address it asked
 */
export function useKeyActions(providerId: string, onPassed: (keyId: string) => void) {
  const client = useQueryClient();
  const { busy, waitingFor, outcome, run } = useActionRunner(() => invalidateProviderKeys(client, providerId), failureText);

  function check(key: KeyView) {
    return run(async () => {
      const answer = await checkProviderKey(providerId, key.id);
      if (!answer.ok) {
        // Also the answer when the vendor was never reached, so it does not count as a test of the key.
        return { text: `${key.label} did not pass the check: ${answer.detail ?? 'no reason was given'}`, bad: true };
      }
      onPassed(key.id);
      return done(`${key.label} passed the check.`);
    }, key.id);
  }

  return {
    busy,
    /** The key being checked: it waits for the vendor, so its button says so. */
    checking: waitingFor,
    outcome,
    check,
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
    remove: (key: KeyView) => run(async () => (await deleteHarnessCredential(key.id)) === 'ERASED'
      ? done(`${key.label} is deleted. Runs that used it still show its name; its secret is erased.`)
      : done(`${key.label} is deleted.`)),
  };
}

export type KeyActions = ReturnType<typeof useKeyActions>;
