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
});
