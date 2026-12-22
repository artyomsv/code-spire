import { useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import {
  clearHarnessCredentialRejection, deleteHarnessCredential, disableHarnessCredential, enableHarnessCredential,
} from '../../api';
import { checkProviderKey, failureText, invalidateProviderKeys, type KeyView } from './aiProvidersApi';

/** What an action says when the server answered. A check can answer and still be bad news. */
interface Outcome {
  text: string;
  bad?: boolean;
}

const done = (text: string): Outcome => ({ text });

/**
 * The actions of one provider's keys: one at a time, each with what happened as text.
 *
 * @param onPassed the vendor accepted this key, at the provider's current address
 */
export function useKeyActions(providerId: string, onPassed: (keyId: string) => void) {
  const client = useQueryClient();
  const [busy, setBusy] = useState(false);
  /** The key being checked: it waits for the vendor, so its button says so. */
  const [checking, setChecking] = useState<string | null>(null);
  const [outcome, setOutcome] = useState<Outcome | null>(null);

  async function run(action: () => Promise<Outcome>) {
    setBusy(true);
    setOutcome(null);
    try {
      setOutcome(await action());
      void invalidateProviderKeys(client, providerId);
    } catch (failure) {
      setOutcome({ text: failureText(failure), bad: true });
    } finally {
      setBusy(false);
      setChecking(null);
    }
  }

  function check(key: KeyView) {
    setChecking(key.id);
    return run(async () => {
      const answer = await checkProviderKey(providerId, key.id);
      if (!answer.ok) {
        // Also the answer when the vendor was never reached, so it does not count as a test of the key.
        return { text: `${key.label} did not pass the check: ${answer.detail ?? 'no reason was given'}`, bad: true };
      }
      onPassed(key.id);
      return done(`${key.label} passed the check.`);
    });
  }

  return {
    busy,
    checking,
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
