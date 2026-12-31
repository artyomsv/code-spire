import { vi } from 'vitest';
import { MemoryRouter, Route, Routes } from 'react-router';
import ReviewDetail from './ReviewDetail';
import * as api from '../api';
import type { ReviewDetail as ReviewDetailData } from '../api';
import { renderWithQuery } from '../test/queryWrapper';
import { runPage, runView } from '../test/liveRuns';
import { FakeSocket } from '../test/fakeSocket';
import { useReviewChanges } from '../useReviewChanges';

/** Test fixture only: every identifier is TEST-prefixed or an example name. */
export const review: ReviewDetailData = {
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

export const HARNESS_RUN = 'run::github:acme/web:review-42-TEST-0123abcd:1';
export const RECONCILE_RUN = 'run::github:acme/web:review-42-TEST-4567cdef:2';
export const failedRun = runView({ runId: HARNESS_RUN, kind: 'REVIEW', status: 'failed', reviewId: review.id,
  baseCommit: 'abc1234def', reviewRound: 2, failureCause: 'MODEL_UNAVAILABLE', failureDetail: 'TEST-joined',
  failure: { code: 'MODEL_UNAVAILABLE', title: 'TEST title', reportedCode: null, message: 'TEST vendor message',
    sessionId: null, requestId: null, pushed: false, agentMayHaveSpent: true } });
export const failedReview: ReviewDetailData = { ...review, status: 'failed', runRound: 2, note: 'TEST-note', errorDetail: 'TEST-error detail' };

/** The app's one reviews feed, as `App` mounts it. */
function Feed() {
  useReviewChanges();
  return null;
}

export const renderPage = () =>
  renderWithQuery(
    <MemoryRouter initialEntries={['/r/acme/web/42']}>
      <Feed />
      <Routes>
        <Route path="/r/:workspace/:slug/:pr" element={<ReviewDetail />} />
      </Routes>
    </MemoryRouter>,
  );

export function setupHarnessPage() {
  vi.spyOn(api, 'fetchReviewContext').mockResolvedValue({ items: [], contributingSources: [], missingSources: [] });
  vi.spyOn(api, 'fetchPrDescription').mockResolvedValue(null);
  vi.spyOn(api, 'fetchReviewDetail').mockResolvedValue(review);
  vi.spyOn(api, 'getRuns').mockResolvedValue(runPage([]));
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
}
