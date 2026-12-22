import { fireEvent, render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { MemoryRouter, useLocation } from 'react-router';
import * as api from '../../api';
import { stubLlmSettingsReads } from '../../test/llmSettingsFixtures';
import { queryWrapper } from '../../test/queryWrapper';
import * as usageApi from '../../usageApi';
import { usage } from '../dashboard/dashboardTestData';
import AiProviders from './AiProviders';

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
});
