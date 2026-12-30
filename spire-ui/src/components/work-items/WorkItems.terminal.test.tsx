import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { item } from '../../test/decisionPanelFixture';
import * as approvalsApi from './approvalsApi';
import { workKeys } from './workQueries';
import { FakeSocket } from '../../test/fakeSocket';
import * as preparation from './workPreparationApi';
import { operator, note, invalid, waiting, session, needs, button, noActions } from './terminalFixture';

async function visitStopped(key: string) {
  expect(await screen.findByText('No work items match this filter.')).toBeInTheDocument();
  expect(button(/^Needs you/)).toHaveTextContent('0');
  expect(screen.queryByRole('region', { name: 'Needs you' })).toBeNull();
  expect(button(/^Stopped/)).toHaveTextContent('1');
  fireEvent.click(button(/^Stopped/));
  fireEvent.click(await screen.findByRole('link', { name: key }));
  fireEvent.click(await screen.findByText('Full history'));
  noActions();
}

it('stops an invalid plan after label removal and discards a delayed snapshot and the old filtered page', async () => {
  const { client, read } = session(invalid, needs);
  fireEvent.click(await screen.findByRole('link', { name: invalid.issueKey }));
  fireEvent.change(await screen.findByRole('textbox', { name: 'Stop note' }), { target: { value: note } });
  let finish!: (value: api.WorkItemDetail) => void;
  read.mockReturnValueOnce(new Promise(resolve => { finish = resolve; }));
  act(() => { void client.refetchQueries({ queryKey: workKeys.item(item.id) }); });
  expect(client.getQueryData(workKeys.list({ filterId: 'needs-you', offset: 0, repo: '', q: '' }))).toBeDefined();
  fireEvent.click(button('Stop work item'));
  fireEvent.click(button('Confirm stop'));
  await waitFor(() => expect(client.getQueryData(workKeys.item(item.id))).toMatchObject({ workflowStatus: 'stopped' }));
  await act(async () => finish(invalid));
  noActions();
  expect(client.getQueryData(workKeys.list({ filterId: 'needs-you', offset: 0, repo: '', q: '' }))).toBeUndefined();
  fireEvent.click(screen.getByRole('link', { name: /Work items/ }));
  fireEvent.click(await screen.findByRole('button', { name: /^Needs you/ }));
  await visitStopped(invalid.issueKey);
  expect(screen.getByText(/WORK_ITEM_STOPPED/)).toHaveTextContent(operator + ' · ' + note);
});

it('rejects the plan after a profile save from Needs you and refreshes the decision and item without a frame', async () => {
  const { client } = session(waiting, needs + '&decide=' + waiting.id);
  fireEvent.change(await screen.findByLabelText('Decision note', { selector: 'textarea' }), { target: { value: note } });
  fireEvent.click(button('Reject'));
  await screen.findByText(/Rejected the plan decision/);
  expect(approvalsApi.answer).toHaveBeenCalledWith(waiting.gate, expect.any(String), false, note);
  await waitFor(() => expect(client.getQueryData(workKeys.openApproval(item.id))).toEqual([]));
  expect(client.getQueryData(workKeys.item(item.id))).toMatchObject({ workflowStatus: 'stopped' });
  await visitStopped(waiting.issueKey);
  expect(screen.getByText(/GATE_RESOLVED/)).toHaveTextContent(operator);
  expect(screen.getByText(/plan decision: rejected by/)).toBeInTheDocument();
});

it.each(['notice', 'reconnect'])('withdraws a plan decision in a second session on %s', async delivery => {
  const { commit, client } = session(waiting, '/work-items/' + waiting.id + '?decide=1');
  await screen.findByRole('button', { name: 'Reject' });
  FakeSocket.open();
  await waitFor(() => expect(client.isFetching()).toBe(0));
  const trackerReads = vi.mocked(api.getWorkItemTracker).mock.calls.length;
  const evidenceReads = vi.mocked(preparation.preparationEvidence).mock.calls.length;
  if (delivery === 'notice') {
    commit();
    FakeSocket.push({ changed: [waiting.id] });
  } else {
    vi.spyOn(auth, 'ensureServiceSessions').mockResolvedValue(false);
    vi.useFakeTimers();
    try {
      await act(async () => FakeSocket.latest.onclose?.({ code: 1006, reason: '' }));
      commit();
      await act(async () => { vi.advanceTimersByTime(1500); });
      expect(FakeSocket.sockets).toHaveLength(2);
      FakeSocket.open();
    } finally { vi.useRealTimers(); }
  }
  await waitFor(() => expect(client.getQueryData(workKeys.openApproval(item.id))).toEqual([]));
  await waitFor(() => noActions());
  expect(client.getQueryData(workKeys.item(item.id))).toMatchObject({ workflowStatus: 'stopped' });
  expect(api.getWorkItemTracker).toHaveBeenCalledTimes(trackerReads);
  expect(preparation.preparationEvidence).toHaveBeenCalledTimes(evidenceReads);
});

it('discards an initial approval read that predates the rejection notice', async () => {
  let finish!: (value: approvalsApi.Approval[]) => void;
  const pending = new Promise<approvalsApi.Approval[]>(resolve => { finish = resolve; });
  const { commit, client } = session(waiting, needs + '&decide=' + waiting.id, pending);
  await screen.findByText('1 item needs you');
  await waitFor(() => expect(approvalsApi.approvals).toHaveBeenCalledWith(false, waiting.id));
  commit();
  for (let i = 0; i < 5; i++) FakeSocket.push({ changed: [waiting.id] });
  await screen.findByText('No work items match this filter.');
  expect(button(/^Needs you/)).toHaveTextContent('0');
  expect(client.getQueryData(workKeys.openApproval(item.id))).toBeUndefined();
  await act(async () => finish([row]));
  await waitFor(() => expect(client.getQueryData(workKeys.openApproval(item.id))).toEqual([]));
  noActions();
});
