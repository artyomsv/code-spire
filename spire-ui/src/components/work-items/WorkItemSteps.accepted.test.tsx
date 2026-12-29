import { cleanup, render } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { formatShortTime } from '../../format';
import type { WorkExecution } from './workPreparationApi';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';
import { AllSteps, step, type StepItem } from '../../test/workItemSteps';

afterEach(cleanup);
beforeEach(() => {
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
});

type Item = StepItem;
const MODES = { INTAKE: 'auto', SPEC: 'auto', PLAN: 'approve', BUILD: 'auto', VERIFY: 'auto', DELIVER: 'draft_pr', REVIEW: 'auto', LAND: 'approve' };
const execution: WorkExecution = { runId: 'TEST-run',
  build: { workItemId: 'TEST-item', generation: 1, buildAttemptId: 'TEST-attempt', preparationBinding: 'a'.repeat(64) },
  head: 'b'.repeat(40), verificationAttempt: 'TEST-verify', pullRequest: null, reviewId: null,
  verification: { attemptId: 'TEST-verify', head: 'b'.repeat(40), outcome: 'UNVERIFIED', reason: 'no_checks_declared', checks: [] } };
const accepted = (sequence: number, generation: number, note: string) => ({ sequence, type: 'VERIFY_ACCEPTED', reason: 'verify_accepted_unverified',
  occurredAt: '2026-12-20T10:00:00Z', phase: 'verify', generation, resolver: 'TEST-subject', note });

// artyomsv/code-spire#615: an accepted build is not a verified one, and the journey says who accepted it and why.
const itemWith = (events: Item['events']): Item => ({ id: 'TEST-item', issueKey: '1', trackerUrl: 'https://TEST.example/1', repositoryId: 'TEST-repository', generation: 1, phase: 'deliver', workflowStatus: 'active', reason: 'phase_started', effectiveModes: MODES,
    profile: { id: 'TEST-profile', name: 'TEST-assisted', version: 1 }, appliedLabels: [], ignoredLabels: [], people: [], builds: [], gate: null,
    operators: [{ subject: 'TEST-subject', username: 'TEST-username', displayName: 'TEST-Operator' }],
    events, progress: { execution } });
const show = (item: Item) => render(<MemoryRouter><AllSteps item={item} /></MemoryRouter>, { wrapper: queryWrapper() });

it('an accepted unverified build names who accepted it and keeps no tick', () => {
  show(itemWith([accepted(9, 1, 'TEST-no checks in this repository'), accepted(3, 0, 'TEST-earlier attempt')]));
  expect(step('Verify').getByText(/Accepted unverified by TEST-Operator/)).toBeInTheDocument();
  expect(step('Verify').getByText('TEST-no checks in this repository')).toBeInTheDocument();
  expect(step('Verify').queryByText('TEST-earlier attempt')).toBeNull();
  expect(step('Verify').getAllByText('Not checked')).not.toHaveLength(0);
  expect(step('Verify').queryByLabelText('Passed')).toBeNull();
});

it('a build that skipped verification names nobody and keeps no tick', () => {
  show(itemWith([{ ...accepted(9, 1, ''), type: 'VERIFY_SKIPPED', reason: 'verify_skipped_no_checks', resolver: null, note: null }]));
  expect(step('Verify').getByText(/^No check commands were set for this item/)).toBeInTheDocument();
  expect(step('Verify').queryByText(/Accepted unverified by/)).toBeNull();
  expect(step('Verify').queryByLabelText('Passed')).toBeNull();
});

it('says once how often the checks were skipped', () => {
  const skipped = (sequence: number, generation: number, at: string) => ({ ...accepted(sequence, generation, ''), type: 'VERIFY_SKIPPED',
    reason: 'verify_skipped_no_checks', resolver: null, note: null, occurredAt: at });
  show(itemWith([skipped(3, 0, '2026-12-20T07:00:00Z'), skipped(5, 1, '2026-12-20T08:00:00Z'), skipped(9, 1, '2026-12-20T10:00:00Z')]));
  expect(step('Verify').getByText(/^No check commands/)).toHaveTextContent(`The factory skipped this step 2 times, last on ${formatShortTime('2026-12-20T10:00:00Z')}`);
  expect(step('Verify').getByRole('link', { name: 'Set check commands' })).toHaveAttribute('href', '/settings/repositories?build=TEST-repository');
});
