import type { Repository } from '../repositories/repositoriesApi';
import type { Policy, Profile } from './workPolicyApi';
import { key } from './policyInput';

/** One profile: its newest version, which new work should use, and the versions before it, newest first. */
export interface ProfileGroup { current: Profile; older: Profile[] }

/** Where one repository uses one version of a profile: as its ceiling, and under which labels. */
export interface PinnedUse { version: number; ceiling: boolean; labels: string[] }

/** A repository that uses a profile in any version. `revision` is the policy the operator was shown. */
export interface ProfileUser { repositoryId: string; repository: string; revision: number; uses: PinnedUse[] }

/** Each profile once, in the server's order: the lowest precedence first. */
export function groupProfiles(profiles: Profile[]): ProfileGroup[] {
  const versions = new Map<string, Profile[]>();
  for (const profile of profiles) {
    const group = versions.get(profile.id);
    if (group) group.push(profile);
    else versions.set(profile.id, [profile]);
  }
  return [...versions.values()]
    .map(all => {
      const [current, ...older] = [...all].sort((a, b) => b.version - a.version);
      return { current, older };
    })
    .sort((a, b) => a.current.precedence - b.current.precedence);
}

/** The names one repository can have, shortest first. The last one is unique: the registry has one row for each. */
function namesOf({ workspace, slug, forgeOrigin, scmType }: Repository): string[] {
  const path = `${workspace}/${slug}`, forge = `${path} · ${forgeOrigin}`;
  return [path, forge, `${forge} · ${scmType}`];
}

/**
 * What to call each repository, by id: the shortest name that no other registration has. Two forges may hold the same
 * `team/service`, also at one address, and a move must say which one it changes.
 */
export function repositoryNames(repositories: Repository[]): Record<string, string> {
  const count = new Map<string, number>();
  for (const name of repositories.flatMap(namesOf)) count.set(name, (count.get(name) ?? 0) + 1);
  return Object.fromEntries(repositories.map(repository => {
    const names = namesOf(repository);
    return [repository.id, names.find(name => count.get(name) === 1) ?? names[names.length - 1]];
  }));
}

/** The repositories that use the profile in any version. One whose policy is not in `policies` is not counted. */
export function usersOf(profileId: string, repositories: Repository[], policies: Record<string, Policy>): ProfileUser[] {
  const names = repositoryNames(repositories);
  return repositories.flatMap(repository => {
    const policy = policies[repository.id];
    if (!policy) return [];
    const uses = pinnedUses(profileId, policy);
    return uses.length ? [{ repositoryId: repository.id, repository: names[repository.id],
      revision: policy.revision, uses }] : [];
  });
}

/** Lowest version first; labels by name, because the server sends them in no order. */
function pinnedUses(profileId: string, policy: Policy): PinnedUse[] {
  const uses = new Map<number, PinnedUse>();
  const useOf = (version: number) => {
    const use = uses.get(version) ?? { version, ceiling: false, labels: [] };
    uses.set(version, use);
    return use;
  };
  if (policy.ceiling?.id === profileId) useOf(policy.ceiling.version).ceiling = true;
  for (const [label, profile] of Object.entries(policy.mappings).sort(([a], [b]) => a.localeCompare(b))) {
    if (profile.id === profileId) useOf(profile.version).labels.push(label);
  }
  return [...uses.values()].sort((a, b) => a.version - b.version);
}

/** The users with at least one use below `version`. */
export function behind(users: ProfileUser[], version: number): ProfileUser[] {
  return users.filter(user => user.uses.some(use => use.version < version));
}

/**
 * The options of a profile select: each profile once, at its newest version. An older version is offered only when it
 * is in `saved`, next to its own profile, so that opening and saving a form never changes a pin nobody touched.
 */
export function pickable(profiles: Profile[], ...saved: (string | undefined)[]): { value: string; label: string }[] {
  return groupProfiles(profiles).flatMap(({ current, older }) => [
    { value: key(current), label: `${current.name} v${current.version}` },
    ...older.filter(profile => saved.includes(key(profile)))
      .map(profile => ({ value: key(profile), label: `${profile.name} v${profile.version} (older)` })),
  ]);
}
