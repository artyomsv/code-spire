import { useQuery } from '@tanstack/react-query';
import type { WorkItemDetail } from '../../api';
import { workDraft, type WorkDraftView } from './workDraftApi';
import { draftVersion, reusedDraft, workKeys } from './workQueries';

export type DraftItem = Pick<WorkItemDetail, 'id' | 'generation' | 'workflowStatus' | 'events' | 'preparation' | 'queue'>;

export interface Draft {
  view: WorkDraftView | null;
  error: Error | null;
}

/**
 * The specification and the plan the factory wrote for a generated item (M4 slice 3, §6.10). Read only once this
 * generation wrote one or took over an approved one (readmit), so an item that never had a draft asks the server nothing.
 *
 * Keyed on the generation's newest write (review of PR 287, M-2): keyed on whether any was written, a revised
 * specification kept the first text on screen and a plan written after the specification never appeared. A read is
 * shown only under the write it was made for, so a stale one never stands in, and every step shares one read. The
 * item's change notice reads it again, since the ticket comment's state changes on its own.
 */
export function useDraft(item: DraftItem): Draft {
  const version = draftVersion(item);
  const { data, error } = useQuery({ queryKey: workKeys.draft(item.id, version ?? ''), queryFn: () => workDraft(item.id), enabled: version !== null });
  if (version === null) return { view: null, error: null };
  if (!data) return { view: null, error };
  // A reused draft has no write of this generation to vouch for it, so its texts must be the registered ones.
  const reused = reusedDraft(item);
  const isOther = reused && (data.specification?.sha256 !== reused.specification.sha256 || data.plan?.sha256 !== reused.plan.sha256);
  return { view: isOther ? null : data, error: null };
}
