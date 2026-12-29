import { fireEvent, screen, waitFor } from '@testing-library/react';
import { Link, MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import * as api from '../api';
import { renderWithQuery } from '../test/queryWrapper';
import { renderList, where } from '../test/renderReviewsList';
import { reviewPage } from '../test/reviewPage';
import { reviewSummary as summary } from '../test/reviewSummary';
import ReviewsList from './ReviewsList';

describe('ReviewsList — merged and closed pull requests', () => {
  it('asks for open pull requests only until the box is checked, and keeps the choice in the URL', async () => {
    const read = await renderList([summary()], '/?page=2', { total: 60, offset: 50 });
    expect(where()).toBe('?page=2');
    expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ openOnly: true }));

    fireEvent.click(screen.getByLabelText('Show merged and closed'));

    expect(where()).toBe('?closed=1');
    await waitFor(() => expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ openOnly: false, offset: 0 })));
  });

  it('offers them when no open pull request matches, and keeps the search', async () => {
    await renderList([], '/?q=784');

    fireEvent.click(screen.getByRole('button', { name: 'Look in merged and closed too' }));

    expect(where()).toBe('?q=784&closed=1');
    expect(await screen.findByText('No reviews match.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Look in merged and closed too' })).not.toBeInTheDocument();
  });

  it('restores every filter from the URL', async () => {
    const read = await renderList([summary()], '/?q=784&repo=github%3ATEST-WS%2FTEST-REPO&filter=failed&closed=1&archived=1');

    expect(screen.getByLabelText('Filter reviews')).toHaveValue('784');
    expect(screen.getByLabelText('Show merged and closed')).toBeChecked();
    expect(screen.getByLabelText('Show archived')).toBeChecked();
    expect(screen.getByRole('button', { name: /^Needs attention/ })).toHaveAttribute('aria-pressed', 'true');
    expect(read).toHaveBeenLastCalledWith(expect.objectContaining({
      q: '784', repo: 'github:TEST-WS/TEST-REPO', filter: 'failed', openOnly: false, includeArchived: true,
    }));
  });

  it('says Loading, not that nothing matches, until the wider search is answered', async () => {
    const read = await renderList([], '/?q=784');
    read.mockReturnValue(new Promise(() => {}));

    fireEvent.click(screen.getByRole('button', { name: 'Look in merged and closed too' }));

    expect(await screen.findByText('Loading…')).toBeInTheDocument();
    expect(screen.queryByText(/match\.$/)).not.toBeInTheDocument();
  });

  it('does not say that nothing matches on a page past the end', async () => {
    const read = vi.spyOn(api, 'fetchReviewPage').mockImplementation((params) =>
      params.offset === 100 ? Promise.resolve(reviewPage([], { total: 60, offset: 100 })) : new Promise(() => {}));
    renderWithQuery(<MemoryRouter initialEntries={['/?page=3']}><ReviewsList /></MemoryRouter>);

    await waitFor(() => expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ offset: 50 })));
    expect(screen.getByText('Loading…')).toBeInTheDocument();
    expect(screen.queryByText(/match\.$/)).not.toBeInTheDocument();
  });

  it('moves back from a page past the end that is already cached with the same total', async () => {
    const read = vi.spyOn(api, 'fetchReviewPage').mockImplementation((params) =>
      Promise.resolve(reviewPage(params.offset === 100 ? [] : [summary()], { total: 60, offset: params.offset })));
    renderWithQuery(<MemoryRouter initialEntries={['/?page=3']}><ReviewsList /><Link to="/?page=3">TEST page 3</Link></MemoryRouter>);
    expect(await screen.findByText('#1')).toBeInTheDocument();
    read.mockClear();

    fireEvent.click(screen.getByRole('link', { name: 'TEST page 3' }));

    await waitFor(() => expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ offset: 50 })));
    expect(await screen.findByText('#1')).toBeInTheDocument();
  });

  it('names the closed filter Stopped, and a saved link still selects it', async () => {
    await renderList([summary({ status: 'cancelled' })], '/?filter=closed', {
      counts: { all: 9, reviewing: 0, completed: 6, failed: 0, closed: 3 },
    });

    expect(screen.getByRole('button', { name: 'Stopped 3' })).toHaveAttribute('aria-pressed', 'true');
  });
});

describe('fetchReviewPage', () => {
  afterEach(() => { vi.unstubAllGlobals(); });

  it.each([{ openOnly: true, sent: 'true' }, { openOnly: false, sent: null }])('sends openOnly=$openOnly as $sent', async ({ openOnly, sent }) => {
    const fetched = vi.fn((_url: string) => Promise.resolve({ ok: true, status: 200, json: async () => reviewPage([]) }));
    vi.stubGlobal('fetch', fetched);

    await api.fetchReviewPage({ offset: 0, limit: 50, filter: 'all', q: '', includeArchived: false, openOnly, repo: '' });

    expect(new URL(String(fetched.mock.calls[0][0]), 'http://example.invalid').searchParams.get('openOnly')).toBe(sent);
  });
});
