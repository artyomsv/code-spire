import type { ReviewDetail } from './api';
import { throwResponse } from './apiError';
import { apiFetch } from './auth';

export interface PostingRetry {
  reviewId: string;
  head: string;
  runToken: string;
  revision: number;
}

export const reviewPath = (workspace: string, slug: string, pr: string | number) =>
  `/api/reviews/${encodeURIComponent(workspace)}/${encodeURIComponent(slug)}/${encodeURIComponent(String(pr))}`;

export async function retryPosting(review: ReviewDetail, failure: PostingRetry): Promise<void> {
  const res = await apiFetch(reviewPath(review.workspace, review.slug, review.pr) + '/retry-posting', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(failure),
  });
  if (!res.ok) await throwResponse(res, 'Failed to resume posting');
}
