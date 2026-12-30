import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import type { WorkItemDetail as Detail } from '../../api';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';
import * as approvalsApi from './approvalsApi';
import WorkItemDetail from './WorkItemDetail';
import * as preparationApi from './workPreparationApi';
import { SIGNED_IN, detail, openGate, waitingItem } from './workItemTestFixture';

// One step is open at a time, and nothing a person must do depends on which one.
beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(approvalsApi, 'approvals').mockResolvedValue([openGate()]);
  vi.spyOn(preparationApi, 'preparationEvidence').mockRejectedValue(new Error('TEST-no evidence'));
});

const building = (): Detail => ({ ...detail(), phase: 'build', workflowStatus: 'active', reason: 'phase_started' });

function Address() {
  return <span data-testid="search">{useLocation().search}</span>;
}

async function show(item: Detail, search = '') {
  const read = vi.spyOn(api, 'getWorkItem').mockResolvedValue(item);
  render(<MemoryRouter initialEntries={['/work-items/TEST-item-0' + search]}><Address /><Routes>
    <Route path="/work-items/:id" element={<WorkItemDetail />} />
  </Routes></MemoryRouter>, { wrapper: queryWrapper() });
  await screen.findByRole('navigation', { name: 'Steps' });
  return read;
}

const openSteps = () => screen.getAllByRole('region', { name: /^Step \d: / }).map(region => region.getAttribute('aria-label'));

/** The item moves on and the feed says so. */
async function moveTo(read: Awaited<ReturnType<typeof show>>, item: Detail) {
  read.mockResolvedValue(item);
  FakeSocket.push({ changed: ['TEST-item-0'] });
  await screen.findByRole('button', { name: /^Step 7: Review, running, active$/ });
}

it('opens the active step when the address names none', async () => {
  await show(building());
  expect(openSteps()).toEqual(['Step 4: Build']);
});

it.each([['plan', 'Step 3: Plan'], ['TEST-unknown', 'Step 4: Build']])('opens the step in the address: %s', async (step, name) => {
  await show(building(), `?step=${step}`);
  expect(openSteps()).toEqual([name]);
});

it('follows the item while nobody chose a step', async () => {
  const read = await show(building());
  await moveTo(read, { ...building(), phase: 'review', revision: 2 });
  expect(openSteps()).toEqual(['Step 7: Review']);
});

it('keeps a chosen step when a live update moves the item', async () => {
  const read = await show(building());
  fireEvent.click(screen.getByRole('button', { name: /^Step 3: Plan/ }));
  expect(openSteps()).toEqual(['Step 3: Plan']);
  await moveTo(read, { ...building(), phase: 'review', revision: 2 });
  expect(openSteps()).toEqual(['Step 3: Plan']);
});

it('shows why the item waits and the way to the plan with another step open', async () => {
  await show({ ...waitingItem(), reason: 'approval_required' }, '?step=intake');
  expect(openSteps()).toEqual(['Step 1: Picked up']);
  const box = within(screen.getByRole('region', { name: 'Where it stands' }));
  expect(await box.findByRole('button', { name: 'Show the plan' })).toBeInTheDocument();
  expect(box.getByText('An operator decision is required before this phase can start.')).toBeInTheDocument();
});

it('keeps the step when a panel opens and closes', async () => {
  await show({ ...detail(), reason: 'specification_required' }, '?step=build');
  fireEvent.click(await screen.findByRole('button', { name: 'Prepare the task' }));
  const panel = await screen.findByRole('dialog');
  expect(screen.getByTestId('search')).toHaveTextContent('?step=build&prepare=1');
  await act(async () => {});
  fireEvent.click(within(panel).getAllByRole('button', { name: 'Close' })[0]);
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  expect(screen.getByTestId('search').textContent).toBe('?step=build');
});

it('opens the step that waits for an old decision address', async () => {
  await show(waitingItem(), '?step=build&decide=1');
  await waitFor(() => expect(openSteps()).toEqual(['Step 3: Plan']));
  expect(screen.getByTestId('search').textContent).toBe('');
});

it('says who decides a step that has not started', async () => {
  await show({ ...building(), effectiveModes: { LAND: 'approve' } }, '?step=land');
  const land = screen.getByRole('region', { name: 'Step 8: Land' });
  expect(land).toHaveTextContent('Not started');
  expect(land).toHaveTextContent('You approve this step');
});

it('opens the last step of a finished item and still offers its actions', async () => {
  await show({ ...detail(), phase: 'complete', workflowStatus: 'completed', reason: 'all_phases_completed' });
  expect(openSteps()).toEqual(['Step 8: Land']);
  const box = within(screen.getByRole('region', { name: 'Where it stands' }));
  expect(await box.findByRole('button', { name: 'Re-admit under current policy' })).toBeInTheDocument();
});

it('counts the repairs only when both numbers are known', async () => {
  const read = await show({ ...building(), progress: { repairs: 3 }, maxRepairs: 15 });
  expect(screen.getByText('3 of 15')).toBeInTheDocument();
  await moveTo(read, { ...building(), phase: 'review', revision: 2, progress: { repairs: 3 }, maxRepairs: null });
  expect(screen.queryByText(/repairs used/)).toBeNull();
  cleanup();
  await show({ ...building(), progress: {}, maxRepairs: 15 });
  expect(screen.queryByText(/repairs used/)).toBeNull();
});
