import { renderToStaticMarkup } from 'react-dom/server';
import type { Finding, ReviewDetail, ReviewEvent } from '../api';
import { findingsCard, generalDiscussionCard } from '../render';

/** Stored conversation events and the two places the review page draws them, for the render tests of a thread. */
export const ev = (
  type: string, det: string, threadRef: string, threadKind: ReviewEvent['threadKind'],
): ReviewEvent => ({
  ts: '2026-07-18T00:00:00Z', at: '+1s', lane: 'integration', type, det, threadRef, threadKind,
});

/** The same event, tagged with the reply it belongs to (V122). */
export const named = (e: ReviewEvent, commentId: string): ReviewEvent => ({ ...e, commentId });

/** The same event on the result lane: where a harness reply's refusal or failure is written. */
export const onResult = (e: ReviewEvent): ReviewEvent => ({ ...e, lane: 'result' });

/** The findings card of a review with one finding on thread `c1` and these events. */
export function findingThread(events: ReviewEvent[]): string {
  const finding = { sev: 'warning', loc: 'src/App.java:9', msg: 'TEST-finding', threadRef: 'c1' } as Finding;
  const r = { status: 'completed', findings: 1, findingsList: [finding], events } as unknown as ReviewDetail;
  return renderToStaticMarkup(<>{findingsCard(r)}</>);
}

/** The general discussion card of a review with no findings and these events. */
export function generalThread(events: ReviewEvent[]): string {
  return renderToStaticMarkup(<>{generalDiscussionCard({ events, findingsList: [] } as unknown as ReviewDetail)}</>);
}
