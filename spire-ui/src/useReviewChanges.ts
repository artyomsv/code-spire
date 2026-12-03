import { useQueryClient, type QueryClient } from '@tanstack/react-query';
import { reviewKeys, runsForReviewKey } from './api';
import { useLiveSocket, type LiveSocketState } from './hooks/useLiveSocket';
import { noticeLive } from './liveCache';

/** `{"changed":["<reviewId>",…]}` names the reviews that changed. */
function changedIds(frame: unknown): readonly string[] | null {
  if (typeof frame !== 'object' || frame === null || !('changed' in frame)) return null;
  const { changed } = frame;
  return Array.isArray(changed) && changed.every(id => typeof id === 'string') ? changed : null;
}

/**
 * The server's review id for a review page's address (`ReviewIds.reviewId`). Built from the key forward and never
 * parsed back: a GitLab workspace can hold `/`, so an id does not split into its parts.
 */
function reviewIdOf(workspace: unknown, slug: unknown, pr: unknown): string {
  return `review::${String(workspace)}/${String(slug)}#${String(pr)}`;
}

/** Every list page, every review page and every review's run link. Not the prompt preview's sample. */
function rereadAll(client: QueryClient) {
  noticeLive(client, { queryKey: reviewKeys.lists() });
  noticeLive(client, { queryKey: ['review'] });
  noticeLive(client, { queryKey: ['review-runs'] });
}

/**
 * Follows `/api/ws/reviews`: a notice re-reads every list page, since a change can move a review between chips and
 * pages, and the review page and the run link of each review it names. The server sends nothing on open and a
 * socket that was down missed its notices, so every open re-reads everything. Mounted once, in `App`.
 */
export function useReviewChanges(): LiveSocketState {
  const client = useQueryClient();
  return useLiveSocket({
    path: '/api/ws/reviews',
    onOpen: () => rereadAll(client),
    onFrame: (frame) => {
      const changed = changedIds(frame);
      if (changed === null) return;
      noticeLive(client, { queryKey: reviewKeys.lists() });
      const named = new Set(changed);
      noticeLive(client, {
        queryKey: ['review'],
        predicate: query => named.has(reviewIdOf(query.queryKey[1], query.queryKey[2], query.queryKey[3])),
      });
      for (const id of changed) noticeLive(client, { queryKey: runsForReviewKey(id) });
    },
  });
}
