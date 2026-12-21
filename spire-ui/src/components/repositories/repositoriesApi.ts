import { apiFetch } from '../../auth';
import type { BlockApprovalAt } from '../../api';
import type { PayWith } from './factory/buildDefaultsApi';

/** Every registered repository. Other keys start with `build-defaults`, so invalidate this one `exact`. */
export const repositoriesKey = ['repositories'] as const;

export interface RepositoryAccount {
  id: string;
  name: string;
  role: string;
  handle: string | null;
  state: string;
}
export interface Repository {
  id: string;
  scmType: string;
  forgeOrigin: string;
  workspace: string;
  slug: string;
  enabled: boolean;
  revision: number;
  reviewer: RepositoryAccount | null;
  factory: RepositoryAccount | null;
  // The reviewer may post Approve / Request changes here (ADR-047); off means every review is a comment.
  reviewerMayApprove: boolean;
  // Open findings at this level or higher make the review Request changes and hold a factory land (V115).
  blockApprovalAt: BlockApprovalAt;
  // From this round of a pull request's review only Major and above is posted and blocks (V134); 0 is never.
  majorBlocksFromRound?: number;
  // From this round a new finding is posted only when it is a Blocker (V146); 0 is never.
  blockersFromRound?: number;
  // Whether a finding in a document may hold the pull request (V146); off by default.
  documentsMayBlock?: boolean;
  // Each posted review sets one `review: ` label from its decided verdict (V120). GitHub only; off by default.
  verdictLabels: boolean;
  // When a review of a new head starts (V121). GitHub only; absent from an older server, which means IMMEDIATELY.
  startReview?: StartReview;
  // Which checks "After checks finish" waits for (V151); absent from an older server, which means REQUIRED.
  checksScope?: ChecksScope;
  // How the review's agents run on the API path (V130); absent from an older server, which means ECONOMY.
  reviewDepth?: ReviewDepth;
  // What a review does when one of its separate agents does not finish (V130); absent means POST_WHAT_FINISHED.
  agentFailure?: AgentFailure;
  // The LLM provider this repository's reviews and replies use; null means the global default.
  reviewLlmProviderId: string | null;
  // The model used with reviewLlmProviderId; null exactly when that is null.
  reviewLlmModel: string | null;
  // The harness this repository's reviews run on (harness reviews, step 5); null means the API.
  reviewHarness: ReviewHarness | null;
}
/** "Start review" (V121): at once, or once every check on the head finished green. */
export type StartReview = 'IMMEDIATELY' | 'AFTER_CHECKS';
/** "Wait for" under "After checks finish" (V151): the checks GitHub requires, or every check. */
export type ChecksScope = 'REQUIRED' | 'ALL';
/** "Review depth" (V130): every agent in one call, repository agents separately, or every agent separately. */
export type ReviewDepth = 'ECONOMY' | 'STANDARD' | 'THOROUGH';
/** "When an agent fails" (V130): post the agents that finished, or fail the review. */
export type AgentFailure = 'POST_WHAT_FINISHED' | 'FAIL_REVIEW';

/** The harness half of "Review with": never set beside an API provider. */
export interface ReviewHarness {
  harness: string;
  model: string;
  /** The thinking level, or null for the model's own default. */
  effort: string | null;
  payWith: PayWith;
}
export interface RepositoryInput {
  scmType: string;
  forgeOrigin: string;
  workspace: string;
  slug: string;
  enabled: boolean;
  reviewerAccountId: string | null;
  factoryAccountId: string | null;
  reviewerMayApprove: boolean;
  blockApprovalAt: BlockApprovalAt;
  majorBlocksFromRound?: number;
  blockersFromRound?: number;
  documentsMayBlock?: boolean;
  verdictLabels: boolean;
  startReview?: StartReview;
  checksScope?: ChecksScope;
  reviewDepth?: ReviewDepth;
  agentFailure?: AgentFailure;
  reviewLlmProviderId: string | null;
  reviewLlmModel: string | null;
  reviewHarness: ReviewHarness | null;
}
export interface PendingMapping {
  registrationId: string; revision: number; scmType: string;
  forgeOrigin: string | null; target: string; problem: string;
}
export const pendingMappingsKey = ['pending-mappings'] as const;

export async function fetchPendingMappings(): Promise<PendingMapping[]> {
  const response = await apiFetch('/api/repositories/pending');
  if (!response.ok) throw new Error('Could not load pending mappings');
  return response.json();
}
export async function linkMapping(pending: PendingMapping, repositoryId: string): Promise<void> {
  const response = await apiFetch(`/api/repositories/pending/${pending.registrationId}`, {
    method: 'PUT', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ repositoryId, revision: pending.revision }),
  });
  if (!response.ok) throw new Error(await response.text() || 'Could not link registration');
}
export async function fetchRepositories(): Promise<Repository[]> {
  const response = await apiFetch('/api/repositories');
  if (!response.ok) throw new Error('Could not load registered repositories');
  return response.json();
}
export const repositoryKindsKey = ['repository-kinds'] as const;

export async function fetchRepositoryKinds(): Promise<string[]> {
  const response = await apiFetch('/api/repositories/kinds');
  if (!response.ok) throw new Error('Could not load supported forge kinds');
  return response.json();
}
export async function saveRepository(input: RepositoryInput, initial: Repository | null): Promise<Repository> {
  const path = initial ? `/api/repositories/${initial.id}?revision=${initial.revision}` : '/api/repositories';
  const response = await apiFetch(path, {
    method: initial ? 'PUT' : 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(input),
  });
  if (!response.ok) throw new Error(await response.text() || 'Could not save repository');
  return response.json();
}
