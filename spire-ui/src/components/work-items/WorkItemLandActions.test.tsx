import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import type { WorkItemDetail as Detail } from '../../api';
import { detail, showDetail, deliveredExecution, readmitOffered } from './workItemTestFixture';

function landView(state: string, handedOver: boolean, stoppable: boolean): NonNullable<Detail['land']> {
  return { state, reason: null, message: null, checks: null, method: 'merge', ticketRule: 'comment', branchDeleted: null, note: null,
    attempt: 0, attemptsAllowed: 3, fixInProgress: false, handedOver, stoppable };
}
function handedItem(reason = 'land_blocked'): Detail {
  return { ...detail(), phase: 'land', workflowStatus: 'awaiting_input', reason, progress: { execution: deliveredExecution(false) },
    land: { ...landView('handed', true, true), reason } };
}
async function showHanded(reason = 'land_blocked', selection: Partial<Detail> = {}) {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...handedItem(reason), ...selection });
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: 'TEST-body', trackerStatus: 'open' });
  showDetail();await screen.findByText('TEST-title');await act(async () => {});
}
it.each<[string, string, RegExp]>([
  ['no_eligible_label', '', /No eligible label selects a profile/],
  ['policy_clamped', 'off', /Land is off for this item/],
  ['policy_selected', 'auto_if_green', /Automatic land alone/],
])('explains the %s restriction with land mode %s and offers both actions', async (policyReason, mode, message) => {
  await showHanded('land_policy_changed', { policyReason, effectiveModes: mode ? { LAND: mode } : {},
    land: landView('not_started', true, true) });
  expect(screen.getByText(message)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Retry land' })).toBeDisabled();
  expect(screen.getByRole('button', { name: 'Stop land' })).toHaveAccessibleDescription('Write a stop note to unlock Stop land.');
  expect(screen.queryByRole('button', { name: 'Recheck and resume' })).toBeNull();
  expect(screen.queryByText(/after land was approved/i)).toBeNull();
});
it('handed item shows Retry land and not Recheck', async () => {
  vi.spyOn(api, 'retryLand').mockResolvedValue({ reason: 'approval_required' });
  await showHanded();
  expect(screen.queryByRole('button', { name: 'Recheck and resume' })).toBeNull();
  const retry = screen.getByRole('button', { name: 'Retry land' });expect(retry).toBeDisabled();
  fireEvent.change(screen.getByLabelText('Land note', { selector: 'textarea' }), { target: { value: 'TEST-the code owners approved' } });
  expect(retry).toBeEnabled();fireEvent.click(retry);
  await waitFor(() => expect(api.retryLand).toHaveBeenCalledWith(handedItem(), 'TEST-the code owners approved'));
});
it('handed item offers Stop with the note', async () => {
  vi.spyOn(api, 'stopLand').mockResolvedValue({ reason: 'land_stopped_by_operator' });
  await showHanded();
  const stop = screen.getByRole('button', { name: 'Stop land' });expect(stop).toBeDisabled();
  fireEvent.change(screen.getByLabelText('Stop note', { selector: 'textarea' }), { target: { value: 'TEST-merging it by hand' } });
  fireEvent.click(stop);
  fireEvent.click(screen.getByRole('button', { name: 'Confirm stop' }));
  await waitFor(() => expect(api.stopLand).toHaveBeenCalledWith(handedItem(), 'TEST-merging it by hand'));
});
it('keeps Retry land and Stop notes independent', async () => {
  await showHanded();
  const stop = screen.getByRole('button', { name: 'Stop land' });
  const retry = screen.getByRole('button', { name: 'Retry land' });
  expect(retry).toHaveAccessibleDescription('Write a land note to unlock Retry land.');
  fireEvent.change(screen.getByRole('textbox', { name: 'Land note' }), { target: { value: 'TEST-approved' } });
  expect(retry).toBeEnabled();
  expect(stop).toBeDisabled();
  expect(screen.queryByText('Write a land note to unlock Retry land.')).toBeNull();
});
it('names only Stop work item in the hint when Retry land is not offered', async () => {
  await readmitOffered({ ...detail(), phase: 'land', workflowStatus: 'not_eligible', reason: 'land_off', progress: { execution: deliveredExecution(false) },
    land: landView('not_started', false, true) });
  expect(screen.getByRole('button', { name: 'Stop work item' })).toHaveAccessibleDescription('Write a stop note to unlock Stop work item.');
});
// Review of slice 9: land unavailable on this forge or for this repository has no other way on, and once land is off
// the item is not eligible at land with its pull request still open. Stop ends either; Retry land follows only a hand-off.
it('offers Stop work item but not Retry land while land is unavailable', async () => {
  expect(await readmitOffered({ ...detail(), phase: 'land', workflowStatus: 'capability_unavailable', reason: 'land_capability_unavailable', progress: { execution: deliveredExecution(false) },
    land: landView('not_started', false, true) })).toBe(false);
  expect(screen.getByRole('button', { name: 'Stop work item' })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Retry land' })).toBeNull();
});
it('offers Stop work item and no re-admission at land once land is off', async () => {
  expect(await readmitOffered({ ...detail(), phase: 'land', workflowStatus: 'not_eligible', reason: 'land_off', progress: { execution: deliveredExecution(false) },
    land: landView('not_started', false, true) })).toBe(false);
  expect(screen.getByRole('button', { name: 'Stop work item' })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Retry land' })).toBeNull();
});
// Review of the branch: the hand-off reasons are the server's. A reason the screen has no copy of still offers Retry land.
it('offers Retry land for any reason the server says handed the item over', async () => {
  await showHanded('TEST-land-future-reason');
  expect(screen.getByRole('button', { name: 'Retry land' })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Recheck and resume' })).toBeNull();
});
it('offers Stop work item but not Retry land while land waits for checks', async () => {
  expect(await readmitOffered({ ...detail(), phase: 'land', workflowStatus: 'active', reason: 'phase_started', progress: { execution: deliveredExecution(false) },
    land: landView('waiting_checks', false, true) })).toBe(false);
  expect(screen.getByRole('button', { name: 'Stop work item' })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Retry land' })).toBeNull();
});
it('offers Stop work item once the merge was sent', async () => {
  await readmitOffered({ ...detail(), phase: 'land', workflowStatus: 'active', reason: 'phase_started', progress: { execution: deliveredExecution(false) },
    land: landView('uncertain', false, false) });
  expect(screen.getByRole('button', { name: 'Stop work item' })).toBeInTheDocument();
});
it('still offers re-admission for a completed item that did not land', async () => {
  expect(await readmitOffered({ ...detail(), phase: 'complete', workflowStatus: 'completed', reason: 'all_phases_completed', progress: { execution: deliveredExecution(false) } })).toBe(true);
});
