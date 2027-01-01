import { QueryClientProvider } from '@tanstack/react-query';
import { createQueryClient } from '../../queryClient';
import { writeLive } from '../../liveCache';
import { workKeys } from './workQueries';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import * as preparation from './workPreparationApi';
import * as recovery from './resumeApi';
import { reviewPreview } from '../../test/resumeTestData';
import { REVIEW_FIX_REASONS } from './reviewFixReasons';
import WorkItemActions from './WorkItemActions';
import { item } from '../../test/decisionPanelFixture';
import { queryWrapper } from '../../test/queryWrapper';

afterEach(cleanup);
beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
});
const requested = { sequence: 9, type: 'REVIEW_FIX_REQUESTED', reason: 'review_fix_requested', occurredAt: '1970-01-01T00:00:00Z', generation: item.generation };
const handed: gateway.WorkItemDetail = { ...item, phase: 'review', workflowStatus: 'awaiting_input', reason: 'review_fix_run_failed', land: null, events: [requested] };
function show(value: gateway.WorkItemDetail) {
  return render(<WorkItemActions item={value} started={() => 1} changed={vi.fn()} />, { wrapper: queryWrapper() });
}

/** A review fix handed over keeps its pull request open (artyomsv/code-spire#623): Stop ends it, readmit is not offered. */
it('offers Stop with a note, and no readmit, when a review fix handed the item over', async () => {
  vi.spyOn(preparation, 'workReviewFixes').mockResolvedValue({ inProgress: false, handedOver: true, stoppable: true, rounds: [] });
  const stop = vi.spyOn(gateway, 'stopLand').mockResolvedValue({ reason: 'review_fix_stopped_by_operator', detail: null } as never);
  show(handed);
  const button = await screen.findByRole('button', { name: 'Stop work item' });
  expect(button).toBeDisabled();
  expect(screen.getByText('Write a stop note to unlock Stop work item.')).toBeInTheDocument();
  await waitFor(() => expect(screen.queryByRole('button', { name: 'Re-admit under current policy' })).toBeNull());
  fireEvent.change(screen.getByRole('textbox', { name: 'Stop note' }), { target: { value: 'TEST-stop note' } });
  fireEvent.click(button);
  fireEvent.click(screen.getByRole('button', { name: 'Confirm stop' }));
  await waitFor(() => expect(stop).toHaveBeenCalledWith(handed, 'TEST-stop note'));
});

it('does not wait for review fix data to offer Stop', async () => {
  vi.spyOn(preparation, 'workReviewFixes').mockReturnValue(new Promise(() => {}));
  show(handed);
  expect(await screen.findByRole('button', { name: 'Stop work item' })).toBeDisabled();
});

it('asks nothing about a review fix for an item that never began one', () => {
  const read = vi.spyOn(preparation, 'workReviewFixes');
  show({ ...handed, reason: 'phase_failed', events: [] });
  expect(read).not.toHaveBeenCalled();
});

it.each(['review_fix_conflict_run_failed', 'review_fix_head_moved', 'review_fix_already_made', 'review_fix_checks_insufficient', 'review_fix_checks_unlocated', 'review_fix_checks_external', 'review_fix_checks_rerun_refused', 'review_fix_checks_not_restarted', 'review_fix_checks_left', 'review_fix_checks_unreported', 'review_fix_run_failed',
  'review_fix_stopped', 'review_fix_forge_refused', 'review_fix_publication_failed', 'review_fix_item_limit_reached'])('keeps Stop available after %s', async reason => {
  vi.spyOn(preparation, 'workReviewFixes').mockResolvedValue({ inProgress: false, handedOver: true, stoppable: true, rounds: [] });
  show({ ...handed, reason, events: [{ ...requested, type: 'REVIEW_FIX_HANDED', reason }] });
  expect(await screen.findByRole('button', { name: 'Recheck and resume' })).toBeEnabled();
  expect(screen.queryByRole('button', { name: 'Push again' })).toBeNull();
  expect(await screen.findByRole('button', { name: 'Stop work item' })).toBeDisabled();
  fireEvent.change(screen.getByRole('textbox', { name: 'Stop note' }), { target: { value: 'TEST-check' } });
  expect(screen.getByRole('button', { name: 'Stop work item' })).toBeEnabled();
  expect(screen.queryByRole('button', { name: 'Re-admit under current policy' })).toBeNull();
});

it('explains a refusal without offering to retry the build or push', async () => {
  vi.spyOn(preparation, 'workReviewFixes').mockResolvedValue({ inProgress: false, handedOver: true, stoppable: true, rounds: [] });
  show({ ...handed, reason: 'review_fix_forge_refused' });
  expect(await screen.findByRole('button', { name: 'Stop work item' })).toBeDisabled();
  expect(screen.getByText(/forge refused the repair push/)).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /retry build|push again|re-admit/i })).toBeNull();
});

it('sends only the current parked opportunity and follows its withdrawal in the live cache', async () => {
  const client = createQueryClient();
  const view = { inProgress: false, handedOver: true, stoppable: true, rounds: [] };
  const offer = { generation: handed.generation, revision: handed.revision, fixId: 'TEST-round', parkedAttemptId: 'TEST-parked' };
  vi.spyOn(preparation, 'workReviewFixes').mockResolvedValue({ ...view, pushAgain: { ...offer, revision: offer.revision - 1 } });
  const request = vi.spyOn(preparation, 'pushAgain').mockResolvedValue({ reason: 'review_fix_push_again' });
  const changed = vi.fn();
  render(<QueryClientProvider client={client}><WorkItemActions item={{ ...handed, reason: 'review_fix_forge_refused' }}
    started={() => 4} changed={changed} /></QueryClientProvider>);
  expect(await screen.findByRole('button', { name: 'Stop work item' })).toBeDisabled();
  expect(screen.queryByRole('button', { name: 'Push again' })).toBeNull();
  act(() => writeLive(client, workKeys.reviewFixesOf(handed.id, handed.generation), { ...view, pushAgain: offer }));
  expect(screen.getByRole('button', { name: 'Recheck and resume' })).toBeEnabled();
  fireEvent.click(await screen.findByRole('button', { name: 'Push again' }));
  await waitFor(() => expect(changed).toHaveBeenCalledWith(expect.any(String), 4));
  expect(request).toHaveBeenCalledExactlyOnceWith(handed.id, offer);
  act(() => writeLive(client, workKeys.reviewFixesOf(handed.id, handed.generation), view));
  expect(screen.queryByRole('button', { name: 'Push again' })).toBeNull();
});

it.each(['review', 'land'].flatMap(kind => ['a', 'b'].map(head => ({ kind, head }))))(
  'offers one $kind fix retry on the same pull request at head $head', async ({ kind, head }) => {
    const preview = reviewPreview(item.revision);
    preview.phase = 'build';
    preview.runs = { spent: 2, remaining: 1, maxRunsPerItem: 3 };
    preview.targets.workBranch.head = head.repeat(40);
    const retry = preview.choices[0];
    retry.startHead = preview.targets.workBranch.head;
    retry.effects![3].text = `Retry the ${kind} fix with its original targets from the current branch tip.`;
    retry.builds = { immediate: 1, minimum: 1, shortfall: false };
    vi.spyOn(recovery, 'resumePreview').mockResolvedValue(preview);
    const post = vi.spyOn(recovery, 'resumeSuspended').mockResolvedValue({ reason: 'phase_started' });
    vi.spyOn(preparation, 'workReviewFixes').mockResolvedValue({ inProgress: true, handedOver: false, stoppable: true, rounds: [] });
    show({ ...handed, phase: 'build', workflowStatus: 'suspended', reason: 'human_takeover',
      events: kind === 'review' ? [requested] : [{ ...requested, type: 'LAND_FIX_REQUESTED' }] });
    if (kind === 'review') expect(await screen.findByRole('button', { name: 'Stop work item' })).toBeDisabled();
    expect(screen.queryByRole('button', { name: 'Re-admit under current policy' })).toBeNull();
    fireEvent.click(await screen.findByRole('button', { name: 'Recheck and resume' }));
    fireEvent.click(await screen.findByRole('radio', { name: 'Continue' }));
    const dialog = screen.getByRole('dialog');
    for (const text of ['Pull request #901', '1 build that uses 1 repair', retry.effects![3].text, head.repeat(40)])
      expect(dialog).toHaveTextContent(text);
    expect(dialog).not.toHaveTextContent('retries step');
    fireEvent.change(screen.getByLabelText('Why are you resuming it?'), { target: { value: 'TEST-retry' } });
    fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
    await waitFor(() => expect(post).toHaveBeenCalledWith(item.id, { choice: 'CONTINUE', expectedRevision: item.revision,
      binding: preview.binding, note: 'TEST-retry' }));
  });

it.each([true, false])('offers suspended fix review only with publication proof (%s)', async publishedReview => {
  const read = vi.spyOn(preparation, 'workReviewFixes').mockResolvedValue({
    inProgress: true, handedOver: false, stoppable: true, rounds: [], publishedReview,
  });
  show({ ...handed, workflowStatus: 'suspended', reason: 'human_takeover' });
  await screen.findByRole('button', { name: 'Stop work item' });
  // Stop does not wait for the review fix data, and the resume button depends on it.
  await waitFor(() => expect(read).toHaveBeenCalled());
  await act(async () => { await read.mock.results[0].value; });
  await waitFor(() => expect(!!screen.queryByRole('button', { name: 'Recheck and resume' })).toBe(publishedReview));
  expect(screen.queryByRole('button', { name: 'Re-admit under current policy' })).toBeNull();
});

it.each([
  ['review_fix_already_made', REVIEW_FIX_REASONS.review_fix_already_made],
  ['review_fix_item_limit_reached', REVIEW_FIX_REASONS.review_fix_item_limit_reached],
  ['unknown_refusal', 'Could not recheck this item (HTTP 409).'],
])('shows only the operator message when Recheck refuses with %s', async (reason, message) => {
  vi.spyOn(preparation, 'workReviewFixes').mockResolvedValue({ inProgress: false, handedOver: true, stoppable: true, rounds: [] });
  const post = vi.spyOn(auth, 'apiFetch').mockResolvedValueOnce(new Response(JSON.stringify({ reason }), { status: 409 }));
  const checksLeft = 'review_fix_checks_left';
  show({ ...handed, reason: checksLeft, events: [{ ...requested, type: 'REVIEW_FIX_HANDED', reason: checksLeft }] });
  fireEvent.click(await screen.findByRole('button', { name: 'Recheck and resume' }));
  expect((await screen.findByRole('alert')).textContent).toBe(message);
  expect(post).toHaveBeenCalledWith(`/api/work-items/${encodeURIComponent(handed.id)}/resume`, expect.objectContaining({
    method: 'POST', body: JSON.stringify({ expectedRevision: handed.revision, readmit: false }),
  }));
});
