import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as liveCache from '../../liveCache';
import { llmProvider } from '../../test/llmSettingsFixtures';
import { keyBudget, providerKey } from '../../test/providerKeyFixtures';
import { renderWithQuery } from '../../test/queryWrapper';
import { usageKey } from '../../usageApi';
import * as keysApi from './aiProvidersApi';
import type { KeyView } from './aiProvidersApi';
import ProviderKeysTable from './ProviderKeysTable';

const PASSED = '1970-01-01T00:00:00Z';
const COMING = '2099-01-01T00:00:00Z';

const onEdit = vi.fn();

function show(keys: KeyView[], over: { providerOn?: boolean; current?: boolean } = {}) {
  return renderWithQuery(<ProviderKeysTable provider={llmProvider({ enabled: over.providerOn ?? true })} keys={keys}
    current={over.current ?? true} onEdit={onEdit} />);
}

const row = (label: string) => screen.getByRole('rowheader', { name: label }).closest('tr') as HTMLElement;
const button = (name: string) => screen.getByRole('button', { name });

beforeEach(() => {
  onEdit.mockReset();
});

describe('ProviderKeysTable — states', () => {
  it.each<[string, Partial<KeyView>, string | RegExp]>([
    ['a usable key', {}, 'Available'],
    ['a key at its budget', { budget: keyBudget({ spentMillicents: 3000, reached: true }) }, 'Budget reached'],
    ['a refused key', { rejectedAt: PASSED }, 'Rejected'],
    ['a key switched off', { enabled: false }, 'Switched off'],
    ['a key whose rest is over', { rateLimitedUntil: PASSED }, 'Available'],
    // A rest is said before a budget: it ends first, and the budget line still shows the amount.
    ['a resting key at its budget', { rateLimitedUntil: COMING, budget: keyBudget({ reached: true }) }, /^Resting until /],
    // Rejected needs a person, so it is said before a budget that resets on its own.
    ['a refused key at its budget', { rejectedAt: PASSED, budget: keyBudget({ reached: true }) }, 'Rejected'],
    // A key that is off pays for nothing whatever its budget says.
    ['a key switched off at its budget', { enabled: false, budget: keyBudget({ reached: true }) }, 'Switched off'],
    ['a key that waits at a new address', { waitsForCheck: true }, 'Address changed'],
    // Both need a person. The refused one must be replaced, and a check alone may not help it.
    ['a refused key that waits too', { waitsForCheck: true, rejectedAt: PASSED }, 'Rejected'],
    // The others end alone, and a check is still needed after them.
    ['a resting key that waits too', { waitsForCheck: true, rateLimitedUntil: COMING }, 'Address changed'],
    ['a key at its budget that waits too', { waitsForCheck: true, budget: keyBudget({ reached: true }) }, 'Address changed'],
    ['a key switched off that waits too', { waitsForCheck: true, enabled: false }, 'Switched off'],
    ['a key whose budget has reset since the read', { budget: keyBudget({ reached: true, resetsAt: PASSED }) }, 'Available'],
  ])('names the state of %s', (_what, over, label) => {
    show([providerKey(over)]);
    expect(within(row('TEST-key')).getByText(label)).toBeInTheDocument();
  });

  it('says what to press for a key that waits, and only for that one', () => {
    show([providerKey({ waitsForCheck: true }), providerKey({ id: 'TEST-key-2', label: 'TEST-second' })]);
    expect(within(row('TEST-key')).getByText("The provider's address changed. Press Check to use this key there."))
      .toBeInTheDocument();
    expect(within(row('TEST-second')).queryByText(/address changed/)).toBeNull();
  });

  it('says until when a resting key rests', () => {
    show([providerKey({ rateLimitedUntil: COMING })]);
    expect(within(row('TEST-key')).getByText(`Resting until ${new Date(COMING).toLocaleString()}`)).toBeInTheDocument();
  });

  it('says that a usable key pays for nothing while its provider is off', () => {
    show([providerKey()], { providerOn: false });
    expect(within(row('TEST-key')).getByText('Provider is off')).toBeInTheDocument();
    expect(within(row('TEST-key')).queryByText('Available')).toBeNull();
  });

  it('shows the reset date of a key at its budget', () => {
    show([providerKey({ budget: keyBudget({ spentMillicents: 3000, reached: true }) })]);
    expect(within(row('TEST-key')).getByText('Budget reached')).toBeInTheDocument();
    expect(within(row('TEST-key')).getByText(/^Resets .*2099 UTC$/)).toBeInTheDocument();
  });

  it('names the amount for what it counts and gives every column a header', () => {
    show([providerKey()]);
    expect(screen.getAllByRole('columnheader').map(header => header.textContent))
      .toEqual(['Key', 'State', 'Spent by this app', 'Last used', 'Actions']);
  });

  it('says so when the provider has no key', () => {
    show([]);
    expect(screen.getByText(/^No key yet\./)).toBeInTheDocument();
    expect(screen.queryByRole('table')).toBeNull();
  });
});

describe('ProviderKeysTable — actions', () => {
  it('opens the key it was asked to edit', () => {
    const second = providerKey({ id: 'TEST-key-2', label: 'TEST-second' });
    show([providerKey(), second]);
    fireEvent.click(button('Edit TEST-second'));
    expect(onEdit).toHaveBeenCalledWith(second);
  });

  it('keeps Edit and Delete disabled until this visit\'s read answered', () => {
    show([providerKey({ enabled: false })], { current: false });
    expect(button('Edit TEST-key')).toBeDisabled();
    expect(button('Delete TEST-key')).toBeDisabled();
    expect(button('Switch on TEST-key')).toBeEnabled();
  });

  it('checks a rejected key with the secret of its row at the address on the card, and says it passed', async () => {
    const check = vi.spyOn(keysApi, 'checkProviderKey').mockResolvedValue({ ok: true, detail: null });
    const shown = providerKey({ rejectedAt: PASSED, secretVersion: 4 });
    show([shown]);
    fireEvent.click(button('Check TEST-key'));

    expect(await screen.findByRole('status')).toHaveTextContent('TEST-key passed the check.');
    expect(check).toHaveBeenCalledWith('TEST-provider-1', shown, llmProvider().baseUrl);
  });

  it('shows why a check failed as an error', async () => {
    vi.spyOn(keysApi, 'checkProviderKey').mockResolvedValue({ ok: false, detail: 'TEST-refused by the vendor' });
    show([providerKey()]);
    fireEvent.click(button('Check TEST-key'));
    expect(await screen.findByRole('alert')).toHaveTextContent('TEST-key did not pass the check: TEST-refused by the vendor');
  });

  it('shows why a check request failed', async () => {
    vi.spyOn(keysApi, 'checkProviderKey').mockRejectedValue(new Error('TEST-server down'));
    show([providerKey()]);
    fireEvent.click(button('Check TEST-key'));
    expect(await screen.findByRole('alert')).toHaveTextContent('TEST-server down');
  });

  it('says that a check is running and locks the other actions', async () => {
    let answer: (value: keysApi.KeyCheck) => void = () => {};
    vi.spyOn(keysApi, 'checkProviderKey').mockReturnValue(new Promise(resolve => { answer = resolve; }));
    show([providerKey()]);
    fireEvent.click(button('Check TEST-key'));

    expect(await screen.findByRole('button', { name: 'Checking… TEST-key' })).toBeDisabled();
    expect(button('Switch off TEST-key')).toBeDisabled();
    answer({ ok: true, detail: null });
    expect(await screen.findByRole('button', { name: 'Check TEST-key' })).toBeEnabled();
  });

  it('offers to clear a rejection on a rejected key only', async () => {
    const clear = vi.spyOn(api, 'clearHarnessCredentialRejection').mockResolvedValue(undefined);
    show([providerKey(), providerKey({ id: 'TEST-key-2', label: 'TEST-refused', rejectedAt: PASSED })]);

    expect(screen.queryByRole('button', { name: 'Clear rejection of TEST-key' })).toBeNull();
    fireEvent.click(button('Clear rejection of TEST-refused'));
    await waitFor(() => expect(clear).toHaveBeenCalledWith('TEST-key-2'));
    expect(await screen.findByRole('status')).toHaveTextContent('TEST-refused may be used again.');
  });

  it('switches a key off, and one that is off back on', async () => {
    const off = vi.spyOn(api, 'disableHarnessCredential').mockResolvedValue(undefined);
    const on = vi.spyOn(api, 'enableHarnessCredential').mockResolvedValue(undefined);
    show([providerKey(), providerKey({ id: 'TEST-key-2', label: 'TEST-off', enabled: false })]);

    fireEvent.click(button('Switch off TEST-key'));
    expect(await screen.findByText('TEST-key is switched off.')).toBeInTheDocument();
    expect(off).toHaveBeenCalledWith('TEST-key-1');
    fireEvent.click(button('Switch on TEST-off'));
    expect(await screen.findByText('TEST-off is switched on.')).toBeInTheDocument();
    expect(on).toHaveBeenCalledWith('TEST-key-2');
  });

  it('re-reads the keys, the pool, the providers and the usage after an action', async () => {
    const invalidate = vi.spyOn(liveCache, 'invalidateLive').mockResolvedValue(undefined);
    vi.spyOn(api, 'disableHarnessCredential').mockResolvedValue(undefined);
    show([providerKey()]);
    fireEvent.click(button('Switch off TEST-key'));

    await waitFor(() => expect(invalidate.mock.calls.map(([, key]) => key)).toEqual(expect.arrayContaining([
      keysApi.providerKeysKey('TEST-provider-1'), api.harnessCredentialsKey, api.llmProvidersKey, usageKey,
    ])));
  });

  it('deletes a switched-off key only after the operator confirms, and never one still on', async () => {
    const remove = vi.spyOn(api, 'deleteHarnessCredential').mockResolvedValue('ERASED');
    show([providerKey(), providerKey({ id: 'TEST-key-2', label: 'TEST-off', enabled: false })]);

    expect(screen.queryByRole('button', { name: 'Delete TEST-key' })).toBeNull();
    fireEvent.click(button('Delete TEST-off'));
    const dialog = screen.getByRole('dialog');
    expect(dialog).toHaveTextContent('Delete “TEST-off”?');
    expect(dialog).toHaveTextContent('Its stored key is erased for good.');
    expect(remove).not.toHaveBeenCalled();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Delete' }));

    await waitFor(() => expect(remove).toHaveBeenCalledWith('TEST-key-2'));
    expect(await screen.findByRole('status'))
      .toHaveTextContent('TEST-off is deleted. Runs that used it still show its name; its secret is erased.');
  });

  it('asks about one key at a time, so an earlier question cannot delete its key', async () => {
    const remove = vi.spyOn(api, 'deleteHarnessCredential').mockResolvedValue('ERASED');
    show([providerKey({ enabled: false }), providerKey({ id: 'TEST-key-2', label: 'TEST-off', enabled: false })]);
    fireEvent.click(button('Delete TEST-key'));
    fireEvent.click(button('Delete TEST-off'));

    // getByRole fails when a second question is still open.
    const dialog = screen.getByRole('dialog');
    expect(dialog).toHaveTextContent('Delete “TEST-off”?');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Delete' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(remove.mock.calls).toEqual([['TEST-key-2']]);
  });

  it('keeps the key when the operator changes their mind', () => {
    const remove = vi.spyOn(api, 'deleteHarnessCredential').mockResolvedValue('DELETED');
    show([providerKey({ enabled: false })]);
    fireEvent.click(button('Delete TEST-key'));
    fireEvent.click(button('Cancel'));
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(button('Delete TEST-key')).toBeInTheDocument();
    expect(remove).not.toHaveBeenCalled();
  });

  it('says a refused delete in words', async () => {
    vi.spyOn(api, 'deleteHarnessCredential').mockRejectedValue(new Error('harness_credential_still_on'));
    show([providerKey({ enabled: false })]);
    fireEvent.click(button('Delete TEST-key'));
    fireEvent.click(button('Delete'));
    expect(await screen.findByRole('alert')).toHaveTextContent('Switch the key off before you delete it.');
  });
});
