import { describe, it, expect, vi } from 'vitest';
import { fireEvent, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import PromptDetail from './PromptDetail';
import * as api from '../api';
import { renderWithQuery } from '../test/queryWrapper';

/**
 * A lens addition (review quality increment 2b) is one text added under a locked review lens: the page shows the
 * locked lens and one field, and never a body or variables.
 */

function lensView(): api.PromptView {
  return {
    kind: 'lens-rules',
    scope: '*',
    inheritedFrom: 'default',
    customized: false,
    system: '',
    body: '',
    updatedAt: null,
    palette: [],
    lockedSuffixPreview: 'Rules lens:\n- TEST built-in rule check',
    baseKnown: true,
    defaultDrifted: false,
    currentDefaultSystem: '',
    currentDefaultBody: '',
    baseSystem: '',
    baseBody: '',
  };
}

function renderLens() {
  vi.spyOn(api, 'fetchPrompt').mockResolvedValue(lensView());
  renderWithQuery(
    <MemoryRouter initialEntries={['/settings/prompts/lens-rules']}>
      <Routes>
        <Route path="/settings/prompts/:kind" element={<PromptDetail />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('a lens addition', () => {
  it('shows the locked lens and one field, with no body', async () => {
    renderLens();

    expect(await screen.findByText('Rules lens: your additions')).toBeInTheDocument();
    expect(screen.getByText('The built-in lens (locked, always included)')).toBeInTheDocument();
    expect(screen.getByText(/TEST built-in rule check/)).toBeInTheDocument();
    expect(screen.getByLabelText(/^Lines added to this lens/)).toBeInTheDocument();
    expect(screen.queryByLabelText('Body')).toBeNull();
    expect(screen.queryByText('Always appended to the system instructions (locked)')).toBeNull();
    // No sample-review picker: an addition has no variables, so a sample would show nothing new.
    expect(screen.queryByRole('button', { name: 'Preview' })).toBeNull();
  });

  it('saves the lines with an empty body', async () => {
    const save = vi.spyOn(api, 'savePrompt').mockResolvedValue({ ...lensView(), customized: true, system: '- TEST check' });
    renderLens();

    fireEvent.change(await screen.findByLabelText(/^Lines added to this lens/), { target: { value: '- TEST check' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(save).toHaveBeenCalledWith('lens-rules', '- TEST check', '', '*'));
  });

  it('stops Save above 2000 characters and allows exactly 2000', async () => {
    renderLens();
    const field = await screen.findByLabelText(/^Lines added to this lens/);

    expect(field).toHaveAttribute('maxLength', '2000');
    fireEvent.change(field, { target: { value: 'x'.repeat(2001) } });
    expect(screen.getByRole('alert')).toHaveTextContent('A lens addition is at most 2000 characters.');
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled();

    fireEvent.change(field, { target: { value: 'x'.repeat(2000) } });
    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.getByRole('button', { name: 'Save' })).toBeEnabled();
  });
});
