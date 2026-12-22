import { useState } from 'react';

/** Which providers got a new address on this visit, and which of their keys passed a check there. */
export interface AddressChanges {
  /** The keys that passed at the new address; null when the provider's address did not change. */
  passedAtNewAddress: (providerId: string) => readonly string[] | null;
  addressChanged: (providerId: string) => void;
  /**
   * The key was tested and works. Call the function of the render in which the test started: when the address changed
   * after that, the test says nothing about the new address and is dropped.
   */
  keyPassed: (providerId: string, keyId: string) => void;
}

interface AddressChange {
  /** Counts the changes of this provider's address, so a test can be matched to the address it asked. */
  revision: number;
  passed: readonly string[];
}

/**
 * Remembers the address changes, so a card can name the keys nobody tested since. It keeps the keys that passed, not
 * the ones to test: the keys may not be read yet when the address is saved.
 */
export function useAddressChanges(): AddressChanges {
  const [changes, setChanges] = useState<Record<string, AddressChange>>({});
  return {
    passedAtNewAddress: providerId => changes[providerId]?.passed ?? null,
    addressChanged: providerId => setChanges(previous => ({
      ...previous, [providerId]: { revision: (previous[providerId]?.revision ?? 0) + 1, passed: [] },
    })),
    keyPassed: (providerId, keyId) => setChanges(previous => {
      const latest = previous[providerId];
      // `changes` is the state of the render the test started in.
      if (latest === undefined || latest.revision !== changes[providerId]?.revision) return previous;
      return { ...previous, [providerId]: { ...latest, passed: [...latest.passed, keyId] } };
    }),
  };
}
