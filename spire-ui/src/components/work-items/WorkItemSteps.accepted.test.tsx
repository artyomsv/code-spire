import { cleanup, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import WorkItemSteps from './WorkItemSteps';
import type { WorkExecution } from './workPreparationApi';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';

afterEach(cleanup);
beforeEach(() => {
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
});

type Item = Parameters<typeof WorkItemSteps>[0]['item'];
const MODES = { INTAKE: 'auto', SPEC: 'auto', PLAN: 'approve', BUILD: 'auto', VERIFY: 'auto', DELIVER: 'draft_pr', REVIEW: 'auto', LAND: 'approve' };
const execution: WorkExecution = { runId: 'TEST-run',
  build: { workItemId: 'TEST-item', generation: 1, buildAttemptId: 'TEST-attempt', preparationBinding: 'a'.repeat(64) },
  head: 'b'.repeat(40), verificationAttempt: 'TEST-verify', pullRequest: null, reviewId: null,
  verification: { attemptId: 'TEST-verify', head: 'b'.repeat(40), outcome: 'UNVERIFIED', reason: 'no_checks_declared', checks: [] } };
const accepted = (sequence: number, generation: number, note: string) => ({ sequence, type: 'VERIFY_ACCEPTED', reason: 'verify_accepted_unverified',
  occurredAt: '2026-12-20T10:00:00Z', phase: 'verify', generation, resolver: 'TEST-subject', note });
const step = (name: string) => within(screen.getByRole('listitem', { name: (accessible) => /^Step \d: (.*)$/.exec(accessible)?.[1] === name }));

// artyomsv/code-spire#615: an accepted build is not a verified one, and the journey says who accepted it and why.
const itemWith = (events: Item['events']): Item => ({ id: 'TEST-item', generation: 1, phase: 'deliver', workflowStatus: 'active', reason: 'phase_started', effectiveModes: MODES,
    profile: { id: 'TEST-profile', name: 'TEST-assisted', version: 1 }, appliedLabels: [], ignoredLabels: [], people: [], builds: [], gate: null,
    operators: [{ subject: 'TEST-subject', username: 'TEST-username', displayName: 'TEST-Operator' }],
    events, progress: { execution } });
const show = (item: Item) => render(<MemoryRouter><WorkItemSteps item={item} current={<span>TEST-current action</span>} /></MemoryRouter>, { wrapper: queryWrapper() });

it('an accepted unverified build names who accepted it and keeps no tick', () => {
  show(itemWith([accepted(9, 1, 'TEST-no checks in this repository'), accepted(3, 0, 'TEST-earlier attempt')]));
  expect(step('Verify').getByText(/Accepted unverified by TEST-Operator/)).toBeInTheDocument();
  expect(step('Verify').getByText('TEST-no checks in this repository')).toBeInTheDocument();
  expect(step('Verify').queryByText('TEST-earlier attempt')).toBeNull();
  expect(step('Verify').getByText('Not checked')).toBeInTheDocument();
  expect(step('Verify').queryByLabelText('Passed')).toBeNull();
});

it('a build that skipped verification names nobody and keeps no tick', () => {
  show(itemWith([{ ...accepted(9, 1, ''), type: 'VERIFY_SKIPPED', reason: 'verify_skipped_no_checks', resolver: null, note: null }]));
  expect(step('Verify').getByText(/Skipped: no check commands are set/)).toBeInTheDocument();
  expect(step('Verify').queryByText(/Accepted unverified by/)).toBeNull();
  expect(step('Verify').queryByLabelText('Passed')).toBeNull();
});
