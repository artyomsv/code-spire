import type { WorkItemDetail } from '../../api';

/** "12 of 15 repairs used"; null from an older server, which counts none. */
export function repairsUsed({ progress, maxRepairs }: Pick<WorkItemDetail, 'progress' | 'maxRepairs'>): string | null {
  return progress?.repairs == null || maxRepairs == null ? null : `${progress.repairs} of ${maxRepairs} repairs used`;
}
