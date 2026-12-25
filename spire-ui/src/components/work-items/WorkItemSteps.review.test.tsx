import { cleanup, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import { queryWrapper } from '../../test/queryWrapper';
import WorkItemSteps from './WorkItemSteps';
import type { WorkExecution } from './workPreparationApi';
import * as reviewApi from './workReviewApi';

// The pull request and the review of an item's attempt in its journey (artyomsv/code-spire#624).
afterEach(cleanup);

type Item = Parameters<typeof WorkItemSteps>[0]['item'];
const PULL = 'https://forge.example.test/TEST-pull/901';
const pullRequest = { number: 901, url: PULL, draft: false };
const execution: WorkExecution = { runId: 'TEST-run', build: { workItemId: 'TEST-item', generation: 1, buildAttemptId: 'TEST-attempt', preparationBinding: 'a'.repeat(64) },
  head: 'b'.repeat(40), verificationAttempt: null, pullRequest, reviewId: 'review::TEST-owner/TEST-repo#901' };

function show(overrides: Partial<Item>) {
  const item: Item = { id: 'TEST-item', generation: 1, phase: 'review', workflowStatus: 'active', reason: 'phase_started', effectiveModes: {}, profile: null,
    appliedLabels: [], ignoredLabels: [], people: [], builds: [], gate: null, events: [], ...overrides };
  render(<MemoryRouter><WorkItemSteps item={item} current={null} /></MemoryRouter>, { wrapper: queryWrapper() });
}
const step = (name: string) => within(screen.getByRole('listitem', { name: (accessible) => /^Step \d: (.*)$/.exec(accessible)?.[1] === name }));
const noReview = () => vi.spyOn(reviewApi, 'workItemReview').mockResolvedValue({ review: null });

// A fix moves the item back to build, and its pull request and review are still on the forge.
it('keeps the pull request and the review while a later build runs', async () => {
  noReview();
  show({ phase: 'build', pullRequest });
  expect(step('Deliver').getByRole('link', { name: 'Open pull request' })).toHaveAttribute('href', PULL);
  expect(await step('Review').findByText('The reviewer has not seen this pull request yet.')).toBeInTheDocument();
  expect(screen.getByRole('listitem', { name: 'Step 8: Land' })).not.toHaveTextContent('pull request');
});

it('does not link a pull request whose address is no web address', () => {
  noReview();
  show({ pullRequest: { ...pullRequest, url: 'javascript:alert(1)' } });
  expect(step('Deliver').getByText('Pull request #901')).toBeInTheDocument();
  expect(step('Deliver').queryByRole('link')).toBeNull();
});

it('reads the pull request of the current attempt from its execution when the server does not name one', async () => {
  const read = noReview();
  show({ progress: { execution } });
  expect(step('Deliver').getByRole('link', { name: 'Open pull request' })).toHaveAttribute('href', PULL);
  expect(await step('Review').findByText('The reviewer has not seen this pull request yet.')).toBeInTheDocument();
  expect(read).toHaveBeenCalledWith('TEST-item');
});

it("shows neither the pull request nor the review of an earlier attempt's execution", () => {
  const read = noReview();
  show({ generation: 2, progress: { execution } });
  expect(screen.queryByRole('link', { name: 'Open pull request' })).toBeNull();
  expect(read).not.toHaveBeenCalled();
});
