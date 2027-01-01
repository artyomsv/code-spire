import { throwResponse } from './api';
import { apiFetch } from './auth';

// The CI log limit (Settings -> General): how much of a failed job's log a check repair reads.
export const MAX_CHECK_LOG_KIB = 16384;

/** `null` means the default, 16384; a number from 16 to 16384 is the limit in KiB. */
export interface CheckLogLimit {
  limitKib: number | null;
}

/** What the server reports: the limit, and whether a stored row is not a valid one (repairs then read 16384 KiB). */
export interface StoredCheckLogLimit extends CheckLogLimit {
  invalidStoredValue?: boolean;
}

export async function getCheckLogLimit(): Promise<StoredCheckLogLimit> {
  const res = await apiFetch('/api/settings/check-log-limit');
  if (!res.ok) return throwResponse(res, 'Failed to load the CI log limit');
  return res.json();
}

export async function putCheckLogLimit(value: CheckLogLimit): Promise<StoredCheckLogLimit> {
  const res = await apiFetch('/api/settings/check-log-limit', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(value),
  });
  if (!res.ok) return throwResponse(res, 'Failed to update the CI log limit');
  return res.json();
}
