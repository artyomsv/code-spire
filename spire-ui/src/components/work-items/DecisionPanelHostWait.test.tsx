import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import { evidence, item, row } from '../../test/decisionPanelFixture';
import { queryWrapper } from '../../test/queryWrapper';
import * as api from './approvalsApi';
import DecisionPanel from './DecisionPanel';
import * as preparation from './workPreparationApi';

const resultGateRow = { ...row, gate: { ...row.gate, phase: 'verify' } };
const failedItem = { ...item, phase: 'verify', reason: 'verify_failed', gate: resultGateRow.gate };

afterEach(cleanup);
beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'approvals').mockResolvedValue([resultGateRow]);
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue(failedItem);
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue(evidence);
});
function show() {
  return render(<MemoryRouter><DecisionPanel itemId="TEST-item" title="TEST-ticket title" onClose={vi.fn()} onDecided={vi.fn()} /></MemoryRouter>, { wrapper: queryWrapper() });
}

// artyomsv/code-spire#680: no run was made, so "the run failed" would hide what a person has to do first.
it('says that a plan step waited for its host, and what to start before a retry', async () => {
  const build = { attemptId: 'TEST-build', state: 'refused', runId: null, reason: 'host_away', generation: failedItem.generation };
  const waited = (builds: unknown[]) => ({ ...failedItem, reason: 'verify_unverified', builds, progress: { execution: { verification: {
    attemptId: 'TEST-attempt', head: 'a'.repeat(40), outcome: 'UNVERIFIED', reason: 'step_run_failed', checks: [] } } } }) as unknown as typeof failedItem;
  vi.mocked(gateway.getWorkItem).mockResolvedValue(waited([build]));
  show();
  expect(await screen.findByRole('region', { name: 'If you approve' })).toHaveTextContent('Start the run worker of that host first');
  expect(screen.getByRole('region', { name: 'What the checks found' })).toHaveTextContent('took no work in time');
  expect(screen.queryByText(/The step's run failed before it was verified/)).toBeNull();
  cleanup();
  // A later build of the step did run, and failed.
  vi.mocked(gateway.getWorkItem).mockResolvedValue(waited([build, { ...build, state: 'sent', reason: null }]));
  show();
  expect(await screen.findByRole('region', { name: 'If you approve' })).toHaveTextContent("The step's run failed before it was verified");
});
