import { describe, it, expect, vi } from 'vitest';
import { screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import PromptsSettings from './PromptsSettings';
import * as api from '../api';
import { renderWithQuery } from '../test/queryWrapper';

/** The prompts list names each lens addition (review quality increment 2b) by its lens. */

function view(kind: string): api.PromptView {
  return {
    kind,
    scope: '*',
    inheritedFrom: 'default',
    customized: false,
    system: '',
    body: '',
    updatedAt: null,
    palette: [],
    lockedSuffixPreview: 'TEST locked',
    baseKnown: true,
    defaultDrifted: false,
    currentDefaultSystem: '',
    currentDefaultBody: '',
    baseSystem: null,
    baseBody: null,
  };
}

describe('PromptsSettings (lens additions)', () => {
  it('names a lens addition row by its lens', async () => {
    vi.spyOn(api, 'fetchPrompts').mockResolvedValue([view('review'), view('lens-security')]);
    vi.spyOn(api, 'fetchPromptScopes').mockResolvedValue([]);
    renderWithQuery(
      <MemoryRouter>
        <PromptsSettings />
      </MemoryRouter>,
    );

    expect(await screen.findByRole('button', { name: /^Security lens: your additions/ })).toBeInTheDocument();
    expect(screen.getByText('Checks added under the built-in security lens of every review.')).toBeInTheDocument();
  });
});
