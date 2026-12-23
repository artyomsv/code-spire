import { cleanup, fireEvent, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { renderWithQuery } from '../../test/queryWrapper';
import { reviewPreview } from '../../test/resumeTestData';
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

it('withholds manual close instructions when the reserved target cannot be verified', async () => {
  const preview = reviewPreview();
  preview.reservedRestart = 'BACK_TO_PLAN';
  preview.closeState = 'unverified';
  open(1, preview);
  expect(await screen.findByText(/Reserved restart/)).toHaveTextContent('Leave the request untouched');
  expect(screen.getByRole('dialog')).not.toHaveTextContent('closing it manually');
});
