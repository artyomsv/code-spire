import { cleanup, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import type { WorkItemDetail as Detail } from '../../api';
import { FakeSocket } from '../../test/fakeSocket';
import { detail, trackerAnswers, showTitledDetail } from './workItemDetailFixture';

afterEach(cleanup);
beforeEach(() => {
  vi.clearAllMocks();
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
});

const review = (reason: string, postNextAttemptAt: string | null = null): Detail =>
  ({ ...detail(), phase: 'review', workflowStatus: 'active', reason, postNextAttemptAt });
const first = '2099-12-24T12:01:00Z';
const later = '2099-12-24T12:02:00Z';
const deadline = () => document.querySelector('.work-reason time');

async function showPostingWait() {
  const read = vi.spyOn(api, 'getWorkItem').mockResolvedValue(review('review_post_pacing', first));
  trackerAnswers();
  await showTitledDetail();
  FakeSocket.open();
  await waitFor(() => expect(read).toHaveBeenCalledTimes(2));
  expect(await screen.findByText(/Waiting between parts/)).toHaveTextContent('Next posting attempt');
  expect(deadline()).toHaveAttribute('datetime', first);

  return (value: Detail) => {
    read.mockResolvedValue(value);
    FakeSocket.push({ changed: [value.id] });
  };
}

it('refreshes the deadline and wait reason from the live feed', async () => {
  const refresh = await showPostingWait();
  refresh(review('review_post_pacing', later));
  await waitFor(() => expect(deadline()).toHaveAttribute('datetime', later));
  refresh(review('review_post_content_creation', later));
  await screen.findByText(/temporarily limited content creation/);
  refresh(review('review_post_backoff', later));
  await screen.findByText(/next automatic retry/);
  expect(deadline()).toHaveAttribute('datetime', later);
  expect(api.getWorkItemTracker).toHaveBeenCalledTimes(1);
});

for (const [reason, words] of [
  ['review_in_progress', /reviewing this build now/],
  ['review_waiting_for_checks', /checks to pass on the repaired commit/],
  ['review_post_failed', /available for recovery/],
  ['review_post_unavailable', /round is ineligible or the saved review is missing or unreadable/],
  ['review_head_not_observed', /do not both cover this build/],
] as const) {
  it(`clears the posting deadline on ${reason}`, async () => {
    const refresh = await showPostingWait();
    refresh(review(reason));
    await screen.findByText(words);
    expect(deadline()).toBeNull();
  });
}

it('clears the posting deadline when the work item advances to land', async () => {
  const refresh = await showPostingWait();
  refresh({ ...review('TEST-review-complete'), phase: 'land' });
  await screen.findByText('TEST-review-complete');
  expect(deadline()).toBeNull();
  expect(api.getWorkItemTracker).toHaveBeenCalledTimes(1);
});
