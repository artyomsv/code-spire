import { useQueries, useQuery } from '@tanstack/react-query';
import { fetchRepositories, repositoriesKey, type Repository } from '../repositories/repositoriesApi';
import * as api from './workPolicyApi';
import { repositoryNames } from './profileVersions';
import { policyKeys } from './workQueries';

export interface ProfileUsage {
  /** Undefined until the list of repositories was read. */
  repositories: Repository[] | undefined;
  /** By repository id. A repository whose policy was never read has no entry. */
  policies: Record<string, api.Policy>;
  /** A read is out or waits for the network, a re-read included: what is shown may be older than what the server holds. */
  pending: boolean;
  /** The names of the repositories whose last policy read failed. */
  failed: string[];
  /** Why the list of repositories could not be read. */
  error: Error | null;
}

/**
 * Every repository and its policy, one read per repository under the key the Factory tab uses. Answers are filed by
 * repository, so a slow one can never land on another.
 */
export function useProfileUsers(): ProfileUsage {
  const read = useQuery({ queryKey: repositoriesKey, queryFn: () => fetchRepositories() });
  const repositories = read.data ?? [];
  const names = repositoryNames(repositories);
  const policyReads = useQueries({ queries: repositories.map(repository =>
    ({ queryKey: policyKeys.policy(repository.id), queryFn: () => api.policy(repository.id) })) });
  return {
    repositories: read.data,
    policies: Object.fromEntries(repositories.flatMap((repository, index) => {
      const policy = policyReads[index]?.data;
      return policy ? [[repository.id, policy]] : [];
    })),
    pending: read.fetchStatus !== 'idle' || policyReads.some(policy => policy.fetchStatus !== 'idle'),
    failed: repositories.filter((_, index) => policyReads[index]?.isError).map(repository => names[repository.id]),
    error: read.error,
  };
}

/** Why the repositories that use a profile are not all known, or null when they are. */
export function unreadReason(usage: ProfileUsage): string | null {
  if (usage.error) return 'The list of repositories could not be read.';
  return usage.failed.length ? `The policy of ${usage.failed.join(', ')} could not be read.` : null;
}
