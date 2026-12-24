import { apiFetch } from '../../../auth';
import { workRefusal } from '../../work-items/workReasons';

/** Whether `/fix` may start a run on the repository. `revision` 0 means nobody saved it, which is off. */
export interface FixSetting {
  revision: number;
  enabled: boolean;
  /** The first thing a person must repair before a `/fix` can run, as a sentence. A limit that ends by itself is not one. */
  problem: string | null;
  /** False when the server could not find that out, so a null `problem` says nothing. */
  checked: boolean;
  updatedBy: string | null;
  updatedAt: string | null;
}

export interface FixSettingInput { expectedRevision: number; enabled: boolean }

/** Refusals arrive as `{reason}`, as for the land setup. */
async function read(path: string, init?: RequestInit): Promise<FixSetting> {
  const response = await apiFetch(path, init);
  if (!response.ok) {
    const body = await response.text();
    let refusal: { reason?: string } = {};
    try { refusal = JSON.parse(body) as typeof refusal; } catch { /* not a refusal the API shaped */ }
    throw new Error(refusal.reason ? workRefusal(refusal.reason, null) : `${response.status}: ${body}`);
  }
  return response.json();
}

const base = (repository: string) => `/api/repositories/${encodeURIComponent(repository)}/factory/fix`;

export const fixSettingsKey = (repositoryId: string) => ['fix-settings', repositoryId] as const;
export const fixSettings = (repository: string) => read(base(repository));
export const saveFixSettings = (repository: string, input: FixSettingInput) =>
  read(base(repository), { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(input) });
