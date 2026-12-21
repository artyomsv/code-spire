import { useQueryClient, type QueryClient } from '@tanstack/react-query';
import { useLiveSocket, type LiveSocketState } from '../../hooks/useLiveSocket';
import { invalidateLive, noticeLive } from '../../liveCache';
import { workKeys } from './workQueries';

/** `{"changed":["<id>",…]}` names the items that changed; `{"changed":"*"}` says any may have. */
function changedIds(frame: unknown): readonly string[] | '*' | null {
  if (typeof frame !== 'object' || frame === null || !('changed' in frame)) return null;
  const { changed } = frame;
  if (changed === '*') return '*';
  return Array.isArray(changed) && changed.every(id => typeof id === 'string') ? changed : null;
}

/** Reads that ask the forge, not the database: no notice covers them, and re-reading them spends its rate limit. */
const FORGE_READS = new Set<unknown>(['tracker', 'evidence']);

/**
 * Counts travel with every page. A change can move rows between filters and close
 * a decision in both the global and per-item views.
 */
function refresh(client: QueryClient, ids: readonly string[] | '*', immediate: boolean) {
  const cache = client.getQueryCache();
  const queries = cache.findAll({
    queryKey: workKeys.all,
    predicate: ({ queryKey: [, kind, id] }) => !FORGE_READS.has(kind)
      && (ids === '*' || kind === workKeys.lists()[1] || kind === workKeys.allApprovals()[1]
        || typeof id === 'string' && ids.includes(id)),
  });
  for (const query of queries) {
    const key = query.queryKey;
    // An inactive page could otherwise flash its old actions on the next visit.
    if (!query.getObserversCount()) cache.remove(query);
    // Supersede outstanding reads on command success and reconnect. Also discard
    // initial snapshots that could present an already closed gate for the first time.
    else if (immediate || query.state.data === undefined) void invalidateLive(client, key);
    else noticeLive(client, { queryKey: key, exact: true });
  }
}

/** A committed command refreshes its reads even if this screen has paused its socket. */
export function refreshWorkItem(client: QueryClient, id: string) {
  refresh(client, [id], true);
}

export function useWorkItemChanges({ enabled = true }: { enabled?: boolean } = {}): LiveSocketState {
  const client = useQueryClient();
  return useLiveSocket({
    path: '/api/ws/work-items',
    enabled,
    onOpen: () => refresh(client, '*', true),
    onFrame: frame => {
      const changed = changedIds(frame);
      if (changed !== null) refresh(client, changed, false);
    },
  });
}
