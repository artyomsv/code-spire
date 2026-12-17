import { throwResponse } from '../api';
import { apiFetch } from '../auth';

/** One site a run asked a proxy for. `model` is the agent's own service; `web` is what it opened under the repository's setting. */
export interface RunSite { host: string; port: number; source: 'model' | 'web'; outcome: 'opened' | 'refused' | 'unreached' }
/** `cut`: the run may have asked for more than was kept. */
export interface RunSites { sites: RunSite[]; cut: boolean }

/** Kept apart from the run's own entry: written once, with the run's result. */
export const runSitesKey = (runId: string) => ['run-sites', runId] as const;

export async function getRunSites(runId: string): Promise<RunSites> {
  const response = await apiFetch(`/api/runs/${encodeURIComponent(runId)}/sites`);
  if (!response.ok) return throwResponse(response, 'Failed to load the sites');
  return response.json();
}
