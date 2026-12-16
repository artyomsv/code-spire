import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';
import { getRuns, runKeys, type RunListEntry, type RunPageParams } from './api';
import { isLeavingForAuth } from './auth';
import { PAGE_SIZE } from './hooks/useListParams';
import { useLiveSocket } from './hooks/useLiveSocket';
import { noticeLive } from './liveCache';

export function isRunEntry(value: unknown): value is RunListEntry {
  return typeof value === 'object' && value !== null
    && typeof (value as { runId?: unknown }).runId === 'string';
}

/**
 * One page of the runs list, read from the server, which filters, orders and counts. Every frame on `/api/ws/runs`
 * re-reads the cached pages: a run that changed may move onto or off any page, and only the server knows which. The
 * server sends nothing on open, and a socket that was down missed its frames, so every open re-reads too.
 */
export function useRunsPage(params: RunPageParams) {
  const client = useQueryClient();
  const query = useQuery({
    queryKey: runKeys.list(params),
    queryFn: () => getRuns({ status: params.status, kind: params.kind, offset: params.offset, limit: PAGE_SIZE }),
    // The old rows stay on screen while the next page is read.
    placeholderData: keepPreviousData,
  });

  const feed = useLiveSocket({
    path: '/api/ws/runs',
    onOpen: () => noticeLive(client, { queryKey: runKeys.lists() }),
    onFrame: () => noticeLive(client, { queryKey: runKeys.lists() }),
  });

  // A failure while the window leaves for a login or a logout is that departure, not something to report.
  const error = query.error && !isLeavingForAuth() ? query.error.message || 'Failed to load runs' : null;
  return {
    page: query.data ?? null,
    /** The page's total once it answers for these params, not the previous page's shown in the meantime. */
    settledTotal: query.data && !query.isPlaceholderData ? query.data.total : undefined,
    loading: query.data === undefined && error === null,
    error,
    feed,
  };
}
