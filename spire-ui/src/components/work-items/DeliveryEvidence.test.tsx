import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import DeliveryEvidence from './DeliveryEvidence';
import * as preparationApi from './workPreparationApi';
import { formatShortTime } from '../../format';
import type { DeliveredPush, PullRequestState } from './workItemDetailTypes';
import { queryWrapper } from '../../test/queryWrapper';
import { AllSteps, BARE_ITEM, type StepItem } from '../../test/workItemSteps';

afterEach(cleanup);

type Item = StepItem;
const base: Item = { ...BARE_ITEM, id: 'TEST-item', generation: 2, phase: 'deliver', workflowStatus: 'active', reason: 'phase_started', effectiveModes: { DELIVER: 'draft_pr' },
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

const closed = (generation: number) => ({ sequence: 1, type: 'PULL_REQUEST_CLOSED', reason: 'TEST', occurredAt: '1970-01-01T00:00:00Z', generation });

describe('the pull request card', () => {
  it('says that the pull request is ready although it was delivered as a draft', () => {
    const card = show(read());
    expect(within(card).getByText('Open')).toBeInTheDocument();
    expect(card).toHaveTextContent('DraftNo, ready for review');
    expect(card).toHaveTextContent('TEST-headmain no conflicts');
    expect(card).toHaveTextContent('Size+12 −3 in 4 filesCommits1Opened');
    expect(card).toHaveTextContent('28 of 33 checks passed, 5 running');
    expect(card).not.toHaveTextContent('can be old');
  });

  it('has its title with the number, and the number alone from an older server', () => {
    expect(within(show(read({ title: 'TEST-title' }))).getByRole('heading')).toHaveTextContent('TEST-title #901');
    cleanup();
    expect(within(show(read())).getByRole('heading')).toHaveTextContent(/^Pull request #901$/);
  });

  it('says how many of the commits the factory pushed, and when it was merged in place of the draft', () => {
    const card = show(read({ state: 'closed', merged: true, mergedAt: '1970-01-01T00:00:00Z' }), { pushes: [] });
    expect(card).toHaveTextContent('Commits1, 0 pushes by the factory');
    expect(card).toHaveTextContent(`Merged${formatShortTime('1970-01-01T00:00:00Z')}`);
    expect(card).not.toHaveTextContent(/Draft|conflict/);
  });

  it.each([['Draft', { draft: true }], ['Open', { draft: null }], ['Merged', { state: 'closed', merged: true }], ['Closed', { state: 'closed' }]] as const)('says %s', (label, overrides) => {
    expect(within(show(read(overrides))).getByText(label, { selector: '.soft-pill' })).toBeInTheDocument();
  });

  it('never says Draft, or anything else, before the first read', () => {
    const card = show(null);
    expect(card).toHaveTextContent(/^Pull request #901Open pull request$/);
    expect(within(card).getByRole('link', { name: 'Open pull request' })).toHaveAttribute('href', pullRequest.url);
  });

  it('lets the recorded merge win over an older read, and says when its branches and size were read', () => {
    const landing = { pullRequest, mergeCommit: 'e'.repeat(40), method: 'merge' as const, mergedBy: 'factory', landedAt: '1970-01-01T00:00:00Z' };
    const card = show(read(), { progress: { execution: { ...execution, landing } }, events: [closed(2)] });
    expect(card).toHaveTextContent('Merged');
    expect(card).not.toHaveTextContent(/checks|conflict|can be old/);
    expect(card).toHaveTextContent(`Merge recorded${formatShortTime(landing.landedAt)}`);
  });

  it('lets the recorded close win over an older read, and says that a later change does not show', () => {
    const card = show(read(), { workflowStatus: 'stopped', reason: 'work_item_stopped_by_operator', events: [closed(2)] });
    expect(within(card).getByText('Closed')).toBeInTheDocument();
    expect(card).toHaveTextContent('Spire does not read a closed pull request again.');
  });

  it('shows a close that was found without any read, and none of an earlier attempt', () => {
    expect(show(null, { events: [closed(2)] })).toHaveTextContent('Closed');
    cleanup();
    expect(show(read(), { events: [closed(1)] })).toHaveTextContent('No, ready for review');
  });

  it('names a conflict, and says nothing of one that is not known', () => {
    expect(show(read({ conflict: true }))).toHaveTextContent('conflicts with main');
    cleanup();
    expect(show(read({ conflict: null }))).not.toHaveTextContent('conflict');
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

  it('becomes old by itself while the page stays open', () => {
    vi.useFakeTimers();
    try {
      const card = show(read({ readAt: new Date(Date.now() - 9 * 60_000).toISOString() }));
      expect(card).not.toHaveTextContent('can be old');
      act(() => { vi.advanceTimersByTime(61_000); });
      expect(card).toHaveTextContent('These facts can be old.');
    } finally { vi.useRealTimers(); }
  });

  it.each([
    [{ state: 'FAILED', done: 5, total: 6, failed: 2, inconclusive: 1 }, '2 of 6 checks passed, 2 failed, 1 inconclusive, 1 running'],
    [{ state: 'FAILED', done: 30, total: 30, failed: 20, inconclusive: 0 }, '20 or more of 30 checks failed'],
    [{ state: 'INCOMPLETE', done: 100, total: 100, failed: 0, inconclusive: 0 }, 'Not all checks could be read'],
    [{ state: 'INCOMPLETE', done: 100, total: 100, failed: 2, inconclusive: 0 }, 'Not all checks could be read, 2 or more failed'],
    [{ state: 'PASSED', done: 0, total: 0, failed: 0, inconclusive: 0 }, 'No checks'],
  ])('counts the checks %o', (checks, words) => {
    expect(within(show(read({ checks }))).getByText(words)).toBeInTheDocument();
  });
});

describe('the pushes', () => {
  const sha = (number: number) => String(number).repeat(40);
  const round = (number: number): preparationApi.ReviewFixView => ({ id: `TEST-${number}`, round: number, pullRequest: 901, reviewedHead: sha(number - 1), fixedHead: number === 5 ? null : sha(number),
    state: number === 5 ? 'fixing' : 'done', targetKind: 'findings', reason: null, note: null, targets: [], left: [], stillOpen: null, sameModel: false, createdAt: '1970-01-01T00:00:00Z',
    runId: null, verification: null });
  const push = (number: number): DeliveredPush => ({ head: sha(number), runId: `TEST-run-${number}`, kind: number === 0 ? 'BUILD' : 'REVIEW_FIX', request: number === 0 ? null : `TEST-${number}`,
    at: '1970-01-01T00:00:00Z', landFix: null });
  const repaired = { events: [{ sequence: 1, type: 'REVIEW_FIX_REQUESTED', reason: 'TEST', occurredAt: '1970-01-01T00:00:00Z', generation: 2 }] };
  const rows = () => within(screen.getByRole('list', { name: 'Pushes' })).getAllByRole('listitem').map(row =>
    [...row.children].filter(part => part.tagName !== 'TIME').map(part => part.textContent).join(' | '));

  it('shows the newest three, and the earlier ones on request', async () => {
    vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue({ inProgress: true, handedOver: false, stoppable: false, rounds: [1, 2, 3, 4, 5].map(round) });
    show(read({ headSha: sha(5) }), { ...repaired, pushes: [0, 1, 2, 3, 4, 5].map(push) });
    await screen.findByText('Repair round 5');
    expect(rows()).toHaveLength(3);
    fireEvent.click(screen.getByRole('button', { name: 'Show 3 earlier pushes' }));
    expect(rows()).toHaveLength(6);
    expect(rows()[0]).toBe('5555555 | Repair round 5 | 28 of 33 checks passed');
    expect(rows()[5]).toBe('0000000 | Build | Reviewed');
    expect(screen.queryByRole('button', { name: /earlier/ })).toBeNull();
    expect(screen.queryByText(/when Spire read it/)).toBeNull();
  });

  it('gives the checks of another commit to no push, and says where that commit can be from', () => {
    show(read({ headSha: 'c'.repeat(40) }), { pushes: [push(0)] });
    expect(rows()).toEqual(['0000000 | Build']);
    expect(screen.getByText(/when Spire read it/)).toHaveTextContent('was at ccccccc when Spire read it. A person pushed that commit');
  });

  it('keeps a push in the list when its round cannot be read', async () => {
    vi.spyOn(preparationApi, 'workReviewFixes').mockRejectedValue(new Error('TEST-failed read'));
    show(read(), { ...repaired, pushes: [push(0), push(1)] });
    expect(await screen.findByRole('alert')).toHaveTextContent('without its round or its result: TEST-failed read');
    expect(rows()).toEqual(['1111111 | Repair', '0000000 | Build']);
  });

  it('says nothing of the pushes when the server does not know them, and says when there is none', () => {
    show(read());
    expect(screen.queryByText('What the factory pushed')).toBeNull();
    cleanup();
    show(read(), { pushes: [] });
    expect(screen.getByText('No push of this attempt is recorded.')).toBeInTheDocument();
  });
});
