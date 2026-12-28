import { cleanup, render, screen, waitFor } from '@testing-library/react';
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
