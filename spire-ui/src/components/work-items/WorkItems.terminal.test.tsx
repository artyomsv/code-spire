import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
<<<<<<< HEAD
import { item } from '../../test/decisionPanelFixture';
=======
import { createQueryClient } from '../../queryClient';
import { evidence, item, row } from '../../test/decisionPanelFixture';
import { mockListReads } from '../../test/workItemsList';
import { FakeSocket } from '../../test/fakeSocket';
import { openWideWindow } from '../../test/wideWindow';
>>>>>>> spire-base-6f78e3f78a68f662511d15144fade4c6b210200a
import * as approvalsApi from './approvalsApi';
import { workKeys } from './workQueries';
<<<<<<< HEAD
import { FakeSocket } from '../../test/fakeSocket';
import * as preparation from './workPreparationApi';
import { operator, note, invalid, waiting, session, needs, button, noActions } from './terminalFixture';
=======

const operator = 'TEST-admin';
const note = 'Delivered manually';
const invalid: api.WorkItemDetail = { ...item, issueKey: 'TEST-627', reason: 'plan_invalid',
  workflowStatus: 'awaiting_input', appliedLabels: [], preparation: null, gate: null };
const waiting: api.WorkItemDetail = { ...item, issueKey: 'TEST-623', reason: 'policy_changed_requires_new_decision',
  profile: { id: 'TEST-profile', name: 'TEST-saved', version: row.gate.policyRevision + 1 } };

beforeEach(() => {
  mockListReads();
  openWideWindow();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: operator, roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItemTracker').mockRejectedValue(new Error('TEST-tracker offline'));
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue(evidence);
});

function session(initial: api.WorkItemDetail, address: string, firstApproval?: Promise<approvalsApi.Approval[]>) {
  let current = initial;
  function commit() {
    const reason = initial.gate ? 'gate_rejected' : 'work_item_stopped_by_operator';
    const gate: approvalsApi.Gate | null = initial.gate ? { ...initial.gate, state: 'REJECTED',
      version: initial.gate.version + 1, resolver: operator, channel: 'dashboard', note } : null;
    current = { ...initial, gate, reason, revision: initial.revision + 1, workflowStatus: 'stopped',
      events: [{ sequence: 2, phase: 'plan', generation: initial.generation, occurredAt: initial.updatedAt, reason,
        ...(gate ? { type: 'GATE_RESOLVED', resolver: operator, gateState: gate.state }
          : { type: 'WORK_ITEM_STOPPED', operator, note }) }] };
  }
  const read = vi.spyOn(api, 'getWorkItem').mockImplementation(async () => current);
  vi.spyOn(api, 'getWorkItems').mockImplementation(async ({ offset = 0, limit = 50, statuses = [] } = {}) => {
    const items = !statuses.length || statuses.includes(current.workflowStatus) ? [current] : [];
    return { offset, limit, items, total: items.length, counts: { [current.workflowStatus]: 1 } };
  });
  const approvals = vi.spyOn(approvalsApi, 'approvals').mockImplementation(async history =>
    current.gate && (current.gate.state !== 'OPEN') === history ? [{ ...row, issueKey: current.issueKey, gate: current.gate }] : []);
  if (firstApproval) approvals.mockReturnValueOnce(firstApproval);
  vi.spyOn(api, 'stopLand').mockImplementation(async () => { commit(); return { reason: current.reason }; });
  vi.spyOn(approvalsApi, 'answer').mockImplementation(async () => commit());
  const client = createQueryClient();
  render(<QueryClientProvider client={client}><MemoryRouter initialEntries={[address]}>
    <Routes>
      <Route path="/work-items" element={<WorkItems />} />
      <Route path="/work-items/:id" element={<WorkItemDetail />} />
    </Routes>
  </MemoryRouter></QueryClientProvider>);
  return { client, commit, read };
}

const needs = '/work-items?filter=needs-you';
const button = (name: string | RegExp) => screen.getByRole('button', { name });

function noActions() {
  expect(screen.queryByRole('button', { name: /^(Stop work item|Reject|Approve)$/ })).toBeNull();
}
>>>>>>> spire-base-6f78e3f78a68f662511d15144fade4c6b210200a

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
  const { commit, client } = session(waiting, '/work-items/' + waiting.id);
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
