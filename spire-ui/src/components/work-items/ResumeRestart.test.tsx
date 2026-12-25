import { cleanup, fireEvent, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import { open, buildPreview } from './resumeDialogFixture';

afterEach(cleanup);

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
