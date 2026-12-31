import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import type { WorkItemDetail as Detail } from '../../api';
import { FakeSocket } from '../../test/fakeSocket';
import * as approvalsApi from './approvalsApi';
import * as draftApi from './workDraftApi';
import * as preparationApi from './workPreparationApi';
import { BINDING, SIGNED_IN, deferred, detail, openGate, showDetail, waitingItem } from './workItemTestFixture';

// The open decision on the item page: its answers are in the status box, its texts in their own step.
beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(waitingItem());
  vi.spyOn(approvalsApi, 'approvals').mockResolvedValue([openGate()]);
  vi.spyOn(approvalsApi, 'answer').mockResolvedValue();
  vi.spyOn(preparationApi, 'preparationEvidence').mockResolvedValue({ reason: null, detail: null, specification: 'TEST-specification',
    instruction: 'TEST-the one step', binding: BINDING });
});

const box = () => within(screen.getByRole('region', { name: 'Where it stands' }));
async function answer(name: string) {
  await screen.findByRole('region', { name: 'Where it stands' });
  return box().findByRole('button', { name });
}
const note = () => box().getByLabelText('Decision note', { selector: 'textarea' });
async function approvable() {
  const button = await answer('Approve');
  await waitFor(() => expect(button).toBeEnabled());
  return button;
}
function push() { FakeSocket.push({ changed: ['TEST-item-0'] }); }

const nextGate = () => ({ ...openGate().gate, id: 'TEST-next-gate' });
function serveNext() {
  vi.mocked(api.getWorkItem).mockResolvedValue({ ...waitingItem(), revision: 2, gate: nextGate() });
  vi.mocked(approvalsApi.approvals).mockResolvedValue([{ ...openGate(), gate: nextGate() }]);
}

it('answers in the box, with the bound text in the open step and no dialog', async () => {
  showDetail();
  await approvable();
  expect(within(screen.getByRole('region', { name: 'Step 3: Plan' })).getByText('TEST-the one step')).toBeInTheDocument();
  expect(screen.queryByRole('dialog')).toBeNull();
  fireEvent.change(note(), { target: { value: 'TEST-note' } });
  fireEvent.click(await answer('Approve'));
  expect(await screen.findByText('Approved the plan decision. The item continues.')).toBeInTheDocument();
  expect(approvalsApi.answer).toHaveBeenCalledWith(openGate().gate, expect.any(String), true, 'TEST-note');
});

// Nobody may approve a text that is not on screen; a refusal needs none.
it('takes Approve away while another step is open, and keeps Reject and the note', async () => {
  showDetail('?step=build');
  expect(await answer('Reject')).toBeEnabled();
  expect(box().queryByRole('button', { name: 'Approve' })).toBeNull();
  fireEvent.change(note(), { target: { value: 'TEST-note' } });
  fireEvent.click(await answer('Show the plan'));
  await approvable();
  expect(note()).toHaveValue('TEST-note');
});

it('draws the plan that is approved in its step once, as it is stored', async () => {
  const sha256 = 'd'.repeat(64);
  const gate = { ...openGate().gate, artifact: sha256 };
  vi.mocked(api.getWorkItem).mockResolvedValue({ ...waitingItem(), preparation: null, generated: true, gate } as Detail);
  vi.mocked(approvalsApi.approvals).mockResolvedValue([{ ...openGate(), gate }]);
  vi.spyOn(preparationApi, 'workSteps').mockResolvedValue({ rows: [] });
  vi.spyOn(draftApi, 'workDraft').mockResolvedValue({ specification: null, revisions: { specification: 0, plan: 0 }, ticketLink: 'https://TEST.example/42',
    plan: { text: '{}', sha256, comment: null, steps: [{ id: 'TEST-s1', title: 'TEST-step-1', instruction: 'TEST *one*', doneWhen: 'TEST-done' }] } });
  showDetail();
  await approvable();
  expect(screen.getAllByRole('list', { name: 'Plan steps' })).toHaveLength(1);
  fireEvent.click(screen.getByRole('tab', { name: 'Instructions' }));
  expect(screen.getByLabelText('Step 1 instructions').textContent).toBe('TEST *one*');
  expect(box().getByRole('button', { name: 'Revise with a note' })).toBeDisabled();
});

it('gives a viewer the terms and no answer', async () => {
  vi.mocked(auth.fetchMe).mockResolvedValue({ ...SIGNED_IN, roles: ['spire-viewer'] });
  showDetail();
  expect(await screen.findByText('Only an administrator can answer this decision.')).toBeInTheDocument();
  expect(screen.getByRole('region', { name: 'Step 3: Plan' })).toHaveTextContent('Only an administrator can read the texts of the tickets here.');
  expect(box().queryByRole('button', { name: /^(Approve|Reject)$/ })).toBeNull();
});

it('keeps the note when the item gets a new revision with the same gate', async () => {
  showDetail();
  await approvable();
  fireEvent.change(note(), { target: { value: 'TEST-note' } });
  vi.mocked(api.getWorkItem).mockResolvedValue({ ...waitingItem(), revision: 2 });
  const reads = vi.mocked(api.getWorkItem).mock.calls.length;
  push();
  await waitFor(() => expect(vi.mocked(api.getWorkItem).mock.calls.length).toBeGreaterThan(reads));
  await act(async () => {});
  expect(note()).toHaveValue('TEST-note');
});

it('drops the note when another item opens', async () => {
  showDetail();
  await approvable();
  fireEvent.change(note(), { target: { value: 'TEST-note' } });
  const other = { ...openGate().gate, id: 'TEST-other-gate' };
  vi.mocked(api.getWorkItem).mockImplementation(async id => ({ ...waitingItem(), id, gate: other }));
  vi.mocked(approvalsApi.approvals).mockResolvedValue([{ ...openGate(), workItemId: 'TEST-item-1', gate: other }]);
  fireEvent.click(screen.getByRole('link', { name: 'TEST-next item' }));
  await waitFor(() => expect(api.getWorkItem).toHaveBeenLastCalledWith('TEST-item-1'));
  await approvable();
  expect(note()).toHaveValue('');
});

it('asks for a separate review when the decision is replaced while it is read', async () => {
  showDetail();
  await approvable();
  fireEvent.change(note(), { target: { value: 'TEST-note' } });
  serveNext();
  push();
  const review = await answer('Review the new plan decision');
  expect(box().queryByRole('button', { name: 'Approve' })).toBeNull();
  await waitFor(() => expect(review).toBeEnabled());
  fireEvent.click(review);
  await approvable();
  expect(note()).toHaveValue('');
});

// The answered gate stays in the cache until the item is read again: a second click must not answer it twice.
it('locks an answered decision, and opens the next one by itself', async () => {
  showDetail();
  const approve = await approvable();
  const later = deferred<Detail>();
  vi.mocked(api.getWorkItem).mockReturnValue(later.promise);
  fireEvent.click(approve);
  expect(await screen.findByText(/Your decision is recorded/)).toBeInTheDocument();
  expect(box().queryByRole('button', { name: 'Reject' })).toBeNull();
  serveNext();
  await act(async () => later.resolve({ ...waitingItem(), revision: 2, gate: nextGate() }));
  push();
  await approvable();
  expect(box().queryByText(/A new decision is available/)).toBeNull();
});

it('keeps the reason of a refused answer after the decision ended', async () => {
  showDetail();
  const approve = await approvable();
  vi.mocked(approvalsApi.answer).mockImplementation(async () => {
    vi.mocked(approvalsApi.approvals).mockResolvedValue([]);
    vi.mocked(api.getWorkItem).mockResolvedValue({ ...detail(), phase: 'plan', workflowStatus: 'stopped', reason: 'gate_rejected', gate: null });
    throw new approvalsApi.DecisionConflict('TEST-refused', 'gate_changed');
  });
  fireEvent.click(approve);
  expect(await screen.findByText('The work stopped')).toBeInTheDocument();
  expect(screen.getByText('TEST-refused')).toBeInTheDocument();
  expect(box().queryByRole('button', { name: 'Approve' })).toBeNull();
  fireEvent.click(box().getByRole('button', { name: 'Dismiss' }));
  expect(screen.queryByText('TEST-refused')).toBeNull();
});

// No notice reads a ticket again, so without this a failed read kept Approve off until the page was left.
it('reads the ticket texts again on Refresh after a failed read', async () => {
  vi.mocked(preparationApi.preparationEvidence).mockRejectedValueOnce(new Error('TEST-tracker down'));
  showDetail();
  expect(await screen.findByText(/TEST-tracker down/)).toBeInTheDocument();
  expect(await answer('Approve')).toBeDisabled();
  fireEvent.click(screen.getByRole('button', { name: 'Refresh workflow' }));
  await approvable();
  expect(screen.queryByText(/TEST-tracker down/)).toBeNull();
});

it('keeps the earlier answers about the plan beside the one that is asked', async () => {
  vi.mocked(api.getWorkItem).mockResolvedValue({ ...waitingItem(), events: [{ sequence: 4, type: 'GATE_RESOLVED', phase: 'plan', gateState: 'REJECTED',
    resolver: 'TEST-human', reason: 'gate_rejected', occurredAt: '1970-01-01T00:00:00Z', generation: 1 }] });
  showDetail();
  await approvable();
  const plan = within(screen.getByRole('region', { name: 'Step 3: Plan' }));
  expect(plan.getByText(/^plan decision: rejected by TEST-human/)).toBeInTheDocument();
  expect(plan.queryByText('Waiting for the plan decision.')).toBeNull();
});

/** The item waits at another gate than the plan's. */
function waitAt(phase: string, gate: Partial<approvalsApi.Gate>, item: object) {
  const open = { ...openGate().gate, phase, ...gate };
  vi.mocked(api.getWorkItem).mockResolvedValue({ ...waitingItem(), phase, gate: open, ...item } as Detail);
  vi.mocked(approvalsApi.approvals).mockResolvedValue([{ ...openGate(), gate: open }]);
}

it('says once what the checks found, and offers a retry or an acceptance only beside the texts', async () => {
  waitAt('verify', {}, { reason: 'verify_unverified', progress: { execution: { build: { generation: 1 },
    verification: { attemptId: 'TEST-attempt', head: 'a'.repeat(40), outcome: 'UNVERIFIED', reason: 'tool_missing', checks: [] } } } });
  showDetail();
  await waitFor(async () => expect(await answer('Retry build')).toBeEnabled());
  expect(box().getByRole('button', { name: 'Accept unverified' })).toBeInTheDocument();
  expect(box().getByRole('region', { name: 'What the checks found' })).toHaveTextContent('Not checked');
  // The head of the step names the outcome too; the result itself, which has this label, is drawn once.
  expect(screen.getAllByLabelText('Not checked')).toHaveLength(1);
  fireEvent.click(screen.getByRole('button', { name: /^Step 3: Plan/ }));
  expect(await answer('Show the Verify step')).toBeInTheDocument();
  expect(box().queryByRole('button', { name: /^(Retry build|Accept unverified)$/ })).toBeNull();
  expect(box().getByRole('button', { name: 'Stop' })).toBeEnabled();
});

it('answers a refused push with any step open, and shows what was refused once', async () => {
  waitAt('build', { expiresAt: null, refusal: { attemptId: 'TEST-attempt', runId: 'TEST-run', step: 1, blocked: [{ path: 'Jenkinsfile', kind: 'ADDED' }] } },
    { reason: 'push_gate_refused', refusalDecision: { totalSteps: 2, acceptedSteps: [], remainingBuildRuns: 4, actions: ['retry', 'stop'] } });
  showDetail('?step=intake');
  expect(await answer('Retry this step')).toBeEnabled();
  expect(screen.getAllByLabelText('Protected changes')).toHaveLength(1);
  expect(box().queryByRole('button', { name: /Approve|Reject|Show the/ })).toBeNull();
});

// A merge binds a commit and not a text, so no step has to be open.
it('approves a merge with any step open', async () => {
  waitAt('land', { artifact: 'b'.repeat(40) }, { reason: 'approval_required' });
  showDetail('?step=intake');
  await approvable();
  expect(box().getByRole('region', { name: 'What land will do' })).toBeInTheDocument();
});

it('explains that a stale plan approval stops work even after a scan', async () => {
  const row = openGate();
  vi.mocked(approvalsApi.approvals).mockResolvedValue([{ ...row, freshness: {
    gateId: row.gate.id, version: row.gate.version, incomplete: false,
    changes: ['policy_changed_requires_new_decision', 'authority_changed_requires_new_decision'],
  } }]);
  vi.mocked(api.getWorkItem).mockResolvedValue({ ...waitingItem(), revision: 3 });
  showDetail();
  await approvable();
  expect(box().getByText(/factory policy changed/)).toBeInTheDocument();
  expect(box().getByText(/source account or approval permissions changed/)).toBeInTheDocument();
  expect(box().getByText(/approving closes this decision and stops the item/)).toBeInTheDocument();
  expect(box().queryByRole('button', { name: 'Request new land decision' })).toBeNull();
});
