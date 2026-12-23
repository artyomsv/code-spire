import { MemoryRouter, Route, Routes } from 'react-router';
import { FakeSocket } from '../../test/fakeSocket';
import { item, SIGNED_IN } from '../../test/workItemsList';
import * as api from '../../api';
import * as recovery from './resumeApi';
import WorkItemDetail from './WorkItemDetail';
import { cleanup, fireEvent, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { renderWithQuery } from '../../test/queryWrapper';
import { prepared, reviewPreview } from '../../test/resumeTestData';
import * as auth from '../../auth';
import ResumeDialog from './ResumeDialog';

afterEach(cleanup);

function open(revision = 1, preview = reviewPreview(revision)) {
  const cancel = vi.fn(), done = vi.fn();
  const fetch = vi.spyOn(auth, 'apiFetch').mockResolvedValueOnce(Response.json(preview));
  renderWithQuery(<ResumeDialog id="TEST/item" revision={1} started={() => 2} done={done} cancel={cancel} />);
  return { cancel, done, fetch };
}

it('discloses effects and costs, requires selection and a note, and cancels without a write', async () => {
  const { cancel, fetch } = open();
  const choice = await screen.findByRole('radio', { name: 'Continue' });
  expect(choice).not.toBeChecked();
  expect(screen.getByRole('radio', { name: 'Go back to the plan decision' })).toBeDisabled();
  expect(screen.getByRole('radio', { name: 'Start over' })).toBeDisabled();
  const dialog = screen.getByRole('dialog');
  for (const text of ['4 of 4', '0 remaining', 'Pull request #901', 'TEST-work', 'main', 'a'.repeat(40),
    'Keep drafts', 'completed steps', 'Generation 2', 'Clear checkpoints', 'Close the old pull request',
    'Builds now 0', 'Minimum total 4', 'Insufficient runs', 'Total unknown', 'retry or fix']) {
    expect(dialog).toHaveTextContent(text);
  }
  const submit = screen.getByRole('button', { name: 'Resume work' });
  const note = screen.getByLabelText('Resume note');
  fireEvent.change(note, { target: { value: 'TEST-note' } });
  expect(submit).toBeDisabled();
  fireEvent.change(note, { target: { value: '  ' } });
  fireEvent.click(choice);
  expect(submit).toBeDisabled();
  fireEvent.click(screen.getByText('Cancel'));
  expect(cancel).toHaveBeenCalledOnce();
  expect(fetch).toHaveBeenCalledOnce();
});

it('sends the bound choice once and requires a fresh selection after a conflict', async () => {
  const { fetch, done } = open();
  let answer!: (response: Response) => void;
  fetch.mockReturnValueOnce(new Promise<Response>(resolve => { answer = resolve; }));
  fireEvent.click(await screen.findByRole('radio', { name: 'Continue' }));
  fireEvent.change(screen.getByLabelText('Resume note'), { target: { value: '  TEST-go  ' } });
  fireEvent.click(screen.getByText('Resume work'));
  const pending = await screen.findByText('Resuming…');
  expect(pending).toBeDisabled();
  fireEvent.click(pending);
  await waitFor(() => expect(fetch).toHaveBeenCalledTimes(2));
  expect(fetch.mock.calls[0][0]).toBe('/api/work-items/TEST%2Fitem/resume-preview');
  expect(fetch.mock.calls[1][0]).toBe('/api/work-items/TEST%2Fitem/resume');
  expect(fetch.mock.calls[1][1]?.method).toBe('POST');
  expect(JSON.parse(String(fetch.mock.calls[1][1]?.body))).toEqual({
    choice: 'CONTINUE', expectedRevision: 1, binding: 'TEST-preview', note: 'TEST-go',
  });
  answer(Response.json({ reason: 'resume_preview_changed' }, { status: 409 }));
  expect(await screen.findByRole('alert')).toHaveTextContent('evidence changed');
  expect(done).not.toHaveBeenCalled();
  fetch.mockResolvedValueOnce(Response.json(reviewPreview()));
  fireEvent.click(screen.getByText('Refresh preview'));
  expect(await screen.findByRole('radio', { name: 'Continue' })).not.toBeChecked();
});

it('explains the fresh land decision on a human push with no builds remaining', async () => {
  const preview = reviewPreview();
  preview.phase = 'land';
  preview.choices[0].consequence = 'Request fresh review first. Open a new land decision. Continue does not merge.';
  open(1, preview);
  expect(await screen.findByRole('radio', { name: 'Continue' })).toBeEnabled();
  const dialog = screen.getByRole('dialog');
  for (const text of ['Continue does not merge', '0 remaining', 'Builds now 0', 'Minimum total 0',
    'even under automatic policy', 'fresh review and passing forge checks', 'earlier approval cannot authorize',
    'Previously delivered at', 'Pull request #901']) {
    expect(dialog).toHaveTextContent(text);
  }
});

it('refuses a preview for another revision', async () => {
  open(2);
  expect(await screen.findByRole('alert')).toHaveTextContent('work item changed');
  expect(screen.getByText('Resume work')).toBeDisabled();
});

it('drops a suspended decision when live data advances the revision', async () => {
  const suspended: api.WorkItemDetail = { ...item(), phase: 'review', workflowStatus: 'suspended',
    effectiveModes: {}, admittedModes: {}, policyReason: 'policy_selected', ceiling: null,
    appliedLabels: [], ignoredLabels: [], events: [], preparation: prepared() };
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  const read = vi.spyOn(api, 'getWorkItem').mockResolvedValue(suspended);
  vi.spyOn(recovery, 'resumePreview').mockResolvedValue(reviewPreview());
  const post = vi.spyOn(recovery, 'resumeSuspended');
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: 'TEST-body', trackerStatus: 'open' });
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
  renderWithQuery(<MemoryRouter initialEntries={['/work-items/TEST-item-0']}>
    <Routes><Route path="/work-items/:id" element={<WorkItemDetail />} /></Routes>
  </MemoryRouter>);
  fireEvent.click(await screen.findByRole('button', { name: 'Recheck and resume' }));
  fireEvent.click(await screen.findByRole('radio', { name: 'Continue' }));
  read.mockResolvedValue({ ...suspended, revision: 2 });
  FakeSocket.push({ changed: [suspended.id] });
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  expect(post).not.toHaveBeenCalled();
});

function buildPreview() {
  const preview = reviewPreview();
  preview.phase = 'build';
  preview.targets.pullRequest = null;
  preview.targets.recordedHead = null;
  preview.targets.workBranch = { name: 'TEST-unpublished', head: null };
  preview.runs = { spent: 2, maxRunsPerItem: 5, remaining: 3 };
  preview.retry = { step: 2, total: 4, checkpointRun: 'TEST-first', head: '1'.repeat(40), refusal: null };
  preview.choices[0] = { ...preview.choices[0], startHead: preview.retry.head,
    consequence: 'Retry only the interrupted build.', builds: { immediate: 1, minimum: 3, shortfall: false } };
  return preview;
}

it('identifies the parked run and counts only the retry and unfinished steps', async () => {
  open(1, buildPreview());
  const choice = await screen.findByRole('radio', { name: 'Continue' });
  expect(choice).toBeEnabled();
  expect(choice).not.toBeChecked();
  const dialog = screen.getByRole('dialog');
  for (const text of ['Retry step 2 of 4', 'Reuse parked checkpoint TEST-first', '1'.repeat(40),
    'Prepared base main', '2 of 5', '3 remaining', 'Builds now 1 · Minimum total 3']) {
    expect(dialog).toHaveTextContent(text);
  }
});

it('shows a prepared base start after an empty step', async () => {
  const preview = buildPreview();
  preview.retry!.checkpointRun = null;
  preview.retry!.head = preview.choices[0].startHead = preview.targets.preparedCommit;
  open(1, preview);
  expect(await screen.findByText(/No checkpoint is needed/)).toHaveTextContent('Retry step 2 of 4');
});

it.each([
  ['checkpoint_unconfirmed', 'required checkpoint is missing'],
  ['prepared_base_changed', 'prepared base branch moved'],
  ['maxRunsPerItem', 'remaining build runs cannot cover'],
])('explains %s and disables a refused build', async (reason, message) => {
  const preview = buildPreview();
  const option = preview.choices[0];
  option.available = false;
  option.refusals = [reason];
  if (reason === 'maxRunsPerItem') {
    preview.runs = { spent: 2, maxRunsPerItem: 4, remaining: 2 };
    option.builds.shortfall = true;
  } else if (reason === 'checkpoint_unconfirmed') {
    preview.retry!.refusal = reason;
    option.startHead = null;
  }
  open(1, preview);
  expect(await screen.findByRole('radio', { name: 'Continue' })).toBeDisabled();
  expect(screen.getByRole('dialog')).toHaveTextContent(message);
  expect(screen.getByText('Resume work')).toBeDisabled();
});

it('explains why changed stored content cannot be reused', async () => {
  const preview = buildPreview();
  preview.choices[1].refusals = ['artifacts_changed'];
  open(1, preview);
  expect(await screen.findByRole('radio', { name: preview.choices[1].label })).toBeDisabled();
  expect(screen.getByRole('dialog')).toHaveTextContent('no longer matches the approved content');
});

async function choosePlan() {
  const preview = buildPreview();
  preview.runs = { spent: 2, maxRunsPerItem: 6, remaining: 4 };
  const plan = preview.choices[1];
  plan.available = true;
  plan.refusals = [];
  plan.builds.shortfall = false;
  plan.consequence = 'Clear execution, steps and checkpoints. No pull request to close. Reuse the approved drafts.';
  const actions = open(1, preview);
  fireEvent.click(await screen.findByRole('radio', { name: plan.label }));
  expect(screen.getByText('Resume work')).toBeDisabled();
  fireEvent.change(screen.getByLabelText('Resume note'), { target: { value: '  TEST-rebuild  ' } });
  return { ...actions, preview, plan };
}

it('cancels a plan restart from the selection screen without a write', async () => {
  const { cancel, fetch } = await choosePlan();
  fireEvent.click(screen.getByText('Cancel'));
  expect(cancel).toHaveBeenCalledOnce();
  expect(fetch).toHaveBeenCalledOnce();
});

it('repeats the exact plan disposition and cost and lets the operator back out', async () => {
  const { cancel, fetch, plan } = await choosePlan();
  fireEvent.click(screen.getByText('Resume work'));
  const dialog = screen.getByRole('dialog');
  for (const text of [plan.label, plan.consequence, 'Generation 2', '2 of 6', '4 remaining',
    'Builds now 0 · Minimum total 4', 'Configured base main', 'c'.repeat(40), 'TEST-rebuild']) {
    expect(dialog).toHaveTextContent(text);
  }
  fireEvent.click(screen.getByText('Cancel'));
  expect(screen.getByRole('radio', { name: plan.label })).not.toBeChecked();
  expect(cancel).not.toHaveBeenCalled();
  expect(fetch).toHaveBeenCalledOnce();
});

it('rechecks the confirmed plan and sends the bound restart once', async () => {
  const { done, fetch, preview } = await choosePlan();
  fetch.mockResolvedValueOnce(Response.json(preview)).mockResolvedValueOnce(Response.json({ reason: 'approval_required' }));
  fireEvent.click(screen.getByText('Resume work'));
  expect(fetch).toHaveBeenCalledOnce();
  fireEvent.click(screen.getByText('Confirm restart'));
  await waitFor(() => expect(done).toHaveBeenCalledOnce());
  expect(fetch).toHaveBeenCalledTimes(3);
  expect(fetch.mock.calls[1][0]).toBe('/api/work-items/TEST%2Fitem/resume-preview');
  expect(fetch.mock.calls[2][0]).toBe('/api/work-items/TEST%2Fitem/resume');
  expect(fetch.mock.calls[2][1]?.method).toBe('POST');
  expect(JSON.parse(String(fetch.mock.calls[2][1]?.body))).toEqual({
    choice: 'BACK_TO_PLAN', expectedRevision: 1, binding: 'TEST-preview', note: 'TEST-rebuild',
  });
});

it('submits nothing when the base changes during confirmation at the same revision', async () => {
  const { done, fetch, preview, plan } = await choosePlan();
  fireEvent.click(screen.getByText('Resume work'));
  preview.targets.configuredBase.head = plan.startHead = 'd'.repeat(40);
  fetch.mockResolvedValueOnce(Response.json({ ...preview, binding: 'TEST-changed' }));
  fireEvent.click(screen.getByText('Confirm restart'));
  expect(await screen.findByRole('alert')).toHaveTextContent('evidence changed');
  expect(screen.getByRole('radio', { name: plan.label })).not.toBeChecked();
  expect(screen.getByText('Resume work')).toBeDisabled();
  expect(fetch).toHaveBeenCalledTimes(2);
  expect(done).not.toHaveBeenCalled();
});

it('confirms discarding drafts with an unknown total and submits Start over only after rechecking', async () => {
  const preview = buildPreview();
  const option = preview.choices[2];
  option.available = true;
  option.refusals = [];
  option.consequence = 'Discard the old specification, plan and approvals. Clear steps and checkpoints. ' +
    'Draft again from the current ticket. Build on a new branch.';
  const { fetch, done } = open(1, preview);
  fireEvent.click(await screen.findByRole('radio', { name: 'Start over' }));
  expect(screen.getByText('Resume work')).toBeDisabled();
  fireEvent.change(screen.getByLabelText('Resume note'), { target: { value: ' TEST-new requirements ' } });
  fireEvent.click(screen.getByText('Resume work'));
  const dialog = screen.getByRole('dialog');
  for (const text of [option.consequence, 'Generation 2', '2 of 5', '3 remaining', 'Configured base main',
    'Builds now 0 · Total unknown until planning', 'TEST-new requirements']) {
    expect(dialog).toHaveTextContent(text);
  }
  fireEvent.click(screen.getByText('Cancel'));
  const choice = screen.getByRole('radio', { name: 'Start over' });
  expect(choice).not.toBeChecked();
  expect(fetch).toHaveBeenCalledOnce();
  fireEvent.click(choice);
  fireEvent.click(screen.getByText('Resume work'));
  fetch.mockResolvedValueOnce(Response.json(preview)).mockResolvedValueOnce(Response.json({ reason: 'specification_to_write' }));
  fireEvent.click(screen.getByText('Confirm restart'));
  await waitFor(() => expect(done).toHaveBeenCalledOnce());
  expect(fetch).toHaveBeenCalledTimes(3);
  expect(fetch.mock.calls[1][0]).toBe('/api/work-items/TEST%2Fitem/resume-preview');
  expect(fetch.mock.calls[2][1]?.method).toBe('POST');
  expect(JSON.parse(String(fetch.mock.calls[2][1]?.body))).toEqual({
    choice: 'START_OVER', expectedRevision: 1, binding: 'TEST-preview', note: 'TEST-new requirements',
  });
});

it.each([
  ['regenerate_unavailable', 'copies its ticket as one step'],
  ['spec_capability_unavailable', 'Specification generation is not available'],
  ['plan_capability_unavailable', 'Plan generation is not available'],
])('explains disabled Start over for %s', async (reason, message) => {
  const preview = buildPreview();
  preview.choices[2].refusals = [reason];
  open(1, preview);
  expect(await screen.findByRole('radio', { name: 'Start over' })).toBeDisabled();
  expect(screen.getByRole('dialog')).toHaveTextContent(message);
});

it.each([1, 2])('shows the exact delivery at selection and confirmation for restart %i', async index => {
  const preview = reviewPreview();
  preview.runs = { spent: 4, maxRunsPerItem: 8, remaining: 4 };
  const option = preview.choices[index];
  option.available = true;
  option.refusals = [];
  option.builds.shortfall = false;
  option.consequence = 'Close the old pull request. Preserve its branch and all human commits. ' +
    'Build on a new branch and deliver a new pull request on success.';
  const { fetch, done } = open(1, preview);
  const radio = await screen.findByRole('radio', { name: option.label });
  function checkDelivery() {
    for (const text of ['Pull request #901', 'Pull request target · main', 'TEST-work', 'a'.repeat(40),
      'Previously delivered at ' + 'b'.repeat(40), option.consequence]) {
      expect(screen.getByRole('dialog')).toHaveTextContent(text);
    }
  }
  checkDelivery();
  fireEvent.click(radio);
  fireEvent.change(screen.getByLabelText('Resume note'), { target: { value: 'TEST-replace' } });
  fireEvent.click(screen.getByText('Resume work'));
  checkDelivery();
  fireEvent.click(screen.getByText('Cancel'));
  expect(fetch).toHaveBeenCalledOnce();
  fireEvent.click(screen.getByRole('radio', { name: option.label }));
  fireEvent.click(screen.getByText('Resume work'));
  preview.targets.workBranch.head = 'f'.repeat(40);
  fetch.mockResolvedValueOnce(Response.json({ ...preview, binding: 'TEST-push' }));
  fireEvent.click(screen.getByText('Confirm restart'));
  expect(await screen.findByRole('alert')).toHaveTextContent('evidence changed');
  expect(fetch).toHaveBeenCalledTimes(2);
  expect(done).not.toHaveBeenCalled();
});

it('explains manual reconciliation and keeps all competing choices disabled', async () => {
  const preview = reviewPreview();
  preview.reservedRestart = 'START_OVER';
  preview.closeState = 'uncertain';
  for (const option of preview.choices) {
    option.available = false;
    option.refusals = [option.choice === 'START_OVER' ? 'restart_close_uncertain' : 'restart_close_pending'];
  }
  open(1, preview);
  await screen.findByText(/Reserved restart/);
  const dialog = screen.getByRole('dialog');
  expect(dialog).toHaveTextContent('Reserved restart · Start over');
  expect(dialog).toHaveTextContent('without deleting the branch');
  expect(dialog).toHaveTextContent('will not send another close');
  for (const radio of screen.getAllByRole('radio')) expect(radio).toBeDisabled();
});
