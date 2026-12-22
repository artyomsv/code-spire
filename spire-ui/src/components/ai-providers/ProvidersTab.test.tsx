import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as api from '../../api';
import { llmProvider as provider } from '../../test/llmSettingsFixtures';
import { providerKey } from '../../test/providerKeyFixtures';
import { enabledButton, renderTab, stubProvidersTabReads } from '../../test/providersTab';
import { queryWrapper } from '../../test/queryWrapper';
import * as keysApi from './aiProvidersApi';

beforeEach(stubProvidersTabReads);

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
