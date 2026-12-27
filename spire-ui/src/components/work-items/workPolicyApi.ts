import { apiFetch } from '../../auth';

export const phases = ['INTAKE', 'SPEC', 'PLAN', 'BUILD', 'VERIFY', 'DELIVER', 'REVIEW', 'LAND'] as const;
export type Phase = typeof phases[number];
export interface Limits {
  gateTtlSeconds: number; maxRunsPerItem: number; maxStepsPerPlan: number; maxWallClockSeconds: number;
  maxCostMillicents: number; maxCallsPerItem: number; protectedPaths: string[];
}
export interface Profile { id: string; name: string; version: number; precedence: number; modes: Record<Phase, string>; limits: Limits }
export interface Pin { id: string; version: number }
export interface Policy { revision: number; ceiling: Profile | null; mappings: Record<string, Profile> }
/** One repository to move, with the revision of its policy that the operator saw. */
export interface MoveTarget { repositoryId: string; revision: number }
export interface VersionResult { profile: Profile; moved: { repositoryId: string; policy: Policy }[] }
async function read<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await apiFetch(`/api/work-policy${path}`, init);
  if (!response.ok) throw new Error(`${response.status}: ${await response.text()}`);
  return response.json();
}
export const profiles = () => read<Profile[]>('/profiles');
export const saveProfile = (profile: Profile) => read<Profile>('/profiles', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(profile) });
const post = (body: unknown): RequestInit => ({ method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
/** Creates the next version of an existing profile and moves the named repositories to it, all or nothing. */
export const createVersion = (profile: Profile, repositories: MoveTarget[]) => read<VersionResult>('/profiles/versions', post({ profile, repositories }));
/** Moves the named repositories to the newest version of a profile, all or nothing. */
export const moveToVersion = (id: string, version: number, repositories: MoveTarget[]) =>
  read<VersionResult>(`/profiles/${encodeURIComponent(id)}/moves`, post({ version, repositories }));
export const policy = (id: string) => read<Policy>(`/repositories/${encodeURIComponent(id)}`);
export const savePolicy = (id: string, input: { revision: number; ceiling: Pin; mappings: Record<string, Pin> }) =>
  read<Policy>(`/repositories/${encodeURIComponent(id)}`, { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(input) });
