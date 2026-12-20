import { QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as gateway from '../../api';
import * as auth from '../../auth';
import { createQueryClient } from '../../queryClient';
import * as approvalsApi from './approvalsApi';
import DecisionPanel from './DecisionPanel';
import * as drafts from './workDraftApi';
import * as preparation from './workPreparationApi';
import { workKeys } from './workQueries';

const specification = { text: 'TEST-reused specification', sha256: 'a'.repeat(64), comment: null };
const plan = { sha256: 'b'.repeat(64), text: '{}', comment: null, steps: [
  { id: 'TEST-1', title: 'TEST-first change', instruction: 'TEST-add field', doneWhen: 'TEST-field exists' },
  { id: 'TEST-2', title: 'TEST-second change', instruction: 'TEST-display field', doneWhen: 'TEST-field visible' },
] };
const binding = 'c'.repeat(64);
const ticketLink = 'https://example.invalid/issues/42';
const draft = { specification, plan, ticketLink, revisions: { specification: 1, plan: 2 } };
const location = { link: ticketLink, issueKey: 'TEST-42',
  ref: { type: 'GITHUB', origin: 'https://example.invalid', projectId: 'TEST-project', issueId: '42' } };
const retained: preparation.Preparation = {
  specification: { location, origin: 'STORED', sha256: specification.sha256 },
  plan: { location, origin: 'STORED', sha256: plan.sha256 },
  bindingVersion: preparation.STEPS_BINDING, baseBranch: 'main', baseCommit: 'd'.repeat(40),
  harness: 'TEST-harness', model: 'TEST-model', registeredBy: 'TEST-admin',
};

beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(approvalsApi, 'answer').mockResolvedValue();
  vi.spyOn(drafts, 'workDraft').mockResolvedValue(draft);
});

type Phase = 'spec' | 'plan';
function show(phase: Phase, artifact: string, { prepared = true, matchingPreparation = false, cachedDraft = false } = {}) {
  const gate: approvalsApi.Gate = {
    id: 'TEST-readmitted', version: 9, generation: 2, phase, state: 'OPEN', artifact, itemRevision: 13, policyRevision: 3,
    openedAt: '2026-09-13T12:00:00Z', expiresAt: '2999-09-14T12:00:00Z', resolver: null, channel: null, note: null,
  };
  const item: gateway.WorkItemDetail = {
    id: 'TEST-item', sourceId: 'TEST-source', repositoryId: 'TEST-repo', repository: 'TEST-owner/TEST-repo',
    issueKey: location.issueKey, trackerUrl: ticketLink, generation: 2, generated: true, phase, gate,
    preparation: prepared ? retained : null, workflowStatus: 'waiting_approval', reason: 'approval_required', profile: null,
    revision: 13, updatedAt: gate.openedAt, effectiveModes: {}, admittedModes: {}, policyReason: 'policy_selected',
    ceiling: null, appliedLabels: [], ignoredLabels: [], events: [],
  };
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue(item);
  vi.spyOn(approvalsApi, 'approvals').mockResolvedValue([{ workItemId: item.id, issueKey: item.issueKey, gate }]);
  const evidence = { binding: matchingPreparation ? artifact : binding, reason: null, detail: null,
    specification: 'TEST-prepared specification', instruction: 'TEST-prepared instruction' };
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue(evidence);
  const client = createQueryClient();
  const key = `${gate.id}:${gate.version}:${specification.sha256}:${plan.sha256}`;
  client.setQueryData(workKeys.evidence(item.id, key), evidence);
  if (cachedDraft) client.setQueryData(workKeys.draft(item.id, 'current'), draft);
  render(<QueryClientProvider client={client}><MemoryRouter>
    <DecisionPanel itemId={item.id} title="TEST-ticket" onClose={vi.fn()} onDecided={vi.fn()} />
  </MemoryRouter></QueryClientProvider>);
  return gate;
}

function expectDraftOnly() {
  expect(preparation.preparationEvidence).not.toHaveBeenCalled();
  expect(screen.queryByText(/TEST-prepared|prepared task|Reading the tickets/i)).toBeNull();
  expect(screen.queryByText(/composed from|\b(one|1) step\b|No check commands are set for this item/i)).toBeNull();
  expect(screen.queryByRole('link', { name: '#TEST-42' })).toBeNull();
  expect(approvalsApi.answer).not.toHaveBeenCalled();
}

function expectBlocked() {
  expectDraftOnly();
  expect(screen.queryByRole('region', { name: 'What you approve' })).toBeNull();
  expect(screen.queryByRole('region', { name: 'Specification for context' })).toBeNull();
  expect(screen.getByRole('button', { name: 'Approve' })).toBeDisabled();
  expect(screen.getByRole('button', { name: 'Reject' })).toBeEnabled();
  expect(screen.queryByRole('button', { name: 'Revise with a note' })).toBeNull();
  expect(screen.queryByLabelText('Plan steps')).toBeNull();
  expect(screen.queryByLabelText('Specification text')).toBeNull();
}

it('approves the reused two-step plan only on click for the current generation 2 gate', async () => {
  const gate = show('plan', plan.sha256);
  const context = within(await screen.findByRole('region', { name: 'Specification for context' }));
  expect(context.getByLabelText('Specification text')).toHaveTextContent(specification.text);
  expect(context.queryByLabelText('Plan steps')).toBeNull();
  const target = within(screen.getByRole('region', { name: 'What you approve' }));
  expect(target.queryByLabelText('Specification text')).toBeNull();
  expect(target.getByText(/Plan — written by the factory · 2 steps/)).toBeInTheDocument();
  const steps = within(target.getByRole('list', { name: 'Plan steps' })).getAllByRole('listitem');
  expect(steps).toHaveLength(2);
  plan.steps.forEach((step, index) => {
    expect(within(steps[index]).getByText(step.title)).toBeInTheDocument();
    expect(within(steps[index]).getByText(`Done when: ${step.doneWhen}`)).toBeInTheDocument();
  });
  expect(screen.getByRole('region', { name: 'If you approve' })).toHaveTextContent(retained.model);
  expectDraftOnly();
  expect(target.getByText('2 of 3 revisions used')).toBeInTheDocument();
  const approve = screen.getByRole('button', { name: 'Approve' });
  expect(approve).toBeEnabled();
  fireEvent.click(approve);
  await waitFor(() => expect(approvalsApi.answer).toHaveBeenCalledWith(gate, expect.any(String), true, ''));
  expect(approvalsApi.answer).toHaveBeenCalledTimes(1);
});

it('shows only the written specification for approval at a spec gate even when a plan exists', async () => {
  show('spec', specification.sha256);
  const target = within(await screen.findByRole('region', { name: 'What you approve' }));
  expect(target.getByText(/Specification — written by the factory/)).toBeInTheDocument();
  expect(target.getByLabelText('Specification text')).toHaveTextContent(specification.text);
  expect(target.getByText('1 of 3 revisions used')).toBeInTheDocument();
  expect(screen.queryByRole('region', { name: 'Specification for context' })).toBeNull();
  expect(screen.queryByLabelText('Plan steps')).toBeNull();
  expect(screen.queryByText(/Plan — written by the factory/)).toBeNull();
  expectDraftOnly();
});

it('shows a matching plan without specification context and gives check guidance once', async () => {
  vi.mocked(drafts.workDraft).mockResolvedValue({ ...draft, specification: null, checksDeclared: false });
  show('plan', plan.sha256);
  const target = within(await screen.findByRole('region', { name: 'What you approve' }));
  expect(target.getByLabelText('Plan steps')).toBeInTheDocument();
  expect(screen.queryByRole('region', { name: 'Specification for context' })).toBeNull();
  expect(screen.getAllByText(/No check commands are set/)).toHaveLength(1);
  expect(screen.getByRole('button', { name: 'Approve' })).toBeEnabled();
  expectDraftOnly();
});

describe.each([
  { phase: 'spec', field: 'specification', other: plan.sha256, label: 'Specification text' },
  { phase: 'plan', field: 'plan', other: specification.sha256, label: 'Plan steps' },
] as const)('generated $phase decision', ({ phase, field, other, label }) => {
  const digest = draft[field].sha256;

  it.each([true, false])('waits for its own artifact with retained preparation = %s', async prepared => {
    let finish!: (value: drafts.WorkDraftView) => void;
    vi.mocked(drafts.workDraft).mockReturnValue(new Promise(resolve => { finish = resolve; }));
    show(phase, digest, { prepared, matchingPreparation: true, cachedDraft: prepared });
    await screen.findByText(`Reading the written ${field}…`);
    expectBlocked();
    await act(async () => finish(draft));
    expect(await screen.findByLabelText(label)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Approve' })).toBeEnabled();
    expectDraftOnly();
  });

  it('keeps a failed refresh blocked despite a matching cached draft and preparation', async () => {
    vi.mocked(drafts.workDraft).mockRejectedValue(new Error('TEST-unavailable'));
    show(phase, digest, { matchingPreparation: true, cachedDraft: true });
    expect(await screen.findByRole('alert')).toHaveTextContent(`The written ${field} could not be read`);
    expectBlocked();
  });

  it.each([
    { problem: 'absent', value: null, error: 'could not be read' },
    { problem: 'digestless', value: { ...draft[field], sha256: '' }, error: 'has no digest' },
    { problem: 'changed', value: { ...draft[field], sha256: 'e'.repeat(64) }, error: `The ${field} changed` },
  ])('blocks an artifact that is $problem despite matching preparation', async ({ value, error }) => {
    vi.mocked(drafts.workDraft).mockResolvedValue({ ...draft, [field]: value });
    show(phase, digest, { matchingPreparation: true });
    expect(await screen.findByRole('alert')).toHaveTextContent(error);
    expectBlocked();
  });

  it.each([true, false])('rejects the other phase digest with retained preparation = %s', async prepared => {
    show(phase, other, { prepared, matchingPreparation: true });
    expect(await screen.findByRole('alert')).toHaveTextContent(`The ${field} changed`);
    expectBlocked();
  });
});

it('does not read or show cached draft evidence to a viewer', async () => {
  vi.mocked(auth.fetchMe).mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-viewer', roles: ['spire-viewer'] });
  show('plan', plan.sha256, { cachedDraft: true });
  await screen.findByText(/Only an administrator can answer/);
  expect(drafts.workDraft).not.toHaveBeenCalled();
  expectDraftOnly();
  expect(screen.queryByLabelText('Plan steps')).toBeNull();
  expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
  expect(screen.queryByRole('button', { name: 'Reject' })).toBeNull();
});
