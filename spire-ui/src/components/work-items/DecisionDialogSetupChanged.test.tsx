import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import * as api from './approvalsApi';
import * as draft from './workDraftApi';
import DecisionDialog from './DecisionDialog';
import { queryWrapper } from '../../test/queryWrapper';

const digest = 'd'.repeat(64);
const gate: api.Approval['gate'] = { id: 'TEST-gate', version: 7, state: 'OPEN', phase: 'plan', generation: 2, itemRevision: 11, policyRevision: 3,
  artifact: digest, openedAt: '2026-09-13T12:00:00Z', expiresAt: '2999-09-14T12:00:00Z', resolver: null, channel: null, note: null };
const item = { id: 'TEST-item', sourceId: 'TEST-source', repositoryId: 'TEST-repository', repository: 'TEST-owner/TEST-repo', issueKey: 'TEST-42',
  trackerUrl: 'https://TEST.example/issues/42', generation: 2, phase: 'plan', workflowStatus: 'waiting_approval', reason: 'plan_written', profile: null,
  revision: 11, updatedAt: '2026-09-13T12:00:00Z', effectiveModes: {}, admittedModes: {}, policyReason: 'policy_selected', ceiling: null, appliedLabels: [], ignoredLabels: [], events: [], gate,
  effectiveLimits: { gateTtlSeconds: 86400, maxRunsPerItem: 5, maxStepsPerPlan: 20, maxWallClockSeconds: 7200, maxCostMillicents: 2_000_000, maxCallsPerItem: 40, protectedPaths: [] },
  preparation: null } satisfies gateway.WorkItemDetail;
const written = (setupChanged: boolean): draft.WorkDraftView => ({ specification: { text: 'TEST-outcome', sha256: digest, comment: null },
  plan: { text: '{}', sha256: digest, comment: null, steps: [{ id: 'TEST-s1', title: 'TEST-step-1', instruction: 'TEST-instruction', doneWhen: 'TEST-done-1' }] },
  revisions: { specification: 0, plan: 0 }, ticketLink: 'https://TEST.example/issues/42', agentInternet: { mode: 'OPEN', hosts: [] },
  checksDeclared: false, toolchain: 'test-java', setupChanged });

afterEach(cleanup);
beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
});
function show(phase: 'spec' | 'plan', setupChanged: boolean) {
  vi.spyOn(api, 'approvals').mockResolvedValue([{ workItemId: 'TEST-item', issueKey: 'TEST-42', trackerCommand: '/approve TEST-gate 2 TEST-artifact', gate: { ...gate, phase } }]);
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue({ ...item, phase, gate: { ...gate, phase } });
  vi.spyOn(draft, 'workDraft').mockResolvedValue(written(setupChanged));
  render(<MemoryRouter><DecisionDialog itemId="TEST-item" onClose={vi.fn()} onDecided={vi.fn()} /></MemoryRouter>, { wrapper: queryWrapper() });
}

// Approving binds the setup the draft was made for, so the settings saved since must not be shown as what is approved.
it('says that the build setup changed and shows none of its new settings', async () => {
  show('plan', true);
  expect(await screen.findByRole('alert')).toHaveTextContent('Approving it starts no build');
  expect(screen.getByRole('list', { name: 'Plan steps' })).toHaveTextContent('TEST-step-1');
  expect(screen.queryByText(/run in the agent image/)).toBeNull();
  expect(screen.queryByText(/the agent may open/)).toBeNull();
  expect(screen.queryByText(/No check commands are set/)).toBeNull();
});

it('says it at the specification too', async () => {
  show('spec', true);
  expect(await screen.findByRole('alert')).toHaveTextContent('Approving it starts no build');
});

it('says nothing while the setup is the one the draft was made for', async () => {
  show('plan', false);
  expect(await screen.findByText(/run in the agent image/)).toHaveTextContent('test-java');
  expect(screen.queryByText(/starts no build/)).toBeNull();
});
