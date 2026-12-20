import { useQuery } from '@tanstack/react-query';
import type { WorkItemDetail } from '../../api';
import type { Gate } from './approvalsApi';
import { workDraft } from './workDraftApi';
import { preparationEvidence } from './workPreparationApi';
import { draftVersion, workKeys } from './workQueries';

export function useDecisionEvidence(itemId: string, admin: boolean, item?: WorkItemDetail, gate?: Gate) {
  const preparation = item?.preparation;
  // A readmitted generation can retain both the written draft and a registered preparation.
  // Older servers omitted generated, so a bound spec/plan without a preparation still needs a draft read.
  const legacyDraft = item?.generated === undefined && !preparation && !!gate?.artifact;
  const usesDraft = (gate?.phase === 'spec' || gate?.phase === 'plan') && (item?.generated === true || legacyDraft);
  const draftWanted = admin && usesDraft;
  const draftRead = useQuery({
    queryKey: workKeys.draft(itemId, (item && draftVersion(item)) ?? 'current'),
    queryFn: () => workDraft(itemId), enabled: draftWanted,
  });
  // A disabled query or a failed refresh can still expose cached data.
  const loadingDraft = draftWanted && (draftRead.isPending || draftRead.isFetching);
  const draft = draftWanted && !loadingDraft && draftRead.isSuccess ? draftRead.data : null;
  const field = gate?.phase === 'plan' ? 'plan' : 'specification';
  const written = draft?.[field];
  const digest = written?.sha256;
  const draftBound = !!digest?.trim() && digest === gate?.artifact;
  const missingDraft = draftWanted && !loadingDraft && !written;
  const draftError = !draftWanted || loadingDraft || draftBound ? null
    : !written ? `The written ${field} could not be read.`
    : !digest?.trim() ? `The written ${field} has no digest.`
    : `The ${field} changed after this decision was opened. The current version cannot be approved here.`;

  const gateKey = gate ? `${gate.id}:${gate.version}` : null;
  const prepared = preparation && !usesDraft ? `${preparation.specification.sha256}:${preparation.plan.sha256}` : null;
  const evidenceWanted = admin && !!gateKey && !!prepared;
  const evidenceRead = useQuery({
    queryKey: workKeys.evidence(itemId, `${gateKey}:${prepared}`),
    queryFn: () => preparationEvidence(itemId), enabled: evidenceWanted,
  });
  const evidence = evidenceWanted ? evidenceRead.data : null;
  const needsTexts = !!prepared && !!gate && gate.phase !== 'land';
  const readable = !!evidence && !evidence.reason;
  const reported = evidence?.binding;
  const unreported = needsTexts && readable && reported === undefined;
  const mismatched = needsTexts && readable && reported !== undefined && reported !== gate?.artifact;
  // Land binds a commit. A missing preparation on another bound decision cannot authorize approval.
  const orphaned = !preparation && !!gate && gate.phase !== 'land' && gate.artifact !== null
    && (!usesDraft || legacyDraft && missingDraft);
  const bound = usesDraft ? draftBound : !orphaned && (!needsTexts || readable && reported !== undefined && reported === gate?.artifact);

  return {
    bound, usesDraft, loadingDraft, draftError: orphaned ? null : draftError,
    draft: draftBound ? draft : null, written: draftBound ? written : null,
    revisionsUsed: draft?.revisions[field] ?? 0,
    orphaned, mismatched, unreported,
    loadingPreparation: evidenceWanted && needsTexts && !evidence && !evidenceRead.error,
    evidence: mismatched || unreported ? null : evidence ?? null,
    evidenceError: evidenceWanted && evidenceRead.error ? String(evidenceRead.error) : '',
  };
}
