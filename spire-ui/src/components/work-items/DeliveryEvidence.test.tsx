import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import DeliveryEvidence from './DeliveryEvidence';
import * as preparationApi from './workPreparationApi';
import type { PullRequestState } from './workItemDetailTypes';
import { queryWrapper } from '../../test/queryWrapper';
import { AllSteps, type StepItem } from '../../test/workItemSteps';

afterEach(cleanup);

type Item = StepItem;
const base: Item = { id: 'TEST-item', generation: 2, phase: 'deliver', workflowStatus: 'active', reason: 'phase_started', effectiveModes: { DELIVER: 'draft_pr' },
  profile: null, appliedLabels: [], ignoredLabels: [], people: [], gate: null, events: [] };
const WAIT = 'The build store that has this build gives no answer. Delivery goes on when it answers.';
const itemWith = (generation: number, deliveryReason: string | null): Item => ({ ...base,
  builds: [{ attemptId: 'TEST-attempt', state: 'sent', runId: 'TEST-run', reason: null, generation, deliveryReason }] });

it('says that the build store gives no answer', () => {
  render(<DeliveryEvidence item={itemWith(2, 'build_store_unavailable')} />);
  expect(screen.getByText(WAIT)).toBeInTheDocument();
});

it('does not blame the build store when the publisher was not ready', () => {
  const { container } = render(<DeliveryEvidence item={itemWith(2, 'publisher_not_ready')} />);
  expect(container).toHaveTextContent('could not make the publisher of this build ready');
  expect(container).not.toHaveTextContent('build store');
});

it('says nothing about the delivery of an earlier attempt', () => {
  const { container } = render(<DeliveryEvidence item={itemWith(1, 'build_store_unavailable')} />);
  expect(container).toBeEmptyDOMElement();
});

it('says nothing when no delivery waits', () => {
  const { container } = render(<DeliveryEvidence item={itemWith(2, null)} />);
  expect(container).toBeEmptyDOMElement();
});

it('is what the Deliver step of the journey shows', () => {
  render(<MemoryRouter><AllSteps item={itemWith(2, 'build_store_unavailable')} /></MemoryRouter>, { wrapper: queryWrapper() });
  expect(within(screen.getByRole('region', { name: 'Step 6: Deliver' })).getByText(WAIT)).toBeInTheDocument();
});

const HEAD = 'a'.repeat(40);
const read = (overrides: Partial<PullRequestState> = {}): PullRequestState => ({ number: 901, state: 'open', merged: false, draft: false, headSha: HEAD, headBranch: 'TEST-head', baseBranch: 'main',
  conflict: false, checks: { state: 'PENDING', done: 28, total: 33, failed: 0, inconclusive: 0 }, size: { additions: 12, deletions: 3, changedFiles: 4, commits: 1, openedAt: '1970-01-01T00:00:00Z' },
  readAt: new Date().toISOString(), ...overrides });
const pullRequest = { number: 901, url: 'https://forge.example.test/TEST-pull/901', draft: true };
const execution = { runId: 'TEST-run', build: { workItemId: 'TEST-item', generation: 2, buildAttemptId: 'TEST-attempt', preparationBinding: 'TEST' }, head: HEAD, verificationAttempt: null, pullRequest, reviewId: null };
const show = (pullRequestState: PullRequestState | null, overrides: Partial<Item> = {}) => {
  render(<DeliveryEvidence item={{ ...base, pullRequest, pullRequestState, progress: { execution }, ...overrides }} />, { wrapper: queryWrapper() });
  return screen.getByRole('region', { name: 'Pull request #901' });
};

describe('the pull request card', () => {
  it('says that the pull request is ready although it was delivered as a draft', () => {
    const card = show(read());
    expect(card).toHaveTextContent('Ready for review');
    expect(card).not.toHaveTextContent('Draft');
    expect(card).toHaveTextContent('TEST-head into main');
    expect(card).toHaveTextContent('+12 −3 in 4 files, 1 commit');
    expect(card).toHaveTextContent('28 of 33 checks passed, 5 running');
    expect(card).toHaveTextContent(/Read .+\.$/);
  });

  it.each([['Draft', { draft: true }], ['Open', { draft: null }], ['Merged', { state: 'closed', merged: true }], ['Closed', { state: 'closed' }]] as const)('says %s', (label, overrides) => {
    expect(within(show(read(overrides))).getByText(label)).toBeInTheDocument();
  });

  it('never says Draft, or anything else, before the first read', () => {
    const card = show(null);
    expect(card).toHaveTextContent(/^Pull request #901Open pull request$/);
    expect(within(card).getByRole('link', { name: 'Open pull request' })).toHaveAttribute('href', pullRequest.url);
  });

  it('lets the recorded merge win over an older read, and leaves out what no longer matters', () => {
    const landing = { pullRequest, mergeCommit: 'e'.repeat(40), method: 'merge' as const, mergedBy: 'factory', landedAt: '1970-01-01T00:00:00Z' };
    const card = show(read(), { progress: { execution: { ...execution, landing } } });
    expect(card).toHaveTextContent('Merged');
    expect(card).not.toHaveTextContent(/checks|Conflict|Read /);
  });

  it('lets the recorded close win over an older read', () => {
    expect(show(read(), { workflowStatus: 'stopped', reason: 'pr_closed_by_human' })).toHaveTextContent('Closed');
  });

  it('names a conflict, and says nothing of one that is not known', () => {
    expect(show(read({ conflict: true }))).toHaveTextContent('Conflicts with main');
    cleanup();
    expect(show(read({ conflict: null }))).not.toHaveTextContent('Conflict');
  });

  it('leaves the size out when the forge did not say it', () => {
    expect(show(read({ size: null }))).not.toHaveTextContent('Size');
  });

  it('says that a read of more than 10 minutes ago can be old', () => {
    const minutesAgo = (minutes: number) => new Date(Date.now() - minutes * 60_000).toISOString();
    expect(show(read({ readAt: minutesAgo(9) }))).not.toHaveTextContent('can be old');
    cleanup();
    expect(show(read({ readAt: minutesAgo(11) }))).toHaveTextContent('These facts can be old.');
  });

  it.each([
    [{ state: 'FAILED', done: 5, total: 6, failed: 2, inconclusive: 1 }, '2 of 6 checks passed, 2 failed, 1 skipped, 1 running'],
    [{ state: 'FAILED', done: 30, total: 30, failed: 20, inconclusive: 0 }, '20 or more of 30 checks failed'],
    [{ state: 'PENDING', done: 4, total: 4, failed: 0, inconclusive: 0 }, '4 of 4 checks passed, more could not be read'],
    [{ state: 'PASSED', done: 0, total: 0, failed: 0, inconclusive: 0 }, 'No checks'],
  ])('counts the checks %o', (checks, words) => {
    expect(within(show(read({ checks }))).getByText(words)).toBeInTheDocument();
  });
});

describe('the pushes', () => {
  const round = (number: number): preparationApi.ReviewFixView => ({ id: `TEST-${number}`, round: number, pullRequest: 901, reviewedHead: String(number - 1).repeat(40), fixedHead: String(number).repeat(40),
    state: number === 5 ? 'fixing' : 'done', targetKind: 'findings', reason: null, note: null, targets: [], left: [], stillOpen: null, sameModel: false, createdAt: '1970-01-01T00:00:00Z',
    runId: null, verification: null });
  const repaired = { events: [{ sequence: 1, type: 'REVIEW_FIX_REQUESTED', reason: 'TEST', occurredAt: '1970-01-01T00:00:00Z', generation: 2 }] };
  const rows = () => within(screen.getByRole('table', { name: 'Pushes' })).getAllByRole('row').slice(1).map(row => row.textContent);

  it('shows the newest three, and the earlier ones on request', async () => {
    vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue({ inProgress: false, handedOver: false, stoppable: false, rounds: [1, 2, 3, 4, 5].map(round) });
    show(read({ headSha: '5'.repeat(40) }), repaired);
    fireEvent.click(await screen.findByRole('button', { name: 'Show 3 earlier pushes' }));
    expect(rows()).toHaveLength(6);
    expect(rows()[0]).toBe('Round 5: findings5555555—28 of 33 checks passed, 5 running');
    expect(rows()[5]).toBe('First build0000000—Reviewed');
    expect(screen.queryByRole('button', { name: /earlier/ })).toBeNull();
  });

  it('gives the checks of another commit to no push, and says that the commit is none of them', () => {
    show(read({ headSha: 'c'.repeat(40) }));
    expect(rows()).toEqual(['First buildaaaaaaa——']);
    expect(screen.getByText(/was at/)).toHaveTextContent('ccccccc when it was read, which is none of these pushes');
  });

  it('says when a push can be missing', async () => {
    vi.spyOn(preparationApi, 'workReviewFixes').mockRejectedValue(new Error('TEST-failed read'));
    show(read(), { ...repaired, events: [...repaired.events, { ...repaired.events[0], sequence: 2, type: 'LAND_FIX_REQUESTED' }, { ...repaired.events[0], sequence: 3, type: 'LAND_FIX_REQUESTED' }] });
    expect(await screen.findByRole('alert')).toHaveTextContent('so a push can be missing: TEST-failed read');
    expect(screen.getByText('A push of a land fix can be missing here.')).toBeInTheDocument();
  });
});
