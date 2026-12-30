import { useQuery } from '@tanstack/react-query';
import type { WorkItemDetail } from '../../api';
import type { Approval } from './approvalsApi';
import { JOURNEY, type JourneyPhase } from './workJourney';
import { workDraft, type WorkDraftView, type WrittenArtifact } from './workDraftApi';
import { preparationEvidence, type PreparationEvidence } from './workPreparationApi';
import { draftVersion, workKeys } from './workQueries';

const DRAFT_NAMES: Record<string, string> = { spec: 'specification', plan: 'plan' };

export interface DecisionSource {
  itemId: string;
  isAdmin: boolean;
  loaded: { approval: Approval | null; item: WorkItemDetail } | null;
  gateKey: string | null;
  /** The item itself already says that this is a refused push, so no ticket text is asked for. */
  isRefusal: boolean;
}

/** The ticket texts of a prepared item: an admin read, beside the decision and never before it. */
function useEvidence({ itemId, isAdmin, loaded, gateKey, isRefusal }: DecisionSource) {
  const preparation = loaded?.item.preparation;
  const prepared = preparation ? `${preparation.specification.sha256}:${preparation.plan.sha256}` : null;
  const isWanted = isAdmin && !!gateKey && !!prepared && !isRefusal;
  const { data, error } = useQuery({ queryKey: workKeys.evidence(itemId, `${gateKey}:${prepared}`),
    queryFn: () => preparationEvidence(itemId), enabled: isWanted });
  return { value: isWanted ? data ?? null : null, error: isWanted && error ? String(error) : '' };
}

/** What the factory wrote for a generated item. Its gate binds that text and not a prepared task (M4 slice 3, A6). */
function useWrittenDraft({ itemId, isAdmin, loaded, gateKey }: DecisionSource) {
  const gate = loaded?.approval?.gate;
  const isDraftGate = !!gate?.artifact && !loaded?.item.preparation && (gate.phase === 'spec' || gate.phase === 'plan');
  const isWanted = isAdmin && !!gateKey && isDraftGate;
  // Keyed as the detail page keys its draft, so both share one read; 'current' when the events show no write yet.
  const read = useQuery({ queryKey: workKeys.draft(itemId, (loaded ? draftVersion(loaded.item) : null) ?? 'current'),
    queryFn: () => workDraft(itemId), enabled: isWanted });
  const view = isWanted ? read.data ?? null : null;
  return { isDraftGate, view, isReading: isWanted && !view && read.isFetching,
    // A failed read says nothing about the text: only an answer without it means that the item lost it.
    error: isWanted && !view && read.error ? read.error.message : '', reread: () => { void read.refetch(); } };
}

/** What is wrong with the texts on screen. Any of them takes Approve away; Reject needs no text and stays. */
export interface TextProblems {
  isChanged: boolean;
  isMismatched: boolean;
  isOrphaned: boolean;
  isUnreported: boolean;
  /** What is being read; null when nothing is. */
  reading: string | null;
  /** Why the text that the factory wrote could not be read; empty when it was. */
  draftError: string;
}

export interface DecisionTextsState {
  evidence: { value: PreparationEvidence | null; error: string };
  view: WorkDraftView | null;
  /** The written text this decision binds; null when it is another one. */
  written: WrittenArtifact | null;
  draftName: string;
  revisionsUsed: number;
  /** The step that must be open to approve; null when approving needs no text on screen. */
  phase: JourneyPhase | null;
  /** The step that draws the texts in place of its own; null when there is nothing to draw. A merge has some and needs none. */
  shownIn: JourneyPhase | null;
  problems: TextProblems;
  isBound: boolean;
  rereadDraft: () => void;
}

/** How the ticket texts that were read stand to the binding that the decision stores. */
function ticketMatch(value: PreparationEvidence | null, artifact: string | null) {
  const isReadable = !!value && !value.reason;
  const isReported = isReadable && value.binding !== undefined;
  return { isUnreported: isReadable && !isReported, isMismatched: isReported && value.binding !== artifact, isMatched: isReported && value.binding === artifact };
}

/**
 * Approving is a promise to build what the screen shows, so Approve waits until the texts on screen were read against the
 * very binding the decision stores. A land decision binds a commit, not these texts, so it shows them and does not wait.
 */
export function useDecisionTexts(source: DecisionSource): DecisionTextsState {
  const evidence = useEvidence(source);
  const draft = useWrittenDraft(source);
  const { isDraftGate, view } = draft;
  const gate = source.loaded?.approval?.gate;
  const preparation = source.loaded?.item.preparation;
  const isPrepared = !!gate && !gate.refusal && !!preparation;
  const needsTexts = isPrepared && gate.phase !== 'land';
  const step = JOURNEY.find(phase => phase === gate?.phase) ?? null;
  const isPlan = gate?.phase === 'plan';
  const text = !isDraftGate ? null : (isPlan ? view?.plan : view?.specification) ?? null;
  const written = text && text.sha256 === gate?.artifact ? text : null;
  // The decision and the item are read separately. A decision that binds a preparation the item no longer has cannot be
  // matched to any texts, so it is not approvable either.
  const isOrphaned = !!gate && !gate.refusal && !preparation && gate.phase !== 'land' && gate.artifact !== null
    && (!isDraftGate || !!view && !text);
  const { isUnreported, isMismatched, isMatched } = ticketMatch(needsTexts ? evidence.value : null, gate?.artifact ?? null);
  const draftName = DRAFT_NAMES[gate?.phase ?? ''] ?? 'specification';
  const isReadingTickets = source.isAdmin && needsTexts && !evidence.value && !evidence.error;
  const readingDraft = draft.isReading ? draftName : null;
  return {
    evidence: isMismatched || isUnreported ? { value: null, error: evidence.error } : evidence,
    view, written, draftName, rereadDraft: draft.reread,
    isBound: !isOrphaned && (!isDraftGate || !!written) && (!needsTexts || isMatched),
    revisionsUsed: (isPlan ? view?.revisions.plan : view?.revisions.specification) ?? 0,
    phase: needsTexts || isDraftGate ? step : null,
    shownIn: isPrepared || written ? step : null,
    problems: { isOrphaned, isUnreported, isMismatched, isChanged: !!text && !written, draftError: draft.error,
      reading: isReadingTickets ? 'tickets' : readingDraft },
  };
}
