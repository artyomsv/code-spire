import { render, screen } from '@testing-library/react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { findingsCard, generalDiscussionCard } from './render';
import type { Finding, ReviewDetail, ReviewEvent } from './api';

/**
 * A reply the bot chose not to answer (`FollowUpDeclined`, PR #457) ends the conversation's pending state: no
 * "responding…" mark, and a quiet "Not answered: <why>" note instead. It is not a message, so the reply count does not
 * include it. A later reply makes the thread pending again.
 */
const ev = (type: string, det: string, threadRef: string, threadKind: ReviewEvent['threadKind']): ReviewEvent => ({
  ts: '2026-07-18T00:00:00Z', at: '+1s', lane: 'integration', type, det, threadRef, threadKind,
});

/** The same event, tagged with the reply it belongs to (V122). */
const named = (e: ReviewEvent, commentId: string): ReviewEvent => ({ ...e, commentId });

/** The same event on the result lane: where a harness reply's refusal or failure is written. */
const onResult = (e: ReviewEvent): ReviewEvent => ({ ...e, lane: 'result' });

const DECLINED = 'reply not answered: another person is in the thread and the reply did not mention the bot';
const NOTE = 'Not answered: another person is in the thread and the reply did not mention the bot';

function findingThread(events: ReviewEvent[]): string {
  const finding = { sev: 'warning', loc: 'src/App.java:9', msg: 'TEST-finding', threadRef: 'c1' } as Finding;
  const r = { status: 'completed', findings: 1, findingsList: [finding], events } as unknown as ReviewDetail;
  return renderToStaticMarkup(<>{findingsCard(r)}</>);
}

function generalThread(events: ReviewEvent[]): string {
  return renderToStaticMarkup(<>{generalDiscussionCard({ events, findingsList: [] } as unknown as ReviewDetail)}</>);
}

describe("a finding's conversation", () => {
  it('ends the pending reply at a decline and says why', () => {
    const html = findingThread([
      ev('AuthorReplied', '@a: why?', 'c1', 'finding'),
      ev('FollowUpDeclined', DECLINED, 'c1', 'finding'),
    ]);

    expect(html).not.toContain('responding…');
    expect(html).toContain(NOTE);
    expect(html).toContain('1 reply');
  });

  it('is pending again after a later reply, and the note goes', () => {
    const html = findingThread([
      ev('AuthorReplied', '@a: why?', 'c1', 'finding'),
      ev('FollowUpDeclined', DECLINED, 'c1', 'finding'),
      ev('AuthorReplied', '@a: @bot why?', 'c1', 'finding'),
    ]);

    expect(html).toContain('responding…');
    expect(html).not.toContain('Not answered');
    expect(html).toContain('2 replies');
  });

  /** The first reply's decline lands after a second reply was asked: the second is still being answered. */
  it('stays pending when a decline of an earlier reply lands after a later one', () => {
    const html = findingThread([
      ev('AuthorReplied', '@a: why?', 'c1', 'finding'),
      ev('AuthorReplied', '@b: @bot why?', 'c1', 'finding'),
      ev('FollowUpDeclined', DECLINED, 'c1', 'finding'),
    ]);

    expect(html).toContain('responding…');
    expect(html).not.toContain('Not answered');
  });

  /** code-quality/M-1: ask A, ask B, B answered, ask C, then A's late decline. C is still being answered. */
  it('stays pending when an older reply is declined after another answer and a newer ask', () => {
    const html = findingThread([
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
      named(ev('AuthorReplied', '@b: @bot why?', 'c1', 'finding'), 'TEST-B'),
      named(ev('FollowUpGenerated', 'Because.', 'c1', 'finding'), 'TEST-B'),
      named(ev('AuthorReplied', '@c: @bot and this?', 'c1', 'finding'), 'TEST-C'),
      named(ev('FollowUpDeclined', DECLINED, 'c1', 'finding'), 'TEST-A'),
    ]);

    expect(html).toContain('responding…');
    expect(html).not.toContain('Not answered');
  });

  /** code-quality/M-6: a reply stored before V122, redelivered with its id after it, then answered. */
  it('is not pending once a redelivered legacy reply is answered', () => {
    const html = findingThread([
      ev('AuthorReplied', '@a: why?', 'c1', 'finding'),
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
      named(ev('FollowUpGenerated', 'Because.', 'c1', 'finding'), 'TEST-A'),
    ]);

    expect(html).not.toContain('responding…');
  });
});

/**
 * A reply the bot was refused or failed to answer (`FollowUpRefused`, `FollowUpFailed`) ends like a decline: no
 * "responding…" mark, the reason in the note, and no extra reply in the count. Rows stored before 2026-12-19 carry no
 * comment id, while their replies do.
 */
describe('a reply that was refused or failed', () => {
  it.each([
    ['FollowUpRefused', 'pull request closed', 'Not answered: pull request closed'],
    ['FollowUpRefused', 'harness reply refused: TEST-harness: TEST-reason', 'Not answered: TEST-harness: TEST-reason'],
    ['FollowUpFailed', 'Harness reply run failed: TEST-cause', 'Not answered: Harness reply run failed: TEST-cause'],
  ])('ends the pending reply at a %s with its id and says why (%s)', (type, det, note) => {
    const html = findingThread([
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
      named(onResult(ev(type, det, 'c1', 'finding')), 'TEST-A'),
    ]);

    expect(html).not.toContain('responding…');
    expect(html).toContain(note);
    expect(html).toContain('1 reply');
  });

  /** The stored rows of a pull request closed before its replies arrived: the reply has an id, the refusal none. */
  it.each(['FollowUpRefused', 'FollowUpFailed'])('ends a reply with an id at a %s stored without one', (type) => {
    const html = findingThread([
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
      onResult(ev(type, 'pull request closed', 'c1', 'finding')),
    ]);

    expect(html).not.toContain('responding…');
    expect(html).toContain('Not answered: pull request closed');
    expect(html).toContain('1 reply');
  });

  it('ends only the oldest waiting reply at a refusal stored without an id', () => {
    const html = findingThread([
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
      named(ev('AuthorReplied', '@b: and this?', 'c1', 'finding'), 'TEST-B'),
      onResult(ev('FollowUpRefused', 'pull request closed', 'c1', 'finding')),
    ]);

    expect(html).toContain('responding…');
    expect(html).not.toContain('Not answered');
    expect(html).toContain('2 replies');
  });

  it('ends each waiting reply at its own refusal stored without an id', () => {
    const html = findingThread([
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
      named(ev('AuthorReplied', '@b: and this?', 'c1', 'finding'), 'TEST-B'),
      onResult(ev('FollowUpRefused', 'pull request closed', 'c1', 'finding')),
      onResult(ev('FollowUpRefused', 'pull request closed', 'c1', 'finding')),
    ]);

    expect(html).not.toContain('responding…');
    expect(html).toContain('Not answered: pull request closed');
    expect(html).toContain('2 replies');
  });

  /** A refusal that names reply A must not end reply B, which is still being answered. */
  it('ends only its own reply at a refusal with an id', () => {
    const html = findingThread([
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
      named(ev('AuthorReplied', '@b: and this?', 'c1', 'finding'), 'TEST-B'),
      named(onResult(ev('FollowUpRefused', 'pull request closed', 'c1', 'finding')), 'TEST-B'),
    ]);

    expect(html).toContain('responding…');
    expect(html).not.toContain('Not answered');
  });

  /**
   * A refusal on the integration lane (a cap, a harness that would not prepare) is written for a reply that is not
   * stored. Without an id it must not end another reply that is still being answered.
   */
  it('keeps another reply pending at an integration refusal stored without an id', () => {
    const html = findingThread([
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
      ev('FollowUpRefused', 'TEST-cap reached', 'c1', 'finding'),
    ]);

    expect(html).toContain('responding…');
    expect(html).not.toContain('Not answered');
    expect(html).toContain('1 reply');
  });

  it('keeps another reply pending at an integration refusal that names a reply not stored', () => {
    const html = findingThread([
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
      named(ev('FollowUpRefused', 'TEST-cap reached', 'c1', 'finding'), 'TEST-B'),
    ]);

    expect(html).toContain('responding…');
    expect(html).not.toContain('Not answered');
  });

  it('says why at an integration refusal when no reply waits', () => {
    const html = findingThread([
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
      named(ev('FollowUpGenerated', 'Because.', 'c1', 'finding'), 'TEST-A'),
      named(ev('FollowUpRefused', 'TEST-cap reached', 'c1', 'finding'), 'TEST-B'),
    ]);

    expect(html).not.toContain('responding…');
    expect(html).toContain('Not answered: TEST-cap reached');
    expect(html).toContain('2 replies');
  });

  it('is pending again after a newer reply, and the note goes', () => {
    const html = findingThread([
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
      onResult(ev('FollowUpFailed', 'Harness reply run failed: TEST-cause', 'c1', 'finding')),
      named(ev('AuthorReplied', '@a: again?', 'c1', 'finding'), 'TEST-B'),
    ]);

    expect(html).toContain('responding…');
    expect(html).not.toContain('Not answered');
    expect(html).toContain('2 replies');
  });

  it('shows the answer and no note when a failed reply is answered later', () => {
    const html = findingThread([
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
      named(onResult(ev('FollowUpFailed', 'Harness reply run failed: TEST-cause', 'c1', 'finding')), 'TEST-A'),
      named(ev('FollowUpGenerated', 'Because.', 'c1', 'finding'), 'TEST-A'),
    ]);

    expect(html).not.toContain('responding…');
    expect(html).not.toContain('Not answered');
    expect(html).toContain('2 replies');
  });

  it('opens no finding conversation for a refusal alone', () => {
    const html = findingThread([ev('FollowUpRefused', 'TEST-cap reached', 'c1', 'finding')]);

    expect(html).not.toContain('finding-convo');
    expect(html).not.toContain('Not answered');
  });

  it('opens no general discussion thread for a refusal alone', () => {
    expect(generalThread([ev('FollowUpRefused', 'TEST-cap reached', 'm1', 'mention')])).toBe('');
  });

  it('does not count a refusal or a failure in general discussion', () => {
    const html = generalThread([
      named(ev('AuthorReplied', '@a: overall?', 'm1', 'mention'), 'TEST-O'),
      named(ev('FollowUpGenerated', 'It is fine.', 'm1', 'mention'), 'TEST-O'),
      named(ev('AuthorReplied', '@b: and this?', 'm1', 'mention'), 'TEST-B'),
      onResult(ev('FollowUpRefused', 'pull request closed', 'm1', 'mention')),
    ]);

    expect(html).not.toContain('responding…');
    expect(html).toContain('Not answered: pull request closed');
    expect(html).toContain('2 replies');
    expect(html).toContain('<span class="badge">3</span>');
  });

  /** A refusal stored before the thread's first message must not be taken for the opener. */
  it('keeps the opener when a refusal was stored before it', () => {
    const html = generalThread([
      ev('FollowUpRefused', 'TEST-cap reached', 'm1', 'mention'),
      named(ev('AuthorReplied', '@a: overall?', 'm1', 'mention'), 'TEST-A'),
      named(ev('AuthorReplied', '@b: and this?', 'm1', 'mention'), 'TEST-B'),
      named(onResult(ev('FollowUpRefused', 'pull request closed', 'm1', 'mention')), 'TEST-B'),
    ]);

    expect(html).toContain('overall?');
    expect(html).toContain('1 reply');
    expect(html).toContain('Not answered: pull request closed');
  });
});

describe('a general discussion thread', () => {
  /** code-quality/M-6: the legacy reply after the opener, redelivered with its id, then declined. */
  it('is not pending once a redelivered legacy reply is declined', () => {
    const html = generalThread([
      named(ev('AuthorReplied', '@a: overall?', 'm1', 'mention'), 'TEST-O'),
      named(ev('FollowUpGenerated', 'It is fine.', 'm1', 'mention'), 'TEST-O'),
      ev('AuthorReplied', '@b: and this?', 'm1', 'mention'),
      named(ev('AuthorReplied', '@b: and this?', 'm1', 'mention'), 'TEST-B'),
      named(ev('FollowUpDeclined', DECLINED, 'm1', 'mention'), 'TEST-B'),
    ]);

    expect(html).not.toContain('responding…');
    expect(html).toContain(NOTE);
  });

  it('ends the pending reply at a decline and says why', () => {
    const html = generalThread([
      ev('AuthorReplied', '@a: overall?', 'm1', 'mention'),
      ev('FollowUpGenerated', 'It is fine.', 'm1', 'mention'),
      ev('AuthorReplied', '@b: and this?', 'm1', 'mention'),
      ev('FollowUpDeclined', DECLINED, 'm1', 'mention'),
    ]);

    expect(html).not.toContain('responding…');
    expect(html).toContain(NOTE);
    expect(html).toContain('2 replies');
  });

  it('says why when the declined reply is the opener itself', () => {
    const html = generalThread([
      ev('AuthorReplied', '@a: overall?', 'm1', 'mention'),
      ev('FollowUpDeclined', DECLINED, 'm1', 'mention'),
    ]);

    expect(html).toContain('overall?');
    expect(html).toContain(NOTE);
    expect(html).not.toContain('finding-convo');
  });

  it('is pending again after a later reply', () => {
    const html = generalThread([
      ev('AuthorReplied', '@a: overall?', 'm1', 'mention'),
      ev('FollowUpDeclined', DECLINED, 'm1', 'mention'),
      ev('AuthorReplied', '@a: @bot overall?', 'm1', 'mention'),
    ]);

    expect(html).toContain('responding…');
    expect(html).not.toContain('Not answered');
  });
});

/**
 * The conversation panel starts closed, and static markup emits a closed panel's content as if it were shown. So the
 * note's visibility is asserted on a real DOM: it must be readable without opening the panel (PR #457).
 */
describe('the decline note while the conversation panel is closed', () => {
  it('is visible under a finding', () => {
    const finding = { sev: 'warning', loc: 'src/App.java:9', msg: 'TEST-finding', threadRef: 'c1' } as Finding;
    const events = [ev('AuthorReplied', '@a: why?', 'c1', 'finding'), ev('FollowUpDeclined', DECLINED, 'c1', 'finding')];
    render(<>{findingsCard({ status: 'completed', findings: 1, findingsList: [finding], events } as unknown as ReviewDetail)}</>);

    expect(screen.getByText('1 reply').closest('details')).not.toHaveAttribute('open');
    expect(screen.getByText(NOTE)).toBeVisible();
  });

  it('is visible under a general discussion thread with replies', () => {
    const events = [
      ev('AuthorReplied', '@a: overall?', 'm1', 'mention'),
      ev('FollowUpGenerated', 'It is fine.', 'm1', 'mention'),
      ev('AuthorReplied', '@b: and this?', 'm1', 'mention'),
      ev('FollowUpDeclined', DECLINED, 'm1', 'mention'),
    ];
    render(<>{generalDiscussionCard({ events, findingsList: [] } as unknown as ReviewDetail)}</>);

    expect(screen.getByText('2 replies').closest('details')).not.toHaveAttribute('open');
    expect(screen.getByText(NOTE)).toBeVisible();
  });
});
