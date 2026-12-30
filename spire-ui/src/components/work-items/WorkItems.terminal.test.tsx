import { QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { createQueryClient } from '../../queryClient';
import { evidence, item, row } from '../../test/decisionPanelFixture';
import { mockListReads } from '../../test/workItemsList';
import { FakeSocket } from '../../test/fakeSocket';
import * as approvalsApi from './approvalsApi';
import { preview, stopped as atLimit } from '../../test/raiseLimitsFixture';
import * as limits from './raiseLimitsApi';
import * as review from './workReviewApi';
import * as preparation from './workPreparationApi';
import WorkItemDetail from './WorkItemDetail';
import WorkItems from './WorkItems';
import { workKeys } from './workQueries';

const operator = 'TEST-admin';
const note = 'Delivered manually';
const invalid: api.WorkItemDetail = { ...item, issueKey: 'TEST-627', reason: 'plan_invalid',
  workflowStatus: 'awaiting_input', appliedLabels: [], preparation: null, gate: null };
const waiting: api.WorkItemDetail = { ...item, issueKey: 'TEST-623', reason: 'policy_changed_requires_new_decision',
  profile: { id: 'TEST-profile', name: 'TEST-saved', version: row.gate.policyRevision + 1 } };

beforeEach(() => {
  mockListReads();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: operator, roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItemTracker').mockRejectedValue(new Error('TEST-tracker offline'));
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue(evidence);
});

function session(initial: api.WorkItemDetail, address: string, firstApproval?: Promise<approvalsApi.Approval[]>) {
  let current = initial;
  let superseded: approvalsApi.Gate | null = null;
  function closeTicket() {
    if (initial.gate?.state === 'OPEN') {
      superseded = { ...initial.gate, state: 'SUPERSEDED', version: initial.gate.version + 1 };
    }
    const reason = 'ticket_closed_externally';
    current = { ...initial, workflowStatus: 'completed', reason, gate: null, limitStop: null, revision: initial.revision + 1,
      events: [...initial.events, { sequence: initial.revision + 1, phase: initial.phase, generation: initial.generation,
        occurredAt: initial.updatedAt, reason, type: 'TICKET_CLOSED_EXTERNALLY' }] };
    FakeSocket.push({ changed: [initial.id] });
  }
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
    history && superseded ? [{ ...row, gate: superseded }] :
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
  return { client, commit, read, closeTicket };
}

const needs = '/work-items?filter=needs-you';
const button = (name: string | RegExp) => screen.getByRole('button', { name });

function noActions() {
  expect(screen.queryByRole('button', { name: /^(Stop work item|Review the plan decision|Reject|Approve)$/ })).toBeNull();
}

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

const explanation = 'The ticket was closed outside the factory.';

it.each([
  ['plan', 'awaiting_input', 'plan_invalid'],
  ['plan', 'suspended', 'human_takeover'],
  ['plan', 'stopped', 'gate_expired'],
  ['review', 'stopped', 'pr_closed_by_human'],
])('moves %s %s (%s) to Finished on a scan notice', async (phase, workflowStatus, reason) => {
  const stopped = workflowStatus === 'stopped';
  const reviewing = phase === 'review';
  vi.spyOn(review, 'workItemReview').mockResolvedValue({ review: null });
  const prior: api.WorkItemDetail = { ...item, phase, workflowStatus, reason, gate: null,
    pullRequest: reviewing ? { number: 901, url: 'https://TEST.example/pull/901', draft: false } : null,
    events: [{ sequence: item.revision, generation: item.generation, occurredAt: item.updatedAt, phase, reason,
      type: reviewing ? 'PULL_REQUEST_CLOSED' : 'WORK_ITEM_REFUSED' }] };
  const { closeTicket } = session(prior, stopped ? '/work-items?filter=stopped' : needs);
  await screen.findByRole('link', { name: prior.issueKey });
  expect(button(stopped ? /^Stopped/ : /^Needs you/)).toHaveTextContent('1');
  closeTicket();
  await screen.findByText('No work items match this filter.');
  expect(button(/^Needs you/)).toHaveTextContent('0');
  expect(button(/^Stopped/)).toHaveTextContent('0');
  expect(button(/^Finished/)).toHaveTextContent('1');
  expect(screen.queryByRole('region', { name: 'Needs you' })).toBeNull();
  fireEvent.click(button(/^Finished/));
  await screen.findByText(explanation);
  expect(screen.getByText('Completed')).toBeInTheDocument();
  expect(screen.queryByLabelText('All phases done')).toBeNull();
  expect(screen.queryByRole('link', { name: /resume|raise limits/i })).toBeNull();
  fireEvent.click(screen.getByRole('link', { name: prior.issueKey }));
  await screen.findByRole('button', { name: 'Re-admit under current policy' });
  expect(screen.getByText('Completed')).toBeInTheDocument();
  expect(screen.getByText(explanation)).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /resume|raise limits/i })).toBeNull();
  expect(button(reviewing ? /^Step 7: Review/ : /^Step 3: Plan/)).toHaveAttribute('aria-current', 'true');
  fireEvent.click(button(/^Step 8: Land, not started/));
  expect(screen.getByText('The ticket closed before this step started.')).toBeInTheDocument();
  if (reviewing) {
    fireEvent.click(button(/^Step 6: Deliver/));
    expect(screen.getByText(/Pull request #901 is closed/)).toBeInTheDocument();
  }
});

it('closes a stale limits form and removes resume as soon as the item completes', async () => {
  vi.spyOn(limits, 'readLimitRaise').mockResolvedValue(preview());
  const { closeTicket } = session(atLimit, '/work-items/' + atLimit.id);
  fireEvent.click(await screen.findByRole('button', { name: 'Raise limits' }));
  await screen.findByRole('button', { name: 'Raise limits and continue' });
  closeTicket();
  await screen.findByText(explanation);
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(screen.queryByRole('button', { name: /resume|raise limits/i })).toBeNull();
});

it('withdraws an open approval from an administrator on external completion', async () => {
  const { client, closeTicket } = session(waiting, '/work-items/' + waiting.id + '?decide=1');
  await screen.findByRole('button', { name: 'Reject' });
  closeTicket();
  await waitFor(() => expect(client.getQueryData(workKeys.openApproval(waiting.id))).toEqual([]));
  await waitFor(() => noActions());
  expect(client.getQueryData(workKeys.item(waiting.id))).toMatchObject({ workflowStatus: 'completed', gate: null });
});

it('withdraws the live decision and refreshes the open detail for a viewer', async () => {
  vi.mocked(auth.fetchMe).mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-viewer', roles: ['spire-viewer'] });
  const { client, closeTicket } = session(waiting, '/work-items/' + waiting.id);
  await screen.findByText('Your decision is needed');
  closeTicket();
  await screen.findByText(explanation);
  expect(client.getQueryData(workKeys.item(waiting.id))).toMatchObject({ workflowStatus: 'completed', gate: null });
  expect(screen.queryByRole('button', { name: /Re-admit|resume|raise limits|Review the plan decision/i })).toBeNull();
});

it('replaces a pending decision with its history even during the first history read', async () => {
  const { client, closeTicket } = session(waiting, needs);
  await screen.findByText('1 item needs you');
  let finish!: (rows: approvalsApi.Approval[]) => void;
  vi.mocked(approvalsApi.approvals).mockReturnValueOnce(new Promise(resolve => { finish = resolve; }));
  fireEvent.click(button('Past decisions'));
  await screen.findByText('Loading past decisions…');
  closeTicket();
  await act(async () => finish([]));
  await screen.findByText('superseded');
  expect(client.getQueryData(workKeys.approvals(true))).toMatchObject([{ gate: { state: 'SUPERSEDED' } }]);
});
