import { throwResponse } from './api';
import { apiFetch } from './auth';

// Re-run as full review (round-aware re-review slice 4). Its own module, so api.ts does not grow.

/**
 * As `rerunReview`, and the round count starts again, so the run reviews the whole pull request as round 1. Open and
 * declined findings are kept.
 */
export async function rerunFullReview(workspace: string, slug: string, pr: string | number): Promise<void> {
  const path = [workspace, slug, String(pr)].map(encodeURIComponent).join('/');
  const res = await apiFetch(`/api/reviews/${path}/rerun-full`, { method: 'POST' });
  if (!res.ok) await throwResponse(res, 'Failed to re-run the full review');
}
