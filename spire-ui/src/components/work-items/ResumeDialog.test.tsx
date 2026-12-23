import { cleanup, fireEvent, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { renderWithQuery } from '../../test/queryWrapper';
import { reviewPreview } from '../../test/resumeTestData';
import * as auth from '../../auth';
import ResumeDialog from './ResumeDialog';

afterEach(cleanup);

function open(revision = 1) {
  const cancel = vi.fn(), done = vi.fn();
  const fetch = vi.spyOn(auth, 'apiFetch').mockResolvedValueOnce(Response.json(reviewPreview(revision)));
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

it('refuses a preview for another revision', async () => {
  open(2);
  expect(await screen.findByRole('alert')).toHaveTextContent('work item changed');
  expect(screen.getByText('Resume work')).toBeDisabled();
});
