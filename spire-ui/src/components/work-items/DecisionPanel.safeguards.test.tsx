import { QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { beforeEach, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import { createQueryClient } from '../../queryClient';
import * as api from './approvalsApi';
import DecisionPanel from './DecisionPanel';
import * as drafts from './workDraftApi';
import * as preparation from './workPreparationApi';
import { workKeys } from './workQueries';

const binding = 'b'.repeat(64);
const build: api.Gate = {
  id: 'TEST-gate', version: 7, state: 'OPEN', phase: 'build', generation: 2, itemRevision: 11, policyRevision: 3,
  artifact: binding, openedAt: '2026-09-13T12:00:00Z', expiresAt: '2999-09-14T12:00:00Z',
  resolver: null, channel: null, note: null,
};

function makeArtifact(issueKey: string, sha256: string): preparation.Artifact {
  const origin = 'https://example.invalid';
  const ref = { type: 'GITHUB', origin, projectId: 'TEST-project', issueId: issueKey };
  return { sha256, location: { ref, issueKey, link: `${origin}/issues/${issueKey}` } };
}

const item = {
  id: 'TEST-item', sourceId: 'TEST-source', repositoryId: 'TEST-repository', repository: 'TEST-owner/TEST-repo',
  issueKey: 'TEST-42', trackerUrl: 'https://example.invalid/issues/TEST-42', generation: 2, generated: true,
  phase: 'build', workflowStatus: 'waiting_approval', reason: 'approval_required', profile: null,
  revision: 11, updatedAt: build.openedAt, effectiveModes: {}, admittedModes: {}, policyReason: 'policy_selected',
  ceiling: null, appliedLabels: [], ignoredLabels: [], events: [], gate: build,
  effectiveLimits: { gateTtlSeconds: 86400, maxRunsPerItem: 5, maxStepsPerPlan: 20, maxWallClockSeconds: 7200,
    maxCostMillicents: 2_000_000, maxCallsPerItem: 40, protectedPaths: [] },
  preparation: {
    specification: makeArtifact('TEST-71', 'a'.repeat(64)), plan: makeArtifact('TEST-72', 'c'.repeat(64)),
    baseBranch: 'main', baseCommit: 'd'.repeat(40), harness: 'TEST-harness', model: 'TEST-model', registeredBy: 'TEST-admin',
  },
} satisfies gateway.WorkItemDetail;

const evidence: preparation.PreparationEvidence = {
  reason: null, detail: null, binding, specification: 'TEST-prepared specification', instruction: 'TEST-prepared step',
};

// Even a cached plan matching the build gate cannot stand in for the registered preparation.
const draft: drafts.WorkDraftView = {
  specification: { text: 'TEST-written specification', sha256: 'a'.repeat(64), comment: null },
  plan: { text: '{}', sha256: binding, comment: null, steps: [
    { id: 'TEST-step', title: 'TEST-title', instruction: 'TEST-written step', doneWhen: 'TEST-done' },
  ] },
  revisions: { specification: 0, plan: 0 }, ticketLink: item.trackerUrl,
};

beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'answer').mockResolvedValue();
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue(item);
  vi.spyOn(drafts, 'workDraft').mockResolvedValue(draft);
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue(evidence);
});

function show(decision = build) {
  vi.spyOn(api, 'approvals').mockResolvedValue([{ workItemId: item.id, issueKey: item.issueKey, gate: decision }]);
  const client = createQueryClient();
  client.setQueryData(workKeys.draft(item.id, 'current'), draft);
  render(<QueryClientProvider client={client}><MemoryRouter>
    <DecisionPanel itemId={item.id} title="TEST-ticket" onClose={vi.fn()} onDecided={vi.fn()} />
  </MemoryRouter></QueryClientProvider>);
}

function expectNoAnswers() {
  expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
  expect(screen.queryByRole('button', { name: 'Reject' })).toBeNull();
}

it.each([
  { field: 'ID', gate: { ...build, id: 'TEST-other-gate' } },
  { field: 'version', gate: { ...build, version: build.version - 1 } },
])('withholds both answers when only the gate $field differs through the reread', async ({ gate }) => {
  const stale = { ...item, gate };
  let finish!: (value: gateway.WorkItemDetail) => void;
  const reread = new Promise<gateway.WorkItemDetail>(resolve => { finish = resolve; });
  vi.mocked(gateway.getWorkItem).mockResolvedValueOnce(stale).mockReturnValue(reread);
  show();
  expect(await screen.findByText(/Reading both again/)).toBeInTheDocument();
  expectNoAnswers();
  await act(async () => finish(stale));
  expect(gateway.getWorkItem).toHaveBeenCalledTimes(2);
  expect(api.approvals).toHaveBeenCalledTimes(2);
  expect(await screen.findByText(/Close the panel and open it again/)).toBeInTheDocument();
  expectNoAnswers();
});

it('offers both answers for a generated build with matching gate ID, version and readable preparation', async () => {
  show();
  expect(await screen.findByText('TEST-prepared step')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Approve' })).toBeEnabled();
  expect(screen.getByRole('button', { name: 'Reject' })).toBeEnabled();
});

it.each([
  { problem: 'unreadable', response: { ...evidence, specification: null, instruction: null,
    reason: 'artifacts_changed', detail: 'plan_changed' }, warning: /The plan ticket changed/ },
  { problem: 'mismatched', response: { ...evidence, binding: 'e'.repeat(64) }, warning: /The prepared task changed/ },
])('blocks a generated build with $problem preparation despite a matching draft', async ({ response, warning }) => {
  vi.mocked(preparation.preparationEvidence).mockResolvedValue(response);
  show();
  expect(await screen.findByRole('alert')).toHaveTextContent(warning);
  expect(screen.getByRole('button', { name: 'Approve' })).toBeDisabled();
  expect(screen.getByRole('button', { name: 'Reject' })).toBeEnabled();
});

it('approves the land commit even after the preparation read fails', async () => {
  const land = { ...build, phase: 'land', artifact: 'f'.repeat(40) };
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, phase: land.phase, gate: land });
  vi.mocked(preparation.preparationEvidence).mockRejectedValue(new Error('TEST-tracker unavailable'));
  show(land);
  expect(await screen.findByRole('alert')).toHaveTextContent('TEST-tracker unavailable');
  fireEvent.click(screen.getByRole('button', { name: 'Approve' }));
  await waitFor(() => expect(api.answer).toHaveBeenCalledWith(land, expect.any(String), true, ''));
});
