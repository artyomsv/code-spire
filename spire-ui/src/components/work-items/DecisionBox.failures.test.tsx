import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import type { WorkItemDetail as Detail } from '../../api';
import * as approvalsApi from './approvalsApi';
import * as draftApi from './workDraftApi';
import * as preparationApi from './workPreparationApi';
import { FakeSocket } from '../../test/fakeSocket';
import { BINDING, SIGNED_IN, deferred, openGate, prepared, showDetail, waitingItem } from './workItemTestFixture';

// What the item page says and locks when a read fails, two requests meet, or a text starts nothing.
beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(waitingItem());
  vi.spyOn(approvalsApi, 'approvals').mockResolvedValue([openGate()]);
  vi.spyOn(approvalsApi, 'answer').mockResolvedValue();
  vi.spyOn(preparationApi, 'preparationEvidence').mockResolvedValue({ reason: null, detail: null, specification: 'TEST-specification',
    instruction: 'TEST-the one step', binding: BINDING });
});

const box = () => within(screen.getByRole('region', { name: 'Where it stands' }));
async function approvable() {
  await screen.findByRole('region', { name: 'Where it stands' });
  const button = await box().findByRole('button', { name: 'Approve' });
  await waitFor(() => expect(button).toBeEnabled());
  return button;
}
const SHA = 'd'.repeat(64);
const written: draftApi.WorkDraftView = { specification: { text: 'TEST-outcome', sha256: SHA, comment: null },
  plan: { text: '{}', sha256: SHA, comment: null, steps: [{ id: 'TEST-s1', title: 'TEST-step-1', instruction: 'TEST-one', doneWhen: 'TEST-done' }] },
  revisions: { specification: 0, plan: 0 }, ticketLink: 'https://TEST.example/42' };
/** The item waits for an answer about a text that the factory wrote. */
function waitForDraft(phase: 'spec' | 'plan', overrides: Partial<Detail> = {}) {
  const gate = { ...openGate().gate, phase, artifact: SHA };
  vi.mocked(api.getWorkItem).mockResolvedValue({ ...waitingItem(), phase, preparation: null, generated: true, gate, ...overrides } as Detail);
  vi.mocked(approvalsApi.approvals).mockResolvedValue([{ ...openGate(), gate }]);
  vi.spyOn(preparationApi, 'workSteps').mockResolvedValue({ rows: [] });
}

it('keeps an answered decision locked and names the refresh when the item cannot be read again', async () => {
  showDetail();
  const approve = await approvable();
  vi.mocked(api.getWorkItem).mockRejectedValue(new Error('TEST-down'));
  vi.mocked(approvalsApi.approvals).mockRejectedValue(new Error('TEST-down'));
  fireEvent.click(approve);
  expect(await screen.findByText(/could not be read again/)).toHaveTextContent('Press Refresh workflow');
  expect(screen.queryByText(/Reading the item again/)).toBeNull();
  expect(box().queryByRole('button', { name: /^(Approve|Reject)$/ })).toBeNull();
});

// Both change the item: the later one would replace the decision that was just answered.
it('locks a new preparation while an answer is on its way, and the answers while one is made', async () => {
  const answered = deferred<void>();
  vi.mocked(approvalsApi.answer).mockReturnValue(answered.promise);
  showDetail();
  fireEvent.click(await approvable());
  const compose = () => box().getByRole('button', { name: /^Prepar(e again from the ticket|ing…)$/ });
  await waitFor(() => expect(compose()).toBeDisabled());
  await act(async () => answered.reject(new Error('TEST-timeout')));
  await waitFor(() => expect(compose()).toBeEnabled());

  const composed = deferred<{ reason: string }>();
  vi.spyOn(preparationApi, 'composePreparation').mockReturnValue(composed.promise as ReturnType<typeof preparationApi.composePreparation>);
  fireEvent.click(compose());
  await waitFor(() => expect(box().getByRole('button', { name: 'Approve' })).toBeDisabled());
  expect(box().getByRole('button', { name: 'Reject' })).toBeDisabled();
  await act(async () => composed.reject(new Error('TEST-no')));
  await approvable();
});

// A new revision remounts the controls, which forgot that they had asked: two preparations then shared one lock.
it('keeps a preparation locked when a new revision arrives before it ends', async () => {
  const composed = deferred<{ reason: string }>();
  const compose = vi.spyOn(preparationApi, 'composePreparation').mockReturnValue(composed.promise as ReturnType<typeof preparationApi.composePreparation>);
  showDetail();
  await approvable();
  fireEvent.click(box().getByRole('button', { name: 'Prepare again from the ticket' }));
  vi.mocked(api.getWorkItem).mockResolvedValue({ ...waitingItem(), revision: 2 });
  FakeSocket.push({ changed: ['TEST-item-0'] });
  // The controls of the new revision have the name of a button that nobody pressed.
  const again = await box().findByRole('button', { name: 'Prepare again from the ticket' });
  expect(again).toBeDisabled();
  expect(box().getByRole('button', { name: 'Approve' })).toBeDisabled();
  fireEvent.click(again);
  expect(compose).toHaveBeenCalledTimes(1);
  await act(async () => composed.reject(new Error('TEST-no')));
  await waitFor(() => expect(again).toBeEnabled());
  await approvable();
});

// A read that failed says nothing about the text, so the page may not advise to close the decision.
it('reads a draft again on request and does not call it lost', async () => {
  waitForDraft('plan');
  vi.spyOn(draftApi, 'workDraft').mockRejectedValue(new Error('503: TEST-down'));
  showDetail();
  const alert = await screen.findByText(/The plan could not be read, so Approve is not offered yet/);
  expect(alert).toHaveTextContent('503: TEST-down');
  expect(screen.queryByText(/binds a prepared task the item no longer has/)).toBeNull();
  expect(box().getByRole('button', { name: 'Approve' })).toBeDisabled();
  vi.mocked(draftApi.workDraft).mockResolvedValue(written);
  fireEvent.click(box().getByRole('button', { name: 'Read it again' }));
  await approvable();
});

it('promises no build for a plan that was made for an older build setup, with any step open', async () => {
  waitForDraft('plan', { effectiveLimits: { gateTtlSeconds: 1, maxRunsPerItem: 5, maxStepsPerPlan: 20, maxWallClockSeconds: 7200, maxCostMillicents: 1000, maxCallsPerItem: 40, protectedPaths: [] } });
  vi.spyOn(draftApi, 'workDraft').mockResolvedValue({ ...written, setupChanged: true });
  showDetail('?step=build');
  expect(await screen.findByText(/^Approving starts no build/)).toHaveTextContent('readmit the item');
  expect(screen.queryByText(/One build starts/)).toBeNull();
});

it('shows what writing the specification cost to the person who decides', async () => {
  const seatCost = { apiCalls: 1, seatCalls: 0, listCostMillicents: 0, unlistedSeatCalls: 0, unpricedApiCalls: 0 };
  const run = { runId: 'TEST-run', kind: 'SPEC', generation: 1, cost: { millicents: 105_000 }, listCost: null, paid: { costMillicents: 105_000, seatCost } };
  waitForDraft('spec', { costs: { runs: [run], costMillicents: 105_000, seatCost } } as Partial<Detail>);
  vi.spyOn(draftApi, 'workDraft').mockResolvedValue(written);
  showDetail();
  await approvable();
  const step = within(screen.getByRole('region', { name: 'Step 2: Specification' }));
  expect(step.getByLabelText('Specification text')).toHaveTextContent('TEST-outcome');
  expect(step.getByText('$1.05')).toBeInTheDocument();
});

// The server gives the first instruction only. Beside a retry of another step it would be the wrong text.
it('does not call the first instruction the step that a retry builds', async () => {
  const gate = { ...openGate().gate, phase: 'verify' };
  vi.mocked(api.getWorkItem).mockResolvedValue({ ...waitingItem(), phase: 'verify', reason: 'verify_failed', gate, preparation: { ...prepared(), bindingVersion: 6 } });
  vi.mocked(approvalsApi.approvals).mockResolvedValue([{ ...openGate(), gate }]);
  vi.spyOn(preparationApi, 'workSteps').mockResolvedValue({ rows: [] });
  showDetail();
  expect(await screen.findByText(/The build follows the plan/)).toBeInTheDocument();
  expect(await screen.findByText('TEST-specification')).toBeInTheDocument();
  expect(screen.queryByText('TEST-the one step')).toBeNull();
});

it('names a ticket that moved in the Land step, and does not hold the merge back', async () => {
  const gate = { ...openGate().gate, phase: 'land', artifact: 'b'.repeat(40) };
  vi.mocked(api.getWorkItem).mockResolvedValue({ ...waitingItem(), phase: 'land', reason: 'approval_required', gate });
  vi.mocked(approvalsApi.approvals).mockResolvedValue([{ ...openGate(), gate }]);
  vi.mocked(preparationApi.preparationEvidence).mockResolvedValue({ reason: 'artifacts_changed', detail: 'plan_changed', specification: null, instruction: null });
  showDetail();
  const land = within(await screen.findByRole('region', { name: 'Step 8: Land' }));
  expect(await land.findByText(/The plan ticket changed after it was checked/)).toBeInTheDocument();
  expect(land.getByText('main @ ccccccc')).toBeInTheDocument();
  await approvable();
});
