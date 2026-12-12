import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import ReviewActions from './ReviewActions';
import * as auth from '../auth';
import type { Me } from '../auth';
import type { ReviewDetail, ReviewStatus } from '../api';

/**
 * Stop review (spired.dev #468): offered to an admin while a review is in progress, a merged pull request's
 * included, confirmed in the page first, and the API's refusal is shown where the operator pressed it.
 */

const ADMIN: Me = {
  authEnabled: true,
  authenticated: true,
  user: 'TEST-OPERATOR',
  roles: ['spire-viewer', 'spire-admin'],
};

const VIEWER: Me = { ...ADMIN, roles: ['spire-viewer'] };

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
    prState: 'OPEN',
    archivedAt: null,
    ...over,
  }) as unknown as ReviewDetail;

const stopButton = () => screen.queryByRole('button', { name: /stop review/i });

/** Archive is admin-only and status-independent, so its arrival proves the admin gate has opened. */
async function renderActions(status: ReviewStatus, over: Partial<ReviewDetail> = {}, onChanged = vi.fn()) {
  render(<ReviewActions review={review(status, over)} onChanged={onChanged} />);
  await screen.findByRole('button', { name: /archive review/i });
}

describe('ReviewActions — Stop review', () => {
  beforeEach(() => {
    vi.spyOn(auth, 'fetchMe').mockResolvedValue(ADMIN);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it.each(['reviewing', 'waiting_for_checks'] as const)('offers Stop while the review is %s', async (status) => {
    await renderActions(status);

    expect(stopButton()).toBeInTheDocument();
  });

  it('offers Stop on a merged pull request stuck reviewing: the #468 shape', async () => {
    await renderActions('reviewing', { prState: 'MERGED' });

    expect(stopButton()).toBeInTheDocument();
  });

  it.each(['completed', 'failed', 'cancelled', 'refused', 'skipped'] as const)(
    'withholds Stop from a %s review',
    async (status) => {
      await renderActions(status);

      expect(stopButton()).not.toBeInTheDocument();
    },
  );

  it('offers Cancel restart on a failed review that restarts by itself', async () => {
    const fetchSpy = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetchSpy);
    const onChanged = vi.fn();
    const restart = { state: 'scheduled', number: 1, maximum: 3, dueAt: '1970-01-01T00:00:00Z', endReason: null } as const;
    await renderActions('failed', { restart }, onChanged);

    expect(stopButton()).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Cancel restart' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel restart' }));

    await vi.waitFor(() => expect(onChanged).toHaveBeenCalled());
    expect(String(fetchSpy.mock.calls[0][0])).toMatch(/\/stop$/);
  });

  it.each(['starting', 'ended'] as const)('withholds Cancel restart once the restart is %s', async (state) => {
    const restart = { state, number: 1, maximum: 3, dueAt: '1970-01-01T00:00:00Z', endReason: null };
    await renderActions('failed', { restart });

    expect(screen.queryByRole('button', { name: 'Cancel restart' })).not.toBeInTheDocument();
  });

  it('withholds Stop from a viewer', async () => {
    vi.spyOn(auth, 'fetchMe').mockResolvedValue(VIEWER);
    render(<ReviewActions review={review('reviewing')} onChanged={vi.fn()} />);
    await screen.findByRole('link', { name: /open in/i });

    expect(stopButton()).not.toBeInTheDocument();
  });

  it('asks first, and Cancel sends nothing', async () => {
    const fetchSpy = vi.fn();
    vi.stubGlobal('fetch', fetchSpy);
    await renderActions('reviewing');

    fireEvent.click(stopButton()!);
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: /^cancel$/i }));

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(fetchSpy).not.toHaveBeenCalled();
  });

  it('stops the review on confirm and reloads the page', async () => {
    const fetchSpy = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetchSpy);
    const onChanged = vi.fn();
    await renderActions('reviewing', {}, onChanged);

    fireEvent.click(stopButton()!);
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: /^stop review$/i }));

    await vi.waitFor(() => expect(onChanged).toHaveBeenCalled());
    expect(String(fetchSpy.mock.calls[0][0])).toMatch(/\/api\/reviews\/TEST-WS\/TEST-REPO\/1\/stop$/);
    expect(fetchSpy.mock.calls[0][1]).toMatchObject({ method: 'POST' });
  });

  it('shows the refusal when the review finished after the page loaded', async () => {
    const reason = 'This review is not in progress, so there is nothing to stop.';
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(reason, { status: 409 })));
    await renderActions('reviewing');

    fireEvent.click(stopButton()!);
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: /^stop review$/i }));

    expect(await within(dialog).findByText(reason)).toBeInTheDocument();
  });
});
