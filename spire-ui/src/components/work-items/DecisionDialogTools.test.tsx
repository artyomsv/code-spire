import { cleanup, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import * as api from './approvalsApi';
import * as preparation from './workPreparationApi';
import * as draft from './workDraftApi';
import DecisionDialog from './DecisionDialog';
import { AllSteps, BARE_ITEM, step } from '../../test/workItemSteps';
import { queryWrapper } from '../../test/queryWrapper';

// A person approves the tools of each check with the plan, so the decision names them beside each command.
const PREPARED_NOTE = 'Your approval covers the exact tools. A later app update does not change them for this ticket.';
const SETUP_NOTE = 'These are the checks of the build setup now.';
const WRITTEN_NOTE = 'Approval locks in the tools supplied by the app version running when your approval is registered. An app update while this page is open can change which versions you get.';
function expectNoToolsNote() {
  expect(screen.queryByText(/Your approval covers the exact tools/)).toBeNull();
  expect(screen.queryByText(/Approval locks in the tools/)).toBeNull();
}

const digest = 'd'.repeat(64);
const artifact = { sha256: digest, location: { ref: { type: 'GITHUB', origin: 'https://TEST.example', projectId: 'TEST-project', issueId: 'TEST-71' }, issueKey: '71', link: 'https://TEST.example/issues/71' } };
const gate: api.Approval['gate'] = { id: 'TEST-gate', version: 7, state: 'OPEN', phase: 'plan', generation: 2, itemRevision: 11, policyRevision: 3,
  artifact: digest, openedAt: '2026-09-13T12:00:00Z', expiresAt: '2999-09-14T12:00:00Z', resolver: null, channel: null, note: null };
const bound: preparation.Preparation = { specification: artifact, plan: artifact, baseBranch: 'main', baseCommit: 'a'.repeat(40), harness: 'TEST-harness', model: 'TEST-model',
  registeredBy: 'TEST-operator', verifyCommands: ['TEST-a', 'TEST-b'], checkImages: [{ base: 'TEST-base', blocks: [{ id: 'test-jdk21' }] }, { base: null, blocks: [] }] };
const item = { id: 'TEST-item', sourceId: 'TEST-source', repositoryId: 'TEST-repository', repository: 'TEST-owner/TEST-repo', issueKey: 'TEST-42',
  trackerUrl: 'https://TEST.example/issues/42', generation: 2, phase: 'plan', workflowStatus: 'waiting_approval', reason: 'approval_required', profile: null,
  revision: 11, updatedAt: '2026-09-13T12:00:00Z', effectiveModes: {}, admittedModes: {}, policyReason: 'policy_selected', ceiling: null, appliedLabels: [], ignoredLabels: [], events: [], gate,
} satisfies gateway.WorkItemDetail;
const view = (more: Partial<draft.WorkDraftView>): draft.WorkDraftView => ({ specification: { text: 'TEST-outcome', sha256: 'b'.repeat(64), comment: null },
  plan: { text: '{}', sha256: digest, comment: null, steps: [{ id: 'TEST-s1', title: 'TEST-step-1', instruction: 'TEST-instruction', doneWhen: 'TEST-done' }] },
  revisions: { specification: 0, plan: 0 }, ticketLink: 'https://TEST.example/issues/42', checksDeclared: true, checks: [{ command: 'TEST-now', tools: ['test-node'] }], toolNames: { 'test-node': 'TEST Node' }, ...more });

afterEach(cleanup);
beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'approvals').mockResolvedValue([{ workItemId: 'TEST-item', issueKey: 'TEST-42', trackerCommand: '/approve TEST-gate 2 TEST-artifact', gate }]);
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue({ reason: null, detail: null, specification: 'TEST-specification', instruction: 'TEST-the one step', binding: digest });
});
const NAMES = { 'test-jdk21': 'TEST JDK 21' };
function show(prepared: preparation.Preparation | null, draftView = view({})) {
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue({ ...item, preparation: prepared, toolNames: NAMES });
  vi.spyOn(draft, 'workDraft').mockResolvedValue(draftView);
  render(<MemoryRouter><DecisionDialog itemId="TEST-item" onClose={vi.fn()} onDecided={vi.fn()} /></MemoryRouter>, { wrapper: queryWrapper() });
}
const cells = (table: HTMLElement) => within(table).getAllByRole('row').slice(1).map(row => within(row).getAllByRole('cell').map(cell => cell.textContent));

it('names the bound tools of a prepared task beside each command', async () => {
  show(bound);
  expect(cells(await screen.findByRole('table', { name: 'Checks' }))).toEqual([['TEST-a', 'TEST JDK 21'], ['TEST-b', 'agent image']]);
  expect(screen.getByText(PREPARED_NOTE)).toBeInTheDocument();
  expect(screen.queryByText(/Approval locks in the tools/)).toBeNull();
});

it('names the tools of the build setup for a written plan, and says that the approval fixes them', async () => {
  show(null, view({ toolchain: 'test-java' }));
  expect(cells(await screen.findByRole('table', { name: 'Checks' }))).toEqual([['TEST-now', 'TEST Node']]);
  expect(screen.getByText(`${SETUP_NOTE} ${WRITTEN_NOTE}`)).toBeInTheDocument();
  expect(screen.queryByText(/Your approval covers the exact tools/)).toBeNull();
  expect(screen.getAllByRole('table', { name: 'Checks' })).toHaveLength(1);
  expect(screen.getByText(/run in the agent image/)).toHaveTextContent('Its builds, and the checks without tools, run in the agent image test-java.');
});

it('says before the approval that a tool is gone, so no build would start', async () => {
  show(null, view({ toolNames: {}, toolsRefusal: 'verify_tools:1:tool_unknown:test-node' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('Check 1 of the build setup uses the tool test-node, which this version does not have.');
  expect(screen.getByRole('alert')).toHaveTextContent('Remove it from the check. Approving this plan starts no build.');
  expect(screen.getByText(SETUP_NOTE)).toBeInTheDocument();
  expectNoToolsNote();
  expect(screen.getByRole('region', { name: 'If you approve' })).toHaveTextContent('Approving starts no build, because the tools of a check are refused.');
  expect(cells(screen.getByRole('table', { name: 'Checks' }))).toEqual([['TEST-now', 'test-node']]);
});

it('names only the saved build setup when a tool of it is gone too', async () => {
  show(null, view({ setupChanged: true, toolNames: {}, toolsRefusal: 'verify_tools:1:tool_unknown:test-node' }));
  await screen.findByRole('list', { name: 'Plan steps' });
  const alerts = screen.getAllByRole('alert');
  expect(alerts).toHaveLength(1);
  expect(alerts[0]).toHaveTextContent('The build setup of this repository was saved after the factory began to write this plan.');
  expect(screen.queryByText(/uses the tool test-node/)).toBeNull();
  expect(screen.queryByRole('table', { name: 'Checks' })).toBeNull();
  expectNoToolsNote();
});

it('promises nothing about tools when no check has any', async () => {
  show(null, view({ checks: [{ command: 'TEST-now', tools: [] }] }));
  expect(cells(await screen.findByRole('table', { name: 'Checks' }))).toEqual([['TEST-now', 'agent image']]);
  expect(screen.getByText(SETUP_NOTE)).toBeInTheDocument();
  expectNoToolsNote();
});

it('makes no promise for a prepared ticket without tools', async () => {
  show({ ...bound, checkImages: [] });
  expect(await screen.findByRole('table', { name: 'Checks' })).toBeInTheDocument();
  expectNoToolsNote();
});

it('shows no checks of a build setup that was saved since the plan was begun', async () => {
  show(null, view({ setupChanged: true }));
  expect(await screen.findByRole('list', { name: 'Plan steps' })).toBeInTheDocument();
  expect(screen.queryByRole('table', { name: 'Checks' })).toBeNull();
  expectNoToolsNote();
});

it('names the tools once when the decision is about a result', async () => {
  const result = { ...gate, phase: 'verify' };
  show(bound);
  vi.mocked(api.approvals).mockResolvedValue([{ workItemId: 'TEST-item', issueKey: 'TEST-42', trackerCommand: '/approve TEST-gate 2 TEST-artifact', gate: result }]);
  vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...item, preparation: bound, toolNames: NAMES, phase: 'verify', reason: 'verify_unverified', gate: result, progress: { execution: { runId: 'TEST-run',
    build: { workItemId: 'TEST-item', generation: 2, buildAttemptId: 'TEST-attempt', preparationBinding: digest }, head: 'b'.repeat(40), verificationAttempt: 'TEST-verify', pullRequest: null, reviewId: null,
    verification: { attemptId: 'TEST-verify', head: 'b'.repeat(40), outcome: 'UNVERIFIED', reason: 'check_image_unavailable', checks: [] } } } });
  cleanup();
  render(<MemoryRouter><DecisionDialog itemId="TEST-item" onClose={vi.fn()} onDecided={vi.fn()} /></MemoryRouter>, { wrapper: queryWrapper() });
  expect(cells(await screen.findByRole('table', { name: 'Checks' }))).toEqual([['TEST-a', 'TEST JDK 21', 'Did not run'], ['TEST-b', 'agent image', 'Did not run']]);
  expect(await screen.findByText('Agent may open')).toBeInTheDocument();
  expect(screen.getAllByRole('table', { name: 'Checks' })).toHaveLength(1);
});

it('names the bound tools in the verify step', () => {
  const head = 'b'.repeat(40);
  const execution: preparation.WorkExecution = { runId: 'TEST-run', build: { workItemId: 'TEST-item', generation: 1, buildAttemptId: 'TEST-attempt', preparationBinding: digest }, head,
    verificationAttempt: 'TEST-verify', pullRequest: null, reviewId: null, verification: { attemptId: 'TEST-verify', head, outcome: 'PASSED', reason: null,
      checks: ['TEST-a', 'TEST-b'].map(command => ({ command, exitCode: 0, wallMillis: 1000, outputTail: '' })) } };
  render(<MemoryRouter><AllSteps item={{ ...BARE_ITEM, phase: 'deliver', preparation: bound, toolNames: NAMES, progress: { execution } }} /></MemoryRouter>, { wrapper: queryWrapper() });
  expect(cells(step('Verify').getByRole('table', { name: 'Checks' })).map(row => row[1])).toEqual(['TEST JDK 21', 'agent image']);
});
