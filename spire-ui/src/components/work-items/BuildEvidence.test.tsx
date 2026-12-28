import { cleanup, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import type { WorkItemDetail } from '../../api';
import { item } from '../../test/decisionPanelFixture';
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

it('says that a repair can stand among the builds when the rounds cannot be read', async () => {
  vi.spyOn(preparationApi, 'workReviewFixes').mockRejectedValue(new Error('TEST-failed read'));
  const requested = { sequence: 9, type: 'REVIEW_FIX_REQUESTED', reason: 'review_fix_requested', occurredAt: '1970-01-01T00:00:00Z', generation: 1 };
  render(page({ ...item, phase: 'build', generation: 1, costs, events: [requested] }), { wrapper: queryWrapper() });
  expect(await screen.findByRole('alert')).toHaveTextContent('a repair can stand among the builds: TEST-failed read');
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
