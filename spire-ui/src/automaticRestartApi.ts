import { throwResponse } from './api';
import { apiFetch } from './auth';

// Automatic restart (Settings -> General). Its own module, as the other review settings are.

/** Whether skipped and failed reviews start again by themselves, how often that is tried, and for how long. */
export interface AutomaticRestart {
  skipped: boolean;
  failed: boolean;
  intervalMinutes: number;
  windowHours: number;
  /** Restarts of failed reviews on one commit. */
  maximum: number;
}

/** What the server reports; with `invalidStoredValue` these are the defaults, and nothing restarts until a save. */
export interface StoredAutomaticRestart extends AutomaticRestart {
  invalidStoredValue?: boolean;
}

export async function getAutomaticRestart(): Promise<StoredAutomaticRestart> {
  const res = await apiFetch('/api/settings/automatic-restart');
  if (!res.ok) return throwResponse(res, 'Failed to load the automatic restart settings');
  return res.json();
}

export async function putAutomaticRestart(value: AutomaticRestart): Promise<StoredAutomaticRestart> {
  const res = await apiFetch('/api/settings/automatic-restart', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(value),
  });
  if (!res.ok) return throwResponse(res, 'Failed to update the automatic restart settings');
  return res.json();
}
