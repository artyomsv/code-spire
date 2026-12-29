import { cleanup, render, screen } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import type { WorkItemDetail } from '../../api';
import { queryWrapper } from '../../test/queryWrapper';
import ItemStatusBox from './ItemStatusBox';
import type { PullRequestState } from './workItemDetailTypes';
import { detail } from './workItemTestFixture';
import * as reviewApi from './workReviewApi';

const running = { state: 'PENDING', done: 3, total: 9, failed: 0, inconclusive: 0 };
const read: PullRequestState = { number: 901, state: 'open', merged: false, draft: false, headSha: 'c'.repeat(40), headBranch: 'TEST-branch', baseBranch: 'TEST-base',
  conflict: false, checks: running, size: null, readAt: '1970-01-01T00:00:00Z' };

async function show(pullRequestState: PullRequestState | null, pushed?: string) {
  vi.spyOn(reviewApi, 'workItemReview').mockResolvedValue({ review: { id: 'TEST', workspace: 'TEST', slug: 'TEST', pr: 901, status: 'waiting_for_checks', degraded: false,
    verdict: null, round: null, url: null, blockApprovalAt: 'MAJOR', unreadable: false, blocking: 0, findings: [] } });
  const pushes = pushed ? [{ head: pushed, runId: 'TEST-run', kind: 'REVIEW_FIX' as const, request: null, at: '1970-01-01T00:00:00Z', landFix: null }] : undefined;
  const item: WorkItemDetail = { ...detail(), phase: 'review', workflowStatus: 'active', reason: 'phase_started', pullRequestState, pushes,
    pullRequest: { number: 901, url: 'https://forge.example.test/TEST/901', draft: false } };
  render(<ItemStatusBox item={item} actions={null} />, { wrapper: queryWrapper() });
  await screen.findByText('The review waits for CI');
  return screen.getByRole('region', { name: 'Where it stands' });
}

it('says that CI runs when the last read saw a check run', async () => {
  expect(await show(read)).toHaveTextContent('CI runs on commit ccccccc. The review starts when CI passes. You do nothing now.');
});

it.each([
  ['no read', null], ['no checks in the read', { ...read, checks: null }], ['no check that runs', { ...read, checks: { ...running, done: 9 } }],
])('promises nothing about CI with %s', async (_, state) => {
  const box = await show(state);
  expect(box).toHaveTextContent('The review starts when the checks of the pull request finish.');
  expect(box).not.toHaveTextContent(/CI runs|You do nothing/);
});

it('says nothing about the commit of a read that is older than the last push', async () => {
  const stale = await show({ ...read, conflict: true }, 'd'.repeat(40));
  expect(stale).toHaveTextContent('The review starts when the checks of the pull request finish.');
  expect(stale).not.toHaveTextContent(/conflicts|ccccccc/);
  cleanup();
  expect(await show(read, read.headSha)).toHaveTextContent('CI runs on commit ccccccc');
});

it('names a conflict, which can keep the checks from starting', async () => {
  const box = await show({ ...read, conflict: true });
  expect(box).toHaveTextContent('The pull request conflicts with TEST-base, so its checks may not start.');
  expect(box).not.toHaveTextContent(/CI runs|You do nothing/);
});

it.each([
  ['waiting_approval', 'attention', 'user-round'], ['awaiting_input', 'attention', 'user-round'], ['active', 'progress', 'clock-3'],
  ['failed', 'failed', 'x'], ['completed', 'done', 'check'], ['stopped', 'neutral', 'circle-slash'], ['not_eligible', 'neutral', 'circle-slash'],
])('draws an item that is %s with the tone %s', (workflowStatus, tone, icon) => {
  render(<ItemStatusBox item={{ ...detail(), phase: 'build', workflowStatus }} actions={null} />, { wrapper: queryWrapper() });
  const box = screen.getByRole('region', { name: 'Where it stands' });
  expect(box).toHaveClass(`attention-box-${tone}`);
  expect(box.querySelector(`svg.lucide-${icon}`)).not.toBeNull();
});
