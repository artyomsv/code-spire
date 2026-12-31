import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';
import * as api from './approvalsApi';
import * as preparation from './workPreparationApi';
import DecisionDialog from './DecisionDialog';
import { useWorkItemChanges } from './useWorkItemChanges';
import { BINDING, deferred, deliveredExecution, detail, openGate, showDetail, SIGNED_IN, waitingItem } from './workItemTestFixture';

const gate = { ...openGate().gate, phase: 'land', artifact: 'b'.repeat(40) };
const policy = 'policy_changed_requires_new_decision';
const request = 'Request new land decision';
const note = () => screen.getByLabelText('Decision note', { selector: 'textarea' });
const button = (name: string) => screen.findByRole('button', { name });
const notice = () => FakeSocket.push({ changed: [detail().id] });
const conflict = () => new api.DecisionConflict('TEST-conflict', policy);

interface ServeOptions { incomplete?: boolean; current?: typeof gate; revision?: number }
function serve(changes: string[], { incomplete = false, current = gate, revision = 1 }: ServeOptions = {}) {
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...detail(), revision, phase: 'land', workflowStatus: 'waiting_approval',
    reason: 'approval_required', gate: current });
  vi.mocked(api.approvals).mockResolvedValue([{ ...openGate(), gate: current,
    freshness: { gateId: current.id, version: current.version, changes, incomplete } }]);
}

function ListDialog() {
  useWorkItemChanges();
  return <DecisionDialog itemId={detail().id} onDecided={vi.fn()} onClose={vi.fn()} />;
}

beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(gateway, 'getWorkItem');
  vi.spyOn(api, 'approvals');
  vi.spyOn(api, 'answer').mockResolvedValue();
  vi.spyOn(api, 'refreshLand').mockRejectedValue(conflict());
});

describe.each(['DecisionBox', 'DecisionDialog'])('%s', surface => {
  function show() {
    if (surface === 'DecisionBox') showDetail('?step=intake');
    else render(<MemoryRouter><ListDialog /></MemoryRouter>, { wrapper: queryWrapper() });
  }

  it.each<[string, RegExp]>([
    [policy, /factory policy changed/],
    ['authority_changed_requires_new_decision', /source account or approval permissions changed/],
    ['labels_changed_requires_new_decision', /labels or the people who applied them changed/],
  ])('shows %s on load and after a scan, even with a partial read', async (reason, words) => {
    serve([reason]);
    show();
    await button(request);
    expect(screen.getByText(words)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    serve([]);
    notice();
    await button('Approve');
    expect(screen.queryByText(words)).toBeNull();
    serve([reason], { incomplete: true, revision: 2 });
    notice();
    expect(await screen.findByText(words)).toBeInTheDocument();
    expect(await button(request)).toBeEnabled();
    expect(screen.getByText(/Some evidence could not be checked/)).toBeInTheDocument();
    expect(api.answer).not.toHaveBeenCalled();
    expect(api.refreshLand).not.toHaveBeenCalled();
  });

  it.each(['plan', 'review'])('warns that a stale %s approval stops the item without offering land actions', async phase => {
    const current = { ...openGate().gate, phase };
    vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue({ reason: null, detail: null,
      specification: 'TEST-specification', instruction: 'TEST-step', binding: BINDING });
    vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...waitingItem(), phase, reason: 'approval_required', gate: current });
    vi.mocked(api.approvals).mockResolvedValue([{ ...openGate(), gate: current,
      freshness: { gateId: current.id, version: current.version, changes: [policy], incomplete: false } }]);
    show();
    expect(await screen.findByText(/approving closes this decision and stops the item/)).toBeInTheDocument();
    expect(screen.getByText(/factory policy changed/)).toBeInTheDocument();
    if (phase === 'review') expect(screen.getByText(/follow the resulting land hand-off/)).toBeInTheDocument();
    expect(screen.queryByText(/new land decision|Retry land|Stop land|Recover land/i)).toBeNull();
    expect(api.refreshLand).not.toHaveBeenCalled();
  });

  it('ignores a warning for another version of this gate', async () => {
    serve([]);
    vi.mocked(api.approvals).mockResolvedValue([{ ...openGate(), gate, freshness: {
      gateId: gate.id, version: gate.version + 1, changes: [policy], incomplete: false,
    } }]);
    show();
    await button('Approve');
    expect(screen.getByText(/Some evidence could not be checked/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: request })).toBeNull();
  });

  it('drops the note and request key when the stale evidence has reverted', async () => {
    serve([policy]);
    vi.mocked(api.refreshLand).mockImplementationOnce(async () => {
      serve([]);
      throw new api.DecisionConflict('TEST-current', 'land_refresh_unavailable');
    });
    show();
    const refresh = await button(request);
    fireEvent.change(note(), { target: { value: 'TEST-note' } });
    fireEvent.click(refresh);
    const approve = await button('Approve');
    await waitFor(() => expect(approve).toBeEnabled());
    expect(note()).toHaveValue('');
    expect(api.answer).not.toHaveBeenCalled();
    serve([policy]);
    notice();
    const again = await button(request);
    fireEvent.change(note(), { target: { value: 'TEST-note' } });
    fireEvent.click(again);
    const calls = vi.mocked(api.refreshLand).mock.calls;
    expect(calls).toHaveLength(2);
    expect(calls[1][1]).not.toBe(calls[0][1]);
  });

  it('distinguishes an unreadable ticket from confirmed drift', async () => {
    serve([], { incomplete: true });
    show();
    await button('Approve');
    expect(screen.getByText(/Some evidence could not be checked/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: request })).toBeNull();
    serve([policy]);
    fireEvent.click(await button('Check decision again'));
    await button(request);
    expect(screen.queryByText(/Some evidence could not be checked/)).toBeNull();
  });

  it('waits for separate review when the live replacement beats the refresh conflict', async () => {
    const pending = deferred<void>();
    vi.mocked(api.refreshLand).mockReturnValueOnce(pending.promise);
    serve([policy]);
    show();
    const refresh = await button(request);
    fireEvent.change(note(), { target: { value: 'TEST-old' } });
    fireEvent.click(refresh);
    const fresh = { ...gate, id: 'TEST-replacement', policyRevision: 2 };
    serve([], { current: fresh, revision: 3 });
    notice();
    const review = await button('Review the new land decision');
    expect(review).toBeDisabled();
    await act(async () => { pending.reject(conflict()); });
    await waitFor(() => expect(review).toBeEnabled());
    expect(api.refreshLand).toHaveBeenCalledTimes(1);
    expect(api.answer).not.toHaveBeenCalled();
    fireEvent.click(review);
    expect(note()).toHaveValue('');
    fireEvent.click(await button('Approve'));
    expect(api.answer).toHaveBeenCalledTimes(1);
    expect(api.answer).toHaveBeenCalledWith(fresh, expect.any(String), true, '');
    expect(vi.mocked(api.answer).mock.calls[0][1]).not.toBe(vi.mocked(api.refreshLand).mock.calls[0][1]);
  });

  it('shows the hand-off when approval conflicts after a clean preview', async () => {
    serve([]);
    vi.mocked(api.answer).mockImplementationOnce(async () => {
      vi.mocked(api.approvals).mockResolvedValue([]);
      vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...detail(), phase: 'land', workflowStatus: 'awaiting_input',
        reason: 'land_policy_changed', policyReason: 'no_eligible_label', progress: { execution: deliveredExecution(false) },
        land: { state: 'not_started', reason: null, message: null, checks: null, method: 'merge', ticketRule: 'comment',
          branchDeleted: null, note: null, attempt: 0, attemptsAllowed: 3, fixInProgress: false, handedOver: true, stoppable: true } });
      throw conflict();
    });
    show();
    fireEvent.click(await button('Approve'));
    if (surface === 'DecisionBox') {
      await button('Retry land');
      await button('Stop land');
    } else {
      expect(await screen.findByText(/Land is waiting for you/)).toHaveTextContent('Retry land or Stop land');
      expect(screen.getByText(/No eligible label selects a profile/)).toBeInTheDocument();
    }
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
    expect(api.answer).toHaveBeenCalledTimes(1);
  });
});
