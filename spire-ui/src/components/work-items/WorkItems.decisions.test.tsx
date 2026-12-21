import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import type { WorkItemDetail as Detail, WorkItemSummary } from '../../api';
import * as approvalsApi from './approvalsApi';
import * as preparationApi from './workPreparationApi';
import WorkItems from './WorkItems';
import WorkItemDetail from './WorkItemDetail';
import { queryWrapper } from '../../test/queryWrapper';
import { FakeSocket } from '../../test/fakeSocket';

// A decision replaced while the operator reads it: the list's panel and the item's history.
afterEach(cleanup);
beforeEach(() => {
  vi.spyOn(api, 'getWorkItemRepositories').mockResolvedValue([]);
  vi.spyOn(api, 'getWorkItemTracker').mockRejectedValue(new Error('TEST-no tracker in list tests'));
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
});

const SIGNED_IN: auth.Me = { authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] };
const BINDING = 'TEST-binding';
function item(): WorkItemSummary {
  return { id: 'TEST-item-0', sourceId: 'TEST-source', repositoryId: 'TEST-repository',
    repository: 'TEST-owner/TEST-repo', issueKey: 'TEST-0', trackerUrl: 'https://github.example.test/TEST/repo/issues/0',
    generation: 1, phase: 'spec', workflowStatus: 'awaiting_input', reason: 'A specification is required.',
    profile: { id: 'TEST-profile', name: 'TEST-suggest', version: 1 }, revision: 1, updatedAt: '2026-09-13T12:00:00Z' };
}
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
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 1, offset: 0, limit: 50 });
  vi.spyOn(approvalsApi, 'approvals').mockImplementation(async () => approvals());
  vi.spyOn(preparationApi, 'preparationEvidence').mockResolvedValue({ reason: null, detail: null, specification: 'TEST-specification',
    instruction: 'TEST-step', binding: BINDING });
  render(<MemoryRouter initialEntries={[address]}><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  await screen.findByText('TEST-0');
}
/** Opens the feed and waits until the open's re-reads are done. */
async function openFeed() {
  FakeSocket.open();
  await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(2));
  await act(async () => {});
}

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
  showDetail();
  expect(await screen.findByRole('button', { name: 'Review the verify decision' })).toBeEnabled();
  fireEvent.click(screen.getByText('Full history'));
  expect(screen.getByText(/GATE_SUPERSEDED/)).toHaveTextContent('labels or the people who applied them');
  expect(screen.queryByText(/Re-admit under current policy/)).toBeNull();
});
