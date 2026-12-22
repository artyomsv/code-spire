import { fireEvent, render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { LlmProviderView } from '../../api';
import { llmProvider } from '../../test/llmSettingsFixtures';
import { providerKey } from '../../test/providerKeyFixtures';
import { queryWrapper } from '../../test/queryWrapper';
import * as keysApi from './aiProvidersApi';
import ProviderCard, { type ProviderCardActions } from './ProviderCard';

function actions(): ProviderCardActions {
  return { onEdit: vi.fn(), onDelete: vi.fn(), onSetDefault: vi.fn(), onAddKey: vi.fn(), onEditKey: vi.fn(), onKeyPassed: vi.fn() };
}

interface Shown {
  provider?: LlmProviderView;
  current?: boolean;
  passedAtNewAddress?: string[] | null;
  on?: ProviderCardActions;
  wrapper?: ReturnType<typeof queryWrapper>;
}

const show = ({ provider = llmProvider(), current = true, passedAtNewAddress = null, on = actions(), wrapper = queryWrapper() }: Shown = {}) =>
  render(<ProviderCard provider={provider} current={current} passedAtNewAddress={passedAtNewAddress} actions={on} />, { wrapper });

beforeEach(() => {
  vi.spyOn(keysApi, 'fetchProviderKeys').mockResolvedValue([providerKey()]);
});

describe('ProviderCard', () => {
  it('names the provider, its address and that it is the default', async () => {
    show();
    expect(await screen.findByRole('rowheader', { name: 'TEST-key' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'TEST-provider' })).toBeInTheDocument();
    expect(screen.getByText(/https:\/\/llm\.example\.test\/v1/)).toBeInTheDocument();
    expect(screen.getByText('Default for reviews')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Set default: TEST-provider' })).toBeNull();
    expect(keysApi.fetchProviderKeys).toHaveBeenCalledWith('TEST-provider-1');
  });

  it('says that the provider is off, on the card and on its keys', async () => {
    show({ provider: llmProvider({ enabled: false }) });
    await screen.findByRole('rowheader', { name: 'TEST-key' });
    expect(screen.getAllByText('Provider is off')).toHaveLength(2);
  });

  it('asks for each change with the provider it belongs to', async () => {
    const provider = llmProvider({ isDefault: false }), on = actions();
    show({ provider, on });
    await screen.findByRole('rowheader', { name: 'TEST-key' });

    fireEvent.click(screen.getByRole('button', { name: 'Set default: TEST-provider' }));
    fireEvent.click(screen.getByRole('button', { name: 'Edit provider TEST-provider' }));
    fireEvent.click(screen.getByRole('button', { name: 'Delete provider TEST-provider' }));
    fireEvent.click(screen.getByRole('button', { name: 'Add key to TEST-provider' }));
    fireEvent.click(screen.getByRole('button', { name: 'Edit TEST-key' }));

    expect(on.onSetDefault).toHaveBeenCalledWith(provider);
    expect(on.onEdit).toHaveBeenCalledWith(provider);
    expect(on.onDelete).toHaveBeenCalledWith(provider);
    expect(on.onAddKey).toHaveBeenCalledWith(provider);
    expect(on.onEditKey).toHaveBeenCalledWith(provider, providerKey());
  });

  it('keeps the actions of the provider and Edit of its keys disabled until the provider was read on this visit', async () => {
    show({ current: false });
    await screen.findByRole('rowheader', { name: 'TEST-key' });
    for (const name of ['Edit provider TEST-provider', 'Delete provider TEST-provider', 'Add key to TEST-provider',
      'Edit TEST-key']) {
      expect(screen.getByRole('button', { name })).toBeDisabled();
    }
  });

  it('shows cached keys at once, and keeps Edit disabled until this visit\'s read of them', async () => {
    const wrapper = queryWrapper();
    const first = show({ wrapper });
    await screen.findByRole('rowheader', { name: 'TEST-key' });
    first.unmount();
    let answer: (keys: keysApi.KeyView[]) => void = () => {};
    vi.mocked(keysApi.fetchProviderKeys).mockReturnValue(new Promise(resolve => { answer = resolve; }));
    show({ wrapper });

    expect(screen.getByRole('button', { name: 'Edit TEST-key' })).toBeDisabled();
    answer([providerKey({ label: 'TEST-renamed' })]);
    expect(await screen.findByRole('button', { name: 'Edit TEST-renamed' })).toBeEnabled();
  });

  it('says that the keys could not be read, shows no amount and no empty list, and retries', async () => {
    vi.mocked(keysApi.fetchProviderKeys).mockRejectedValueOnce(new Error('TEST-keys down'));
    show();

    expect(await screen.findByRole('alert')).toHaveTextContent('Could not load the keys: TEST-keys down');
    expect(screen.queryByText(/\$/)).toBeNull();
    expect(screen.queryByText(/^No key yet/)).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Retry loading the keys of TEST-provider' }));
    expect(await screen.findByRole('rowheader', { name: 'TEST-key' })).toBeInTheDocument();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('names the keys that did not pass since an address change, and no other', async () => {
    vi.mocked(keysApi.fetchProviderKeys).mockResolvedValue([providerKey(), providerKey({ id: 'TEST-key-2', label: 'TEST-later' })]);
    show({ passedAtNewAddress: ['TEST-key-2'] });
    const hint = await screen.findByText(/The address of this provider changed/);
    expect(hint).toHaveTextContent('tested at the old address: TEST-key. Run Check on each one.');
  });
});
