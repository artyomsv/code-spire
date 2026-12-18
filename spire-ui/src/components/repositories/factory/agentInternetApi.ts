import { apiFetch } from '../../../auth';
import { workRefusal } from '../../work-items/workReasons';

export type InternetMode = 'installed' | 'off' | 'hosts' | 'open';

/** What an agent that writes code may open. `revision` 0 and the mode `installed` both mean: as the deployment does without it. */
export interface AgentInternetSetting {
  revision: number;
  mode: InternetMode;
  /** Bare host names, or `*.` before one; only for the mode `hosts`. */
  hosts: string[];
  updatedBy: string | null;
  updatedAt: string | null;
}

export interface AgentInternetInput { expectedRevision: number; mode: InternetMode; hosts: string[] }

/** Refusals arrive as `{reason}`, as for the land setup. */
async function read(path: string, init?: RequestInit): Promise<AgentInternetSetting> {
  const response = await apiFetch(path, init);
  if (!response.ok) {
    const body = await response.text();
    let refusal: { reason?: string } = {};
    try { refusal = JSON.parse(body) as typeof refusal; } catch { /* not a refusal the API shaped */ }
    throw new Error(refusal.reason ? workRefusal(refusal.reason, null) : `${response.status}: ${body}`);
  }
  return response.json();
}

const base = (repository: string) => `/api/repositories/${encodeURIComponent(repository)}/factory/internet`;

export const agentInternetKey = (repositoryId: string) => ['agent-internet', repositoryId] as const;
export const agentInternet = (repository: string) => read(base(repository));
export const saveAgentInternet = (repository: string, input: AgentInternetInput) =>
  read(base(repository), { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(input) });
