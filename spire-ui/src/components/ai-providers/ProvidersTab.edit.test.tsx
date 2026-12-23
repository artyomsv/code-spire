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
  const MOVED = 'https://new.example.test/v1';

  it('shows after the save that the keys wait, and checks them at the new address', async () => {
    renderTab();
    fireEvent.click(await enabledButton('Edit provider TEST-provider'));
    const form = await screen.findByRole('dialog', { name: 'Edit LLM provider' });
    fireEvent.change(within(form).getByLabelText('Base URL'), { target: { value: MOVED } });
    // What the server answers from the save on.
    vi.spyOn(api, 'updateLlmProvider').mockResolvedValue(provider({ baseUrl: MOVED }));
    vi.mocked(api.fetchLlmProviders).mockResolvedValue([provider({ baseUrl: MOVED })]);
    vi.mocked(keysApi.fetchProviderKeys).mockResolvedValue([providerKey({ waitsForCheck: true })]);
    fireEvent.click(within(form).getByRole('button', { name: 'Save changes' }));

    expect(await screen.findByText('Address changed')).toBeInTheDocument();
    await screen.findByText(/https:\/\/new\.example\.test\/v1/);
    const check = vi.spyOn(keysApi, 'checkProviderKey').mockResolvedValue({ ok: true, detail: null });
    vi.mocked(keysApi.fetchProviderKeys).mockResolvedValue([providerKey()]);
    fireEvent.click(await enabledButton('Check TEST-key'));

    expect(await screen.findByText('Available')).toBeInTheDocument();
    expect(check).toHaveBeenCalledWith('TEST-provider-1', providerKey({ waitsForCheck: true }), MOVED);
    expect(screen.queryByText('Address changed')).toBeNull();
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
