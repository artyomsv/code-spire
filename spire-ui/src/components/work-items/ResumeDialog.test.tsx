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
import { open, buildPreview } from './resumeDialogFixture';

afterEach(cleanup);

it('discloses effects and costs, requires selection and a note, and cancels without a write', async () => {
  const { cancel, fetch } = open();
  const choice = await screen.findByRole('radio', { name: 'Continue' });
  expect(choice).not.toBeChecked();
  expect(screen.queryByRole('textbox')).toBeNull();
  expect(screen.getByRole('button', { name: 'Resume' })).toBeDisabled();
  expect(screen.getByRole('radio', { name: 'Go back to the plan decision' })).toBeDisabled();
  expect(screen.getByRole('radio', { name: 'Start over' })).toBeDisabled();
  fireEvent.click(choice);
  const dialog = screen.getByRole('dialog');
  for (const text of ['4 of 4 builds used', '2 of 15 repairs used', 'Pull request #901', 'TEST-work', 'main', 'a'.repeat(40),
    'Stay approved', 'Stay finished', 'Stays open', 'A new review', 'Generation 2', 'Builds needed: None',
    'remaining build runs cannot cover', 'not available for this phase', 'Plan retries use build runs', 'repairs (2 of 15 spent)']) {
    expect(dialog).toHaveTextContent(text);
  }
  const submit = screen.getByRole('button', { name: 'Continue' });
  expect(submit).toBeDisabled();
  fireEvent.change(screen.getByLabelText('Why are you resuming it?'), { target: { value: '  ' } });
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
  fireEvent.change(screen.getByLabelText('Why are you resuming it?'), { target: { value: '  TEST-go  ' } });
  fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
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
  preview.choices[0].effects![3].text = 'A new review first. This does not merge.';
  open(1, preview);
  fireEvent.click(await screen.findByRole('radio', { name: 'Continue' }));
  const dialog = screen.getByRole('dialog');
  for (const text of ['This does not merge', 'Builds needed: None',
    'even under automatic policy', 'fresh review and passing forge checks', 'earlier approval cannot authorize',
    'Delivered before at', 'Pull request #901']) {
    expect(dialog).toHaveTextContent(text);
  }
});

it('refuses a preview for another revision', async () => {
  open(2);
  expect(await screen.findByRole('alert')).toHaveTextContent('work item changed');
  expect(screen.getByRole('button', { name: 'Resume' })).toBeDisabled();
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

it('identifies the parked run and counts only the retry and unfinished steps', async () => {
  open(1, buildPreview());
  const choice = await screen.findByRole('radio', { name: 'Continue' });
  expect(choice).toBeEnabled();
  expect(choice).not.toBeChecked();
  fireEvent.click(choice);
  const dialog = screen.getByRole('dialog');
  expect(dialog).not.toHaveTextContent('null');
  for (const text of ['Continue retries step 2 of 4', 'CheckpointTEST-first', '1'.repeat(40),
    'Prepared basemain', '2 of 5', 'Builds needed: 1 now, at least 3 in total']) {
    expect(dialog).toHaveTextContent(text);
  }
});

it('shows a prepared base start after an empty step', async () => {
  const preview = buildPreview();
  preview.retry!.checkpointRun = null;
  preview.retry!.head = preview.choices[0].startHead = preview.targets.preparedCommit;
  open(1, preview);
  expect(await screen.findByText(/No checkpoint is needed/)).toHaveTextContent('Continue retries step 2 of 4');
});

it.each([
  ['checkpoint_unconfirmed', 'required checkpoint is missing'],
  ['prepared_base_changed', 'prepared base branch moved'],
  ['maxRunsPerItem', 'remaining build runs cannot cover'],
  ['maxRepairsPerItem', 'No repairs remain'],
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
  expect(screen.getByRole('button', { name: 'Resume' })).toBeDisabled();
});

it('explains why changed stored content cannot be reused', async () => {
  const preview = buildPreview();
  preview.choices[1].refusals = ['artifacts_changed'];
  open(1, preview);
  expect(await screen.findByRole('radio', { name: preview.choices[1].label })).toBeDisabled();
  expect(screen.getByRole('dialog')).toHaveTextContent('no longer matches the approved content');
});
