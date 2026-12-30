import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { Link, MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import type { WorkItemDetail as Detail } from '../../api';
import * as approvalsApi from './approvalsApi';
import * as preparationApi from './workPreparationApi';
import WorkItems from './WorkItems';
import WorkItemDetail from './WorkItemDetail';
import { queryWrapper } from '../../test/queryWrapper';
import { FakeSocket } from '../../test/fakeSocket';
import { openWideWindow } from '../../test/wideWindow';
import { SIGNED_IN, item, listOf, mockListReads, showList } from '../../test/workItemsList';

// A decision replaced while the operator reads it: the list's dialog and the item's history.
let desktop: ReturnType<typeof openWideWindow>;
beforeEach(() => {
  mockListReads();
  desktop = openWideWindow();
});

const BINDING = 'TEST-binding';
function detail(): Detail {
  return { ...item(), effectiveModes: { PLAN: 'approve' }, admittedModes: { PLAN: 'approve' }, policyReason: 'policy_clamped',
    ceiling: item().profile, appliedLabels: [], ignoredLabels: [], events: [] };
}
function prepared(): NonNullable<Detail['preparation']> {
  const artifact = (key: string) => ({ sha256: key.repeat(64).slice(0, 64), location: { ref: { type: 'GITHUB', origin: 'https://TEST.example', projectId: 'TEST-project', issueId: key }, issueKey: key, link: `https://TEST.example/${key}` } });
  return { specification: artifact('71'), plan: artifact('72'), baseBranch: 'main', baseCommit: 'c'.repeat(40), harness: 'TEST-harness', model: 'TEST-model', registeredBy: 'TEST-operator' };
}
const openGate = (): approvalsApi.Approval => ({ workItemId: 'TEST-item-0', issueKey: 'TEST-0', gate: { id: 'TEST-gate', version: 1, state: 'OPEN', phase: 'plan',
  generation: 1, itemRevision: 1, policyRevision: 1, artifact: BINDING, openedAt: '2026-09-13T12:00:00Z', expiresAt: '2999-01-01T00:00:00Z', resolver: null, channel: null, note: null } });
const waitingItem = (): Detail => ({ ...detail(), phase: 'plan', workflowStatus: 'waiting_approval', preparation: prepared(), gate: openGate().gate });
function showDetail() {
  render(<MemoryRouter initialEntries={['/work-items/TEST-item-0']}><Routes>
    <Route path="/work-items/:id" element={<WorkItemDetail />} />
  </Routes></MemoryRouter>, { wrapper: queryWrapper() });
}
async function showListWith(address: string, approvals: () => approvalsApi.Approval[]) {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf(item()));
  vi.spyOn(approvalsApi, 'approvals').mockImplementation(async () => approvals());
  vi.spyOn(preparationApi, 'preparationEvidence').mockResolvedValue({ reason: null, detail: null, specification: 'TEST-specification',
    instruction: 'TEST-step', binding: BINDING });
  showList(address);
  await screen.findByText('TEST-0');
}
/** Opens the feed and waits until the open's re-reads are done. */
async function openFeed() {
  FakeSocket.open();
  await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(2));
  await act(async () => {});
}
const answeredCalls = (answered: boolean) => vi.mocked(approvalsApi.approvals).mock.calls.filter(([history]) => history === answered).length;

it('requires a new review if a live notice replaces the gate while an answer is in flight', async () => {
  let approval = openGate();
  vi.spyOn(api, 'getWorkItem').mockImplementation(async () => ({ ...waitingItem(), gate: approval.gate }));
  let refuse!: (error: Error) => void;
  vi.spyOn(approvalsApi, 'answer').mockReturnValue(new Promise<void>((_, reject) => { refuse = reject; }));
  await showListWith('/work-items?decide=TEST-item-0', () => [approval]);
  const approve = await screen.findByRole('button', { name: 'Approve' });
  await openFeed();
  await waitFor(() => expect(approve).toBeEnabled());
  const note = () => screen.getByLabelText('Decision note', { selector: 'textarea' });
  fireEvent.change(note(), { target: { value: 'TEST-first' } });
  fireEvent.click(approve);
  approval = { ...approval, gate: { ...approval.gate, id: 'TEST-fresh' } };
  FakeSocket.push({ changed: ['TEST-item-0'] });
  const review = await screen.findByRole('button', { name: 'Review the new plan decision' });
  expect(review).toBeDisabled();
  await act(async () => refuse(new approvalsApi.DecisionConflict('TEST-refused', 'gate_changed')));
  await waitFor(() => expect(review).toBeEnabled());
  expect(screen.getByText('TEST-refused')).toBeInTheDocument();
  fireEvent.click(review);
  expect(note()).toHaveValue('');
  expect(screen.queryByText('TEST-refused')).toBeNull();
});

it('shows the superseded reason in history alongside the current verify decision', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  const gate = { ...openGate().gate, id: 'TEST-replacement', phase: 'verify' };
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...detail(), phase: 'verify', workflowStatus: 'waiting_approval',
    reason: 'verify_unverified', gate, events: [
      { sequence: 1, type: 'GATE_SUPERSEDED', reason: 'labels_changed_requires_new_decision', occurredAt: item().updatedAt },
      { sequence: 2, type: 'GATE_OPENED', reason: 'verify_unverified', occurredAt: item().updatedAt },
    ] });
  vi.spyOn(approvalsApi, 'approvals').mockResolvedValue([{ ...openGate(), gate }]);
  showDetail();
  expect(await screen.findByRole('button', { name: 'Stop' })).toBeEnabled();
  fireEvent.click(screen.getByText('Full history'));
  expect(screen.getByText(/GATE_SUPERSEDED/)).toHaveTextContent('labels or the people who applied them');
  expect(screen.queryByText(/Re-admit under current policy/)).toBeNull();
});

// A decision opens beside the list, from the row that needs it; approving never needs a second page.
it('offers an open decision from its row in a dialog and on the item page', async () => {
  const waiting = { ...item(), workflowStatus: 'waiting_approval', phase: 'plan', gate: { id: 'TEST-gate', version: 1, state: 'OPEN' as const, phase: 'plan', generation: 1,
    itemRevision: 1, policyRevision: 1, artifact: null, openedAt: '2026-09-13T12:00:00Z', expiresAt: '2999-01-01T00:00:00Z', resolver: null, channel: null, note: null } };
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [waiting], total: 1, offset: 0, limit: 50 });
  showList();
  expect(await screen.findByRole('link', { name: 'Review the plan decision' })).toHaveAttribute('href', '/work-items?filter=needs-you&decide=TEST-item-0');
  expect(screen.getByRole('link', { name: 'Open the plan' })).toHaveAttribute('href', '/work-items/TEST-item-0?step=plan');
});

// A phone has no room for the dialog, so the address of one leads to the page; a window made narrow later keeps the note.
it('opens the item page for a decision address in a narrow window', async () => {
  vi.mocked(window.matchMedia).mockRestore();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf(item()));
  render(<MemoryRouter initialEntries={['/work-items?decide=TEST-item-0']}><Routes>
    <Route path="/work-items" element={<WorkItems />} />
    <Route path="/work-items/:id" element={<p>TEST-item page</p>} />
  </Routes></MemoryRouter>, { wrapper: queryWrapper() });
  expect(await screen.findByText('TEST-item page')).toBeInTheDocument();
});

it('keeps the dialog and its note when the window gets narrow', async () => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(waitingItem());
  await showListWith('/work-items?decide=TEST-item-0', () => [openGate()]);
  const note = await screen.findByLabelText('Decision note', { selector: 'textarea' });
  fireEvent.change(note, { target: { value: 'TEST-note' } });
  desktop.makeNarrow();
  expect(screen.getByRole('dialog', { name: 'Approve the plan' })).toBeInTheDocument();
  expect(note).toHaveValue('TEST-note');
  expect(note).toBeInTheDocument();
});

it('renders the decision named by the address', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 1, offset: 0, limit: 50 });
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail());
  vi.spyOn(approvalsApi, 'approvals').mockResolvedValue([]);
  showList('/work-items?filter=needs-you&decide=TEST-item-0');
  expect(await screen.findByRole('dialog', { name: 'Decision' })).toHaveTextContent('This item has no open decision.');
});

// Review finding: moving the address from one decision to another kept the first decision's note and answer.
it('starts a fresh decision when the address names another item', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item(0), item(1)], total: 2, offset: 0, limit: 50 });
  vi.spyOn(api, 'getWorkItem').mockImplementation(async id => ({ ...detail(), id, issueKey: id, phase: 'plan', workflowStatus: 'waiting_approval', gate: open(id).gate }));
  const open = (id: string) => ({ workItemId: id, issueKey: id, gate: { id: `${id}-gate`, version: 1, state: 'OPEN' as const, phase: 'plan', generation: 1,
    itemRevision: 1, policyRevision: 1, artifact: null, openedAt: '2026-09-13T12:00:00Z', expiresAt: '2999-01-01T00:00:00Z', resolver: null, channel: null, note: null } });
  vi.spyOn(approvalsApi, 'approvals').mockResolvedValue([open('TEST-item-0'), open('TEST-item-1')]);
  render(<MemoryRouter initialEntries={['/work-items?decide=TEST-item-0']}><Link to="/work-items?decide=TEST-item-1">TEST-next decision</Link><Routes>
    <Route path="/work-items" element={<WorkItems />} /></Routes></MemoryRouter>, { wrapper: queryWrapper() });
  fireEvent.change(await screen.findByLabelText('Decision note', { selector: 'textarea' }), { target: { value: 'TEST-note for the first item' } });
  fireEvent.click(screen.getByRole('link', { name: 'TEST-next decision' }));
  await waitFor(() => expect(api.getWorkItem).toHaveBeenLastCalledWith('TEST-item-1'));
  expect(await screen.findByLabelText('Decision note', { selector: 'textarea' })).toHaveValue('');
});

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

// The gate was answered on the tracker: the dialog must stop offering an answer the server would refuse.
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
