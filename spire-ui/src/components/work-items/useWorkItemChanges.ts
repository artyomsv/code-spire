import { useQueryClient, type QueryClient, type QueryFunctionContext } from '@tanstack/react-query';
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

// Keep the first snapshot out of the cache if a notice arrived while it was being read.
// During the one follow-up, subsequent notices use the ordinary coalescing path.
const initial = new WeakMap<object, { changed: boolean }>();

export function workRead<T>(read: () => Promise<T>) {
  return async ({ client, queryKey }: QueryFunctionContext): Promise<T> => {
    const query = client.getQueryCache().find({ queryKey, exact: true });
    if (!query || query.state.data !== undefined) return read();
    const pending = { changed: false };
    initial.set(query, pending);
    try {
      const result = await read();
      if (!pending.changed) return result;
    } catch (error) {
      if (!pending.changed) throw error;
    } finally {
      if (initial.get(query) === pending) initial.delete(query);
    }
    return read();
  };
}

/** Reads that ask the forge, not the database: no notice covers them, and re-reading them spends its rate limit. */
const FORGE_READS = new Set<unknown>(['tracker', 'evidence']);

/**
<<<<<<< HEAD
 * Counts travel with every page. A change can move rows between filters and close
 * a decision in both the global and per-item views.
=======
 * Follows `/api/ws/work-items` (docs/superpowers/specs/2026-10-28-live-data-design.md §3.3, §4.3): a notice re-reads
 * the named items, their drafts, their plan steps and the review of their pull request, every list page, since a change can move an item between
 * filters, the build slots, since a change can start or end work, and the open and past decisions, since a gate is part
 * of its item. The server sends nothing on open and a socket that was down missed its notices, so every open re-reads
 * everything.
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
 */
function refresh(client: QueryClient, ids: readonly string[] | '*', mode: 'replace' | 'notice') {
  const cache = client.getQueryCache();
  const queries = cache.findAll({
    queryKey: workKeys.all,
    predicate: ({ queryKey: [, kind, id] }) => !FORGE_READS.has(kind)
      && (ids === '*' || kind === workKeys.lists()[1] || kind === workKeys.allApprovals()[1]
        || typeof id === 'string' && ids.includes(id)),
  });
  for (const query of queries) {
    const key = query.queryKey;
    const pending = initial.get(query);
    // An inactive page could otherwise flash its old actions on the next visit.
    if (!query.getObserversCount()) cache.remove(query);
    else if (mode === 'replace') {
      initial.delete(query);
      void invalidateLive(client, key);
    } else if (pending) pending.changed = true;
    else noticeLive(client, { queryKey: key, exact: true });
  }
}

/** A committed command refreshes its reads even if this screen has paused its socket. */
export function refreshWorkItem(client: QueryClient, id: string) {
  refresh(client, [id], 'replace');
}

export function useWorkItemChanges({ enabled = true }: { enabled?: boolean } = {}): LiveSocketState {
  const client = useQueryClient();
  return useLiveSocket({
    path: '/api/ws/work-items',
    enabled,
    onOpen: () => refresh(client, '*', 'replace'),
    onFrame: frame => {
      const changed = changedIds(frame);
<<<<<<< HEAD
      if (changed !== null) refresh(client, changed, 'notice');
=======
      if (changed === '*') return rereadAll(client);
      if (changed === null) return;
      noticeLive(client, { queryKey: workKeys.lists() });
      noticeLive(client, { queryKey: workKeys.queue() });
      noticeLive(client, { queryKey: workKeys.allApprovals() });
      for (const id of changed) {
        noticeLive(client, { queryKey: workKeys.item(id) });
        noticeLive(client, { queryKey: workKeys.drafts(id) });
        noticeLive(client, { queryKey: workKeys.steps(id) });
        noticeLive(client, { queryKey: workKeys.reviewFixes(id) });
        noticeLive(client, { queryKey: workKeys.review(id) });
      }
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    },
  });
}
