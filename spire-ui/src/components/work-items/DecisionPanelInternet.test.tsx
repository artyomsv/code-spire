import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import * as api from './approvalsApi';
import * as preparation from './workPreparationApi';
import * as draft from './workDraftApi';
import DecisionPanel from './DecisionPanel';
import { queryWrapper } from '../../test/queryWrapper';

const artifact = (key: string): preparation.Artifact => ({ sha256: key.repeat(64).slice(0, 64),
  location: { ref: { type: 'GITHUB', origin: 'https://TEST.example', projectId: 'TEST-project', issueId: `TEST-${key}` }, issueKey: key, link: `https://TEST.example/issues/${key}` } });
const row: api.Approval = { workItemId: 'TEST-item', issueKey: 'TEST-42', trackerCommand: '/approve TEST-gate 2 TEST-artifact', gate: { id: 'TEST-gate', version: 7, state: 'OPEN', phase: 'plan', generation: 2,
  itemRevision: 11, policyRevision: 3, artifact: 'TEST-sha256', openedAt: '2026-09-13T12:00:00Z', expiresAt: '2999-09-14T12:00:00Z', resolver: null, channel: null, note: null } };
const item = { id: 'TEST-item', sourceId: 'TEST-source', repositoryId: 'TEST-repository', repository: 'TEST-owner/TEST-repo', issueKey: 'TEST-42',
  trackerUrl: 'https://TEST.example/issues/42', generation: 2, phase: 'plan', workflowStatus: 'waiting_approval', reason: 'approval_required', profile: null,
  revision: 11, updatedAt: '2026-09-13T12:00:00Z', effectiveModes: {}, admittedModes: {}, policyReason: 'policy_selected', ceiling: null, appliedLabels: [], ignoredLabels: [], events: [], gate: row.gate,
  effectiveLimits: { gateTtlSeconds: 86400, maxRunsPerItem: 5, maxStepsPerPlan: 20, maxWallClockSeconds: 7200, maxCostMillicents: 2_000_000, maxCallsPerItem: 40, protectedPaths: [] },
  preparation: { specification: artifact('71'), plan: artifact('72'), baseBranch: 'main', baseCommit: 'a0f8a41'.padEnd(40, '0'), harness: 'TEST-harness', model: 'TEST-model', registeredBy: 'TEST-operator' },
} satisfies gateway.WorkItemDetail;
const evidence: preparation.PreparationEvidence = { reason: null, detail: null, specification: 'TEST-specification text', instruction: 'TEST-the one step', binding: row.gate.artifact! };
const decided = vi.fn();

afterEach(cleanup);
beforeEach(() => {
  decided.mockReset();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'approvals').mockResolvedValue([row]);
  vi.spyOn(api, 'answer').mockResolvedValue();
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue(item);
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue(evidence);
});
function show() { return render(<MemoryRouter><DecisionPanel itemId="TEST-item" title="TEST-ticket title" onClose={vi.fn()} onDecided={decided} /></MemoryRouter>, { wrapper: queryWrapper() }); }

// The answer opens the internet for the agent, so both kinds of plan decision say what it opens.
it('a written plan says what approving lets the agent open', async () => {
  vi.mocked(api.approvals).mockResolvedValue([{ ...row, gate: { ...row.gate, phase: 'plan', artifact: 'd'.repeat(64) } }]);
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, phase: 'plan', reason: 'plan_written', preparation: null });
  vi.spyOn(draft, 'workDraft').mockResolvedValue({ specification: { text: 'TEST-outcome', sha256: 'b'.repeat(64), comment: null },
    plan: { text: '{}', sha256: 'd'.repeat(64), comment: null, steps: [{ id: 'TEST-s1', title: 'TEST-step-1', instruction: 'TEST-instruction', doneWhen: 'TEST-done-1' }] },
    revisions: { specification: 0, plan: 0 }, ticketLink: 'https://TEST.example/issues/42', agentInternet: { mode: 'OPEN', hosts: [] } });
  show();
  expect(await screen.findByText(/If you approve, the agent may open/)).toHaveTextContent('every site');
});

it('both kinds of plan decision name the agent image the builds run in', async () => {
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, preparation: { ...item.preparation, toolchain: 'test-java' } });
  show();
  expect((await screen.findByText('Agent image')).parentElement).toHaveTextContent('test-java');
  cleanup();
  vi.mocked(api.approvals).mockResolvedValue([{ ...row, gate: { ...row.gate, phase: 'plan', artifact: 'd'.repeat(64) } }]);
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, phase: 'plan', reason: 'plan_written', preparation: null });
  vi.spyOn(draft, 'workDraft').mockResolvedValue({ specification: { text: 'TEST-outcome', sha256: 'b'.repeat(64), comment: null },
    plan: { text: '{}', sha256: 'd'.repeat(64), comment: null, steps: [{ id: 'TEST-s1', title: 'TEST-step-1', instruction: 'TEST-instruction', doneWhen: 'TEST-done-1' }] },
    revisions: { specification: 0, plan: 0 }, ticketLink: 'https://TEST.example/issues/42', toolchain: 'test-java' });
  show();
  expect(await screen.findByText(/run in the agent image/)).toHaveTextContent('test-java');
});

it('a copied plan says it too, with its hosts', async () => {
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, preparation: { ...item.preparation, agentInternet: { mode: 'HOSTS', hosts: ['registry.example.test'] } } });
  show();
  expect((await screen.findByText('Agent may open')).parentElement).toHaveTextContent('its model and registry.example.test');
});
