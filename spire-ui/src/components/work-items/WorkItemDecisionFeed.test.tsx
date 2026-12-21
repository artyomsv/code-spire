import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import * as approvalsApi from './approvalsApi';
import * as preparationApi from './workPreparationApi';
import WorkItems from './WorkItems';
import { queryWrapper } from '../../test/queryWrapper';
import { FakeSocket } from '../../test/fakeSocket';
import { item, showDetail, deferred, SIGNED_IN, listOf, BINDING, waitingItem, openGate } from './workItemTestFixture';

// Step 6: a decision opened beside the list follows the item's change notices.
it('locks the plan decision while Stop is pending even when a live read changes the revision', async () => {
  const request = deferred<api.WorkItemOutcome>();
  vi.spyOn(api, 'stopLand').mockReturnValue(request.promise);
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  const current = vi.spyOn(api, 'getWorkItem').mockResolvedValue(waitingItem());
  showDetail();
  fireEvent.change(await screen.findByRole('textbox', { name: 'Stop note' }), { target: { value: 'TEST-manual delivery' } });
  const decision = { name: 'Review the plan decision' };
  expect(screen.getByRole('button', decision)).toBeEnabled();
  fireEvent.click(screen.getByRole('button', { name: 'Stop work item' }));
  fireEvent.click(screen.getByRole('button', { name: 'Confirm stop' }));
  await waitFor(() => expect(screen.getByRole('button', decision)).toBeDisabled());
  current.mockResolvedValue({ ...waitingItem(), revision: 2 });
  fireEvent.click(screen.getByRole('button', { name: 'Refresh workflow' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  expect(screen.getByRole('button', decision)).toBeDisabled();
  expect(await screen.findByRole('textbox', { name: 'Stop note' })).toBeDisabled();
  current.mockResolvedValue({ ...waitingItem(), revision: 3, workflowStatus: 'stopped', gate: null });
  await act(async () => request.resolve({ reason: 'work_item_stopped_by_operator' }));
  await waitFor(() => expect(screen.queryByRole('button', decision)).toBeNull());
  expect(screen.queryByRole('button', { name: 'Stop work item' })).toBeNull();
  expect(api.stopLand).toHaveBeenCalledTimes(1);
});

const answeredCalls = (answered: boolean) => vi.mocked(approvalsApi.approvals).mock.calls.filter(([history]) => history === answered).length;
async function showListWith(address: string, approvals: () => approvalsApi.Approval[]) {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf(item()));
  vi.spyOn(approvalsApi, 'approvals').mockImplementation(async () => approvals());
  vi.spyOn(preparationApi, 'preparationEvidence').mockResolvedValue({ reason: null, detail: null, specification: 'TEST-specification',
    instruction: 'TEST-step', binding: BINDING });
  render(<MemoryRouter initialEntries={[address]}><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  await screen.findByText('TEST-0');
}
/** Opens the feed and waits until the open's re-reads are done, so a later count is the notice's alone. */
async function openFeed() {
  FakeSocket.open();
  await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(2));
  await act(async () => {});
}

it('reads an open decision again when its item changes', async () => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(waitingItem());
  await showListWith('/work-items?decide=TEST-item-0', () => [openGate()]);
  await screen.findByRole('dialog', { name: 'Approve the plan' });
  await openFeed();
  const decisions = answeredCalls(false), items = vi.mocked(api.getWorkItem).mock.calls.length;
  FakeSocket.push({ changed: ['TEST-item-0'] });
  await waitFor(() => expect(answeredCalls(false)).toBe(decisions + 1));
  await waitFor(() => expect(api.getWorkItem).toHaveBeenCalledTimes(items + 1));
});

// The gate was answered on the tracker: the panel must stop offering an answer the server would refuse.
it('hides Approve when a notice closes the decision elsewhere', async () => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(waitingItem());
  let open = true;
  await showListWith('/work-items?decide=TEST-item-0', () => (open ? [openGate()] : []));
  const approve = await screen.findByRole('button', { name: 'Approve' });
  await waitFor(() => expect(approve).toBeEnabled());
  await openFeed();
  open = false;
  FakeSocket.push({ changed: ['TEST-item-0'] });
  expect(await screen.findByText(/This item has no open decision/)).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
});

it('reads past decisions again when an item changes', async () => {
  await showListWith('/work-items?history=1', () => []);
  await screen.findByText('No decision has been answered, expired or replaced yet.');
  await openFeed();
  const past = answeredCalls(true);
  FakeSocket.push({ changed: ['TEST-item-0'] });
  await waitFor(() => expect(answeredCalls(true)).toBe(past + 1));
});

it('keeps the decision on screen when a re-read fails', async () => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValueOnce(waitingItem()).mockRejectedValue(new Error('TEST-item outage'));
  await showListWith('/work-items?decide=TEST-item-0', () => [openGate()]);
  await screen.findByRole('dialog', { name: 'Approve the plan' });
  FakeSocket.open();
  FakeSocket.push({ changed: ['TEST-item-0'] });
  expect(await screen.findByText(/TEST-item outage/)).toBeInTheDocument();
  expect(screen.getByRole('dialog', { name: 'Approve the plan' })).toBeInTheDocument();
});

it('opens on the page the URL names, so Back and a shared link land on the same rows', async () => {
  vi.spyOn(api, 'getWorkItems').mockImplementation(async (offset = 0, limit = 50) => ({ items: [item(offset)], total: 100, offset, limit }));
  render(<MemoryRouter initialEntries={['/?page=2']}><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  expect(await screen.findByText('51–51 of 100')).toBeInTheDocument();
  expect(api.getWorkItems).toHaveBeenLastCalledWith(50, 50, []);
});
