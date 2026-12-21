import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { item } from '../../test/decisionPanelFixture';
import { renderWithQuery } from '../../test/queryWrapper';
import WorkItemActions from './WorkItemActions';

const admin = { authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] };
const invalidPlan: api.WorkItemDetail = { ...item, issueKey: 'TEST-627', workflowStatus: 'awaiting_input',
  reason: 'plan_invalid', appliedLabels: [], preparation: null, gate: null };
const oldGate: api.WorkItemDetail = { ...item, issueKey: 'TEST-623', reason: 'policy_changed_requires_new_decision',
  profile: { id: 'TEST-profile', name: 'TEST-updated', version: 4 } };
const stop = { name: 'Stop work item' };
const confirm = { name: 'Confirm stop' };
const note = 'Delivered manually';

beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(admin);
});

function show(value: api.WorkItemDetail) {
  const changed = vi.fn();
  const actions = (current: api.WorkItemDetail) => <WorkItemActions item={current} started={() => 7} changed={changed} />;
  const { rerender } = renderWithQuery(actions(value));
  return { changed, refresh: (current: api.WorkItemDetail) => rerender(actions(current)) };
}

async function openStop() {
  const button = await screen.findByRole('button', stop);
  fireEvent.change(screen.getByRole('textbox', { name: 'Stop note' }), { target: { value: '  ' + note + '  ' } });
  fireEvent.click(button);
  return screen.getByRole('dialog');
}

it.each(['active', 'suspended', 'failed', 'not_eligible', 'capability_unavailable', 'awaiting_input', 'waiting_approval', 'retired'])(
  'offers a single Stop without a branch, gate or preparation when %s', async workflowStatus => {
    show({ ...invalidPlan, workflowStatus });
    expect(await screen.findByRole('button', stop)).toHaveAccessibleDescription('Write a stop note to unlock Stop work item.');
    if (workflowStatus === 'suspended') {
      expect(screen.getByText(/no branch to re-observe/)).toBeInTheDocument();
      expect(screen.queryByRole('button', { name: 'Recheck and resume' })).toBeNull();
    }
  });

it.each(['completed', 'stopped'])('hides Stop for %s items', async workflowStatus => {
  show({ ...invalidPlan, workflowStatus });
  await screen.findByRole('button', { name: 'Re-admit under current policy' });
  expect(screen.queryByRole('button', stop)).toBeNull();
  expect(screen.queryByLabelText('Stop note')).toBeNull();
});

it('hides Stop while identity loads and for a viewer', async () => {
  let finish!: (me: auth.Me) => void;
  vi.mocked(auth.fetchMe).mockReturnValue(new Promise(resolve => { finish = resolve; }));
  show(invalidPlan);
  expect(screen.queryByRole('button', stop)).toBeNull();
  await act(async () => finish({ ...admin, roles: ['spire-viewer'] }));
  expect(screen.queryByRole('button', stop)).toBeNull();
});

it('requires a nonblank note and lets the operator cancel without sending', async () => {
  const send = vi.spyOn(api, 'stopLand');
  show(invalidPlan);
  const button = await screen.findByRole('button', stop);
  fireEvent.change(screen.getByLabelText('Stop note'), { target: { value: '   ' } });
  expect(button).toBeDisabled();
  fireEvent.click(button);
  expect(screen.queryByRole('dialog')).toBeNull();
  const dialog = await openStop();
  expect(dialog).toHaveTextContent('TEST-627 (revision 11) will stop');
  expect(dialog).toHaveTextContent('Any open pull request will stay open');
  expect(dialog).toHaveTextContent('A merge already sent can still finish');
  expect(dialog).toHaveTextContent(note);
  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(send).not.toHaveBeenCalled();
});

it.each([{ revision: 12 }, { id: 'TEST-other' }])('drops the confirmation when the item changes to %j', async change => {
  const send = vi.spyOn(api, 'stopLand');
  const { refresh } = show(oldGate);
  await openStop();
  refresh({ ...oldGate, ...change });
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(screen.getByRole('button', stop)).toBeDisabled();
  expect(send).not.toHaveBeenCalled();
});

it.each([invalidPlan, oldGate])('posts one local Stop for $issueKey with the displayed revision and trimmed note', async value => {
  let finish!: (response: Response) => void;
  const send = vi.spyOn(auth, 'apiFetch').mockReturnValue(new Promise(resolve => { finish = resolve; }));
  const { changed } = show(value);
  await openStop();
  const button = screen.getByRole('button', confirm);
  fireEvent.click(button);
  fireEvent.click(button);
  await waitFor(() => expect(send).toHaveBeenCalledTimes(1));
  expect(send).toHaveBeenCalledWith('/api/work-items/TEST-item/stop-land', expect.objectContaining({
    method: 'POST', body: JSON.stringify({ expectedRevision: 11, note }),
  }));
  expect(screen.getByRole('button', { name: 'Prepare again from the ticket' })).toBeDisabled();
  expect(screen.getByRole('button', { name: 'Cancel' })).toBeDisabled();
  finish(Response.json({ reason: 'work_item_stopped_by_operator' }));
  await waitFor(() => expect(changed).toHaveBeenCalledWith(undefined, 7));
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  expect(send).toHaveBeenCalledTimes(1);
});

it.each([
  { status: 409, body: { reason: 'work_item_changed' }, message: 'The work item changed' },
  { status: 500, body: { error: 'TEST-down' }, message: 'TEST-down' },
  { status: 200, body: { reason: 'work_item_stop_unavailable', detail: 'terminal' }, message: 'already completed or stopped' },
])('shows a refusal or error ($status) without reporting success', async ({ status, body, message }) => {
  vi.spyOn(auth, 'apiFetch').mockResolvedValue(Response.json(body, { status }));
  const { changed } = show(invalidPlan);
  await openStop();
  fireEvent.click(screen.getByRole('button', confirm));
  await waitFor(() => expect(screen.getByRole('dialog')).toHaveTextContent(message));
  expect(changed).not.toHaveBeenCalled();
  expect(screen.getByRole('button', { name: 'Cancel' })).toBeEnabled();
});
