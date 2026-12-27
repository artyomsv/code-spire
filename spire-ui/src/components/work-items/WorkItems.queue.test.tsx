import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import type { WorkItemDetail as Detail } from '../../api';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';
import { item, listOf, mockListReads, showList } from '../../test/workItemsList';
import * as queueApi from './factoryQueueApi';
import type { QueuePlace } from './factoryQueueApi';
import WorkItemDetail from './WorkItemDetail';

// What waits for a build slot: the list's row and head, and the item's own page.
beforeEach(mockListReads);

const place = (position: number, reason = 'waiting_for_slot'): QueuePlace => ({ position, waiting: 5, reason });
const building = (queue?: QueuePlace | null) => ({ ...item(), phase: 'build', workflowStatus: 'active', reason: 'phase_started', queue });
const slots = (inUse: number, waiting: number) => ({ slots: 3, inUse, waiting, workers: [] });

function showDetail(queue: QueuePlace | null) {
  const detail: Detail = { ...building(queue), effectiveModes: {}, admittedModes: {}, policyReason: 'policy_clamped', ceiling: null,
    appliedLabels: [], ignoredLabels: [], events: [] };
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail);
  render(<MemoryRouter initialEntries={['/work-items/TEST-item-0']}><Routes>
    <Route path="/work-items/:id" element={<WorkItemDetail />} />
  </Routes></MemoryRouter>, { wrapper: queryWrapper() });
}

it('says in the row that the item waits and where it stands', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf(building(place(3))));
  showList();
  expect(await screen.findByText('Waiting for a slot, 3rd of 5')).toHaveClass('pill', 'cancelled');
  expect(screen.queryByText('Active', { selector: '.pill' })).toBeNull();
  expect(screen.getByText(/^It starts by itself when a build slot is free/)).toBeInTheDocument();
  expect(screen.getByRole('img', { name: 'Phase 4 of 8: build. Waiting for a slot, 3rd of 5' })).toBeInTheDocument();
});

it.each([['no_run_worker', 'Waiting for a run worker, 1st of 5'], ['TEST-future', 'Waiting (TEST-future), 1st of 5']])(
  'warns in the row about the reason %s', async (reason, text) => {
    vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf(building(place(1, reason))));
    showList();
    expect(await screen.findByText(text)).toHaveClass('pill', 'refused');
    expect(screen.getByRole('img', { name: `Phase 4 of 8: build. ${text}` })).toBeInTheDocument();
  });

// An older server sends no place at all.
it.each([[null], [undefined]])('shows a running item as active when its place is %s', async queue => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf(building(queue)));
  showList();
  expect(await screen.findByText('Active', { selector: '.pill' })).toBeInTheDocument();
  expect(screen.getByRole('img', { name: 'Phase 4 of 8: build, running' })).toBeInTheDocument();
});

it('shows how full the slots are above the list', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf());
  vi.mocked(queueApi.getFactoryQueue).mockResolvedValue(slots(2, 5));
  showList();
  expect(await screen.findByText('2 of 3 build slots in use, 5 waiting')).toBeInTheDocument();
});

it('shows nothing about the slots when no run worker ever reported', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf());
  showList();
  await screen.findByText('No work items yet.');
  await waitFor(() => expect(queueApi.getFactoryQueue).toHaveBeenCalled());
  expect(screen.queryByText(/slot|run worker/)).toBeNull();
});

it('drops the old numbers when the slots cannot be read again', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf());
  vi.mocked(queueApi.getFactoryQueue).mockResolvedValueOnce(slots(2, 5)).mockRejectedValue(new Error('TEST-outage'));
  showList();
  await screen.findByText('2 of 3 build slots in use, 5 waiting');
  fireEvent.click(await screen.findByRole('button', { name: 'Refresh work items' }));
  expect(await screen.findByText('Build slots could not be read')).toBeInTheDocument();
  expect(screen.queryByText(/build slots in use/)).toBeNull();
});

it.each([['*'], [['TEST-item-0']]])('moves the row and the numbers on the notice %s, with no reload', async changed => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValueOnce(listOf(building(place(2)))).mockResolvedValue(listOf(building(place(1))));
  vi.mocked(queueApi.getFactoryQueue).mockResolvedValueOnce(slots(3, 5)).mockResolvedValue(slots(3, 4));
  showList();
  await screen.findByText('Waiting for a slot, 2nd of 5');
  await screen.findByText('3 of 3 build slots in use, 5 waiting');
  FakeSocket.push({ changed });
  expect(await screen.findByText('Waiting for a slot, 1st of 5')).toBeInTheDocument();
  expect(await screen.findByText('3 of 3 build slots in use, 4 waiting')).toBeInTheDocument();
});

it('says the same on the current step of the item, with what to check', async () => {
  showDetail(place(2, 'no_run_worker'));
  const build = await screen.findByRole('listitem', { name: 'Step 4: Build' });
  expect(build).toHaveClass('editing');
  const step = within(build);
  expect(step.getByText('Waiting for a run worker, 2nd of 5')).toBeInTheDocument();
  expect(step.getByText(/Check that a run worker is running/)).toBeInTheDocument();
  expect(step.queryByText('This phase has started.')).toBeNull();
  // The head of the page says it too.
  expect(screen.getAllByText('Waiting for a run worker, 2nd of 5')).toHaveLength(2);
});

it('says why the current step runs when the item does not wait', async () => {
  showDetail(null);
  const step = within(await screen.findByRole('listitem', { name: 'Step 4: Build' }));
  expect(step.getByText('This phase has started.')).toBeInTheDocument();
  expect(screen.queryByText(/^Waiting/)).toBeNull();
});
