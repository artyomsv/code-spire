import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import ReviewActions from './ReviewActions';
import * as auth from '../auth';
import type { Me } from '../auth';
import type { ReviewDetail, ReviewStatus } from '../api';

/** Re-run as full review (round-aware re-review slice 4): offered where Re-run is, and posts to /rerun-full once. */

const ADMIN: Me = {
  authEnabled: true,
  authenticated: true,
  user: 'TEST-OPERATOR',
  roles: ['spire-viewer', 'spire-admin'],
};

/** Self-labelling fixture (TEST-*); ReviewActions reads only these fields. */
const review = (status: ReviewStatus, over: Partial<ReviewDetail> = {}): ReviewDetail =>
  ({
    id: 'review::TEST-WS/TEST-REPO#1',
    workspace: 'TEST-WS',
    slug: 'TEST-REPO',
    repo: 'TEST-REPO',
    pr: 1,
    htmlUrl: 'https://example.invalid/TEST-WS/TEST-REPO/pull/1',
    providerType: 'github',
    status,
    archivedAt: null,
    ...over,
  }) as unknown as ReviewDetail;

async function renderActions(status: ReviewStatus, onChanged = vi.fn(), over: Partial<ReviewDetail> = {}) {
  render(<ReviewActions review={review(status, over)} onChanged={onChanged} />);
  await screen.findByRole('button', { name: /archive review/i });
}

const fullButton = () => screen.queryByRole('button', { name: 'Re-run as full review' });

describe('ReviewActions — Re-run as full review', () => {
  beforeEach(() => {
    vi.spyOn(auth, 'fetchMe').mockResolvedValue(ADMIN);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('is offered on a completed review of an open pull request', async () => {
    await renderActions('completed');

    expect(fullButton()).toBeInTheDocument();
  });

  it('is withheld while a review is in progress, as Re-run is', async () => {
    await renderActions('reviewing');

    expect(fullButton()).not.toBeInTheDocument();
  });

  it('is withheld from a merged pull request', async () => {
    await renderActions('completed', vi.fn(), { prState: 'MERGED' });

    expect(fullButton()).not.toBeInTheDocument();
  });

  it('posts to rerun-full once after the confirmation, then reloads', async () => {
    const fetch = vi.fn().mockResolvedValue(new Response('{}', { status: 200 }));
    vi.stubGlobal('fetch', fetch);
    const onChanged = vi.fn();
    await renderActions('completed', onChanged);

    fireEvent.click(fullButton()!);
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText(/Open and declined findings are kept/)).toBeInTheDocument();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Re-run as full review' }));

    await vi.waitFor(() => expect(onChanged).toHaveBeenCalledTimes(1));
    const posts = fetch.mock.calls.filter(([url]) => String(url).endsWith('/rerun-full'));
    expect(posts).toHaveLength(1);
    expect(String(posts[0][0])).toContain('/api/reviews/TEST-WS/TEST-REPO/1/rerun-full');
    expect(posts[0][1]).toMatchObject({ method: 'POST' });
  });
});
