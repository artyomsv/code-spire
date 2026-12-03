import { describe, it, expect, vi, beforeEach } from 'vitest';
import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { Link, MemoryRouter, Route, Routes } from 'react-router';
import PromptsSettings from './PromptsSettings';
import PromptDetail from './PromptDetail';
import * as api from '../api';
import { queryWrapper } from '../test/queryWrapper';
import { renderWithQuery } from '../test/queryWrapper';
import { reviewPage } from '../test/reviewPage';

const reviewView: api.PromptView = {
  kind: 'review',
  scope: '*',
  inheritedFrom: 'default',
  customized: false,
  system: 'persona',
  body: 'review {{diff}}',
  updatedAt: null,
  palette: [{ name: 'diff', required: true, fenced: true, maxTokens: 24000, description: 'The diff.' }],
  lockedSuffixPreview: 'SECURITY: ... "findings"',
  baseKnown: true,
  defaultDrifted: false,
  currentDefaultSystem: 'persona',
  currentDefaultBody: 'review {{diff}}',
  baseSystem: null,
  baseBody: null,
};
const reconcileView: api.PromptView = {
  ...reviewView,
  kind: 'reconcile',
  inheritedFrom: 'global',
  customized: true,
  baseSystem: 'persona',
  baseBody: 'review {{diff}}',
};
const followupView: api.PromptView = { ...reviewView, kind: 'followup' };

describe('PromptsSettings (list)', () => {
  beforeEach(() => {
    vi.spyOn(api, 'fetchPrompts').mockResolvedValue([reviewView, reconcileView, followupView]);
    vi.spyOn(api, 'fetchPromptScopes').mockResolvedValue([]);
  });

  it('lists each prompt kind as a link, tagged Default/Custom', async () => {
    renderWithQuery(
      <MemoryRouter>
        <PromptsSettings />
      </MemoryRouter>,
    );
    // One clickable row per kind. Names are anchored at the start (the label leads the button's
    // accessible name, which concatenates without a space as "ReviewDefault…") so a "Re-review"
    // in a blurb can't collide.
    await waitFor(() => expect(screen.getByRole('button', { name: /^Review/ })).toBeInTheDocument());
    expect(screen.getByRole('button', { name: /^Reconcile/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^Follow-up/ })).toBeInTheDocument();
    expect(screen.getAllByRole('button')).toHaveLength(3);
    // The customized kind is tagged Custom; the list no longer shows editors/palettes.
    expect(screen.getByText('Custom')).toBeInTheDocument();
  });

  it('names a lens addition row by its lens', async () => {
    vi.spyOn(api, 'fetchPrompts').mockResolvedValue([reviewView, { ...reviewView, kind: 'lens-security', customized: false }]);
    renderWithQuery(
      <MemoryRouter>
        <PromptsSettings />
      </MemoryRouter>,
    );

    expect(await screen.findByRole('button', { name: /^Security lens: your additions/ })).toBeInTheDocument();
    expect(screen.getByText('Checks added under the built-in security lens of every review.')).toBeInTheDocument();
  });

  it('badges only the kind whose shipped default has drifted', async () => {
    vi.spyOn(api, 'fetchPrompts').mockResolvedValue([
      reviewView,
      { ...reconcileView, defaultDrifted: true },
      followupView,
    ]);
    renderWithQuery(
      <MemoryRouter>
        <PromptsSettings />
      </MemoryRouter>,
    );

    await waitFor(() => expect(screen.getByText(/update available/i)).toBeInTheDocument());
    expect(screen.getAllByText(/update available/i)).toHaveLength(1);
  });

  /**
   * L1: the list showed the drift badge on `p.defaultDrifted` alone, with no ownership gate, while
   * `PromptDetail`'s banner is gated on `ownScope`. At a repo scope inheriting a drifted global row,
   * the list showed "Inherited · global" AND "Update available" -- but clicking through offered
   * nothing to act on, since neither of the banner's two actions match a row at that scope.
   */
  it('badges only a drifted row this scope actually owns', async () => {
    vi.spyOn(api, 'fetchPrompts').mockResolvedValue([
      { ...reviewView, scope: 'acme/widgets', inheritedFrom: 'global', defaultDrifted: true },
      { ...reconcileView, scope: 'acme/widgets', inheritedFrom: 'repo', defaultDrifted: true },
      followupView,
    ]);
    renderWithQuery(
      <MemoryRouter initialEntries={['/settings/prompts?scope=acme/widgets']}>
        <PromptsSettings />
      </MemoryRouter>,
    );

    await waitFor(() => expect(screen.getByText(/update available/i)).toBeInTheDocument());
    // Only the repo-owned drifted row shows the badge -- the row inheriting global's drift has
    // nothing at this scope to act on.
    expect(screen.getAllByText(/update available/i)).toHaveLength(1);
  });

  it('distinguishes a repo override from an inherited global at a repository scope', async () => {
    // The exact ambiguity this task exists to remove: at a repo scope, "Custom" alone cannot say
    // whether THIS repo was customized or the row is falling back to the global override.
    vi.spyOn(api, 'fetchPrompts').mockResolvedValue([
      { ...reviewView, scope: 'acme/widgets', inheritedFrom: 'repo', customized: true },
      { ...reconcileView, scope: 'acme/widgets', inheritedFrom: 'global', customized: true },
      { ...followupView, scope: 'acme/widgets', inheritedFrom: 'default', customized: false },
    ]);
    renderWithQuery(
      <MemoryRouter initialEntries={['/settings/prompts?scope=acme/widgets']}>
        <PromptsSettings />
      </MemoryRouter>,
    );

    await waitFor(() => expect(api.fetchPrompts).toHaveBeenCalledWith('acme/widgets'));
    expect(screen.getByText('Custom · this repo')).toBeInTheDocument();
    expect(screen.getByText('Inherited · global')).toBeInTheDocument();
    expect(screen.getByText('Default')).toBeInTheDocument();
  });

  it('carries the URL scope into a kind link so a reload lands back on the same repository', async () => {
    vi.spyOn(api, 'fetchPrompt').mockResolvedValue(reviewView);
    renderWithQuery(
      <MemoryRouter initialEntries={['/settings/prompts?scope=acme/widgets']}>
        <Routes>
          <Route path="/settings/prompts" element={<PromptsSettings />} />
          <Route path="/settings/prompts/:kind" element={<PromptDetail />} />
        </Routes>
      </MemoryRouter>,
    );

    await waitFor(() => expect(screen.getByRole('button', { name: /^Review/ })).toBeInTheDocument());
    fireEvent.click(screen.getByRole('button', { name: /^Review/ }));

    await waitFor(() => expect(api.fetchPrompt).toHaveBeenCalledWith('review', 'acme/widgets'));
  });

  it('re-fetches at the new scope when the picker changes', async () => {
    vi.spyOn(api, 'fetchPromptScopes').mockResolvedValue(['acme/widgets']);
    renderWithQuery(
      <MemoryRouter initialEntries={['/settings/prompts']}>
        <PromptsSettings />
      </MemoryRouter>,
    );

    await waitFor(() => expect(api.fetchPrompts).toHaveBeenCalledWith('*'));
    fireEvent.change(await screen.findByLabelText('Prompt scope'), { target: { value: 'acme/widgets' } });

    await waitFor(() => expect(api.fetchPrompts).toHaveBeenCalledWith('acme/widgets'));
  });
});

describe('Prompt screens on the query cache', () => {
  beforeEach(() => {
    vi.spyOn(api, 'fetchPrompts').mockResolvedValue([reviewView, followupView]);
    vi.spyOn(api, 'fetchPromptScopes').mockResolvedValue([]);
    vi.spyOn(api, 'fetchPrompt').mockResolvedValue(reviewView);
    vi.spyOn(api, 'fetchReviewPage').mockResolvedValue(reviewPage([]));
  });
  const screens = (path: string) => (
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/settings/prompts" element={<PromptsSettings />} />
        <Route path="/settings/prompts/:kind" element={<PromptDetail />} />
      </Routes>
    </MemoryRouter>
  );

  it('shows the prompt list at once when it opens again', async () => {
    const wrapper = queryWrapper();
    const first = renderWithQuery(screens('/settings/prompts'), { wrapper });
    expect(await screen.findByRole('button', { name: /^Review/ })).toBeInTheDocument();
    first.unmount();
    vi.mocked(api.fetchPrompts).mockReturnValue(new Promise(() => {}));
    renderWithQuery(screens('/settings/prompts'), { wrapper });
    expect(screen.getByRole('button', { name: /^Review/ })).toBeInTheDocument();
  });

  // The editor holds its own copy of the text; a cached copy may be out of date.
  it('opens the editor only from a read made on this visit', async () => {
    const wrapper = queryWrapper();
    const first = renderWithQuery(screens('/settings/prompts/review'), { wrapper });
    expect(await screen.findByRole('button', { name: 'Save' })).toBeInTheDocument();
    first.unmount();
    vi.mocked(api.fetchPrompt).mockReturnValue(new Promise(() => {}));
    renderWithQuery(screens('/settings/prompts/review'), { wrapper });
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(screen.getByText('Loading…')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save' })).toBeNull();
  });

  const linked = (path: string) => (
    <MemoryRouter initialEntries={[path]}>
      <Link to="/settings/prompts/review">TEST to review</Link>
      <Link to="/settings/prompts/followup">TEST to followup</Link>
      <Link to="/settings/prompts/review?scope=acme/widgets">TEST to repo review</Link>
      <Routes>
        <Route path="/settings/prompts/:kind" element={<PromptDetail />} />
      </Routes>
    </MemoryRouter>
  );

  // Review of PR 361, M-1: coming back to a prompt is a new visit; its cached copy may be out of date.
  it('opens the editor again only from the read made on the return visit', async () => {
    renderWithQuery(linked('/settings/prompts/review'));
    expect(await screen.findByRole('button', { name: 'Save' })).toBeInTheDocument();
    vi.mocked(api.fetchPrompt).mockReturnValue(new Promise(() => {}));
    fireEvent.click(screen.getByText('TEST to followup'));
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Save' })).toBeNull());
    fireEvent.click(screen.getByText('TEST to review'));
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(screen.queryByRole('button', { name: 'Save' })).toBeNull();
  });

  // Review of PR 361, M-2: a repository's first read that started before a global save must not open the editor
  // with the old inherited text; a read after the save does.
  it('re-reads an inheriting scope whose first read began before a save', async () => {
    let answerOld: (view: api.PromptView) => void = () => {};
    let repoReads = 0;
    vi.mocked(api.fetchPrompt).mockImplementation((_kind, scope) => {
      if (scope !== 'acme/widgets') return Promise.resolve(reviewView);
      repoReads += 1;
      if (repoReads === 1) return new Promise((resolve) => { answerOld = resolve; });
      return Promise.resolve({ ...reviewView, scope: 'acme/widgets', inheritedFrom: 'global', system: 'TEST-new' });
    });
    let saved: (view: api.PromptView) => void = () => {};
    vi.spyOn(api, 'savePrompt').mockReturnValue(new Promise((resolve) => { saved = resolve; }));
    renderWithQuery(linked('/settings/prompts/review'));
    fireEvent.click(await screen.findByRole('button', { name: 'Save' }));
    fireEvent.click(screen.getByText('TEST to repo review'));
    await waitFor(() => expect(repoReads).toBe(1));
    await act(async () => { saved({ ...reviewView, customized: true, system: 'TEST-new' }); });
    await act(async () => { answerOld({ ...reviewView, scope: 'acme/widgets', inheritedFrom: 'global', system: 'TEST-old' }); });
    expect(await screen.findByDisplayValue('TEST-new')).toBeInTheDocument();
    expect(screen.queryByDisplayValue('TEST-old')).toBeNull();
  });

  it('shows a save on the list before the list is read again', async () => {
    vi.spyOn(api, 'savePrompt').mockResolvedValue({ ...reviewView, customized: true, inheritedFrom: 'global' });
    renderWithQuery(screens('/settings/prompts'));
    fireEvent.click(await screen.findByRole('button', { name: /^Review/ }));
    fireEvent.click(await screen.findByRole('button', { name: 'Save' }));
    await waitFor(() => expect(api.savePrompt).toHaveBeenCalled());
    vi.mocked(api.fetchPrompts).mockReturnValue(new Promise(() => {}));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Save' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: /All prompts/ }));
    expect(await screen.findByText('Custom')).toBeInTheDocument();
  });
});

describe('PromptDetail (edit)', () => {
  beforeEach(() => {
    vi.spyOn(api, 'fetchPrompt').mockResolvedValue(reviewView);
  });

  it('loads the kind from the route and renders its variable palette', async () => {
    renderWithQuery(
      <MemoryRouter initialEntries={['/settings/prompts/review']}>
        <Routes>
          <Route path="/settings/prompts/:kind" element={<PromptDetail />} />
        </Routes>
      </MemoryRouter>,
    );
    // The editor heading + the palette chip live on the detail page now.
    await waitFor(() => expect(screen.getByRole('heading', { name: /review/i })).toBeInTheDocument());
    expect(screen.getByRole('button', { name: /\{\{diff\}\}/ })).toBeInTheDocument();
    expect(api.fetchPrompt).toHaveBeenCalledWith('review', '*');
  });
});
