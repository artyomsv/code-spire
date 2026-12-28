import { cleanup, fireEvent, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { renderWithQuery } from '../../test/queryWrapper';
import { effects, remove, reviewPreview } from '../../test/resumeTestData';
import * as auth from '../../auth';
import ResumeDialog from './ResumeDialog';

afterEach(cleanup);

function open(revision = 1, preview = reviewPreview(revision)) {
  const cancel = vi.fn(), done = vi.fn();
  const fetch = vi.spyOn(auth, 'apiFetch').mockResolvedValueOnce(Response.json(preview));
  renderWithQuery(<ResumeDialog id="TEST/item" revision={1} started={() => 2} done={done} cancel={cancel} />);
  return { cancel, done, fetch };
}

it.each([1, 2])('shows the exact delivery at selection and confirmation for restart %i', async index => {
  const preview = reviewPreview();
  preview.runs = { spent: 4, maxRunsPerItem: 8, remaining: 4 };
  const option = preview.choices[index];
  option.available = true;
  option.refusals = [];
  option.builds.shortfall = false;
  option.effects = effects({ plan: remove('TEST-plan fact'), steps: remove('TEST-steps fact'),
    pull: remove('TEST-close fact'), next: 'TEST-next fact' });
  const { fetch, done } = open(1, preview);
  const radio = await screen.findByRole('radio', { name: option.label });
  function checkDelivery() {
    for (const text of ['Pull request #901', 'Target branchmain', 'TEST-work', 'a'.repeat(40),
      'Delivered before at' + 'b'.repeat(40), ...option.effects!.map(e => e.text)]) {
      expect(screen.getByRole('dialog')).toHaveTextContent(text);
    }
  }
  fireEvent.click(radio);
  checkDelivery();
  fireEvent.change(screen.getByLabelText('Why are you resuming it?'), { target: { value: 'TEST-replace' } });
  fireEvent.click(screen.getByRole('button', { name: option.label }));
  checkDelivery();
  fireEvent.click(screen.getByText('Cancel'));
  expect(fetch).toHaveBeenCalledOnce();
  fireEvent.click(screen.getByRole('radio', { name: option.label }));
  fireEvent.click(screen.getByRole('button', { name: option.label }));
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
  expect(dialog).toHaveTextContent('Reserved restart: Start over');
  expect(dialog).toHaveTextContent('without deleting the branch');
  expect(dialog).toHaveTextContent('will not send another close');
  for (const radio of screen.getAllByRole('radio')) expect(radio).toBeDisabled();
  expect(dialog).toHaveTextContent('No option is available now');
  expect(dialog).not.toHaveTextContent('Select an option');
});

it('says before and at the confirmation that a confirmed closure sends no other close', async () => {
  const preview = reviewPreview();
  preview.reservedRestart = 'START_OVER';
  preview.closeState = 'closed';
  preview.choices[2].available = true;
  preview.choices[2].refusals = [];
  open(1, preview);
  fireEvent.click(await screen.findByRole('radio', { name: 'Start over' }));
  expect(screen.getByRole('dialog')).toHaveTextContent('finish without another close');
  fireEvent.change(screen.getByLabelText('Why are you resuming it?'), { target: { value: 'TEST-closed' } });
  fireEvent.click(screen.getByRole('button', { name: 'Start over' }));
  expect(screen.getByText('Confirm restart')).toBeEnabled();
  expect(screen.getByRole('dialog')).toHaveTextContent('finish without another close');
});

it('withholds manual close instructions when the reserved target cannot be verified', async () => {
  const preview = reviewPreview();
  preview.reservedRestart = 'BACK_TO_PLAN';
  preview.closeState = 'unverified';
  open(1, preview);
  await screen.findByText(/Reserved restart/);
  expect(screen.getByRole('dialog')).toHaveTextContent('Leave the request untouched');
  expect(screen.getByRole('dialog')).not.toHaveTextContent('closing it manually');
});
