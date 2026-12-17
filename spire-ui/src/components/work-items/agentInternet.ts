/** What a build's agent may open, as a preparation binds it. Absent or null: as the run worker is installed. */
export interface AgentInternet { mode: 'OFF' | 'HOSTS' | 'OPEN'; hosts: string[] }

/** The setting in an approver's words. */
export function agentInternetLabel(setting: AgentInternet | null | undefined): string {
  if (!setting) return 'as installed';
  if (setting.mode === 'OFF') return 'its model only';
  return setting.mode === 'OPEN' ? 'every public site' : `its model and ${setting.hosts.join(', ')}`;
}
