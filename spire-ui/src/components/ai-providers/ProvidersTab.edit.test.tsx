import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { QueryClientProvider } from '@tanstack/react-query';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as api from '../../api';
import { createQueryClient } from '../../queryClient';
import { llmProvider as provider } from '../../test/llmSettingsFixtures';
import { keyBudget, providerKey } from '../../test/providerKeyFixtures';
import { enabledButton, renderTab, stubProvidersTabReads } from '../../test/providersTab';
import * as keysApi from './aiProvidersApi';

beforeEach(stubProvidersTabReads);

describe('ProvidersTab — an address change', () => {
  async function saveAddress(baseUrl: string) {
    renderTab();
    await changeAddress(baseUrl);
  }

  /** Saves the provider with this address and waits for the panel to close. */
  async function changeAddress(baseUrl: string) {
    vi.spyOn(api, 'updateLlmProvider').mockResolvedValue(provider({ baseUrl }));
    fireEvent.click(await enabledButton('Edit provider TEST-provider'));
    const form = await screen.findByRole('dialog', { name: 'Edit LLM provider' });
    fireEvent.change(within(form).getByLabelText('Base URL'), { target: { value: baseUrl } });
    fireEvent.click(within(form).getByRole('button', { name: 'Save changes' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  }

  it('asks for a check of the keys tested at the old address, until each passed one', async () => {
    vi.spyOn(keysApi, 'checkProviderKey').mockResolvedValue({ ok: true, detail: null });
    await saveAddress('https://new.example.test/v1');

    expect(await screen.findByText(/tested at the old address: TEST-key\./)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Check TEST-key' }));
    await waitFor(() => expect(screen.queryByText(/tested at the old address/)).toBeNull());
  });

  it('keeps asking after a check that did not pass: the vendor may never have been reached', async () => {
    vi.spyOn(keysApi, 'checkProviderKey').mockResolvedValue({ ok: false, detail: 'TEST-timed out' });
    await saveAddress('https://new.example.test/v1');
    await screen.findByText(/tested at the old address: TEST-key\./);

    fireEvent.click(screen.getByRole('button', { name: 'Check TEST-key' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('TEST-timed out');
    expect(screen.getByText(/tested at the old address: TEST-key\./)).toBeInTheDocument();
  });

  it('does not count a check that started at the old address and passed after the change', async () => {
    let answer: (check: keysApi.KeyCheck) => void = () => {};
    vi.spyOn(keysApi, 'checkProviderKey').mockReturnValue(new Promise(resolve => { answer = resolve; }));
    renderTab();
    fireEvent.click(await enabledButton('Check TEST-key'));
    await changeAddress('https://new.example.test/v1');
    await screen.findByText(/tested at the old address: TEST-key\./);

    answer({ ok: true, detail: null });
    expect(await screen.findByText('TEST-key passed the check.')).toBeInTheDocument();
    expect(screen.getByText(/tested at the old address: TEST-key\./)).toBeInTheDocument();
  });

  it('names the keys once they load, when they were not read as the address was saved', async () => {
    let answer: (keys: keysApi.KeyView[]) => void = () => {};
    vi.mocked(keysApi.fetchProviderKeys).mockReturnValue(new Promise(resolve => { answer = resolve; }));
    await saveAddress('https://new.example.test/v1');
    expect(screen.queryByText(/tested at the old address/)).toBeNull();

    answer([providerKey()]);
    expect(await screen.findByText(/tested at the old address: TEST-key\./)).toBeInTheDocument();
  });

  /** Opens a key panel, types a secret when given one, saves and waits for the panel to close. */
  async function saveKey(open: string, secret?: { field: string; label?: string }) {
    fireEvent.click(await enabledButton(open));
    const panel = await screen.findByRole('dialog');
    if (secret?.label) fireEvent.change(within(panel).getByLabelText('Label'), { target: { value: secret.label } });
    if (secret) fireEvent.change(within(panel).getByLabelText(secret.field), { target: { value: 'TEST-secret' } });
    fireEvent.click(within(panel).getByRole('button', { name: secret ? 'Test and save' : 'Save' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  }

  it('stops asking about a key whose secret was replaced, since that save tested it', async () => {
    vi.spyOn(keysApi, 'updateProviderKey').mockResolvedValue(providerKey());
    await saveAddress('https://new.example.test/v1');
    await screen.findByText(/tested at the old address: TEST-key\./);

    await saveKey('Edit TEST-key', { field: 'New key' });
    await waitFor(() => expect(screen.queryByText(/tested at the old address/)).toBeNull());
  });

  it('keeps asking after an edit that sent no secret', async () => {
    vi.spyOn(keysApi, 'updateProviderKey').mockResolvedValue(providerKey());
    await saveAddress('https://new.example.test/v1');
    await screen.findByText(/tested at the old address: TEST-key\./);

    await saveKey('Edit TEST-key');
    expect(screen.getByText(/tested at the old address: TEST-key\./)).toBeInTheDocument();
  });

  it('does not ask about a key that was added at the new address', async () => {
    const added = providerKey({ id: 'TEST-key-2', label: 'TEST-second' });
    vi.spyOn(keysApi, 'addProviderKey').mockResolvedValue(added);
    await saveAddress('https://new.example.test/v1');
    await screen.findByText(/tested at the old address: TEST-key\./);
    vi.mocked(keysApi.fetchProviderKeys).mockResolvedValue([providerKey(), added]);

    await saveKey('Add key to TEST-provider', { field: 'API key', label: 'TEST-second' });
    await screen.findByRole('rowheader', { name: 'TEST-second' });
    expect(screen.getByText(/tested at the old address: TEST-key\./)).toBeInTheDocument();
  });

  it('asks for nothing when the address stayed the same', async () => {
    await saveAddress(provider().baseUrl);
    await screen.findByRole('rowheader', { name: 'TEST-key' });
    expect(screen.queryByText(/tested at the old address/)).toBeNull();
  });
});

describe('ProvidersTab — the provider panel', () => {
  it('starts again for another provider, so one provider\'s address is never saved to another', async () => {
    const other = provider({ id: 'TEST-provider-2', name: 'TEST-other', baseUrl: 'https://other.example.test/v1', isDefault: false });
    vi.mocked(api.fetchLlmProviders).mockResolvedValue([provider(), other]);
    const update = vi.spyOn(api, 'updateLlmProvider').mockResolvedValue(other);
    renderTab();
    fireEvent.click(await enabledButton('Edit provider TEST-provider'));
    await screen.findByRole('dialog', { name: 'Edit LLM provider' });

    fireEvent.click(screen.getByRole('button', { name: 'Edit provider TEST-other' }));

    const form = screen.getByRole('dialog', { name: 'Edit LLM provider' });
    expect(within(form).getByLabelText('Name')).toHaveValue('TEST-other');
    fireEvent.click(within(form).getByRole('button', { name: 'Save changes' }));
    await waitFor(() => expect(update).toHaveBeenCalledWith('TEST-provider-2',
      expect.objectContaining({ name: 'TEST-other', baseUrl: 'https://other.example.test/v1' })));
  });
});

describe('ProvidersTab — the key panel', () => {
  it('sends a key for the address it showed when the list brings another one, and shows the refusal', async () => {
    const add = vi.spyOn(keysApi, 'addProviderKey').mockRejectedValue(new Error('TEST-reload and check the address'));
    const client = createQueryClient();
    renderTab(undefined, ({ children }) => <QueryClientProvider client={client}>{children}</QueryClientProvider>);
    fireEvent.click(await enabledButton('Add key to TEST-provider'));
    const panel = await screen.findByRole('dialog', { name: 'Add key' });
    fireEvent.change(within(panel).getByLabelText('Label'), { target: { value: 'TEST-second' } });
    fireEvent.change(within(panel).getByLabelText('API key'), { target: { value: 'TEST-secret' } });

    vi.mocked(api.fetchLlmProviders).mockResolvedValue([provider({ baseUrl: 'https://moved.example.test/v1' })]);
    await act(() => client.invalidateQueries({ queryKey: api.llmProvidersKey }));
    await screen.findByText(/https:\/\/moved\.example\.test\/v1/);

    expect(within(panel).getByText(`The key you enter is sent to ${provider().baseUrl}`)).toBeInTheDocument();
    fireEvent.click(within(panel).getByRole('button', { name: 'Test and save' }));
    expect(await within(panel).findByRole('alert')).toHaveTextContent('TEST-reload and check the address');
    expect(add).toHaveBeenCalledWith('TEST-provider-1', expect.objectContaining({ baseUrl: provider().baseUrl }));
  });

  it('starts again for another key, so what was typed for one is never saved to the other', async () => {
    vi.mocked(keysApi.fetchProviderKeys).mockResolvedValue([
      providerKey(),
      providerKey({ id: 'TEST-key-2', label: 'TEST-second', budget: keyBudget({ limitMillicents: 200_000, resetDay: 9 }) }),
    ]);
    renderTab();
    fireEvent.click(await enabledButton('Edit TEST-key'));
    const first = await screen.findByRole('dialog', { name: 'Edit key' });
    fireEvent.change(within(first).getByLabelText('New key'), { target: { value: 'TEST-secret' } });

    fireEvent.click(screen.getByRole('button', { name: 'Edit TEST-second' }));

    const second = screen.getByRole('dialog', { name: 'Edit key' });
    expect(within(second).getByLabelText('New key')).toHaveValue('');
    expect(within(second).getByLabelText('Label')).toHaveValue('TEST-second');
    expect(within(second).getByLabelText('Budget (USD)')).toHaveValue('2.00');
    expect(within(second).getByLabelText('Reset day')).toHaveValue('9');
  });
});
