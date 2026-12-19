import { describe, expect, it } from 'vitest';
import { ev, findingThread, generalThread, named, onResult } from './test/conversationThreads';

/**
 * A reply the bot was refused or failed to answer (`FollowUpRefused`, `FollowUpFailed`) ends like a decline: no
 * "responding…" mark, the reason in the note, and no extra reply in the count. Rows stored before 2026-12-19 carry no
 * comment id, while their replies do. A refusal on the integration lane (a cap, a harness that would not prepare) is
 * written for a delivery that stored no reply, so it ends none and only says why.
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

  /** Rows from before V122: neither the reply nor its ending has an id. */
  it.each(['FollowUpRefused', 'FollowUpFailed'])('ends a reply without an id at a %s stored without one', (type) => {
    const html = findingThread([
      ev('AuthorReplied', '@a: why?', 'c1', 'finding'),
      onResult(ev(type, 'pull request closed', 'c1', 'finding')),
    ]);

    expect(html).not.toContain('responding…');
    expect(html).toContain('Not answered: pull request closed');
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

  /** A second delivery of the comment was refused by the cap while the first is being answered. */
  it('keeps a reply pending at an integration refusal that names it', () => {
    const html = findingThread([
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
      named(ev('FollowUpRefused', 'TEST-cap reached', 'c1', 'finding'), 'TEST-A'),
    ]);

    expect(html).toContain('responding…');
    expect(html).not.toContain('Not answered');
  });

  /** The cap refused the comment, then it was delivered again and sent on: that answer is coming. */
  it('is pending when a reply is stored after an integration refusal that names it', () => {
    const html = findingThread([
      named(ev('FollowUpRefused', 'TEST-cap reached', 'c1', 'finding'), 'TEST-A'),
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
    ]);

    expect(html).toContain('responding…');
    expect(html).not.toContain('Not answered');
  });

  /**
   * The comment is delivered again after its run failed: the server starts no second run and writes no second ending,
   * so the reply must not wait again.
   */
  it('is not pending when a reply is stored again after its failure on the result lane', () => {
    const html = findingThread([
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
      named(onResult(ev('FollowUpFailed', 'Harness reply run failed: TEST-cause', 'c1', 'finding')), 'TEST-A'),
      named(ev('AuthorReplied', '@a: why?', 'c1', 'finding'), 'TEST-A'),
    ]);

    expect(html).not.toContain('responding…');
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
