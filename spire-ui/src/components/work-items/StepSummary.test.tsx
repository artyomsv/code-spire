import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { item } from '../../test/decisionPanelFixture';
import { queryWrapper } from '../../test/queryWrapper';
import StepSummary from './StepSummary';
import * as reviewApi from './workReviewApi';
import type { ItemReview, ReviewFindingLine } from './workReviewApi';

afterEach(cleanup);

const finding = (blocking: boolean, state: ReviewFindingLine['state'] = 'new'): ReviewFindingLine =>
  ({ state, sev: 'warning', loc: 'TEST:1', message: 'TEST', blocking, url: null, round: null });
const review = (overrides: Partial<ItemReview>): ItemReview => ({ id: 'TEST', workspace: 'TEST', slug: 'TEST', pr: 901, status: 'completed', degraded: false,
  verdict: 'changes_requested', round: 1, url: null, blockApprovalAt: 'MAJOR', unreadable: false, blocking: 0, findings: [], ...overrides });

async function show(value: ItemReview) {
  vi.spyOn(reviewApi, 'workItemReview').mockResolvedValue({ review: value });
  const reviewed = { ...item, pullRequest: { number: 901, url: 'https://forge.example.test/TEST/901', draft: false } };
  return render(<p data-testid="line"><StepSummary item={reviewed} phase="review" /></p>, { wrapper: queryWrapper() });
}

it('counts what blocks and what else is open, and leaves closed findings out', async () => {
  await show(review({ blocking: 1, findings: [finding(true), finding(false), finding(false), finding(false, 'fixed')] }));
  expect(await screen.findByText('1 blocks approval')).toBeInTheDocument();
  expect(screen.getByTestId('line')).toHaveTextContent('1 blocks approval2 more findings');
});

it('calls nothing clean before the review is complete', async () => {
  await show(review({ status: 'waiting_for_checks' }));
  expect(await screen.findByText('waits for CI')).toBeInTheDocument();
  expect(screen.getByTestId('line')).not.toHaveTextContent('No open findings');
  cleanup();
  await show(review({}));
  expect(await screen.findByText('No open findings')).toBeInTheDocument();
});
