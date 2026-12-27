import { QueryClientProvider, useQuery, type QueryKey } from '@tanstack/react-query';
import { act, render, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { reviewDetailKey, reviewKeys, runsForReviewKey } from './api';
import { dashboardKeys } from './dashboardApi';
import { createQueryClient } from './queryClient';
import { forgeApiUsageKeys } from './forgeApiUsageApi';
import { usageKey } from './usageApi';
import { FakeSocket } from './test/fakeSocket';
import { useReviewChanges } from './useReviewChanges';
import { workKeys } from './components/work-items/workQueries';

beforeEach(() => {
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
});

const PARAMS = { offset: 0, limit: 50, filter: 'all', q: '', includeArchived: false, openOnly: true, repo: '' } as const;

/** Every review read a screen may show, each counting how often it was read. */
const KEYS = {
  listFirst: reviewKeys.list(PARAMS),
  listSecond: reviewKeys.list({ ...PARAMS, offset: 50, filter: 'failed' }),
  sample: reviewKeys.sample(),
  review7: reviewDetailKey('TEST-WS', 'app', '7'),
  review8: reviewDetailKey('TEST-WS', 'app', '8'),
  runs7: runsForReviewKey('review::TEST-WS/app#7'),
  runs8: runsForReviewKey('review::TEST-WS/app#8'),
  itemReview7: workKeys.review('TEST-item-7'),
  itemReview8: workKeys.review('TEST-item-8'),
  itemUnreviewed: workKeys.review('TEST-item-new'),
  item7: workKeys.item('TEST-item-7'),
  dashboard: dashboardKeys.read('7d', null),
  usage: usageKey,
  forgeRequests: forgeApiUsageKeys.read('7d'),
} satisfies Record<string, QueryKey>;
type Name = keyof typeof KEYS;

/** What a work item's review read answers: the feed finds the reads to repeat by the review they show. */
const ANSWERS: Partial<Record<Name, unknown>> = {
  itemReview7: { review: { id: 'review::TEST-WS/app#7' } },
  itemReview8: { review: { id: 'review::TEST-WS/app#8' } },
  itemUnreviewed: { review: null },
};

function Read({ name, reads }: { name: Name; reads: Record<string, number> }) {
  useQuery({ queryKey: KEYS[name], queryFn: async () => { reads[name] = (reads[name] ?? 0) + 1; return ANSWERS[name] ?? name; } });
  return null;
}

function Feed() {
  useReviewChanges();
  return null;
}

async function showAll() {
  const reads: Record<string, number> = {};
  render(<QueryClientProvider client={createQueryClient()}>
    {(Object.keys(KEYS) as Name[]).map(name => <Read key={name} name={name} reads={reads} />)}
    <Feed />
  </QueryClientProvider>);
  await waitFor(() => expect(Object.keys(reads)).toHaveLength(Object.keys(KEYS).length));
  return reads;
}

/** The reads that happened since `before`, by name. */
function since(before: Record<string, number>, after: Record<string, number>) {
  return Object.fromEntries(Object.keys(KEYS).map(name => [name, (after[name] ?? 0) - (before[name] ?? 0)]));
}

it('opens /api/ws/reviews', async () => {
  await showAll();
  expect(FakeSocket.latest.url).toMatch(/\/api\/ws\/reviews$/);
});

it('re-reads every list page and the named review page and run link, not the sample', async () => {
  const reads = await showAll();
  const before = { ...reads };
  FakeSocket.push({ changed: ['review::TEST-WS/app#7'] });
  await waitFor(() => expect(since(before, reads).runs7).toBe(1));
  await act(async () => {});
  expect(since(before, reads)).toEqual({ listFirst: 1, listSecond: 1, sample: 0, review7: 1, review8: 0, runs7: 1, runs8: 0, itemReview7: 1, itemReview8: 0, itemUnreviewed: 1, item7: 0, dashboard: 1, usage: 1, forgeRequests: 1 });
});

// The server sends nothing on open, and a socket that was down missed its notices.
it('re-reads every list, review page and run link on every open, not the sample', async () => {
  const reads = await showAll();
  const before = { ...reads };
  FakeSocket.open();
  await waitFor(() => expect(since(before, reads).runs8).toBe(1));
  await act(async () => {});
  expect(since(before, reads)).toEqual({ listFirst: 1, listSecond: 1, sample: 0, review7: 1, review8: 1, runs7: 1, runs8: 1, itemReview7: 1, itemReview8: 1, itemUnreviewed: 1, item7: 0, dashboard: 1, usage: 1, forgeRequests: 1 });
});

it('ignores a frame that is not a change notice', async () => {
  const reads = await showAll();
  const before = { ...reads };
  FakeSocket.push({ changed: 5 });
  FakeSocket.push([]);
  FakeSocket.push({ changed: [7] });
  await act(async () => {});
  expect(Object.values(since(before, reads)).every(count => count === 0)).toBe(true);
});
