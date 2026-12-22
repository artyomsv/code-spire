import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { MemoryRouter } from 'react-router';
import * as api from '../../api';
import { llmProvider as provider, manualModel } from '../../test/llmSettingsFixtures';
import { keyBudget, providerKey } from '../../test/providerKeyFixtures';
import { queryWrapper } from '../../test/queryWrapper';
import * as keysApi from './aiProvidersApi';
import ProvidersTab from './ProvidersTab';
import { useAddressChanges } from './useAddressChanges';

/** The tab with the state its page holds for it. */
function Tab() {
  return <ProvidersTab addressChanges={useAddressChanges()} />;
}

const openaiModel = manualModel({ id: 'TEST-o-id', name: 'TEST-o', label: 'TEST openai' });
const anthropicModel = manualModel({ id: 'TEST-a-id', type: 'anthropic', name: 'TEST-a', label: 'TEST anthropic' });

const renderTab = (path = '/settings/ai-providers', wrapper = queryWrapper()) =>
  render(<MemoryRouter initialEntries={[path]}><Tab /></MemoryRouter>, { wrapper });

/** A button that waits for this visit's reads, once it may be used. */
async function enabledButton(name: string): Promise<HTMLElement> {
  const button = await screen.findByRole('button', { name });
  await waitFor(() => expect(button).toBeEnabled());
  return button;
}

beforeEach(() => {
  vi.spyOn(api, 'fetchLlmProviders').mockResolvedValue([provider()]);
  vi.spyOn(api, 'fetchLlmModels').mockResolvedValue([openaiModel, anthropicModel]);
  vi.spyOn(keysApi, 'fetchProviderKeys').mockResolvedValue([providerKey()]);
});

describe('ProvidersTab — the list', () => {
  it('shows one card for each provider, with that provider\'s keys', async () => {
    vi.mocked(api.fetchLlmProviders).mockResolvedValue([provider(), provider({ id: 'TEST-provider-2', name: 'TEST-other', isDefault: false })]);
    vi.mocked(keysApi.fetchProviderKeys).mockImplementation(async id => [providerKey({ providerId: id, label: `TEST-key of ${id}` })]);
    renderTab();

    const other = await screen.findByRole('region', { name: 'TEST-other' });
    expect(await within(other).findByRole('rowheader', { name: 'TEST-key of TEST-provider-2' })).toBeInTheDocument();
    expect(within(other).queryByRole('rowheader', { name: 'TEST-key of TEST-provider-1' })).toBeNull();
    expect(screen.getByRole('region', { name: 'TEST-provider' })).toBeInTheDocument();
  });

  it('says so when there is no provider', async () => {
    vi.mocked(api.fetchLlmProviders).mockResolvedValue([]);
    renderTab();
    expect(await screen.findByText(/^No LLM providers yet/)).toBeInTheDocument();
  });

  it('says that the providers could not be read, instead of an empty list', async () => {
    vi.mocked(api.fetchLlmProviders).mockRejectedValue(new Error('TEST-providers down'));
    renderTab();
    expect(await screen.findByRole('alert')).toHaveTextContent('TEST-providers down');
    expect(screen.queryByText(/^No LLM providers yet/)).toBeNull();
  });

  it('shows the cached list at once, and keeps Edit disabled until this visit\'s read', async () => {
    const wrapper = queryWrapper();
    const first = renderTab(undefined, wrapper);
    await enabledButton('Edit provider TEST-provider');
    first.unmount();
    let answer: (rows: api.LlmProviderView[]) => void = () => {};
    vi.mocked(api.fetchLlmProviders).mockReturnValue(new Promise(resolve => { answer = resolve; }));
    renderTab(undefined, wrapper);

    expect(screen.getByRole('button', { name: 'Edit provider TEST-provider' })).toBeDisabled();
    expect(screen.getByText(/^Showing the last list read/)).toBeInTheDocument();
    answer([provider({ name: 'TEST-renamed' })]);
    await enabledButton('Edit provider TEST-renamed');
    expect(screen.queryByText(/^Showing the last list read/)).toBeNull();
  });

  it('opens the provider an attention row names', async () => {
    vi.mocked(api.fetchLlmProviders).mockResolvedValue([provider(), provider({ id: 'TEST-provider-2', name: 'TEST-other', isDefault: false })]);
    renderTab('/settings/ai-providers?edit=TEST-provider-2');
    const form = await screen.findByRole('dialog', { name: 'Edit LLM provider' });
    expect(within(form).getByLabelText('Name')).toHaveValue('TEST-other');
  });

  it('opens a named provider from this visit\'s read, never from the cached list', async () => {
    const wrapper = queryWrapper();
    const first = renderTab(undefined, wrapper);
    await enabledButton('Edit provider TEST-provider');
    first.unmount();
    let answer: (rows: api.LlmProviderView[]) => void = () => {};
    vi.mocked(api.fetchLlmProviders).mockReturnValue(new Promise(resolve => { answer = resolve; }));
    renderTab('/settings/ai-providers?edit=TEST-provider-1', wrapper);

    expect(screen.getByRole('button', { name: 'Edit provider TEST-provider' })).toBeInTheDocument();
    expect(screen.queryByRole('dialog')).toBeNull();
    answer([provider({ name: 'TEST-renamed' })]);
    const form = await screen.findByRole('dialog', { name: 'Edit LLM provider' });
    expect(within(form).getByLabelText('Name')).toHaveValue('TEST-renamed');
  });
});

describe('ProvidersTab — default provider and model', () => {
  it('the provider form has no model field', async () => {
    vi.mocked(api.fetchLlmProviders).mockResolvedValue([]);
    renderTab();
    fireEvent.click(await screen.findByRole('button', { name: 'Add provider' }));
    const form = await screen.findByRole('dialog', { name: 'Add LLM provider' });

    expect(within(form).queryByRole('combobox', { name: 'Model' })).not.toBeInTheDocument();
    expect(within(form).queryByRole('textbox', { name: 'Model' })).not.toBeInTheDocument();
    expect(within(form).getByLabelText('Use as the default provider')).toBeInTheDocument();
  });

  it('making another provider default asks for its model and sends both', async () => {
    vi.mocked(api.fetchLlmProviders).mockResolvedValue([
      provider(),
      provider({ id: 'TEST-provider-2', name: 'TEST-anthropic', type: 'anthropic', isDefault: false }),
    ]);
    const setDefault = vi.spyOn(api, 'setDefaultLlmProvider').mockResolvedValue(provider());
    renderTab();

    fireEvent.click(await enabledButton('Set default: TEST-anthropic'));
    const dialog = await screen.findByRole('dialog', { name: /Make .TEST-anthropic. the default/ });
    expect(within(dialog).getByRole('button', { name: 'Make default' })).toBeDisabled();
    fireEvent.click(within(dialog).getByRole('combobox', { name: 'Default review model' }));
    expect(screen.queryByRole('option', { name: 'TEST openai (TEST-o)' })).not.toBeInTheDocument();
    fireEvent.click(await screen.findByRole('option', { name: 'TEST anthropic (TEST-a)' }));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Make default' }));

    await waitFor(() => expect(setDefault).toHaveBeenCalledWith('TEST-provider-2', 'TEST-a'));
  });

  async function openNewDefaultForm(): Promise<HTMLElement> {
    renderTab();
    await enabledButton('Edit provider TEST-provider');
    fireEvent.click(screen.getByRole('button', { name: 'Add provider' }));
    const form = await screen.findByRole('dialog', { name: 'Add LLM provider' });
    fireEvent.click(within(form).getByLabelText('Use as the default provider'));
    return form;
  }

  it('replacing an enabled default requires its model before Save', async () => {
    const form = await openNewDefaultForm();

    expect(within(form).getByText(/Required: it replaces the current default model/)).toBeInTheDocument();
    expect(within(form).getByRole('button', { name: 'Add provider' })).toBeDisabled();
    fireEvent.click(within(form).getByRole('combobox', { name: 'Default review model' }));
    fireEvent.click(await screen.findByRole('option', { name: 'TEST openai (TEST-o)' }));
    expect(within(form).getByRole('button', { name: 'Add provider' })).toBeEnabled();
  });

  it('with no enabled default the model may be chosen later', async () => {
    vi.mocked(api.fetchLlmProviders).mockResolvedValue([provider({ enabled: false })]);
    const form = await openNewDefaultForm();

    expect(within(form).getByText(/leave empty to choose it later/)).toBeInTheDocument();
    expect(within(form).getByRole('button', { name: 'Add provider' })).toBeEnabled();
  });
});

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

describe('ProvidersTab — delete', () => {
  async function confirmDelete() {
    fireEvent.click(await enabledButton('Delete provider TEST-provider'));
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent('Delete “TEST-provider”?');
    return dialog;
  }

  it('deletes a provider after the operator confirms', async () => {
    const remove = vi.spyOn(api, 'deleteLlmProvider').mockResolvedValue(undefined);
    renderTab();
    const dialog = await confirmDelete();
    expect(remove).not.toHaveBeenCalled();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Delete' }));
    await waitFor(() => expect(remove).toHaveBeenCalledWith('TEST-provider-1'));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('says to switch the keys off first when the server refuses', async () => {
    vi.spyOn(api, 'deleteLlmProvider').mockRejectedValue(new Error('provider_has_active_keys'));
    renderTab();
    const dialog = await confirmDelete();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Delete' }));
    expect(await within(dialog).findByText('Switch off the keys of this provider before you delete it.')).toBeInTheDocument();
  });
});
