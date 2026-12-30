import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import * as api from './approvalsApi';
import * as preparation from './workPreparationApi';
import DecisionDialog from './DecisionDialog';
import { evidence, item, row } from '../../test/decisionPanelFixture';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';
import { useWorkItemChanges } from './useWorkItemChanges';

// The ways into the dialog, around in it and out of it.
const decided = vi.fn();
afterEach(cleanup);
beforeEach(() => {
  decided.mockReset();
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'approvals').mockResolvedValue([row]);
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue(item);
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue(evidence);
});
async function approvable() {
  const button = await screen.findByRole('button', { name: 'Approve' });
  await waitFor(() => expect(button).toBeEnabled());
  return button;
}
function Feed() { useWorkItemChanges(); return null; }
const page = (isOpen: boolean) => <MemoryRouter><Feed /><button type="button">TEST-list button</button>
  {isOpen && <DecisionDialog itemId="TEST-item" onClose={vi.fn()} onDecided={decided} />}</MemoryRouter>;

it('offers the item page on the step that waits, and closes only on request', async () => {
  const onClose = vi.fn();
  render(<MemoryRouter><DecisionDialog itemId="TEST-item" onClose={onClose} onDecided={decided} /></MemoryRouter>, { wrapper: queryWrapper() });
  await approvable();
  expect(screen.getByRole('link', { name: 'Open the plan' })).toHaveAttribute('href', '/work-items/TEST-item?step=plan');
  // A click beside the dialog would throw away a note.
  fireEvent.click(screen.getByRole('dialog').parentElement!);
  expect(onClose).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('button', { name: 'Close' }));
  expect(onClose).toHaveBeenCalledTimes(1);
});

// The list behind it stays in the page: leaving by the keyboard would change it and throw away the note.
it('keeps Tab inside the dialog in both directions', async () => {
  render(page(true), { wrapper: queryWrapper() });
  await approvable();
  const first = screen.getByRole('link', { name: 'Open the plan' }), last = screen.getByRole('button', { name: 'Cancel' });
  expect(screen.getByRole('button', { name: 'Close' })).toHaveFocus();
  last.focus();
  fireEvent.keyDown(last, { key: 'Tab' });
  expect(first).toHaveFocus();
  fireEvent.keyDown(first, { key: 'Tab', shiftKey: true });
  expect(last).toHaveFocus();
  screen.getByRole('button', { name: 'TEST-list button' }).focus();
  fireEvent.keyDown(document.activeElement!, { key: 'Tab' });
  expect(first).toHaveFocus();
});

it('gives the focus back to what opened it', () => {
  const view = render(page(false), { wrapper: queryWrapper() });
  const opener = screen.getByRole('button', { name: 'TEST-list button' });
  opener.focus();
  view.rerender(page(true));
  // While it loads, the foot has a Close button too; the one in the head comes first.
  expect(screen.getAllByRole('button', { name: 'Close' })[0]).toHaveFocus();
  view.rerender(page(false));
  expect(opener).toHaveFocus();
});

// A notice can end the decision before the answer returns. The link would leave before the refusal is on screen.
it('offers no way to the item while an answer is on its way', async () => {
  let refuse!: (error: Error) => void;
  vi.spyOn(api, 'answer').mockReturnValue(new Promise<void>((_, reject) => { refuse = reject; }));
  render(page(true), { wrapper: queryWrapper() });
  FakeSocket.open();
  fireEvent.click(await approvable());
  vi.mocked(api.approvals).mockResolvedValue([]);
  FakeSocket.push({ changed: ['TEST-item'] });
  await waitFor(() => expect(screen.queryByRole('button', { name: 'Approving…' })).toBeNull());
  const dialog = within(screen.getByRole('dialog'));
  expect(dialog.getByText(/Recording your decision/)).toBeInTheDocument();
  expect(dialog.queryByRole('link')).toBeNull();
  await act(async () => refuse(new Error('TEST-refused')));
  expect(dialog.getByText('TEST-refused')).toBeInTheDocument();
  expect(dialog.getByRole('link', { name: 'View the item and its available actions' })).toBeInTheDocument();
});
