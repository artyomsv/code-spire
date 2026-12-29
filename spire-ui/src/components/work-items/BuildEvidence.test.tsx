import { cleanup, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import type { WorkItemDetail } from '../../api';
import { item } from '../../test/decisionPanelFixture';
import { createQueryClient } from '../../queryClient';
import { queryWrapper } from '../../test/queryWrapper';
import * as preparationApi from './workPreparationApi';
import type { StepRow } from './workPreparationApi';
import WorkItemSteps from './WorkItemSteps';

afterEach(cleanup);

const costs = { costMillicents: 0, seatCost: { apiCalls: 0, seatCalls: 0, listCostMillicents: 0, unlistedSeatCalls: 0, unpricedApiCalls: 0 },
  runs: [{ runId: 'TEST-spec-run', kind: 'SPEC', cost: { millicents: 700 }, listCost: null, status: 'failed', generation: 1 }] };
const page = (value: WorkItemDetail) => <MemoryRouter><WorkItemSteps item={value} open="build" /></MemoryRouter>;

it('shows the runs before the build has started, or a failed specification run would be on no step', () => {
  render(page({ ...item, phase: 'spec', costs }), { wrapper: queryWrapper() });
  expect(screen.getByRole('link', { name: 'TEST-spec-run' })).toBeInTheDocument();
});

// A readmitted item starts its plan again, so the results of the attempt before it are not this attempt's.
it('does not show the step results of the attempt before', async () => {
  const row: StepRow = { index: 0, title: 'TEST-built before', state: 'passed', head: 'a'.repeat(40), summaryState: null, summary: null };
  const read = vi.spyOn(preparationApi, 'workSteps').mockResolvedValue({ rows: [row] });
  const artifact = { sha256: 'c'.repeat(64), location: { ref: { type: 'GITHUB', origin: 'https://TEST.example', projectId: 'TEST', issueId: '1' }, issueKey: '1', link: 'https://TEST.example/1' } };
  const built = { ...item, phase: 'build', workflowStatus: 'active', generation: 1, preparation: { specification: artifact, plan: artifact, baseBranch: 'main', baseCommit: 'd'.repeat(40),
    harness: 'TEST-harness', model: 'TEST-model', registeredBy: 'system:draft@1', bindingVersion: 6 } };
  const { rerender } = render(page(built), { wrapper: queryWrapper() });
  expect(await screen.findByText(/TEST-built before/)).toBeInTheDocument();
  read.mockReturnValue(new Promise(() => {}));
  rerender(page({ ...built, generation: 2 }));
  await waitFor(() => expect(read).toHaveBeenCalledTimes(2));
  expect(screen.queryByText(/TEST-built before/)).toBeNull();
});

it('keeps the reason of a dispatch whose run is in the table, and calls none without a run pending unless it is', () => {
  const build = (attemptId: string, state: string, overrides = {}) => ({ generation: 1, attemptId, runId: null, state, reason: null, ...overrides });
  render(page({ ...item, phase: 'build', generation: 1, costs, builds: [build('TEST-a', 'uncertain', { runId: 'TEST-spec-run', reason: 'dispatch_uncertain' }),
    build('TEST-b', 'refused'), build('TEST-c', 'pending')] }), { wrapper: queryWrapper() });
  const [uncertain, refused, pending] = within(screen.getByRole('list', { name: 'Build dispatches' })).getAllByRole('listitem');
  expect(uncertain).toHaveTextContent('Build dispatch was not acknowledged');
  expect(refused).toHaveTextContent(/^Build dispatch without a run · refused$/);
  expect(pending).toHaveTextContent(/^Build dispatch pending · pending$/);
});

const run = (runId: string, startedAt: string) => ({ runId, kind: 'BUILD', cost: { millicents: 700 }, listCost: null, status: 'succeeded', generation: 1, stepIndex: null, startedAt });
const requested = (type: string) => ({ sequence: 9, type, reason: 'TEST-reason', occurredAt: '1970-01-01T01:00:00Z', generation: 1 });
const repaired = (type: string): WorkItemDetail => ({ ...item, phase: 'build', generation: 1, events: [requested(type)],
  costs: { ...costs, runs: [run('TEST-build', '1970-01-01T00:00:00Z'), run('TEST-repair', '1970-01-01T01:00:05Z')] } });
/** The titles of the groups, each with its count. */
const groups = () => screen.getAllByRole('table').map(table => `${table.getAttribute('aria-label')} ${table.querySelectorAll('tbody tr').length}`);

it('keeps a repair out of the builds when the rounds cannot be read, and says what is missing', async () => {
  vi.spyOn(preparationApi, 'workReviewFixes').mockRejectedValue(new Error('TEST-failed read'));
  render(page(repaired('REVIEW_FIX_REQUESTED')), { wrapper: queryWrapper() });
  expect(await screen.findByRole('alert')).toHaveTextContent('a repair does not name its round: TEST-failed read');
  expect(groups()).toEqual(['Builds 1', 'Repairs after review 1']);
});

it('says that the rounds can be old when only the newer read failed', async () => {
  const read = vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue({ inProgress: false, handedOver: false, stoppable: false, rounds: [], generation: 1 });
  const client = createQueryClient();
  render(<QueryClientProvider client={client}>{page(repaired('REVIEW_FIX_REQUESTED'))}</QueryClientProvider>);
  await waitFor(() => expect(client.isFetching()).toBe(0));
  read.mockRejectedValue(new Error('TEST-failed read'));
  await client.refetchQueries();
  expect(await screen.findByRole('alert')).toHaveTextContent('could not be read again, so they can be old: TEST-failed read');
});

it('counts a land fix of a one-step item as a repair', () => {
  render(page(repaired('LAND_FIX_REQUESTED')), { wrapper: queryWrapper() });
  expect(groups()).toEqual(['Builds 1', 'Repairs after review 1']);
});

it('leaves the builds alone when only the attempt before was repaired', () => {
  const value = repaired('LAND_FIX_REQUESTED');
  render(page({ ...value, events: [{ ...value.events[0], generation: 0 }] }), { wrapper: queryWrapper() });
  expect(groups()).toEqual(['Builds 2']);
});

it('shows no step result that the server gives for another attempt', async () => {
  const row: StepRow = { index: 0, title: 'TEST-built later', state: 'passed', head: 'a'.repeat(40), summaryState: null, summary: null };
  vi.spyOn(preparationApi, 'workSteps').mockResolvedValue({ rows: [row], generation: 2 });
  const artifact = { sha256: 'c'.repeat(64), location: { ref: { type: 'GITHUB', origin: 'https://TEST.example', projectId: 'TEST', issueId: '1' }, issueKey: '1', link: 'https://TEST.example/1' } };
  render(page({ ...item, phase: 'build', generation: 1, costs, preparation: { specification: artifact, plan: artifact, baseBranch: 'main', baseCommit: 'd'.repeat(40),
    harness: 'TEST-harness', model: 'TEST-model', registeredBy: 'system:draft@1', bindingVersion: 6 } }), { wrapper: queryWrapper() });
  expect(await screen.findByText(/The item was started again/)).toBeInTheDocument();
  expect(screen.queryByText(/TEST-built later/)).toBeNull();
});
