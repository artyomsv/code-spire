import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import * as api from '../api';
import * as auth from '../auth';
import type { ReviewDetail as ReviewDetailData } from '../api';
import { runPage, runView } from '../test/liveRuns';
import { failedReview, failedRun, HARNESS_RUN, RECONCILE_RUN, renderPage, review, setupHarnessPage } from './harnessPageFixture';

const title = "The vendor's safety filter rejected the review prompt";
const code = 'PROMPT_SAFETY_REFUSED';
const detail = 'TEST-[redacted] <b>plain text</b>';
const errorDetail = `Harness review run failed: ${title} [${code}]. Comment /review or select Re-run to try again. (${detail})`;

type Scenario = { kind: 'REVIEW' | 'RECONCILE'; runId: string };

function refusalRun({ kind, runId }: Scenario) {
  return runView({ ...failedRun, kind, runId, baseCommit: review.sha, failureCause: code, failureDetail: detail,
    failure: { code, title, reportedCode: null, message: 'TEST vendor message', sessionId: null,
      requestId: null, pushed: false, agentMayHaveSpent: true } });
}

function setupRefusal(run: ReturnType<typeof refusalRun>) {
  setupHarnessPage();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({
    authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'],
  });
  vi.mocked(api.fetchReviewDetail).mockResolvedValue({ ...failedReview, errorDetail });
  vi.mocked(api.getRuns).mockResolvedValue(runPage([run]));
  vi.spyOn(api, 'getRun').mockResolvedValue(run);
}

async function showsRecovery(state: 'scheduled' | 'ended' | 'absent') {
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
}

async function keepsRecovery(state: string, run: ReturnType<typeof refusalRun>) {
  const read = vi.mocked(api.getRun);
  if (state === 'unavailable') read.mockRejectedValue(new Error('TEST-down'));
  else read.mockResolvedValue({ ...run, reviewRound: 1 });
  renderPage();

  await waitFor(() => expect(read).toHaveBeenCalledWith(run.runId));
  await act(async () => { await Promise.allSettled(read.mock.results.map(result => result.value)); });
  expect(screen.getByText(errorDetail)).toBeVisible();
  expect(screen.queryByRole('region', { name: 'Why the run failed' })).toBeNull();
  expect(screen.queryByText(/^Restarts at|^Restarting now/)).toBeNull();
}

describe.each([
  { kind: 'REVIEW' as const, runId: HARNESS_RUN },
  { kind: 'RECONCILE' as const, runId: RECONCILE_RUN },
])('$kind prompt safety refusal', scenario => {
  const run = refusalRun(scenario);
  beforeEach(() => setupRefusal(run));

  it.each(['scheduled', 'ended', 'absent'] as const)('shows recovery with restart %s', showsRecovery);
  it.each(['unavailable', 'from an older round on the same commit'])('keeps recovery when the run is %s',
    state => keepsRecovery(state, run));
});
