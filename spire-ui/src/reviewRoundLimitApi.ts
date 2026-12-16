import { throwResponse } from './api';
import { apiFetch } from './auth';

// The round limit (Settings -> General, round-aware re-review slice 4). Its own module, as the other review limits are.

/** `null` means the default, 8; 0 means never; 2 to 20 is the round from which the bot opens no new finding. */
export interface ReviewRoundLimit {
  roundLimit: number | null;
}

/** What the server reports: the limit, and whether a stored row is not a valid limit (reviews then use 8). */
export interface StoredReviewRoundLimit extends ReviewRoundLimit {
  invalidStoredValue?: boolean;
}

export async function getReviewRoundLimit(): Promise<StoredReviewRoundLimit> {
  const res = await apiFetch('/api/settings/review-round-limit');
  if (!res.ok) return throwResponse(res, 'Failed to load the round limit');
  return res.json();
}

export async function putReviewRoundLimit(value: ReviewRoundLimit): Promise<StoredReviewRoundLimit> {
  const res = await apiFetch('/api/settings/review-round-limit', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(value),
  });
  if (!res.ok) return throwResponse(res, 'Failed to update the round limit');
  return res.json();
}
