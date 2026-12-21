import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import type { WorkItemDetail as Detail } from '../../api';
import * as preparationApi from './workPreparationApi';
import WorkItems from './WorkItems';
import WorkItemDetail from './WorkItemDetail';
import { queryWrapper } from '../../test/queryWrapper';
import { FakeSocket } from '../../test/fakeSocket';
import { item, detail, prepared, showDetail, deferred, SIGNED_IN, listOf, waitingItem } from './workItemTestFixture';

// Live-data step 5: the screens follow the work-item change feed instead of a timer.
const itemWith = (reason: string): Detail => ({ ...detail(), events: [{ sequence: 1, type: 'Admitted', reason, occurredAt: item().updatedAt }] });
function trackerAnswers() {
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: 'TEST-body', trackerStatus: 'open' });
}
/** The feed drops while the session is fine, so the hook reports it down and reconnects after 1.5 s. */
async function dropFeed() {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(auth, 'ensureServiceSessions').mockResolvedValue(false);
  await act(async () => FakeSocket.latest.onclose?.({ code: 1006, reason: '' }));
}
async function showTitledDetail() {
  showDetail();
  await screen.findByRole('heading', { level: 2, name: 'TEST-title' });
}

it('re-reads the list when the feed names a change, without blanking the rows', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf(item()));
  render(<MemoryRouter><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  await screen.findByText('TEST-0');
  FakeSocket.open();
  await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(2));
  FakeSocket.push({ changed: ['TEST-item-0'] });
  await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(3));
  expect(screen.getByText('TEST-0')).toBeInTheDocument();
  expect(screen.getByText(/^Updated /)).toBeInTheDocument();
});

// A socket that was down missed its notices, so every open reads the list again.
it('re-reads the list when the feed reconnects', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf(item()));
  vi.useFakeTimers({ shouldAdvanceTime: true });
  try {
    render(<MemoryRouter><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
    await screen.findByText('TEST-0');
    FakeSocket.open();
    await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(2));
    await dropFeed();
    await act(async () => { vi.advanceTimersByTime(1500); });
    expect(FakeSocket.sockets).toHaveLength(2);
    FakeSocket.open();
    await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(3));
  } finally { vi.useRealTimers(); }
});

it('never reads the list on a timer', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf(item()));
  vi.useFakeTimers({ shouldAdvanceTime: true });
  try {
    render(<MemoryRouter><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
    await screen.findByText('TEST-0');
    await act(async () => { vi.advanceTimersByTime(60_000); });
    expect(api.getWorkItems).toHaveBeenCalledTimes(1);
  } finally { vi.useRealTimers(); }
});

// With no poll behind it, a dropped feed would leave old rows looking current.
it('says the list is not live while the feed is down', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf(item()));
  render(<MemoryRouter><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  await screen.findByText('TEST-0');
  FakeSocket.open();
  await dropFeed();
  expect(await screen.findByText('Live updates paused')).toBeInTheDocument();
});

it('reads the item again when the feed names it', async () => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail());
  trackerAnswers();
  await showTitledDetail();
  FakeSocket.open();
  await waitFor(() => expect(api.getWorkItem).toHaveBeenCalledTimes(2));
  FakeSocket.push({ changed: ['TEST-item-0'] });
  await waitFor(() => expect(api.getWorkItem).toHaveBeenCalledTimes(3));
});

it('ignores a notice for another item', async () => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail());
  trackerAnswers();
  await showTitledDetail();
  FakeSocket.open();
  await waitFor(() => expect(api.getWorkItem).toHaveBeenCalledTimes(2));
  FakeSocket.push({ changed: ['TEST-item-9'] });
  await act(async () => {});
  expect(api.getWorkItem).toHaveBeenCalledTimes(2);
});

// The ticket text comes from the forge, which no database notice covers; reading it on every notice spends rate limit.
it('does not ask the tracker again on a notice', async () => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail());
  trackerAnswers();
  await showTitledDetail();
  FakeSocket.open();
  FakeSocket.push({ changed: '*' });
  await waitFor(() => expect(api.getWorkItem).toHaveBeenCalledTimes(3));
  expect(api.getWorkItemTracker).toHaveBeenCalledTimes(1);
});

// A build writes several tables in a row; a slow read must still answer, and the change it may predate is read after.
it('reads the item once more after a burst, never two at once', async () => {
  const slow = deferred<Detail>();
  vi.spyOn(api, 'getWorkItem').mockResolvedValueOnce(itemWith('TEST-first read')).mockReturnValueOnce(slow.promise)
    .mockResolvedValue(itemWith('TEST-newest read'));
  trackerAnswers();
  showDetail();
  expect(await screen.findByText(/TEST-first read/)).toBeInTheDocument();
  FakeSocket.open();
  await waitFor(() => expect(api.getWorkItem).toHaveBeenCalledTimes(2));
  FakeSocket.push({ changed: ['TEST-item-0'] });
  FakeSocket.push({ changed: ['TEST-item-0'] });
  FakeSocket.push({ changed: ['TEST-item-0'] });
  expect(api.getWorkItem).toHaveBeenCalledTimes(2);
  await act(async () => slow.resolve(itemWith('TEST-slow read')));
  expect(await screen.findByText(/TEST-newest read/)).toBeInTheDocument();
  expect(api.getWorkItem).toHaveBeenCalledTimes(3);
});

// A failed read is said beside the item it could not refresh, so stale data is never shown as current (PR 349).
it('shows a failed read beside the item until a later read succeeds', async () => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValueOnce(itemWith('TEST-first read'))
    .mockRejectedValueOnce(new Error('TEST-read failed')).mockResolvedValue(itemWith('TEST-later read'));
  trackerAnswers();
  showDetail();
  expect(await screen.findByText(/TEST-first read/)).toBeInTheDocument();
  FakeSocket.open();
  expect(await screen.findByRole('alert')).toHaveTextContent('TEST-read failed');
  expect(screen.getByText(/TEST-first read/)).toBeInTheDocument();
  FakeSocket.push({ changed: ['TEST-item-0'] });
  expect(await screen.findByText(/TEST-later read/)).toBeInTheDocument();
  expect(screen.queryByRole('alert')).toBeNull();
});

// A first load that fails must not leave the page without the item for good (review of PR #179).
it('shows the item after a failed first load once the feed opens', async () => {
  vi.spyOn(api, 'getWorkItem').mockRejectedValueOnce(new Error('TEST-first load failed')).mockResolvedValue(itemWith('TEST-later read'));
  trackerAnswers();
  showDetail();
  expect(await screen.findByRole('alert')).toHaveTextContent('TEST-first load failed');
  FakeSocket.open();
  expect(await screen.findByText(/TEST-later read/)).toBeInTheDocument();
  expect(screen.queryByRole('alert')).toBeNull();
});

// The preparation form keeps its snapshot while the operator edits.
it('reads nothing while a preparation panel is open, and reads again when it closes', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...detail(), reason: 'specification_required' });
  trackerAnswers();
  render(<MemoryRouter initialEntries={['/work-items/TEST-item-0?prepare=1']}><Routes><Route path="/work-items/:id" element={<WorkItemDetail />} /></Routes></MemoryRouter>, { wrapper: queryWrapper() });
  const panel = await screen.findByRole('dialog', { name: 'Prepare the task' });
  expect(FakeSocket.sockets).toHaveLength(0);
  const reads = vi.mocked(api.getWorkItem).mock.calls.length;
  fireEvent.click(within(panel).getAllByRole('button', { name: 'Close' })[0]);
  await waitFor(() => expect(FakeSocket.sockets).toHaveLength(1));
  FakeSocket.open();
  await waitFor(() => expect(api.getWorkItem).toHaveBeenCalledTimes(reads + 1));
});

it('says the item is not live while the feed is down', async () => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail());
  trackerAnswers();
  await showTitledDetail();
  FakeSocket.open();
  await dropFeed();
  expect(await screen.findByText('Live updates paused')).toBeInTheDocument();
});

it('never reads the item on a timer', async () => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail());
  trackerAnswers();
  vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
  vi.useFakeTimers({ shouldAdvanceTime: true });
  try {
    await showTitledDetail();
    await act(async () => { vi.advanceTimersByTime(60_000); });
    expect(api.getWorkItem).toHaveBeenCalledTimes(1);
  } finally { vi.useRealTimers(); }
});

// Review of PR 356, M-1: closing the feed stops new notices, but a read already out still lands. It must not remount
// the form the operator is filling in.
it('keeps what the operator typed when a read lands under the preparation panel', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  const ready: Detail = { ...detail(), reason: 'specification_required' };
  const slow = deferred<Detail>();
  vi.spyOn(api, 'getWorkItem').mockResolvedValueOnce(ready).mockReturnValueOnce(slow.promise).mockResolvedValue({ ...ready, revision: 3 });
  trackerAnswers();
  await showTitledDetail();
  FakeSocket.open();
  await waitFor(() => expect(api.getWorkItem).toHaveBeenCalledTimes(2));
  fireEvent.click(screen.getByRole('button', { name: 'Prepare the task' }));
  fireEvent.change(await screen.findByRole('textbox', { name: 'Specification ticket' }), { target: { value: 'TEST-81' } });
  await act(async () => slow.resolve({ ...ready, revision: 2 }));
  expect(screen.getByRole('textbox', { name: 'Specification ticket' })).toHaveValue('TEST-81');
});

// Review of PR 356, M-2: with the feed down, Refresh workflow is how the plan steps catch up with the item.
it('reads the plan steps again on Refresh workflow', async () => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...detail(), phase: 'build', workflowStatus: 'active', reason: 'phase_started',
    preparation: { ...prepared(), bindingVersion: 6 } });
  trackerAnswers();
  const steps = vi.spyOn(preparationApi, 'workSteps').mockResolvedValue({ rows: [] });
  await showTitledDetail();
  await waitFor(() => expect(steps).toHaveBeenCalledTimes(1));
  fireEvent.click(screen.getByRole('button', { name: 'Refresh workflow' }));
  await waitFor(() => expect(steps).toHaveBeenCalledTimes(2));
});


it('coalesces notices during the first read without exposing the obsolete decision', async () => {
  const first = deferred<Detail>(), follow = deferred<Detail>();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  const reads = vi.spyOn(api, 'getWorkItem').mockReturnValueOnce(first.promise).mockReturnValueOnce(follow.promise);
  showDetail();
  await waitFor(() => expect(reads).toHaveBeenCalledTimes(1));
  for (let i = 0; i < 10; i++) FakeSocket.push({ changed: [item().id] });
  expect(reads).toHaveBeenCalledTimes(1);
  await act(async () => first.resolve(waitingItem()));
  expect(reads).toHaveBeenCalledTimes(2);
  expect(screen.queryByRole('button', { name: /Review the plan decision|Stop work item/ })).toBeNull();
  await act(async () => follow.resolve({ ...detail(), workflowStatus: 'stopped', reason: 'gate_rejected' }));
  expect(await screen.findByText('Stopped')).toBeInTheDocument();
  expect(reads).toHaveBeenCalledTimes(2);
});
