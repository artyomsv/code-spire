import { useState } from 'react';

/** Which providers got a new address on this visit, and which of their keys passed a check there. */
export interface AddressChanges {
  /** The keys that passed at the new address; null when the provider's address did not change. */
  passedAtNewAddress: (providerId: string) => readonly string[] | null;
  addressChanged: (providerId: string) => void;
  /** The key was tested at the provider's current address and works. */
  keyPassed: (providerId: string, keyId: string) => void;
}

/**
 * Remembers the address changes, so a card can name the keys nobody tested since. It keeps the keys that passed, not
 * the ones to test: the keys may not be read yet when the address is saved.
 */
export function useAddressChanges(): AddressChanges {
  const [passed, setPassed] = useState<Record<string, readonly string[]>>({});
  return {
    passedAtNewAddress: providerId => passed[providerId] ?? null,
    addressChanged: providerId => setPassed(previous => ({ ...previous, [providerId]: [] })),
    keyPassed: (providerId, keyId) => setPassed(previous => previous[providerId] === undefined
      ? previous
      : { ...previous, [providerId]: [...previous[providerId], keyId] }),
  };
}
