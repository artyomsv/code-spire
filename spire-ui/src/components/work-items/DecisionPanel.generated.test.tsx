import { onlineManager, QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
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
const draft: drafts.WorkDraftView = { specification, plan, ticketLink, revisions: { specification: 1, plan: 2 } };
const location = { link: ticketLink, issueKey: 'TEST-42',
  ref: { type: 'GITHUB', origin: 'https://example.invalid', projectId: 'TEST-project', issueId: '42' } };
const retained: preparation.Preparation = {
  specification: { location, origin: 'STORED', sha256: specification.sha256 },
  plan: { location, origin: 'STORED', sha256: plan.sha256 },
  bindingVersion: preparation.STEPS_BINDING, baseBranch: 'main', baseCommit: 'd'.repeat(40),
  harness: 'TEST-harness', model: 'TEST-model', registeredBy: 'TEST-admin',
};
const RESULT_REASONS = { spec: 'specification_written', plan: 'plan_written' } as const;

beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(approvalsApi, 'answer').mockResolvedValue();
  vi.spyOn(approvalsApi, 'revise').mockResolvedValue();
  vi.spyOn(drafts, 'workDraft').mockResolvedValue(draft);
});

afterEach(() => { onlineManager.setOnline(true); });

type Phase = 'spec' | 'plan';

/** How the decision is set up; each field names its variant, so no case leaves one implicit. */
interface Setup {
  /** `readmitted`: generation 2 kept its preparation and asks permission. `written`: the factory just wrote the artifact. */
  decision: 'readmitted' | 'written';
  /** What the preparation evidence endpoint says the prepared task binds. */
  preparationEvidence: 'binds-gate' | 'binds-other';
  /** What the query cache holds before the panel opens. */
  cache: 'empty' | 'draft' | 'decision-and-draft';
  /** The preparation the item kept, when the decision is `readmitted`. */
  kept: preparation.Preparation;
}

const READMITTED: Setup = { decision: 'readmitted', preparationEvidence: 'binds-other', cache: 'empty', kept: retained };

function show(phase: Phase, artifact: string, setup: Setup = READMITTED) {
  const gate: approvalsApi.Gate = {
    id: 'TEST-readmitted', version: 9, generation: 2, phase, state: 'OPEN', artifact, itemRevision: 13, policyRevision: 3,
    openedAt: '2026-09-13T12:00:00Z', expiresAt: '2999-09-14T12:00:00Z', resolver: null, channel: null, note: null,
  };
  const readmitted = setup.decision === 'readmitted';
  const item: gateway.WorkItemDetail = {
    id: 'TEST-item', sourceId: 'TEST-source', repositoryId: 'TEST-repo', repository: 'TEST-owner/TEST-repo',
    issueKey: location.issueKey, trackerUrl: ticketLink, generation: 2, generated: true, phase, gate,
    preparation: readmitted ? setup.kept : null, workflowStatus: 'waiting_approval',
    reason: readmitted ? 'approval_required' : RESULT_REASONS[phase], profile: null,
    revision: 13, updatedAt: gate.openedAt, effectiveModes: {}, admittedModes: {}, policyReason: 'policy_selected',
    ceiling: null, appliedLabels: [], ignoredLabels: [], events: [],
  };
  const approvals = [{ workItemId: item.id, issueKey: item.issueKey, gate }];
  vi.spyOn(gateway, 'getWorkItem').mockResolvedValue(item);
  vi.spyOn(approvalsApi, 'approvals').mockResolvedValue(approvals);
  const evidence = { binding: setup.preparationEvidence === 'binds-gate' ? artifact : binding, reason: null, detail: null,
    specification: 'TEST-prepared specification', instruction: 'TEST-prepared instruction' };
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue(evidence);
  const client = createQueryClient();
  const key = `${gate.id}:${gate.version}:${specification.sha256}:${plan.sha256}`;
  client.setQueryData(workKeys.evidence(item.id, key), evidence);
  if (setup.cache !== 'empty') client.setQueryData(workKeys.draft(item.id, 'current'), draft);
  if (setup.cache === 'decision-and-draft') {
    client.setQueryData(workKeys.approvals(false), approvals);
    client.setQueryData(workKeys.item(item.id), item);
  }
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
  const approve = screen.getByRole('button', { name: 'Approve' });
  expect(approve).toBeEnabled();
  fireEvent.click(approve);
  await waitFor(() => expect(approvalsApi.answer).toHaveBeenCalledWith(gate, expect.any(String), true, ''));
  expect(approvalsApi.answer).toHaveBeenCalledTimes(1);
});

it('offers no Revise on a readmitted plan, whose permission gate the server will not revise', async () => {
  show('plan', plan.sha256);
  const target = within(await screen.findByRole('region', { name: 'What you approve' }));
  expect(target.getByLabelText('Plan steps')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Approve' })).toBeEnabled();
  expect(screen.queryByRole('button', { name: 'Revise with a note' })).toBeNull();
  expect(screen.queryByText(/revisions used/)).toBeNull();
});

it('offers Revise on a plan the factory just wrote', async () => {
  const gate = show('plan', plan.sha256, { ...READMITTED, decision: 'written' });
  const target = within(await screen.findByRole('region', { name: 'What you approve' }));
  expect(target.getByText('2 of 3 revisions used')).toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Decision note'), { target: { value: 'TEST-note' } });
  fireEvent.click(screen.getByRole('button', { name: 'Revise with a note' }));
  await waitFor(() => expect(approvalsApi.revise).toHaveBeenCalledWith(gate, expect.any(String), 'TEST-note'));
});

it('shows the setup the readmitted plan kept, not the repository setting the draft reports today', async () => {
  vi.mocked(drafts.workDraft).mockResolvedValue({ ...draft, agentInternet: { mode: 'OFF', hosts: [] }, checksDeclared: true });
  show('plan', plan.sha256, { ...READMITTED, kept: { ...retained, agentInternet: { mode: 'OPEN', hosts: [] } } });
  const target = within(await screen.findByRole('region', { name: 'What you approve' }));
  expect(target.queryByText(/If you approve, the agent may open/)).toBeNull();
  const effect = screen.getByRole('region', { name: 'If you approve' });
  expect(effect).toHaveTextContent('Registered build setup');
  expect(effect).toHaveTextContent('every site');
  expect(effect).not.toHaveTextContent('its model only');
  expect(within(effect).getByText(/No check commands are set in this item's registered build setup/)).toBeInTheDocument();
  expect(screen.getAllByText(/No check commands are set/)).toHaveLength(1);
});

it('names the kept checks, and gives no check guidance, when the readmitted plan has them', async () => {
  vi.mocked(drafts.workDraft).mockResolvedValue({ ...draft, checksDeclared: false });
  show('plan', plan.sha256, { ...READMITTED, kept: { ...retained, verifyCommands: ['TEST-check'] } });
  const effect = await screen.findByRole('region', { name: 'If you approve' });
  await within(effect).findByText('TEST-check');
  expect(screen.queryByText(/No check commands are set/)).toBeNull();
});

it('shows the draft setup for a plan the factory just wrote, which approval registers afresh', async () => {
  vi.mocked(drafts.workDraft).mockResolvedValue({ ...draft, specification: null, agentInternet: { mode: 'OFF', hosts: [] }, checksDeclared: false });
  show('plan', plan.sha256, { ...READMITTED, decision: 'written' });
  const target = within(await screen.findByRole('region', { name: 'What you approve' }));
  expect(target.getByText(/If you approve, the agent may open/)).toHaveTextContent('its model only');
  expect(screen.queryByRole('region', { name: 'Specification for context' })).toBeNull();
  expect(screen.queryByText('Registered build setup')).toBeNull();
  expect(screen.getAllByText(/No check commands are set/)).toHaveLength(1);
  expect(target.getByText(/No check commands are set for this repository/)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Approve' })).toBeEnabled();
  expectDraftOnly();
});

it('shows only the written specification for approval at a spec gate even when a plan exists', async () => {
  show('spec', specification.sha256, { ...READMITTED, decision: 'written' });
  const target = within(await screen.findByRole('region', { name: 'What you approve' }));
  expect(target.getByText(/Specification — written by the factory/)).toBeInTheDocument();
  expect(target.getByLabelText('Specification text')).toHaveTextContent(specification.text);
  expect(target.getByText('1 of 3 revisions used')).toBeInTheDocument();
  expect(screen.queryByRole('region', { name: 'Specification for context' })).toBeNull();
  expect(screen.queryByLabelText('Plan steps')).toBeNull();
  expect(screen.queryByText(/Plan — written by the factory/)).toBeNull();
  expectDraftOnly();
});

it('waits for a paused draft read although the cache holds a matching draft', async () => {
  onlineManager.setOnline(false);
  show('plan', plan.sha256, { ...READMITTED, preparationEvidence: 'binds-gate', cache: 'decision-and-draft' });
  await screen.findByText('Reading the written plan…');
  expectBlocked();
  await act(async () => { onlineManager.setOnline(true); });
  expect(await screen.findByLabelText('Plan steps')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Approve' })).toBeEnabled();
});

describe.each([
  { phase: 'spec', field: 'specification', other: plan.sha256, label: 'Specification text' },
  { phase: 'plan', field: 'plan', other: specification.sha256, label: 'Plan steps' },
] as const)('generated $phase decision', ({ phase, field, other, label }) => {
  const digest = draft[field]!.sha256;
  const variants = [
    { decision: 'readmitted', cache: 'draft' },
    { decision: 'written', cache: 'empty' },
  ] as const;

  it.each(variants)('waits for its own artifact when $decision', async ({ decision, cache }) => {
    let finish!: (value: drafts.WorkDraftView) => void;
    vi.mocked(drafts.workDraft).mockReturnValue(new Promise(resolve => { finish = resolve; }));
    show(phase, digest, { ...READMITTED, decision, cache, preparationEvidence: 'binds-gate' });
    await screen.findByText(`Reading the written ${field}…`);
    expectBlocked();
    await act(async () => finish(draft));
    expect(await screen.findByLabelText(label)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Approve' })).toBeEnabled();
    expectDraftOnly();
  });

  it('keeps a failed refresh blocked despite a matching cached draft and preparation', async () => {
    vi.mocked(drafts.workDraft).mockRejectedValue(new Error('TEST-unavailable'));
    show(phase, digest, { ...READMITTED, preparationEvidence: 'binds-gate', cache: 'draft' });
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent(`The written ${field} could not be read`);
    expect(alert).toHaveTextContent('open it again to retry');
    expect(alert).toHaveTextContent('TEST-readmitted');
    expectBlocked();
  });

  it.each([
    { problem: 'absent', value: null, error: 'could not be read' },
    { problem: 'digestless', value: { ...draft[field]!, sha256: '' }, error: 'has no digest' },
    { problem: 'changed', value: { ...draft[field]!, sha256: 'e'.repeat(64) }, error: `The ${field} changed` },
  ])('blocks an artifact that is $problem despite matching preparation', async ({ value, error }) => {
    vi.mocked(drafts.workDraft).mockResolvedValue({ ...draft, [field]: value });
    show(phase, digest, { ...READMITTED, preparationEvidence: 'binds-gate' });
    expect(await screen.findByRole('alert')).toHaveTextContent(error);
    expectBlocked();
  });

  // Equal digests are not enough: an empty or blank digest on both sides binds nothing.
  it.each(['', '   '])('blocks a gate and an artifact that both carry the blank digest "%s"', async blank => {
    vi.mocked(drafts.workDraft).mockResolvedValue({ ...draft, [field]: { ...draft[field]!, sha256: blank } });
    show(phase, blank, { ...READMITTED, preparationEvidence: 'binds-gate' });
    expect(await screen.findByRole('alert')).toHaveTextContent('has no digest');
    expectBlocked();
  });

  it.each(variants)('rejects the other phase digest when $decision', async ({ decision }) => {
    show(phase, other, { ...READMITTED, decision, preparationEvidence: 'binds-gate' });
    expect(await screen.findByRole('alert')).toHaveTextContent(`The ${field} changed`);
    expectBlocked();
  });
});

it('does not read or show cached draft evidence to a viewer', async () => {
  vi.mocked(auth.fetchMe).mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-viewer', roles: ['spire-viewer'] });
  show('plan', plan.sha256, { ...READMITTED, cache: 'draft' });
  await screen.findByText(/Only an administrator can answer/);
  expect(drafts.workDraft).not.toHaveBeenCalled();
  expectDraftOnly();
  expect(screen.queryByLabelText('Plan steps')).toBeNull();
  expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
  expect(screen.queryByRole('button', { name: 'Reject' })).toBeNull();
});
