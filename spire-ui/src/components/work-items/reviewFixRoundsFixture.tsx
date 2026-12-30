import { render } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import ReviewFixRounds from './ReviewFixRounds';
import type { ReviewFixView, ReviewFixesView } from './workPreparationApi';
import { queryWrapper } from '../../test/queryWrapper';

type Item = Parameters<typeof ReviewFixRounds>[0]['item'];
export const requested = { sequence: 9, type: 'REVIEW_FIX_REQUESTED', reason: 'review_fix_requested', occurredAt: '1970-01-01T00:00:00Z', generation: 1 };
export function item(events: Item['events']): Item { return { id: 'TEST-item', generation: 1, events }; }
export function round(overrides: Partial<ReviewFixView> = {}): ReviewFixView {
  return { id: 'TEST-fix-1', round: 1, pullRequest: 901, reviewedHead: 'b'.repeat(40), fixedHead: null, state: 'fixing', targetKind: 'findings', reason: null, note: null,
    targets: [{ number: 1, key: 't:TEST-thread-1', severity: 'BLOCKER', location: 'TEST-file:3', message: 'TEST unresolved blocker', threadRef: null, blocking: true },
      { number: 2, key: 'l:TEST-other-file:4', severity: 'MINOR', location: 'TEST-other-file:4', message: 'TEST lesser finding', threadRef: null, blocking: false }],
    left: [], stillOpen: null, sameModel: false, createdAt: '1970-01-01T00:00:00Z', runId: 'TEST-run-1', verification: null, ...overrides };
}
export function view(...rounds: ReviewFixView[]): ReviewFixesView { return { inProgress: false, handedOver: false, stoppable: false, rounds }; }
export function show(value: Item) {
  return render(<MemoryRouter><ReviewFixRounds item={value} /></MemoryRouter>, { wrapper: queryWrapper() });
}
