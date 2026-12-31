import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import * as api from './approvalsApi';
import * as refusals from './refusalApi';
import * as preparation from './workPreparationApi';
import DecisionDialog from './DecisionDialog';
import { evidence, item, row } from '../../test/decisionPanelFixture';
import { queryWrapper } from '../../test/queryWrapper';

// Protected paths at the plan decision, and the refusal decision after a push was blocked (artyomsv/code-spire#629).
const decided = vi.fn();

afterEach(cleanup);
beforeEach(() => {
  decided.mockReset();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'approvals').mockResolvedValue([row]);
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue(item);
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue(evidence);
});
function show() { return render(<MemoryRouter><DecisionDialog itemId="TEST-item" onClose={vi.fn()} onDecided={decided} /></MemoryRouter>, { wrapper: queryWrapper() }); }

it('shows the final refused step, accepted work and exhausted budget and sends only Stop', async () => {
  const gate: api.Gate = { ...row.gate, phase: 'build', expiresAt: null,
    refusal: { attemptId: 'TEST-attempt', runId: 'TEST-run', step: 5, blocked: [{ path: '.github/workflows/ci.yml', kind: 'MODIFIED' }] } };
  vi.mocked(api.approvals).mockResolvedValue([{ ...row, gate,
    freshness: { gateId: gate.id, version: gate.version, changes: ['refusal_binding_changed'], incomplete: false } }]);
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, gate, phase: 'build', reason: 'push_gate_refused',
    refusalDecision: { totalSteps: 5, acceptedSteps: [1, 2, 3, 4], remainingBuildRuns: 0, actions: ['stop'] } });
  const send = vi.spyOn(refusals, 'resolveRefusal').mockResolvedValue();
  show();
  const details = await screen.findByLabelText('Protected changes');
  expect(screen.getByText(/selected profile changed after this refusal/)).toBeInTheDocument();
  expect(screen.getByText(/Retry or Deliver reopens/)).toHaveTextContent('Stop is final and releases the accepted work');
  expect(details).toHaveTextContent('Step 5 of 5');
  expect(details).toHaveTextContent('.github/workflows/ci.yml · MODIFIED');
  expect(details).toHaveTextContent('Accepted steps — 1, 2, 3, 4');
  expect(details).toHaveTextContent('0 build runs remaining. No retry is available.');
  expect(screen.queryByRole('button', { name: /Approve|Reject/ })).toBeNull();
  expect(screen.getByRole('button', { name: 'Retry this step' })).toBeDisabled();
  fireEvent.click(await screen.findByRole('button', { name: 'Stop' }));
  // Stop releases the accepted work, so it asks first and names what it releases.
  const confirm = (await screen.findByText(/steps 1, 2, 3, 4 is released/)).closest('.modal') as HTMLElement;
  expect(confirm).toHaveTextContent('Stop this plan?');
  expect(send).not.toHaveBeenCalled();
  fireEvent.click(within(confirm).getByRole('button', { name: 'Stop' }));
  await waitFor(() => expect(decided).toHaveBeenCalledWith('Stopped the plan without publishing.'));
  expect(send).toHaveBeenCalledWith('stop', gate, expect.any(String), '');
});

it('delivers the accepted prefix with no builds remaining', async () => {
  const gate: api.Gate = { ...row.gate, phase: 'build', expiresAt: null,
    refusal: { attemptId: 'TEST-fifth', runId: 'TEST-run', step: 5, blocked: [{ path: 'Jenkinsfile', kind: 'ADDED' }] } };
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, gate, phase: 'build', reason: 'push_gate_refused',
    refusalDecision: { totalSteps: 5, acceptedSteps: [1, 2, 3, 4], remainingBuildRuns: 0, actions: ['deliver', 'stop'] } });
  vi.mocked(api.approvals).mockResolvedValue([{ ...row, gate }]);
  const send = vi.spyOn(refusals, 'resolveRefusal').mockResolvedValue();
  show();
  expect(await screen.findByLabelText('Protected changes')).toHaveTextContent('without another build');
  expect(screen.getByRole('button', { name: 'Retry this step' })).toBeDisabled();
  fireEvent.click(screen.getByRole('button', { name: 'Deliver accepted steps' }));
  await waitFor(() => expect(decided).toHaveBeenCalledWith('Delivery started for the accepted steps.'));
  expect(send).toHaveBeenCalledWith('deliver', gate, expect.any(String), '');
});

// The keyboard went back to the answers behind the question, and Enter sent the opposite one.
it('keeps the keyboard in the question about Stop and locks the answers behind it', async () => {
  const gate: api.Gate = { ...row.gate, phase: 'build', expiresAt: null,
    refusal: { attemptId: 'TEST-fifth', runId: 'TEST-run', step: 5, blocked: [{ path: 'Jenkinsfile', kind: 'ADDED' }] } };
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, gate, phase: 'build', reason: 'push_gate_refused',
    refusalDecision: { totalSteps: 5, acceptedSteps: [1], remainingBuildRuns: 0, actions: ['deliver', 'stop'] } });
  vi.mocked(api.approvals).mockResolvedValue([{ ...row, gate }]);
  show();
  const stop = await screen.findByRole('button', { name: 'Stop' });
  stop.focus();
  fireEvent.click(stop);
  const question = within(screen.getByText('Stop this plan?').closest('.modal') as HTMLElement);
  expect(question.getByRole('button', { name: 'Cancel' })).toHaveFocus();
  expect(screen.getByRole('button', { name: 'Deliver accepted steps' })).toBeDisabled();
  const first = question.getByRole('button', { name: 'Close' }), last = question.getByRole('button', { name: 'Stop' });
  first.focus();
  fireEvent.keyDown(first, { key: 'Tab', shiftKey: true });
  expect(last).toHaveFocus();
  fireEvent.keyDown(last, { key: 'Tab' });
  expect(first).toHaveFocus();
  fireEvent.click(question.getByRole('button', { name: 'Cancel' }));
  expect(stop).toHaveFocus();
  expect(screen.getByRole('button', { name: 'Deliver accepted steps' })).toBeEnabled();
});

it('offers Retry for a first-step refusal with no accepted change', async () => {
  const gate: api.Gate = { ...row.gate, phase: 'build', expiresAt: null,
    refusal: { attemptId: 'TEST-first', runId: 'TEST-first-run', step: 1, blocked: [{ path: 'Jenkinsfile', kind: 'ADDED' }] } };
  vi.mocked(api.approvals).mockResolvedValue([{ ...row, gate }]);
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, gate, phase: 'build', reason: 'push_gate_refused',
    refusalDecision: { totalSteps: 2, acceptedSteps: [], remainingBuildRuns: 4, actions: ['retry', 'stop'], deliveryUnavailableReason: 'no_accepted_changes' } });
  const send = vi.spyOn(refusals, 'resolveRefusal').mockResolvedValue();
  show();
  const details = await screen.findByLabelText('Protected changes');
  expect(details).toHaveTextContent('Accepted steps — none');
  expect(details).toHaveTextContent('No accepted step has made changes');
  expect(screen.getByRole('button', { name: 'Deliver accepted steps' })).toBeDisabled();
  expect(details).toHaveTextContent('4 build runs remaining');
  fireEvent.click(screen.getByRole('button', { name: 'Retry this step' }));
  await waitFor(() => expect(decided).toHaveBeenCalledWith('Retrying the refused step.'));
  expect(send).toHaveBeenCalledWith('retry', gate, expect.any(String), '');
});

it('explains a lost checkpoint even with build runs left', async () => {
  const gate: api.Gate = { ...row.gate, phase: 'build', expiresAt: null,
    refusal: { attemptId: 'TEST-second', runId: 'TEST-run', step: 2, blocked: [{ path: 'Jenkinsfile', kind: 'ADDED' }] } };
  vi.mocked(api.approvals).mockResolvedValue([{ ...row, gate }]);
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, gate, phase: 'build', reason: 'push_gate_refused',
    refusalDecision: { totalSteps: 2, acceptedSteps: [1], remainingBuildRuns: 3, actions: ['stop'], retryUnavailableReason: 'step_checkpoint_lost', deliveryUnavailableReason: 'step_checkpoint_lost' } });
  show();
  expect(await screen.findByLabelText('Protected changes')).toHaveTextContent('The required checkpoint is unavailable');
  expect(screen.getByRole('button', { name: 'Retry this step' })).toBeDisabled();
  expect(screen.getByLabelText('Protected changes')).toHaveTextContent('The bundle containing the accepted changes is unavailable');
  expect(screen.getByRole('button', { name: 'Deliver accepted steps' })).toBeDisabled();
  expect(await screen.findByRole('button', { name: 'Stop' })).toBeEnabled();
});

it('does not point to Raise limits, which an open refusal does not offer', async () => {
  const gate: api.Gate = { ...row.gate, phase: 'build', expiresAt: null,
    refusal: { attemptId: 'TEST-second', runId: 'TEST-run', step: 2, blocked: [{ path: 'Jenkinsfile', kind: 'ADDED' }] } };
  vi.mocked(api.approvals).mockResolvedValue([{ ...row, gate }]);
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, gate, phase: 'build', reason: 'push_gate_refused',
    refusalDecision: { totalSteps: 2, acceptedSteps: [1], remainingBuildRuns: 3, actions: ['stop'], retryUnavailableReason: 'policy_cap_reached', deliveryUnavailableReason: 'policy_cap_reached' } });
  show();
  const details = await screen.findByLabelText('Protected changes');
  expect(details).toHaveTextContent('Retry is unavailable. A limit of this item is used up.');
  expect(details).toHaveTextContent('Delivery is unavailable. A limit of this item is used up.');
  expect(details).not.toHaveTextContent('Raise limits');
});

it('keeps the count of steps and builds in the decision about a plan that a person gave', async () => {
  vi.mocked(preparation.preparationEvidence).mockResolvedValue({ ...evidence, steps: [],
    review: { executableSteps: 1, remainingBuildRuns: 4, noRetry: false, findings: [] } });
  show();
  expect(await screen.findByText(/Executable steps: 1/)).toHaveTextContent('Remaining build runs: 4');
});

it('shows the flagged step in a reused generated plan bound to its digest', async () => {
  const digest = item.preparation.plan.sha256;
  vi.mocked(api.approvals).mockResolvedValue([{ ...row, gate: { ...row.gate, artifact: digest } }]);
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, gate: { ...row.gate, artifact: digest },
    preparation: { ...item.preparation, bindingVersion: preparation.STEPS_BINDING } });
  vi.mocked(preparation.preparationEvidence).mockResolvedValue({ ...evidence, binding: digest,
    steps: ['one', 'two'].map(id => ({ id, title: 'TEST-' + id, instruction: id, doneWhen: id })),
    review: { executableSteps: 2, remainingBuildRuns: 4, noRetry: false, findings: [{ step: 2, path: 'Jenkinsfile' }] } });
  show();
  expect(await screen.findByLabelText('Protected paths')).toHaveTextContent('Step 2 — Jenkinsfile');
  expect(screen.getByLabelText('Plan steps')).toHaveTextContent('TEST-two');
  // Approval authorizes the text the build is given, so the flagged step's instruction can be read here.
  fireEvent.click(screen.getByRole('button', { name: /TEST-two/ }));
  fireEvent.click(screen.getByRole('tab', { name: 'Instructions' }));
  expect(screen.getByLabelText('Step 2 instructions').textContent).toBe('two');
  const approve = await screen.findByRole('button', { name: 'Approve' });
  await waitFor(() => expect(approve).toBeEnabled());
});
