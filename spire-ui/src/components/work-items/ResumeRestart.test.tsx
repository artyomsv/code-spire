import { cleanup, fireEvent, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import { open, buildPreview } from './resumeDialogFixture';
import { effects, keep, remove } from '../../test/resumeTestData';

afterEach(cleanup);

async function choosePlan() {
  const preview = buildPreview();
  preview.runs = { spent: 2, maxRunsPerItem: 6, remaining: 4 };
  const plan = preview.choices[1];
  plan.available = true;
  plan.refusals = [];
  plan.builds.shortfall = false;
  plan.effects = effects({ plan: keep('TEST-plan fact'), steps: remove('TEST-steps fact'), pull: keep('None to close'), next: 'TEST-next fact' });
  const actions = open(1, preview);
  fireEvent.click(await screen.findByRole('radio', { name: plan.label }));
  expect(screen.getByRole('button', { name: plan.label })).toBeDisabled();
  fireEvent.change(screen.getByLabelText('Why are you resuming it?'), { target: { value: '  TEST-rebuild  ' } });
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
  fireEvent.click(screen.getByRole('button', { name: plan.label }));
  const dialog = screen.getByRole('dialog');
  for (const text of [plan.label, ...plan.effects!.map(e => e.text), 'NowGeneration 1', 'Generation 2', '2 of 6',
    'Builds needed: None now, at least 4 in total', 'Configured basemain', 'c'.repeat(40), 'TEST-rebuild']) {
    expect(dialog).toHaveTextContent(text);
  }
  fireEvent.click(screen.getByText('Cancel'));
  expect(screen.getByRole('radio', { name: plan.label })).not.toBeChecked();
  expect(cancel).not.toHaveBeenCalled();
  expect(fetch).toHaveBeenCalledOnce();
});

it('rechecks the confirmed plan and sends the bound restart once', async () => {
  const { done, fetch, preview, plan } = await choosePlan();
  fetch.mockResolvedValueOnce(Response.json(preview)).mockResolvedValueOnce(Response.json({ reason: 'approval_required' }));
  fireEvent.click(screen.getByRole('button', { name: plan.label }));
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
  fireEvent.click(screen.getByRole('button', { name: plan.label }));
  preview.targets.configuredBase.head = plan.startHead = 'd'.repeat(40);
  fetch.mockResolvedValueOnce(Response.json({ ...preview, binding: 'TEST-changed' }));
  fireEvent.click(screen.getByText('Confirm restart'));
  expect(await screen.findByRole('alert')).toHaveTextContent('evidence changed');
  expect(screen.getByRole('radio', { name: plan.label })).not.toBeChecked();
  expect(screen.getByRole('button', { name: 'Resume' })).toBeDisabled();
  expect(fetch).toHaveBeenCalledTimes(2);
  expect(done).not.toHaveBeenCalled();
});

it('confirms discarding drafts with an unknown total and submits Start over only after rechecking', async () => {
  const preview = buildPreview();
  const option = preview.choices[2];
  option.available = true;
  option.refusals = [];
  option.effects = effects({ plan: remove('TEST-discard fact'), steps: remove('TEST-steps fact'), pull: keep('None to close'), next: 'TEST-redraft fact' });
  const { fetch, done } = open(1, preview);
  fireEvent.click(await screen.findByRole('radio', { name: 'Start over' }));
  expect(screen.getByRole('button', { name: 'Start over' })).toBeDisabled();
  fireEvent.change(screen.getByLabelText('Why are you resuming it?'), { target: { value: ' TEST-new requirements ' } });
  fireEvent.click(screen.getByRole('button', { name: 'Start over' }));
  const dialog = screen.getByRole('dialog');
  for (const text of [...option.effects!.map(e => e.text), 'Generation 2', '2 of 5', 'Configured basemain',
    'None now. The total is known after planning and must fit the 3 left.', 'TEST-new requirements']) {
    expect(dialog).toHaveTextContent(text);
  }
  fireEvent.click(screen.getByText('Cancel'));
  const choice = screen.getByRole('radio', { name: 'Start over' });
  expect(choice).not.toBeChecked();
  expect(fetch).toHaveBeenCalledOnce();
  fireEvent.click(choice);
  fireEvent.click(screen.getByRole('button', { name: 'Start over' }));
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
