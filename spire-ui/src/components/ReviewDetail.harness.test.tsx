import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, screen, waitFor } from '@testing-library/react';
import * as api from '../api';
import { runPage, runRow } from '../test/liveRuns';
import { FakeSocket } from '../test/fakeSocket';
import { failedReview, failedRun, HARNESS_RUN, RECONCILE_RUN, renderPage, review, setupHarnessPage } from './harnessPageFixture';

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

/** Harness reviews, step 5: the review page links the run that is reviewing it, so its transcript is one click away. */
describe('ReviewDetail harness run', () => {
  beforeEach(setupHarnessPage);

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
