import { cleanup, render, screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { item as detail } from '../../test/decisionPanelFixture';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';
import { SIGNED_IN } from '../../test/workItemsList';
import { useReviewChanges } from '../../useReviewChanges';
import ReviewFindings from './ReviewFindings';
import WorkItemDetail from './WorkItemDetail';
import * as reviewApi from './workReviewApi';
import type { ItemReview, ReviewFindingLine } from './workReviewApi';

const PULL = 'https://forge.example.test/TEST-pull/901';
const REVIEW_ID = 'review::TEST-group/TEST-sub/TEST-repo#901';
const pullRequest = { number: 901, url: PULL, draft: false };

beforeEach(() => {
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
});
afterEach(cleanup);

type Item = Parameters<typeof ReviewFindings>[0]['item'];
const delivered: Item = { id: 'TEST-item', generation: 1, pullRequest };

function line(overrides: Partial<ReviewFindingLine> = {}): ReviewFindingLine {
  return { state: 'new', sev: 'critical', loc: 'TEST-file:9', message: 'TEST blocker', blocking: true, url: `${PULL}#discussion_r9002`, round: null, ...overrides };
}
function review(overrides: Partial<ItemReview> = {}): ItemReview {
  return { id: REVIEW_ID, workspace: 'TEST-group/TEST-sub', slug: 'TEST-repo', pr: 901, status: 'completed', degraded: false,
    verdict: 'changes_requested', round: 1, url: `${PULL}#TEST-review`, blockApprovalAt: 'MAJOR', unreadable: false, blocking: 1,
    findings: [line(), line({ sev: 'suggestion', loc: 'TEST-file:3', message: 'TEST lesser', blocking: false, url: null })], ...overrides };
}
function show(value: Item = delivered) {
  return render(<MemoryRouter><ReviewFindings item={value} /></MemoryRouter>, { wrapper: queryWrapper() });
}
const answer = (value: ItemReview | null) => vi.spyOn(reviewApi, 'workItemReview').mockResolvedValue({ review: value });

it('asks the server nothing before the item has a pull request', () => {
  const read = answer(review());
  const { container } = show({ ...delivered, pullRequest: null });
  expect(read).not.toHaveBeenCalled();
  expect(container).toBeEmptyDOMElement();
});

it('lists the findings as the server sorted them, and links each comment, the review and the review page', async () => {
  answer(review());
  show();
  const rows = within(await screen.findByRole('list', { name: 'Open findings' })).getAllByRole('listitem');
  expect(rows).toHaveLength(2);
  expect(rows[0]).toHaveTextContent('critical');
  expect(rows[0]).toHaveTextContent('blocks approval');
  expect(rows[0]).toHaveTextContent('TEST-file:9');
  expect(within(rows[0]).getByRole('link', { name: 'TEST blocker' })).toHaveAttribute('href', `${PULL}#discussion_r9002`);
  expect(rows[1]).toHaveTextContent('TEST lesser');
  expect(rows[1]).not.toHaveTextContent('blocks approval');
  expect(within(rows[1]).queryByRole('link')).toBeNull();

  const newest = screen.getByRole('region', { name: 'Newest review' });
  expect(newest).toHaveTextContent('Changes requested · round 1 · 2 open, 1 blocking (Major and above)');
  expect(screen.getByRole('link', { name: 'Open the review' })).toHaveAttribute('href', `${PULL}#TEST-review`);
  expect(screen.getByRole('link', { name: 'Review page' })).toHaveAttribute('href', '/r/TEST-group%2FTEST-sub/TEST-repo/901');
});

it('tells fixed, still open, declined and not posted findings apart', async () => {
  answer(review({ round: 2, findings: [
    line({ state: 'still_open' }),
    line({ state: 'fixed', loc: 'TEST-file:5', message: 'TEST repaired', blocking: false }),
    line({ state: 'declined', loc: 'TEST-file:6', message: 'TEST not wanted', blocking: false }),
    line({ state: 'not_posted', loc: 'TEST-file:7', message: 'TEST kept back', blocking: false, url: null, round: 2 }),
  ] }));
  show();
  const open = await screen.findByRole('list', { name: 'Open findings' });
  expect(within(open).getAllByRole('listitem')).toHaveLength(1);
  expect(open).toHaveTextContent('still open');
  expect(screen.getByText('Closed (2)')).toBeInTheDocument();
  expect(screen.getByText('TEST repaired').closest('.finding')).toHaveTextContent('fixed');
  expect(screen.getByText('TEST not wanted').closest('.finding')).toHaveTextContent('declined');
  expect(screen.getByText('Not posted (1)')).toBeInTheDocument();
  expect(screen.getByText('TEST kept back').closest('.finding')).toHaveTextContent('not posted in round 2');
});

it('links only web addresses, and shows markup in a finding as text', async () => {
  answer(review({ url: 'javascript:alert(1)', findings: [line({ url: 'javascript:alert(1)', message: 'TEST <b>quoted</b>' })] }));
  show();
  const open = await screen.findByRole('list', { name: 'Open findings' });
  expect(open).toHaveTextContent('TEST <b>quoted</b>');
  expect(open.querySelector('a, b')).toBeNull();
  expect(screen.queryByRole('link', { name: 'Open the review' })).toBeNull();
});

it.each([
  ['reviewing', false, 'A review is running. Findings may be from the review before it'],
  ['waiting_for_checks', false, 'The next review waits for the checks.'],
  ['failed', false, 'The newest review has no posted result: Attention. Findings may come from this attempt or an earlier review.'],
  ['completed', true, 'findings may be missing'],
] as const)('says when the list is not whole or not the newest (%s)', async (status, degraded, words) => {
  answer(review({ status, degraded }));
  show();
  expect(await screen.findByRole('region', { name: 'Newest review' })).toHaveTextContent(words);
});

it('says that there is no review yet, no open finding, or no answer', async () => {
  answer(null);
  const first = show();
  expect(await screen.findByText('The reviewer has not seen this pull request yet.')).toBeInTheDocument();
  first.unmount();

  answer(review({ verdict: 'approved', blocking: 0, findings: [] }));
  const second = show();
  expect(await screen.findByText('No open findings.')).toBeInTheDocument();
  second.unmount();

  // A first review that is still running has found nothing because it has not looked.
  answer(review({ status: 'reviewing', verdict: null, round: null, findings: [] }));
  const third = show();
  expect(await screen.findByRole('region', { name: 'Newest review' })).not.toHaveTextContent('No open findings');
  third.unmount();

  vi.spyOn(reviewApi, 'workItemReview').mockRejectedValue(new Error('TEST-read failed'));
  show();
  expect(await screen.findByRole('alert')).toHaveTextContent('TEST-read failed');
});

it('never calls a review clean whose findings cannot be read', async () => {
  answer(review({ unreadable: true, blocking: null, findings: [] }));
  show();
  expect(await screen.findByRole('alert')).toHaveTextContent('The stored findings of this review cannot be read, so it is not known what is open.');
  const newest = screen.getByRole('region', { name: 'Newest review' });
  expect(newest).toHaveTextContent('Changes requested · round 1');
  expect(newest).not.toHaveTextContent('No open findings');
  expect(newest).not.toHaveTextContent('blocking');
});

// A readmitted item delivers another pull request: the first one's findings are not shown while the read is out, or after it failed.
it.each([
  ['another pull request', { pullRequest: { ...pullRequest, number: 902 } }],
  ['another attempt', { generation: 2 }],
] as const)('does not keep the findings for %s', async (_, change) => {
  const read = answer(review());
  const { rerender } = show();
  await screen.findByText('TEST blocker');

  let fail!: (cause: Error) => void;
  read.mockReturnValue(new Promise((_resolve, reject) => { fail = reject; }));
  rerender(<MemoryRouter><ReviewFindings item={{ ...delivered, ...change }} /></MemoryRouter>);
  expect(screen.getByText('Loading the review…')).toBeInTheDocument();
  expect(screen.queryByText('TEST blocker')).toBeNull();

  fail(new Error('TEST-read failed'));
  expect(await screen.findByRole('alert')).toHaveTextContent('TEST-read failed');
  expect(screen.queryByText('TEST blocker')).toBeNull();
});

it('does not show the review of a pull request the page does not name', async () => {
  answer(review({ pr: 902 }));
  show();
  expect(await screen.findByText(/The newest review is of pull request #902/)).toBeInTheDocument();
  expect(screen.queryByText('TEST blocker')).toBeNull();
});

it('still links the recorded review when the read fails', async () => {
  vi.spyOn(reviewApi, 'workItemReview').mockRejectedValue(new Error('TEST-404'));
  show({ ...delivered, progress: { execution: { runId: 'TEST-run', build: { workItemId: 'TEST-item', generation: 1, buildAttemptId: 'TEST-attempt', preparationBinding: 'a'.repeat(64) },
    head: 'b'.repeat(40), verificationAttempt: null, pullRequest, reviewId: REVIEW_ID } } });
  expect(await screen.findByRole('alert')).toHaveTextContent('TEST-404');
  expect(screen.getByRole('link', { name: 'Review page' })).toHaveAttribute('href', '/r/TEST-group%2FTEST-sub/TEST-repo/901');
});

function Followed() {
  useReviewChanges();
  return <ReviewFindings item={delivered} />;
}

it('follows a re-review without a reload', async () => {
  const read = answer(review());
  render(<MemoryRouter><Followed /></MemoryRouter>, { wrapper: queryWrapper() });
  await screen.findByRole('list', { name: 'Open findings' });

  read.mockResolvedValue({ review: review({ verdict: 'approved', round: 2, blocking: 0, findings: [line({ state: 'fixed', blocking: false })] }) });
  FakeSocket.push({ changed: [REVIEW_ID] });

  expect(await screen.findByText('No open findings.')).toBeInTheDocument();
  expect(screen.getByRole('region', { name: 'Newest review' })).toHaveTextContent('Approved · round 2');
  expect(screen.getByText('Closed (1)')).toBeInTheDocument();
});

it('opens the pull request from the page heading once there is one', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: '', trackerStatus: 'open' });
  answer(null);
  const page = () => render(<MemoryRouter initialEntries={['/work-items/TEST-item']}><Routes>
    <Route path="/work-items/:id" element={<WorkItemDetail />} /></Routes></MemoryRouter>, { wrapper: queryWrapper() });
  const heading = () => screen.getByRole('link', { name: 'Open ticket in tracker' }).closest('div')!;

  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...detail, pullRequest: null });
  const before = page();
  await screen.findByText('TEST-title');
  expect(screen.queryByRole('link', { name: 'Open pull request' })).toBeNull();
  before.unmount();

  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...detail, pullRequest });
  page();
  await screen.findByText('TEST-title');
  expect(within(heading()).getByRole('link', { name: 'Open pull request' })).toHaveAttribute('href', PULL);
});
