import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { MemoryRouter, useLocation } from 'react-router';
import * as api from '../../api';
import { llmProvider, stubLlmSettingsReads } from '../../test/llmSettingsFixtures';
import { providerKey } from '../../test/providerKeyFixtures';
import { queryWrapper } from '../../test/queryWrapper';
import * as usageApi from '../../usageApi';
import { usage } from '../dashboard/dashboardTestData';
import AiProviders from './AiProviders';
import * as keysApi from './aiProvidersApi';

function Address() {
  const { search } = useLocation();
  return <output data-testid="query">{search}</output>;
}

const renderPage = (query = '') =>
  render(<MemoryRouter initialEntries={[`/settings/ai-providers${query}`]}><AiProviders /><Address /></MemoryRouter>,
    { wrapper: queryWrapper() });

const tab = (name: string) => screen.getByRole('tab', { name });

beforeEach(() => {
  stubLlmSettingsReads();
  vi.spyOn(api, 'fetchLlmProviders').mockResolvedValue([]);
  vi.spyOn(api, 'fetchLlmModels').mockResolvedValue([]);
  vi.spyOn(usageApi, 'fetchUsage').mockResolvedValue(usage({ seats: [] }));
});

describe('AiProviders', () => {
  it.each([
    ['', 'Providers and keys', /^No LLM providers yet/],
    ['?tab=keys', 'Providers and keys', /^No LLM providers yet/],
    ['?tab=TEST-unknown', 'Providers and keys', /^No LLM providers yet/],
    ['?tab=models', 'Models', /Register a provider first/],
    ['?tab=harnesses', 'Harnesses', /^No seat yet/],
  ])('opens the tab the address names: "%s"', async (query, name, content) => {
    renderPage(query);
    expect(await screen.findByText(content)).toBeInTheDocument();
    expect(tab(name)).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByRole('tabpanel', { name })).toBeInTheDocument();
  });

  it('writes the chosen tab to the address and keeps the other parameters', async () => {
    renderPage('?models=openai');
    await screen.findByText(/^No LLM providers yet/);
    fireEvent.click(tab('Harnesses'));

    expect(await screen.findByText(/^No seat yet/)).toBeInTheDocument();
    expect(screen.getByTestId('query')).toHaveTextContent('?models=openai&tab=harnesses');
  });

  it('still names the keys to check after a visit to another tab', async () => {
    vi.mocked(api.fetchLlmProviders).mockResolvedValue([llmProvider()]);
    vi.spyOn(keysApi, 'fetchProviderKeys').mockResolvedValue([providerKey()]);
    vi.spyOn(api, 'updateLlmProvider').mockResolvedValue(llmProvider({ baseUrl: 'https://new.example.test/v1' }));
    renderPage();
    const edit = await screen.findByRole('button', { name: 'Edit provider TEST-provider' });
    await waitFor(() => expect(edit).toBeEnabled());
    fireEvent.click(edit);
    const form = await screen.findByRole('dialog', { name: 'Edit LLM provider' });
    fireEvent.click(within(form).getByRole('button', { name: 'Save changes' }));
    await screen.findByText(/tested at the old address: TEST-key\./);

    fireEvent.click(tab('Harnesses'));
    await screen.findByText(/^No seat yet/);
    expect(screen.queryByText(/tested at the old address/)).toBeNull();
    fireEvent.click(tab('Providers and keys'));
    expect(await screen.findByText(/tested at the old address: TEST-key\./)).toBeInTheDocument();
  });
});
