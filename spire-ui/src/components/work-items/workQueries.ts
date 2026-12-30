import type { WorkItemDetail } from '../../api';
import { STEPS_BINDING } from './workPreparationApi';

/** What one page of the list is read for. */
export interface WorkListKey {
  filterId: string;
  offset: number;
  repo: string;
  q: string;
}

/**
 * Every work-item read's query key, under one root, so a change notice can name exactly the reads it concerns
 * (docs/superpowers/specs/2026-10-28-live-data-design.md §3.3).
 */
export const workKeys = {
  all: ['work-items'] as const,
  repositories: () => [...workKeys.all, 'repositories'] as const,
  /** The build slots and the line for them, for the head of the list. */
  queue: () => ['work-items', 'queue'] as const,
  lists: () => ['work-items', 'list'] as const,
  list: ({ filterId, offset, repo, q }: WorkListKey) => [...workKeys.lists(), filterId, offset, repo, q] as const,
  item: (id: string) => ['work-items', 'item', id] as const,
  /** The ticket text, read from the forge: no database trigger covers it, so no notice re-reads it. */
  tracker: (id: string) => ['work-items', 'tracker', id] as const,
  resume: (id: string, revision: number) => ['work-items', 'resume-preview', id, revision] as const,
  drafts: (id: string) => ['work-items', 'draft', id] as const,
  draft: (id: string, version: string) => ['work-items', 'draft', id, version] as const,
  /** Every read of an item's plan steps: what a notice names. */
  steps: (id: string) => ['work-items', 'steps', id] as const,
  /** The read of one attempt, so a readmitted item never shows the build results of the attempt before it. */
  stepsOf: (id: string, generation: number) => [...workKeys.steps(id), generation] as const,
  /** Every read of an item's review fix rounds (artyomsv/code-spire#623): what a notice names. */
  reviewFixes: (id: string) => ['work-items', 'review-fixes', id] as const,
  /** The read of one attempt, so the rounds of the attempt before it are never shown while it loads or fails. */
  reviewFixesOf: (id: string, generation: number) => [...workKeys.reviewFixes(id), generation] as const,
  /** The newest review of the item's pull request (artyomsv/code-spire#624); the reviews feed re-reads it too. */
  reviews: () => ['work-items', 'review'] as const,
  /** Every review read of one item: what a notice names. */
  review: (id: string) => [...workKeys.reviews(), id] as const,
  /** The read of one attempt's pull request, so another one's findings are never shown while it loads or fails. */
  reviewOf: (id: string, generation: number, pullRequest: number | null) => [...workKeys.review(id), generation, pullRequest] as const,
  /** The open (`false`) or the answered (`true`) decisions. */
  approvals: (answered: boolean) => ['work-items', 'approvals', answered] as const,
  allApprovals: () => ['work-items', 'approvals'] as const,
  /** One item's open decision, read by its id: the list of all of them stops at 100. */
  openApproval: (id: string) => ['work-items', 'approvals', false, id] as const,
  /**
   * The ticket texts a decision binds, read from the tracker: no database trigger covers them, so no notice re-reads
   * them. `binding` names the gate and the preparation they were read for, so a new one is a new read.
   */
  evidence: (id: string, binding: string) => ['work-items', 'evidence', id, binding] as const,
  /** Every ticket text read for one item, whatever it was read for. */
  allEvidence: (id: string) => ['work-items', 'evidence', id] as const,
};

/**
 * Configuration the preparation form offers. No database notice concerns it, so it sits outside `workKeys.all` and is
 * read again each time the form opens; a form opened again shows the last answer meanwhile.
 */
export const preparationKeys = {
  options: (id: string) => ['work-preparation', 'options', id] as const,
  llmModels: () => ['llm-models'] as const,
};

/** Policy profiles and each repository's pinned policy: configuration, outside `workKeys.all`. */
export const policyKeys = {
  all: ['work-policies'] as const,
  profiles: () => ['work-policies', 'profiles'] as const,
  policy: (repositoryId: string) => ['work-policies', 'policy', repositoryId] as const,
};

type DraftedItem = Pick<WorkItemDetail, 'generation' | 'events' | 'preparation'>;

/** The plan and specification of an earlier generation that this one took over: readmit reuses an approved draft. */
export function reusedDraft(item: DraftedItem) {
  const isWritten = item.events.some(event => event.type === 'DRAFT_ARTIFACT_WRITTEN' && event.generation === item.generation);
  return !isWritten && item.preparation?.bindingVersion === STEPS_BINDING ? item.preparation : null;
}

/** Names the draft of this generation: its newest write, or the one it took over; null before it has one. */
export function draftVersion(item: DraftedItem) {
  const reused = reusedDraft(item);
  if (reused) return `${item.generation}:${reused.specification.sha256}:${reused.plan.sha256}`;
  const writes = item.events.filter(event => event.type === 'DRAFT_ARTIFACT_WRITTEN' && event.generation === item.generation);
  return writes.length === 0 ? null : `${item.generation}:${Math.max(...writes.map(event => event.sequence))}`;
}
