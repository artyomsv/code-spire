import { useQueryClient, type QueryClient } from '@tanstack/react-query';
import { reviewKeys, runsForReviewKey } from './api';
import { dashboardKeys } from './dashboardApi';
import { useLiveSocket, type LiveSocketState } from './hooks/useLiveSocket';
import { forgeApiUsageKeys } from './forgeApiUsageApi';
import { noticeLive } from './liveCache';
import { usageKey } from './usageApi';
import { workKeys } from './components/work-items/workQueries';
import type { ItemReviewView } from './components/work-items/workReviewApi';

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

/**
 * The dashboard and its limits. A review's charges are written as it changes, so its notice is when they move. The
 * dashboard subscribes to the review feed only: the run feed sends a factory run's cost, but the dashboard does not
 * follow it, and no feed carries a seat's new limit numbers; both show at the next review notice, Refresh or open.
 * The GitHub requests are re-read here too: a review is when most of them are sent, and they trail it by up to a
 * minute, the interval at which a service publishes its counts.
 */
function rereadDashboard(client: QueryClient) {
  noticeLive(client, { queryKey: dashboardKeys.all });
  noticeLive(client, { queryKey: usageKey });
  noticeLive(client, { queryKey: forgeApiUsageKeys.all });
}

/** Every list page, every review page and every review's run link, every work item's review, and the dashboard. Not the prompt preview's sample. */
function rereadAll(client: QueryClient) {
  noticeLive(client, { queryKey: reviewKeys.lists() });
  noticeLive(client, { queryKey: ['review'] });
  noticeLive(client, { queryKey: ['review-runs'] });
  noticeLive(client, { queryKey: workKeys.reviews() });
  rereadDashboard(client);
}

/**
 * The review a work item's Review step shows (artyomsv/code-spire#624). Its key names the item, so the answer says which
 * review it is. One that has no review yet may be about any of the named ones: its first review is a new row.
 */
function rereadItemReviews(client: QueryClient, named: ReadonlySet<string>) {
  noticeLive(client, {
    queryKey: workKeys.reviews(),
    predicate: query => {
      const shown = (query.state.data as ItemReviewView | undefined)?.review;
      return !shown || named.has(shown.id);
    },
  });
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
      rereadItemReviews(client, named);
      rereadDashboard(client);
    },
  });
}
