import { useQueryClient } from '@tanstack/react-query';
import {
  clearHarnessCredentialRejection, disableHarnessCredential, enableHarnessCredential, type LlmProviderView,
} from '../../api';
import { checkProviderKey, failureText, invalidateProviderKeys, type KeyView } from './aiProvidersApi';
import { deletePoolMember } from './poolMemberActions';
import { done, useActionRunner, type Outcome } from './useActionRunner';

/** The provider as its card shows it. */
export type ShownProvider = Pick<LlmProviderView, 'id' | 'baseUrl'>;

/** Asks the vendor about one key as its row shows it, at the address on the card. */
async function checkKey(provider: ShownProvider, key: KeyView): Promise<Outcome> {
  const answer = await checkProviderKey(provider.id, key, provider.baseUrl);
  if (!answer.ok) {
    return { text: `${key.label} did not pass the check: ${answer.detail ?? 'no reason was given'}`, bad: true };
  }
  return done(`${key.label} passed the check.`);
}

/** The actions of one provider's keys: one at a time, each with what happened as text. */
export function useKeyActions(provider: ShownProvider) {
  const client = useQueryClient();
  const { busy, waitingFor, outcome, run } = useActionRunner(() => invalidateProviderKeys(client, provider.id), failureText);

  return {
    busy,
    /** The key being checked: it waits for the vendor, so its button says so. */
    checking: waitingFor,
    outcome,
    check: (key: KeyView) => run(() => checkKey(provider, key), key.id),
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
