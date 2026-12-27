import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import * as preparation from './workPreparationApi';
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

it.each(['review_fix_head_moved', 'review_fix_already_made', 'review_fix_checks_insufficient', 'review_fix_checks_unlocated', 'review_fix_checks_left', 'review_fix_checks_unreported', 'review_fix_run_failed',
  'review_fix_stopped', 'review_fix_item_limit_reached'])('keeps Stop available after %s', async reason => {
  vi.spyOn(preparation, 'workReviewFixes').mockResolvedValue({ inProgress: false, handedOver: true, stoppable: true, rounds: [] });
  show({ ...handed, reason, events: [{ ...requested, type: 'REVIEW_FIX_HANDED', reason }] });
  expect(await screen.findByRole('button', { name: 'Stop work item' })).toBeDisabled();
  fireEvent.change(screen.getByRole('textbox', { name: 'Stop note' }), { target: { value: 'TEST-check' } });
  expect(screen.getByRole('button', { name: 'Stop work item' })).toBeEnabled();
  expect(screen.queryByRole('button', { name: 'Re-admit under current policy' })).toBeNull();
});
