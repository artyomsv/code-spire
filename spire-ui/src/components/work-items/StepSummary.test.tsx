import { act, cleanup, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { item } from '../../test/decisionPanelFixture';
import { BARE_ITEM } from '../../test/workItemSteps';
import { queryWrapper } from '../../test/queryWrapper';
import StepSummary from './StepSummary';
import * as draftApi from './workDraftApi';
import * as reviewApi from './workReviewApi';
import type { ItemReview, ReviewFindingLine } from './workReviewApi';

afterEach(cleanup);

const finding = (overrides: Partial<ReviewFindingLine> = {}): ReviewFindingLine =>
  ({ state: 'new', sev: 'warning', loc: 'TEST:1', message: 'TEST', blocking: false, url: null, round: null, ...overrides });
const review = (overrides: Partial<ItemReview>): ItemReview => ({ id: 'TEST', workspace: 'TEST', slug: 'TEST', pr: 901, status: 'completed', degraded: false,
  verdict: 'changes_requested', round: 1, url: null, blockApprovalAt: 'MAJOR', unreadable: false, blocking: 0, findings: [], ...overrides });

async function show(value: ItemReview) {
  vi.spyOn(reviewApi, 'workItemReview').mockResolvedValue({ review: value });
  const reviewed = { ...item, pullRequest: { number: 901, url: 'https://forge.example.test/TEST/901', draft: false } };
  return render(<p data-testid="line"><StepSummary item={reviewed} phase="review" /></p>, { wrapper: queryWrapper() });
}

it('counts what blocks and what else is open, and leaves closed findings out', async () => {
  await show(review({ blocking: 1, findings: [finding({ blocking: true }), finding(), finding(), finding({ state: 'fixed' })] }));
  expect(await screen.findByText('1 blocks approval')).toBeInTheDocument();
  expect(screen.getByTestId('line')).toHaveTextContent('1 blocks approval2 more findings');
});

it('says how the pull request stands and what its checks say, and nothing before the first read', () => {
  const pullRequest = { number: 901, url: 'https://forge.example.test/TEST/901', draft: true };
  const read = { number: 901, state: 'open' as const, merged: false, draft: false, headSha: 'a'.repeat(40), headBranch: 'TEST-head', baseBranch: 'main', conflict: null,
    checks: { state: 'PENDING', done: 28, total: 33, failed: 0, inconclusive: 0 }, size: null, readAt: '1970-01-01T00:00:00Z' };
  const line = (pullRequestState: typeof read | null) => {
    cleanup();
    render(<p data-testid="line"><StepSummary item={{ ...BARE_ITEM, pullRequest, pullRequestState }} phase="deliver" /></p>, { wrapper: queryWrapper() });
    return screen.getByTestId('line').textContent;
  };
  expect(line(read)).toBe('Pull request #901 is open and ready for review · 28 of 33 checks passed');
  expect(line({ ...read, draft: true })).toBe('Pull request #901 is open as a draft · 28 of 33 checks passed');
  expect(line({ ...read, merged: true })).toBe('Pull request #901 is merged');
  expect(line(null)).toBe('');
});

it('calls nothing clean before the review is complete', async () => {
  await show(review({ status: 'waiting_for_checks' }));
  expect(await screen.findByText('waits for CI')).toBeInTheDocument();
  expect(screen.getByTestId('line')).not.toHaveTextContent('No open findings');
  cleanup();
  await show(review({}));
  expect(await screen.findByText('No open findings')).toBeInTheDocument();
});

it('calls nothing clean when the findings cannot be read', async () => {
  await show(review({ unreadable: true, blocking: null }));
  await waitFor(() => expect(reviewApi.workItemReview).toHaveBeenCalled());
  await act(async () => {});
  expect(screen.getByTestId('line')).toBeEmptyDOMElement();
});

it('counts the questions of every part that asks some', async () => {
  const text = '## Outcome\nTEST\n## Open questions\nNone\n## Open questions\n- TEST-1\n- TEST-2';
  vi.spyOn(draftApi, 'workDraft').mockResolvedValue({ specification: { text, sha256: 'a'.repeat(64), comment: null }, plan: null,
    revisions: { specification: 0, plan: 0 }, ticketLink: 'https://forge.example.test/1' });
  const written = { sequence: 1, type: 'DRAFT_ARTIFACT_WRITTEN', reason: 'TEST', occurredAt: '1970-01-01T00:00:00Z', generation: 1 };
  render(<p><StepSummary item={{ ...BARE_ITEM, events: [written] }} phase="spec" /></p>, { wrapper: queryWrapper() });
  expect(await screen.findByText('2 open questions')).toBeInTheDocument();
});

it('counts the checks that passed, and names the one that failed', () => {
  const head = 'b'.repeat(40);
  const line = (outcome: 'PASSED' | 'FAILED', exitCodes: number[], commands: string[]) => {
    const verification = { attemptId: 'TEST', head, outcome, reason: outcome === 'FAILED' ? 'check_failed' : null,
      checks: exitCodes.map((exitCode, index) => ({ command: commands[index], exitCode, wallMillis: 0, outputTail: '' })) };
    const execution = { runId: 'TEST-run', build: { workItemId: 'TEST-item', generation: 1, buildAttemptId: 'TEST', preparationBinding: 'a'.repeat(64) }, head,
      verificationAttempt: 'TEST', pullRequest: null, reviewId: null, verification };
    const artifact = { sha256: 'c'.repeat(64), location: { ref: { type: 'GITHUB', origin: 'https://TEST.example', projectId: 'TEST', issueId: '1' }, issueKey: '1', link: 'https://TEST.example/1' } };
    const preparation = { specification: artifact, plan: artifact, baseBranch: 'main', baseCommit: 'd'.repeat(40), harness: 'TEST', model: 'TEST', registeredBy: 'TEST', verifyCommands: commands };
    cleanup();
    render(<p data-testid="line"><StepSummary item={{ ...BARE_ITEM, preparation, progress: { execution } }} phase="verify" /></p>, { wrapper: queryWrapper() });
    return screen.getByTestId('line').textContent;
  };
  expect(line('PASSED', [0, 0], ['TEST-a', 'TEST-b'])).toBe('2 of 2 checks passed');
  expect(line('FAILED', [0, 1], ['TEST-a', 'TEST-b', 'TEST-c'])).toBe('Check 2 failed, the rest did not run');
  expect(line('FAILED', [0, 1], ['TEST-a', 'TEST-b'])).toBe('Check 2 failed');
});

it('says that no commands were set only when the server skipped the checks for that', () => {
  const head = 'b'.repeat(40);
  const execution = { runId: 'TEST-run', build: { workItemId: 'TEST-item', generation: 1, buildAttemptId: 'TEST', preparationBinding: 'a'.repeat(64) }, head,
    verificationAttempt: 'TEST', pullRequest: null, reviewId: null, verification: { attemptId: 'TEST', head, outcome: 'UNVERIFIED' as const, reason: 'no_checks_declared', checks: [] } };
  const skipped = { sequence: 1, type: 'VERIFY_SKIPPED', reason: 'verify_skipped_no_checks', occurredAt: '1970-01-01T00:00:00Z', generation: 1 };
  const line = (events: typeof BARE_ITEM.events) => render(<p data-testid="line"><StepSummary item={{ ...BARE_ITEM, events, progress: { execution } }} phase="verify" /></p>, { wrapper: queryWrapper() });
  line([]);
  expect(screen.getByTestId('line').textContent).toBe('Not checked');
  cleanup();
  line([skipped]);
  expect(screen.getByTestId('line').textContent).toBe('Not checked, no check commands were set');
});
