import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as api from '../../api';
import { llmProvider } from '../../test/llmSettingsFixtures';
import { defaultBaseUrl } from './providerFields';
import ProviderForm from './ProviderForm';

const onSaved = vi.fn(async () => {});

const show = (initial: api.LlmProviderView | null) =>
  render(<ProviderForm initial={initial} models={[]} hasEnabledDefault={false} onClose={vi.fn()} onSaved={onSaved} />);

beforeEach(() => onSaved.mockClear());

describe('defaultBaseUrl', () => {
  it('returns the base URL for each supported type', () => {
    expect(defaultBaseUrl('openai')).toBe('https://api.openai.com/v1');
    expect(defaultBaseUrl('anthropic')).toBe('https://api.anthropic.com/v1');
    expect(defaultBaseUrl('gemini')).toBe('https://generativelanguage.googleapis.com/v1beta');
  });

  it('returns empty for an unknown type', () => {
    expect(defaultBaseUrl('cohere')).toBe('');
    expect(defaultBaseUrl('')).toBe('');
  });
});

describe('ProviderForm', () => {
  it('adds a provider with its first key', async () => {
    const saved = llmProvider();
    const create = vi.spyOn(api, 'createLlmProvider').mockResolvedValue(saved);
    show(null);
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: ' TEST-provider ' } });
    fireEvent.change(screen.getByLabelText('API key'), { target: { value: 'TEST-not-a-key' } });
    fireEvent.click(screen.getByRole('button', { name: 'Add provider' }));

    await waitFor(() => expect(onSaved).toHaveBeenCalledWith(saved));
    expect(create).toHaveBeenCalledWith(expect.objectContaining({
      name: 'TEST-provider', type: 'openai', baseUrl: defaultBaseUrl('openai'), apiKey: 'TEST-not-a-key', enabled: true,
    }));
  });

  // React writes the value of a controlled input into its `value` attribute, so the attribute tells the two apart.
  it('never holds the typed key in React, and empties the field after the save', async () => {
    vi.spyOn(api, 'createLlmProvider').mockResolvedValue(llmProvider());
    show(null);
    const secret = screen.getByLabelText('API key');
    fireEvent.change(secret, { target: { value: 'TEST-not-a-key' } });
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'TEST-provider' } });
    expect(secret).toHaveValue('TEST-not-a-key');
    expect(secret).not.toHaveAttribute('value', 'TEST-not-a-key');
    fireEvent.click(screen.getByRole('button', { name: 'Add provider' }));

    await waitFor(() => expect(onSaved).toHaveBeenCalled());
    expect(secret).toHaveValue('');
  });

  it('has no key field on an edit, and sends no key and no default', async () => {
    const provider = llmProvider({ enabled: false });
    const update = vi.spyOn(api, 'updateLlmProvider').mockResolvedValue(provider);
    show(provider);
    expect(screen.queryByLabelText('API key')).toBeNull();
    expect(screen.queryByLabelText('Use as the default provider')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Save changes' }));

    await waitFor(() => expect(update).toHaveBeenCalled());
    const [id, input] = update.mock.calls[0];
    expect(id).toBe('TEST-provider-1');
    expect(input).not.toHaveProperty('apiKey');
    expect(input).not.toHaveProperty('isDefault');
    // An edit must not switch a provider back on.
    expect(input.enabled).toBe(false);
  });

  it('says that the keys wait when an edit gives another address, and not for a trailing slash', () => {
    const provider = llmProvider();
    show(provider);
    const address = screen.getByLabelText('Base URL');
    expect(screen.queryByRole('status')).toBeNull();

    fireEvent.change(address, { target: { value: `${provider.baseUrl}/` } });
    expect(screen.queryByRole('status')).toBeNull();
    fireEvent.change(address, { target: { value: 'https://other.example.test/v1' } });
    expect(screen.getByRole('status')).toHaveTextContent('no key of this provider is used until you press Check on it.');
  });

  it('follows the type with its address until the operator writes one', async () => {
    show(null);
    fireEvent.click(screen.getByRole('combobox', { name: 'Type' }));
    fireEvent.click(await screen.findByRole('option', { name: 'anthropic' }));
    expect(screen.getByLabelText('Base URL')).toHaveValue(defaultBaseUrl('anthropic'));

    fireEvent.change(screen.getByLabelText('Base URL'), { target: { value: 'https://llm.example.test' } });
    fireEvent.click(screen.getByRole('combobox', { name: 'Type' }));
    fireEvent.click(await screen.findByRole('option', { name: 'gemini' }));
    expect(screen.getByLabelText('Base URL')).toHaveValue('https://llm.example.test');
  });

  const chooseAnthropic = async () => {
    fireEvent.click(screen.getByRole('combobox', { name: 'Type' }));
    fireEvent.click(await screen.findByRole('option', { name: 'anthropic' }));
  };
  const changeAddress = async () => {
    fireEvent.change(screen.getByLabelText('Base URL'), { target: { value: 'https://other.example.test/v1' } });
  };

  it.each([
    ['vendor', chooseAnthropic],
    ['address', changeAddress],
  ])('never sends a key typed before the %s changed', async (_what, change) => {
    const create = vi.spyOn(api, 'createLlmProvider').mockResolvedValue(llmProvider());
    show(null);
    fireEvent.change(screen.getByLabelText('API key'), { target: { value: 'TEST-first-key' } });
    await change();

    expect(screen.getByLabelText('API key')).toHaveValue('');
    expect(screen.getByRole('status')).toHaveTextContent('The key was cleared');
    fireEvent.click(screen.getByRole('button', { name: 'Add provider' }));
    await waitFor(() => expect(create).toHaveBeenCalled());
    expect(create.mock.calls[0][0].apiKey).toBeUndefined();
  });

  it('takes the key entered again after the change', async () => {
    const create = vi.spyOn(api, 'createLlmProvider').mockResolvedValue(llmProvider());
    show(null);
    fireEvent.change(screen.getByLabelText('API key'), { target: { value: 'TEST-first-key' } });
    await chooseAnthropic();
    fireEvent.change(screen.getByLabelText('API key'), { target: { value: 'TEST-second-key' } });

    expect(screen.queryByRole('status')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Add provider' }));
    await waitFor(() => expect(create).toHaveBeenCalled());
    expect(create.mock.calls[0][0]).toMatchObject({ type: 'anthropic', apiKey: 'TEST-second-key' });
  });

  it('keeps the panel open with the server\'s words when the save is refused', async () => {
    vi.spyOn(api, 'createLlmProvider').mockRejectedValue(new Error('TEST-the key was refused'));
    show(null);
    fireEvent.change(screen.getByLabelText('API key'), { target: { value: 'TEST-not-a-key' } });
    fireEvent.click(screen.getByRole('button', { name: 'Add provider' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('TEST-the key was refused');
    expect(screen.getByLabelText('API key')).toHaveValue('TEST-not-a-key');
    expect(onSaved).not.toHaveBeenCalled();
  });
});
