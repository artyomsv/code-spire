import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import ReviewDetail from './ReviewDetail';
import * as api from '../api';
import * as auth from '../auth';
import type { ReviewDetail as ReviewDetailData } from '../api';
import { renderWithQuery } from '../test/queryWrapper';
import { runPage, runRow, runView } from '../test/liveRuns';
import { FakeSocket } from '../test/fakeSocket';
import { useReviewChanges } from '../useReviewChanges';

/** Test fixture only: every identifier is TEST-prefixed or an example name. */
const review: ReviewDetailData = {
  id: 'review::acme/web#42',
  workspace: 'acme',
  slug: 'web',
  repo: 'web',
  pr: 42,
  title: 'TEST harness review',
  author: 'TEST-author',
  authorId: '1',
  branch: 'feature',
  base: 'main',
  sha: 'abc1234',
  htmlUrl: 'https://forge.example.test/acme/web/pull/42',
  providerType: 'github',
  prState: 'OPEN',
  status: 'reviewing',
  stage: 3,
  findings: 0,
  blockerCount: 0,
  updatedAt: '2026-08-01T00:00:00Z',
  unpricedCalls: 0,
  openFindings: 0,
  openBlockers: 0,
  openBlocking: 0,
  blockApprovalAt: 'BLOCKER',
  attempt: 1,
  stages: ['done', 'done', 'done', 'active', 'pending', 'pending'],
  timings: ['0.1s', '0.2s', '0.1s', '', '', ''],
  findingsList: [],
  chargeLines: [],
  note: null,
  errorDetail: null,
  archivedAt: null,
  degraded: false,
  events: [],
};

const HARNESS_RUN = 'run::github:acme/web:review-42-TEST-0123abcd:1';
const RECONCILE_RUN = 'run::github:acme/web:review-42-TEST-4567cdef:2';
const FIX_RUN = 'run::github:acme/web:fix-42-TEST-89abcdef:1';

const runHref = (runId: string) => `/runs/${encodeURIComponent(runId)}`;

/** The line that links a run: its label, the run and its status. */
const runLine = async (runId: string): Promise<HTMLElement> => {
  const link = await waitFor(() => {
    const found = screen.getAllByRole('link').find(candidate => candidate.getAttribute('href') === runHref(runId));
    if (!found) throw new Error(`no link to ${runId}`);
    return found;
  });
  return link.closest('p') as HTMLElement;
};

/** The app's one reviews feed, as `App` mounts it. */
function Feed() {
  useReviewChanges();
  return null;
}

const renderPage = () =>
  renderWithQuery(
    <MemoryRouter initialEntries={['/r/acme/web/42']}>
      <Feed />
      <Routes>
        <Route path="/r/:workspace/:slug/:pr" element={<ReviewDetail />} />
      </Routes>
    </MemoryRouter>,
  );

/** Harness reviews, step 5: the review page links the run that is reviewing it, so its transcript is one click away. */
describe('ReviewDetail harness run', () => {
  beforeEach(() => {
    vi.spyOn(api, 'fetchReviewContext').mockResolvedValue({ items: [], contributingSources: [], missingSources: [] });
    vi.spyOn(api, 'fetchPrDescription').mockResolvedValue(null);
    vi.spyOn(api, 'fetchReviewDetail').mockResolvedValue(review);
    vi.spyOn(api, 'getRuns').mockResolvedValue(runPage([]));
    FakeSocket.sockets = [];
    vi.stubGlobal('WebSocket', FakeSocket);
  });

  // A run's progress changes its review, and the review's change notice is the run link's only cue to re-read.
  it('re-reads the run link on a notice that names the review', async () => {
    renderPage();
    await waitFor(() => expect(api.getRuns).toHaveBeenCalledTimes(1));
    vi.mocked(api.getRuns).mockResolvedValue(runPage([runRow({ runId: HARNESS_RUN, kind: 'REVIEW', status: 'running', reviewId: review.id })]));

    FakeSocket.push({ changed: [review.id] });

    expect((await runLine(HARNESS_RUN)).textContent).toContain('Review');
  });

  it('the review page links its harness run', async () => {
    vi.mocked(api.getRuns).mockResolvedValue(runPage([runRow({ runId: HARNESS_RUN, kind: 'REVIEW', status: 'running', reviewId: review.id })]));

    renderPage();

    expect((await runLine(HARNESS_RUN)).textContent).toContain('Review');
    expect(api.getRuns).toHaveBeenCalledWith({ reviewId: review.id, kind: 'REVIEW,RECONCILE', limit: 1 });
  });

  it('the review page shows no run link for an API review', async () => {
    renderPage();

    expect(await screen.findByText('TEST harness review')).toBeInTheDocument();
    await waitFor(() => expect(api.getRuns).toHaveBeenCalledWith({ reviewId: review.id, kind: 'REVIEW,RECONCILE', limit: 1 }));
    expect(screen.getAllByRole('link').some(link => (link.getAttribute('href') ?? '').startsWith('/runs/'))).toBe(false);
  });

  /** Harness reviews, step 6: a re-review runs as one RECONCILE run, and the page links it too. */
  it("the review page links a re-review's run", async () => {
    vi.mocked(api.getRuns).mockResolvedValue(runPage([runRow({ runId: RECONCILE_RUN, kind: 'RECONCILE', status: 'running', reviewId: review.id })]));

    renderPage();

    const line = await runLine(RECONCILE_RUN);
    expect(line.textContent).toContain('Re-review');
    expect(line.textContent).not.toContain('Harness run');
  });

  /** The server lists a review's runs newest first, so the first review-round run is the current round's. */
  it('the review page links the newest review run', async () => {
    vi.mocked(api.getRuns).mockResolvedValue(runPage([
      runRow({ runId: RECONCILE_RUN, kind: 'RECONCILE', status: 'running', reviewId: review.id, startedAt: '2026-08-02T00:00:00Z' }),
      runRow({ runId: HARNESS_RUN, kind: 'REVIEW', status: 'succeeded', reviewId: review.id, startedAt: '2026-08-01T00:00:00Z' }),
    ]));

    renderPage();

    expect((await runLine(RECONCILE_RUN)).textContent).toContain('Re-review');
    expect(screen.getAllByRole('link').some(link => link.getAttribute('href') === runHref(HARNESS_RUN))).toBe(false);
  });

  const failedRun = runView({ runId: HARNESS_RUN, kind: 'REVIEW', status: 'failed', reviewId: review.id,
    baseCommit: 'abc1234def', reviewRound: 2, failureCause: 'MODEL_UNAVAILABLE', failureDetail: 'TEST-joined',
    failure: { code: 'MODEL_UNAVAILABLE', title: 'TEST title', reportedCode: null, message: 'TEST vendor message',
      sessionId: null, requestId: null, pushed: false, agentMayHaveSpent: true } });
  const failedReview: ReviewDetailData = { ...review, status: 'failed', runRound: 2, note: 'TEST-note', errorDetail: 'TEST-error detail' };

  /** The run page and the review page explain one failure in the same words. */
  it('a failed review shows why its run failed, beside its own error', async () => {
    vi.mocked(api.fetchReviewDetail).mockResolvedValue(failedReview);
    vi.mocked(api.getRuns).mockResolvedValue(runPage([failedRun]));
    vi.spyOn(api, 'getRun').mockResolvedValue(failedRun);

    renderPage();

    const card = await screen.findByRole('region', { name: 'Why the run failed' });
    expect(card).toHaveTextContent('TEST title');
    expect(card).toHaveTextContent('TEST vendor message');
    expect(screen.getByText('TEST-error detail')).toBeInTheDocument();
    expect(screen.queryByText(/Comment \/review or select Re-run/)).toBeNull();
  });

  describe.each([
    { kind: 'REVIEW' as const, runId: HARNESS_RUN },
    { kind: 'RECONCILE' as const, runId: RECONCILE_RUN },
  ])('$kind prompt safety refusal', ({ kind, runId }) => {
    const title = "The vendor's safety filter rejected the review prompt";
    const code = 'PROMPT_SAFETY_REFUSED';
    const detail = 'TEST-[redacted] <b>plain text</b>';
    const errorDetail = `Harness review run failed: ${title} [${code}]. Comment /review or select Re-run to try again. (${detail})`;
    const run = runView({ ...failedRun, kind, runId, baseCommit: review.sha, failureCause: code, failureDetail: detail,
      failure: { code, title, reportedCode: null, message: 'TEST vendor message', sessionId: null,
        requestId: null, pushed: false, agentMayHaveSpent: true } });

    beforeEach(() => {
      vi.spyOn(auth, 'fetchMe').mockResolvedValue({
        authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'],
      });
      vi.mocked(api.fetchReviewDetail).mockResolvedValue({ ...failedReview, errorDetail });
      vi.mocked(api.getRuns).mockResolvedValue(runPage([run]));
      vi.spyOn(api, 'getRun').mockResolvedValue(run);
    });

    it.each(['scheduled', 'ended', 'absent'] as const)('shows recovery with restart %s', async state => {
      const restart: ReviewDetailData['restart'] = state === 'absent' ? null : {
        state, number: state === 'ended' ? 4 : 1, maximum: 3, dueAt: '2026-08-01T00:15:00Z',
        endReason: state === 'ended' ? 'maximum' : null,
      };
      vi.mocked(api.fetchReviewDetail).mockResolvedValue({ ...failedReview, errorDetail, restart });
      const rerun = vi.spyOn(api, 'rerunReview').mockResolvedValue(undefined);
      renderPage();

      const card = await screen.findByRole('region', { name: 'Why the run failed' });
      expect(card).toHaveTextContent(title);
      expect(card).toHaveTextContent('TEST vendor message');
      expect(card).toHaveTextContent(detail);
      expect(screen.getByText(errorDetail)).toBeVisible();
      if (state === 'scheduled') {
        expect(screen.getByText(/^Restarts at .*\(1 of 3\)/)).toBeVisible();
        expect(await screen.findByRole('button', { name: 'Cancel restart' })).toBeEnabled();
        return;
      }
      expect(screen.queryByText(/^Restarts at|^Restarting now/)).toBeNull();
      expect(screen.queryByRole('button', { name: 'Cancel restart' })).toBeNull();
      if (state === 'ended') expect(screen.getByText(/failed after 3 automatic restarts/)).toBeVisible();
      fireEvent.click(await screen.findByRole('button', { name: 'Re-run review' }));
      fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Re-run' }));
      await waitFor(() => expect(rerun).toHaveBeenCalledWith(review.workspace, review.slug, review.pr));
    });

    it.each(['unavailable', 'from an older round on the same commit'])('keeps recovery when the run is %s', async state => {
      const read = vi.mocked(api.getRun);
      if (state === 'unavailable') read.mockRejectedValue(new Error('TEST-down'));
      else read.mockResolvedValue({ ...run, reviewRound: 1 });
      renderPage();

      await waitFor(() => expect(read).toHaveBeenCalledWith(runId));
      await act(async () => { await Promise.allSettled(read.mock.results.map(result => result.value)); });
      expect(screen.getByText(errorDetail)).toBeVisible();
      expect(screen.queryByRole('region', { name: 'Why the run failed' })).toBeNull();
      expect(screen.queryByText(/^Restarts at|^Restarting now/)).toBeNull();
    });
  });

  /** The refusal says what to do about the review; the run says what the vendor answered. Neither replaces the other. */
  it('a refused review keeps its refusal beside why its run failed', async () => {
    vi.mocked(api.fetchReviewDetail).mockResolvedValue({ ...failedReview, status: 'refused', note: 'TEST-refusal' });
    vi.mocked(api.getRuns).mockResolvedValue(runPage([failedRun]));
    vi.spyOn(api, 'getRun').mockResolvedValue(failedRun);

    renderPage();

    expect(await screen.findByRole('region', { name: 'Why the run failed' })).toHaveTextContent('TEST vendor message');
    expect(screen.getByText('TEST-refusal')).toBeInTheDocument();
  });

  it.each([
    ['cannot be read', () => vi.spyOn(api, 'getRun').mockRejectedValue(new Error('TEST-down'))],
    // The same commit: round 2 was refused before it started a run, so the newest run is round 1's.
    ['is of an earlier round', () => vi.spyOn(api, 'getRun').mockResolvedValue({ ...failedRun, reviewRound: 1 })],
    ['names no round', () => vi.spyOn(api, 'getRun').mockResolvedValue({ ...failedRun, reviewRound: undefined })],
  ])('a run that %s leaves the review its own explanation', async (_name, answer) => {
    vi.mocked(api.fetchReviewDetail).mockResolvedValue(failedReview);
    vi.mocked(api.getRuns).mockResolvedValue(runPage([failedRun]));
    const read = answer();

    renderPage();

    await waitFor(() => expect(read).toHaveBeenCalledWith(HARNESS_RUN));
    await act(async () => { await Promise.allSettled(read.mock.results.map(result => result.value)); });
    expect(screen.getByText('TEST-error detail')).toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'Why the run failed' })).toBeNull();
  });

  /** A fix run of the same review is not the review's own run: it is never linked as one. */
  it('a fix run of the same review is never linked', async () => {
    vi.mocked(api.getRuns).mockResolvedValue(runPage([runRow({ runId: FIX_RUN, kind: 'FIX', status: 'running', reviewId: review.id })]));

    renderPage();

    expect(await screen.findByText('TEST harness review')).toBeInTheDocument();
    await waitFor(() => expect(api.getRuns).toHaveBeenCalled());
    // The read has answered and its answer has rendered, so an absent link is a decision, not a read still out.
    await act(async () => { await vi.mocked(api.getRuns).mock.results[0].value; });
    expect(screen.getAllByRole('link').some(link => (link.getAttribute('href') ?? '').startsWith('/runs/'))).toBe(false);
  });
});
