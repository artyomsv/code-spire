import { throwResponse } from './api';
import { apiFetch } from './auth';

// Max repository agents per review (Settings -> General). Its own module, as the Review diff limit's is.

/** `null` means the default, 4; a number from 0 to 16 caps the repository agents one review runs. */
export interface ReviewMaxAgents {
  maxAgents: number | null;
}

/** What the server reports: the cap, and whether a stored row is not a valid cap (reviews then run 4). */
export interface StoredReviewMaxAgents extends ReviewMaxAgents {
  invalidStoredValue?: boolean;
}

export async function getReviewMaxAgents(): Promise<StoredReviewMaxAgents> {
  const res = await apiFetch('/api/settings/review-max-agents');
  if (!res.ok) return throwResponse(res, 'Failed to load the max repository agents');
  return res.json();
}

export async function putReviewMaxAgents(value: ReviewMaxAgents): Promise<StoredReviewMaxAgents> {
  const res = await apiFetch('/api/settings/review-max-agents', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(value),
  });
  if (!res.ok) return throwResponse(res, 'Failed to update the max repository agents');
  return res.json();
}
