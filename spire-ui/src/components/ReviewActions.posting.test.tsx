import { afterEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, screen } from '@testing-library/react';
import * as auth from '../auth';
import type { ReviewDetail } from '../api';
import { renderWithQuery } from '../test/queryWrapper';
import ReviewActions from './ReviewActions';

const failure = { reviewId: 'review::TEST-WS/web#7', head: 'abc123', runToken: 'TEST-run', revision: 2 };
const review = {
  id: failure.reviewId, workspace: 'TEST-WS', slug: 'web', pr: 7, sha: failure.head,
  status: 'failed', prState: 'OPEN', postingRetry: failure, providerType: 'github', htmlUrl: '',
} as ReviewDetail;

function session(roles: string[]) {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authenticated: true, authEnabled: true, user: 'TEST', roles });
}

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe('Retry posting', () => {
  it('submits the displayed failure once, separately from paid Re-run, then follows the live detail', async () => {
    session(['spire-admin']);
    let finish!: (response: Response) => void;
    const request = new Promise<Response>((resolve) => { finish = resolve; });
    const fetch = vi.fn().mockReturnValue(request);
    vi.stubGlobal('fetch', fetch);
    const onChanged = vi.fn();
    const view = renderWithQuery(<ReviewActions review={review} onChanged={onChanged} />);
    const retry = await screen.findByRole('button', { name: 'Retry posting' });
    expect(screen.getByRole('button', { name: 'Re-run review' })).toBeEnabled();
    fireEvent.click(retry);
    await screen.findByText('Scheduling…');
    expect(retry).toBeDisabled();
    fireEvent.click(retry);
    expect(fetch).toHaveBeenCalledTimes(1);
    expect(fetch).toHaveBeenCalledWith('/api/reviews/TEST-WS/web/7/retry-posting',
      expect.objectContaining({ method: 'POST', body: JSON.stringify(failure) }));
    finish(new Response(null, { status: 202 }));
    await screen.findByText('Posting scheduled');
    expect(onChanged).toHaveBeenCalledTimes(1);
    view.rerender(<ReviewActions review={{ ...review, status: 'reviewing', postingRetry: null }} onChanged={onChanged} />);
    expect(screen.queryByText('Posting scheduled')).toBeNull();
    expect(screen.queryByText('Retry posting')).toBeNull();
  });

  it('hides recovery from viewers', async () => {
    session(['spire-viewer']);
    await act(async () => { renderWithQuery(<ReviewActions review={review} onChanged={vi.fn()} />); });
    expect(screen.queryByText('Retry posting')).toBeNull();
  });

  it('explains unavailable data and never substitutes a paid request', async () => {
    session(['spire-admin']);
    const failed = { ...review, postingRetry: null, postingUnavailable: 'Saved post is missing.' };
    renderWithQuery(<ReviewActions review={failed} onChanged={vi.fn()} />);
    await screen.findByRole('button', { name: 'Re-run review' });
    expect(screen.getByText('Saved post is missing.')).toBeInTheDocument();
    expect(screen.queryByText('Retry posting')).toBeNull();
  });

  it('surfaces a stale failure and refreshes without retrying the mutation', async () => {
    session(['spire-admin']);
    const fetch = vi.fn().mockResolvedValue(new Response('Refresh this review.', { status: 409 }));
    vi.stubGlobal('fetch', fetch);
    const onChanged = vi.fn();
    renderWithQuery(<ReviewActions review={review} onChanged={onChanged} />);
    fireEvent.click(await screen.findByText('Retry posting'));
    expect(await screen.findByRole('alert')).toHaveTextContent('Refresh this review.');
    expect(fetch).toHaveBeenCalledTimes(1);
    expect(onChanged).toHaveBeenCalledOnce();
  });
});
