import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import * as api from './approvalsApi';
import * as preparation from './workPreparationApi';
import DecisionDialog from './DecisionDialog';
import { noChecksOutcome } from './VerifyResult';
import { queryWrapper } from '../../test/queryWrapper';

// Accept unverified (artyomsv/code-spire#615): a build whose checks did not run could only be retried or stopped.
const artifact = (key: string): preparation.Artifact => ({ sha256: key.repeat(64).slice(0, 64),
  location: { ref: { type: 'GITHUB', origin: 'https://TEST.example', projectId: 'TEST-project', issueId: `TEST-${key}` }, issueKey: key, link: `https://TEST.example/issues/${key}` } });
const gate: api.Gate = { id: 'TEST-gate', version: 7, state: 'OPEN', phase: 'verify', generation: 2, itemRevision: 11, policyRevision: 3,
  artifact: 'TEST-sha256', openedAt: '2026-09-13T12:00:00Z', expiresAt: '2999-09-14T12:00:00Z', resolver: null, channel: null, note: null };
const row: api.Approval = { workItemId: 'TEST-item', issueKey: 'TEST-42', trackerCommand: '/approve TEST-gate 2 TEST-artifact', gate };
const planRow: api.Approval = { ...row, gate: { ...gate, phase: 'plan' } };
const base = { id: 'TEST-item', sourceId: 'TEST-source', repositoryId: 'TEST-repository', repository: 'TEST-owner/TEST-repo', issueKey: 'TEST-42',
  trackerUrl: 'https://TEST.example/issues/42', generation: 2, phase: 'verify', workflowStatus: 'waiting_approval', reason: 'verify_unverified', profile: null,
  revision: 11, updatedAt: '2026-09-13T12:00:00Z', effectiveModes: {}, admittedModes: {}, policyReason: 'policy_selected', ceiling: null, appliedLabels: [], ignoredLabels: [], events: [], gate,
  effectiveLimits: { gateTtlSeconds: 86400, maxRunsPerItem: 5, maxStepsPerPlan: 20, maxWallClockSeconds: 7200, maxCostMillicents: 2_000_000, maxCallsPerItem: 40, protectedPaths: [] },
  preparation: { specification: artifact('71'), plan: artifact('72'), baseBranch: 'main', baseCommit: 'a0f8a41'.padEnd(40, '0'), harness: 'TEST-harness', model: 'TEST-model', registeredBy: 'TEST-operator' },
} satisfies gateway.WorkItemDetail;
const withResult = (reason: string, outcome: 'UNVERIFIED' | 'FAILED', itemReason: string) => ({ ...base, reason: itemReason, progress: { execution: { verification: {
  attemptId: 'TEST-attempt', head: 'a'.repeat(40), outcome, reason, checks: [] } } } }) as unknown as typeof base;
const decided = vi.fn();

afterEach(cleanup);
beforeEach(() => {
  decided.mockReset();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'approvals').mockResolvedValue([row]);
  vi.spyOn(api, 'answer').mockResolvedValue();
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue({ reason: null, detail: null, specification: 'TEST-specification text',
    instruction: 'TEST-the one step', binding: gate.artifact! });
});
function show(item: typeof base) {
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue(item);
  return render(<MemoryRouter><DecisionDialog itemId="TEST-item" onClose={vi.fn()} onDecided={decided} /></MemoryRouter>, { wrapper: queryWrapper() });
}
const unverified = (reason: string) => withResult(reason, 'UNVERIFIED', 'verify_unverified');

it('Accept unverified needs a note and sends it to its own endpoint', async () => {
  const accept = vi.spyOn(api, 'acceptUnverified').mockResolvedValue();
  show(unverified('tool_missing'));
  const button = await screen.findByRole('button', { name: 'Accept unverified' });
  expect(button).toBeDisabled();
  expect(screen.getByRole('region', { name: 'If you accept unverified' })).toHaveTextContent('who accepted it');
  expect(screen.getByRole('button', { name: 'Retry build' })).toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Decision note', { selector: 'textarea' }), { target: { value: ' TEST-why ' } });
  fireEvent.click(button);
  await waitFor(() => expect(decided).toHaveBeenCalledWith('Accepted the build unverified. The item continues.'));
  expect(accept).toHaveBeenCalledWith(gate, expect.any(String), 'TEST-why');
  expect(api.answer).not.toHaveBeenCalled();
});
it('offers both answers for a full quota, and says to make room before a new build', async () => {
  show(unverified('runtime_quota_full'));
  expect(await screen.findByRole('button', { name: 'Accept unverified' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Retry build' })).toBeInTheDocument();
  const found = screen.getByRole('region', { name: 'What the checks found' });
  expect(found).toHaveTextContent('quota of the run namespace was full');
  expect(found).toHaveTextContent('then press Retry build');
});
it('offers both answers when the image of a check could not be made, and links the registries', async () => {
  show(unverified('check_image_unavailable'));
  expect(await screen.findByRole('button', { name: 'Accept unverified' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Retry build' })).toBeInTheDocument();
  expect(screen.getByRole('region', { name: 'What the checks found' })).toHaveTextContent('This says nothing about the code');
  expect(screen.getByRole('link', { name: 'Open Image registries' })).toHaveAttribute('href', '/settings/image-registries');
});
it('gives the advice about the registry to administrators only', async () => {
  vi.mocked(auth.fetchMe).mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-viewer', roles: ['spire-viewer'] });
  show(unverified('check_image_unavailable'));
  expect(await screen.findByText('Only an administrator can answer this decision.')).toBeInTheDocument();
  expect(screen.getByRole('region', { name: 'What the checks found' })).toHaveTextContent('This says nothing about the code');
  expect(screen.queryByRole('link', { name: 'Open Image registries' })).toBeNull();
});
it('offers no Retry build when the item has no check commands, and says why', async () => {
  show(unverified('no_checks_declared'));
  expect(await screen.findByRole('button', { name: 'Accept unverified' })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Retry build' })).toBeNull();
  expect(screen.getByRole('button', { name: 'Stop' })).toBeEnabled();
  expect(screen.getByRole('region', { name: 'If you approve' })).toHaveTextContent('Retry build is not offered');
});
it.each([['check_failed', 'FAILED', 'verify_failed'], ['checkpoint_missing', 'UNVERIFIED', 'verify_unverified'],
  ['step_run_failed', 'UNVERIFIED', 'verify_unverified']] as const)('never offers Accept unverified for %s', async (reason, outcome, itemReason) => {
  show(withResult(reason, outcome, itemReason));
  expect(await screen.findByRole('button', { name: 'Retry build' })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Accept unverified' })).toBeNull();
});
it('never offers Accept unverified to a viewer', async () => {
  vi.mocked(auth.fetchMe).mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-viewer', roles: ['spire-viewer'] });
  show(unverified('no_checks_declared'));
  expect(await screen.findByText('Only an administrator can answer this decision.')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Accept unverified' })).toBeNull();
});
it('a plan decision says what happens to builds when no checks are set', async () => {
  const planItem = { ...base, phase: 'plan', reason: 'approval_required', gate: planRow.gate };
  vi.mocked(api.approvals).mockResolvedValue([planRow]);
  show({ ...planItem, effectiveModes: { VERIFY: 'approve' } });
  expect(await screen.findByText(/Each build stops as unverified/)).toBeInTheDocument();
  cleanup();
  show({ ...planItem, effectiveModes: { VERIFY: 'auto' } });
  expect(await screen.findByText(/Each build goes on without verification/)).toBeInTheDocument();
  expect(screen.queryByText(/Each build stops as unverified/)).toBeNull();
  cleanup();
  show({ ...planItem, preparation: { ...planItem.preparation, verifyCommands: ['TEST-check'] } } as typeof base);
  await waitFor(() => expect(screen.getByRole('button', { name: 'Approve' })).toBeEnabled());
  expect(screen.queryByText(/No check commands are set/)).toBeNull();
});

it('names what each verify mode does with a build that has no check commands', () => {
  expect(noChecksOutcome({ VERIFY: 'auto' })).toMatch(/goes on without verification/);
  expect(noChecksOutcome({ VERIFY: 'approve' })).toMatch(/waits for a person/);
  expect(noChecksOutcome({ VERIFY: 'off' })).toMatch(/ends as not eligible/);
  expect(noChecksOutcome(null)).toMatch(/ends as not eligible/);
});

it('keeps the refused reason and requires a separate acceptance on the refreshed verify gate', async () => {
  const current = unverified('tool_missing');
  const fresh = { ...gate, id: 'TEST-replacement', version: 1, policyRevision: 4 };
  const post = vi.spyOn(auth, 'apiFetch').mockImplementationOnce(async () => {
    vi.mocked(api.approvals).mockResolvedValue([{ ...row, gate: fresh }]);
    vi.mocked(gateway.getWorkItem).mockResolvedValue({ ...current, gate: fresh });
    return Response.json({ reason: 'policy_changed_requires_new_decision' }, { status: 409 });
  }).mockResolvedValueOnce(Response.json({ reason: 'verify_accepted_unverified' }));
  show(current);
  const note = () => screen.getByLabelText('Decision note', { selector: 'textarea' });
  const accept = await screen.findByRole('button', { name: 'Accept unverified' });
  fireEvent.change(note(), { target: { value: 'TEST-first' } });
  fireEvent.click(accept);
  const review = await screen.findByRole('button', { name: 'Review the new verify decision' });
  await waitFor(() => expect(review).toBeEnabled());
  expect(screen.getByRole('alert')).toHaveTextContent('factory policy changed');
  expect(screen.queryByText(/re-admit/i)).toBeNull();
  expect(decided).not.toHaveBeenCalled();
  fireEvent.click(review);
  expect(screen.queryByRole('alert')).toBeNull();
  expect(note()).toHaveValue('');
  const next = screen.getByRole('button', { name: 'Accept unverified' });
  expect(next).toBeDisabled();
  fireEvent.change(note(), { target: { value: 'TEST-second' } });
  fireEvent.click(next);
  await waitFor(() => expect(decided).toHaveBeenCalledTimes(1));
  expect(post.mock.calls.map(([url]) => url)).toEqual(['/api/approvals/TEST-gate/accept-unverified', '/api/approvals/TEST-replacement/accept-unverified']);
  const [first, second] = post.mock.calls.map(([, request]) => JSON.parse(String(request?.body)));
  expect(second).toEqual({ expectedVersion: 1, idempotencyKey: expect.any(String), note: 'TEST-second' });
  expect(second.idempotencyKey).not.toBe(first.idempotencyKey);
});
