import { useEffect, useRef } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { getWorkItem, type WorkItemDetail } from '../../api';
import * as approvalsApi from './approvalsApi';
import { workRead } from './useWorkItemChanges';
import { workKeys } from './workQueries';

interface Loaded { approval: approvalsApi.Approval | null; item: WorkItemDetail }

/** An item's open decision and the item itself, offered together only when both name the same gate. Off, it reads and answers nothing. */
export function useDecisionReads(itemId: string, { isEnabled }: { isEnabled: boolean }) {
  // The open decisions and the item are read apart, and the item under the key the detail page keeps it under. On the
  // list the change feed re-reads both while the dialog is open; Approve follows the binding checks below, so a newer
  // read can only take Approve away, never offer it for something the operator did not see.
  // This item's open decision is asked for by its id: the whole list stops at 100, so a missing row would prove nothing.
  const approval = useQuery<approvalsApi.Approval[], Error, Loaded['approval']>({
    queryKey: workKeys.openApproval(itemId), queryFn: workRead(() => approvalsApi.approvals(false, itemId)), enabled: isEnabled,
    select: open => open.find(row => row.workItemId === itemId) ?? null });
  const itemRead = useQuery({ queryKey: workKeys.item(itemId), queryFn: workRead(() => getWorkItem(itemId)), enabled: isEnabled });
  const { loaded, apart, itemGate, freshness, incomplete } = compareGate(
    isEnabled && approval.isFetchedAfterMount ? approval.data : undefined, itemRead.data, approval.error);
  const reading = approval.isFetching || itemRead.isFetching;
  const client = useQueryClient(), rereadFor = useRef<string | null>(null);
  useEffect(() => {
    if (!apart || reading || rereadFor.current === apart) return;
    rereadFor.current = apart;
    void client.invalidateQueries({ queryKey: workKeys.openApproval(itemId), exact: true });
    void client.invalidateQueries({ queryKey: workKeys.item(itemId), exact: true });
  }, [apart, reading, client, itemId]);
  return { loaded, apart, reading, itemGate, freshness, incomplete,
    recheck() { void approval.refetch(); void itemRead.refetch(); },
    readFailure: approval.error ?? itemRead.error,
    /** The title the server keeps, also while the two reads name different gates. */
    storedTitle: itemRead.data?.title ?? null };
}

function compareGate(approval: Loaded['approval'] | undefined, item: WorkItemDetail | undefined, error: Error | null) {
  // The two are read at different moments, and the item may come from the cache: they can name different gates. The
  // words, the evidence and the binding checks follow the item while the answer goes to the decision's gate, so an old
  // verify item beside a new land gate would offer Retry build and approve the land (review of PR 357, H-1). Only a
  // pair that names one gate is loaded; a pair that does not is read again, once, and offers no answer meanwhile.
  const bothRead = approval !== undefined && item !== undefined;
  const itemGate = item?.gate ?? null;
  const sameGate = !approval || item?.workflowStatus === 'waiting_approval'
    && itemGate?.state === 'OPEN' && approval.gate.state === 'OPEN' && itemGate.id === approval.gate.id && itemGate.version === approval.gate.version;
  // Loaded once both answered: "no open decision" answers null, and a failed re-read keeps the last answer.
  const loaded: Loaded | null = bothRead && sameGate ? { approval, item } : null;
  const apart = bothRead && !sameGate
    ? `${approval?.gate.id}:${approval?.gate.version}/${itemGate?.id}:${itemGate?.version}` : null;
  const preview = loaded?.approval?.freshness;
  const freshness = preview && preview.gateId === itemGate?.id && preview.version === itemGate.version
    ? preview : null;
  return { loaded, apart, itemGate, freshness,
    incomplete: !!loaded?.approval && (!!error || preview !== undefined && (!freshness || freshness.incomplete)) };
}
