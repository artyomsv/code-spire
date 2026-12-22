import { render, screen, waitFor } from '@testing-library/react';
import { expect, vi } from 'vitest';
import { MemoryRouter } from 'react-router';
import * as api from '../api';
import * as keysApi from '../components/ai-providers/aiProvidersApi';
import ProvidersTab from '../components/ai-providers/ProvidersTab';
import { useAddressChanges } from '../components/ai-providers/useAddressChanges';
import { llmProvider, manualModel } from './llmSettingsFixtures';
import { providerKey } from './providerKeyFixtures';
import { queryWrapper } from './queryWrapper';

/** The tab with the state its page holds for it. */
function Tab() {
  return <ProvidersTab addressChanges={useAddressChanges()} />;
}

const openaiModel = manualModel({ id: 'TEST-o-id', name: 'TEST-o', label: 'TEST openai' });
const anthropicModel = manualModel({ id: 'TEST-a-id', type: 'anthropic', name: 'TEST-a', label: 'TEST anthropic' });

export const renderTab = (path = '/settings/ai-providers', wrapper = queryWrapper()) =>
  render(<MemoryRouter initialEntries={[path]}><Tab /></MemoryRouter>, { wrapper });

/** A button that waits for this visit's reads, once it may be used. */
export async function enabledButton(name: string): Promise<HTMLElement> {
  const button = await screen.findByRole('button', { name });
  await waitFor(() => expect(button).toBeEnabled());
  return button;
}

/** One provider with one key, and a model of two vendors. */
export function stubProvidersTabReads() {
  vi.spyOn(api, 'fetchLlmProviders').mockResolvedValue([llmProvider()]);
  vi.spyOn(api, 'fetchLlmModels').mockResolvedValue([openaiModel, anthropicModel]);
  vi.spyOn(keysApi, 'fetchProviderKeys').mockResolvedValue([providerKey()]);
}
