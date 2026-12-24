import { apiFetch } from '../../../auth';
import { workRefusal } from '../../work-items/workReasons';

/** Whether `/fix` may start a run on the repository. `revision` 0 means nobody saved it, which is off. */
export interface FixSetting {
  revision: number;
  enabled: boolean;
  /** Why a `/fix` would be refused now, as a sentence. The server gives it with the switch off too. */
  problem: string | null;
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
