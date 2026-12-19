import { describe, expect, it } from 'vitest';
import type { ReviewEvent } from '../api';
import { eventsAfterOpener } from './ConversationDecline';

const event = (type: string, lane: ReviewEvent['lane']): ReviewEvent => ({
  ts: '2026-07-18T00:00:00Z', at: '+1s', lane, type, det: 'TEST-detail', threadRef: 'TEST-thread',
});

describe('eventsAfterOpener', () => {
  it('returns what follows the opener when the opener is first', () => {
    const opening = event('AuthorReplied', 'integration');
    const answer = event('FollowUpGenerated', 'result');

    expect(eventsAfterOpener([opening, answer], opening)).toEqual([answer]);
  });

  /** A refusal stored before the thread's first message must not be taken for the opener. */
  it('skips a refusal stored before the opener', () => {
    const early = event('FollowUpRefused', 'integration');
    const opening = event('AuthorReplied', 'integration');
    const reply = event('AuthorReplied', 'integration');
    const failed = event('FollowUpFailed', 'result');

    expect(eventsAfterOpener([early, opening, reply, failed], opening)).toEqual([reply, failed]);
  });

  it('returns nothing after an opener that is last', () => {
    const opening = event('AuthorReplied', 'integration');

    expect(eventsAfterOpener([opening], opening)).toEqual([]);
  });
});
