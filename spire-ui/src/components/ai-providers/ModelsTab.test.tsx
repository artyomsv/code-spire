import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import * as api from '../../api';
import { llmProvider, manualModel, renderModelsTab, rowOf, stubLlmSettingsReads } from '../../test/llmSettingsFixtures';

beforeEach(() => {
  stubLlmSettingsReads();
  vi.spyOn(api, 'fetchLlmProviders').mockResolvedValue([llmProvider()]);
  vi.spyOn(api, 'fetchLlmModels').mockResolvedValue([manualModel()]);
});

describe('ModelsTab', () => {
  it('says the default model failed to load while the models still show', async () => {
    vi.mocked(api.fetchLlmDefaultModel).mockRejectedValue(new Error('TEST-settings down'));
    renderModelsTab();

    expect(await screen.findByRole('alert')).toHaveTextContent('Could not load the default review model: TEST-settings down');
    expect(await rowOf('TEST-manual')).toBeInTheDocument();
  });

  it('deletes a manual model after the operator confirms', async () => {
    const remove = vi.spyOn(api, 'deleteLlmModel').mockResolvedValue(undefined);
    renderModelsTab();
    const row = await rowOf('TEST-manual');
    await waitFor(() => expect(within(row).getByRole('button', { name: 'Delete' })).toBeEnabled());
    fireEvent.click(within(row).getByRole('button', { name: 'Delete' }));

    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent('Delete “TEST manual”?');
    expect(remove).not.toHaveBeenCalled();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Delete' }));
    await waitFor(() => expect(remove).toHaveBeenCalledWith('TEST-manual-id'));
  });
});
