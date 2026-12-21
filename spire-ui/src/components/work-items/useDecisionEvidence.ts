import { useQuery } from '@tanstack/react-query';
import type { WorkItemDetail } from '../../api';
import type { Gate } from './approvalsApi';
import { workDraft } from './workDraftApi';
import { preparationEvidence } from './workPreparationApi';
import { draftVersion, workKeys } from './workQueries';

/** The decision a panel shows: who reads it, the item and the gate it names. Item and gate are absent until both are read. */
export interface DecisionContext {
  itemId: string;
  admin: boolean;
  item?: WorkItemDetail;
  gate?: Gate;
}

/** The reason that makes a spec or plan gate a result gate, the only kind the server revises or registers afresh (A6). */
const RESULT_REASONS: Record<string, string> = { spec: 'specification_written', plan: 'plan_written' };

/**
 * Whether the gate asks about an artifact the factory just wrote (`WorkDraftLifecycle.resultGate`). Approving one registers
 * a fresh preparation from the draft; a readmitted generation's permission gate keeps the retained preparation instead.
 */
export function isDraftResultGate(item: WorkItemDetail, gate: Gate): boolean {
  return item.phase === gate.phase && RESULT_REASONS[gate.phase] !== undefined && item.reason === RESULT_REASONS[gate.phase];
}

/** Whether the gate binds a written draft artifact rather than a prepared task. */
function isDraftGate({ item, gate }: DecisionContext) {
  // Older servers omitted generated, so a bound spec/plan without a preparation still needs a draft read.
  const isLegacyDraftGate = item?.generated === undefined && !item?.preparation && !!gate?.artifact;
  const isDraftPhase = gate?.phase === 'spec' || gate?.phase === 'plan';
  return { isLegacyDraftGate, isDraftGate: isDraftPhase && (item?.generated === true || isLegacyDraftGate) };
}

function draftErrorOf(field: string, gateId: string | undefined, digest: string | undefined, hasWritten: boolean) {
  if (!hasWritten) return `The written ${field} could not be read. Close this decision and open it again to retry; `
    + `if it fails again, report gate ${gateId ?? 'unknown'}.`;
  if (!digest?.trim()) return `The written ${field} has no digest.`;
  return `The ${field} changed after this decision was opened. The current version cannot be approved here.`;
}

/** The written draft of a spec or plan gate, shown only once a settled, successful read matches the gate's digest. */
function useDraftEvidence(context: DecisionContext, isDraftWanted: boolean) {
  const { itemId, item, gate } = context;
  const draftRead = useQuery({
    queryKey: workKeys.draft(itemId, (item && draftVersion(item)) ?? 'current'),
    queryFn: () => workDraft(itemId), enabled: isDraftWanted,
  });
  // Cached data survives a disabled, failed or paused read; only an idle, successful read is evidence.
  const isDraftLoading = isDraftWanted && (draftRead.isPending || draftRead.fetchStatus !== 'idle');
  const draft = isDraftWanted && !isDraftLoading && draftRead.isSuccess ? draftRead.data : null;
  const field = gate?.phase === 'plan' ? 'plan' : 'specification';
  const written = draft?.[field];
  const isDraftBound = !!written?.sha256?.trim() && written.sha256 === gate?.artifact;
  const isDraftArtifactMissing = isDraftWanted && !isDraftLoading && !written;
  const draftError = !isDraftWanted || isDraftLoading || isDraftBound ? null
    : draftErrorOf(field, gate?.id, written?.sha256, !!written);
  return {
    isDraftBound, isDraftLoading, isDraftArtifactMissing, draftError,
    draft: isDraftBound ? draft : null, written: isDraftBound ? written : null,
    revisionsUsed: draft?.revisions[field] ?? 0,
  };
}

/** The ticket texts of a prepared task, and whether the server says they belong to the binding the gate stores. */
function usePreparationEvidence({ itemId, admin, item, gate }: DecisionContext, isDraftGateNow: boolean) {
  const preparation = item?.preparation;
  const gateKey = gate ? `${gate.id}:${gate.version}` : null;
  const prepared = preparation && !isDraftGateNow ? `${preparation.specification.sha256}:${preparation.plan.sha256}` : null;
  const isEvidenceWanted = admin && !!gateKey && !!prepared;
  const evidenceRead = useQuery({
    queryKey: workKeys.evidence(itemId, `${gateKey}:${prepared}`),
    queryFn: () => preparationEvidence(itemId), enabled: isEvidenceWanted,
  });
  const evidence = isEvidenceWanted ? evidenceRead.data : null;
  const needsTexts = !!prepared && !!gate && gate.phase !== 'land';
  const isReadable = !!evidence && !evidence.reason;
  const reported = evidence?.binding;
  const unreported = needsTexts && isReadable && reported === undefined;
  const mismatched = needsTexts && isReadable && reported !== undefined && reported !== gate?.artifact;
  return {
    needsTexts, unreported, mismatched,
    isPreparationBound: !needsTexts || isReadable && reported !== undefined && reported === gate?.artifact,
    isPreparationEvidenceLoading: isEvidenceWanted && needsTexts && !evidence && !evidenceRead.error,
    evidence: mismatched || unreported ? null : evidence ?? null,
    evidenceError: isEvidenceWanted && evidenceRead.error ? String(evidenceRead.error) : '',
  };
}

/** What a decision binds, read against what the server says it binds: Approve is offered only when they match. */
export function useDecisionEvidence(context: DecisionContext) {
  const { item, gate } = context;
  const kind = isDraftGate(context);
  const draft = useDraftEvidence(context, context.admin && kind.isDraftGate);
  const prepared = usePreparationEvidence(context, kind.isDraftGate);
  // Land binds a commit. A missing preparation on another bound decision cannot authorize approval.
  const orphaned = !item?.preparation && !!gate && gate.phase !== 'land' && gate.artifact !== null
    && (!kind.isDraftGate || kind.isLegacyDraftGate && draft.isDraftArtifactMissing);
  return {
    bound: kind.isDraftGate ? draft.isDraftBound : !orphaned && prepared.isPreparationBound,
    evidenceKind: kind.isDraftGate ? 'draft' as const : 'preparation' as const,
    isResultGate: !!item && !!gate && isDraftResultGate(item, gate),
    isDraftLoading: draft.isDraftLoading, draftError: orphaned ? null : draft.draftError,
    draft: draft.draft, written: draft.written, revisionsUsed: draft.revisionsUsed,
    orphaned, mismatched: prepared.mismatched, unreported: prepared.unreported,
    isPreparationEvidenceLoading: prepared.isPreparationEvidenceLoading,
    evidence: prepared.evidence, evidenceError: prepared.evidenceError,
  };
}
