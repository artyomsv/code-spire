import type { ReviewPage, ReviewSummary } from '../api';

/** A reviews-list answer holding `items`: counts and tiles default to zero, so a test names only what it checks. */
export function reviewPage(items: ReviewSummary[], over: Partial<ReviewPage> = {}): ReviewPage {
  return {
    items,
    total: items.length,
    offset: 0,
    limit: 50,
    counts: { all: items.length, reviewing: 0, completed: 0, failed: 0, closed: 0 },
    tiles: { inFlight: 0, completedToday: 0, needsAttention: 0 },
    ...over,
  };
}
