import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  addedLines, assignRounds, isMajorOrAbove, isRound, listedItems, measure, measurePr, median, modeOf, outcomes, parseRef,
  reviewFacts, severities,
} from './lib.mjs';

// Bodies built from the production literals each pattern mirrors (the class is named beside each piece).
const HEAD = '### Code Spire review (`2d2b2ce6a5dd0b90e30ac3873b51eb94c0394f8e`) <!-- code-spire-run:6636fee9 -->\n\n';

// The round-limit Comment posted on artyomsv/spire-test#119 round 8 (2026-12-12), cut to two listed findings.
const LIMIT_HOLD = HEAD
  + '**Verdict:** approve\n\n'
  + '**Round 8, round limit.** Only a new Blocker is opened on this pull request from this round; any other new finding '
  + 'is listed for a person to decide. Reviewed the changes since `d6e12d3`.\n\n'
  + 'The new `Coupons` fixture has one real correctness bug.\n\n'
  + '> **Note:** 3 new findings were not posted: this pull request reached the round limit (round 8). Only a Blocker is '
  + 'opened from this round; a person decides whether they matter. They are listed here:\n'
  + '> - `src/main/java/com/rounds/Coupons.java:28` (Major): `add` stores codes trimmed, but `has` compares the raw List&lt;String>\n'
  + '> - `src/main/java/com/rounds/Coupons.java:23` (Minor): `percent` is not validated.\n';

// NewFindingScope.keepOnly, the late variant, with its list cut by DroppedFindingsNote ("and N more").
const OFF_DELTA = HEAD
  + '**Round 4.** Reviewed the changes since `abc1234`. From round 3 only findings at Major and above block this pull '
  + 'request; 2 open findings below Major do not.\n\n'
  + 'Summary.\n\n'
  + '> **Note:** 12 new findings were not posted: they are off the lines changed since `abc1234`. From round 3 a new '
  + 'finding off the changed lines is posted only when it is a Blocker. They do not block, and they are listed here so '
  + 'they can be fixed in this round:\n'
  + '> - `a.ts:1` (Minor): one\n'
  + '> - `a.ts:2` (Unknown): two\n'
  + '> - and 10 more\n';

// DeclinedSection.lines and .matched, DroppedFindingsNote.codeSpan with a backtick in the path.
const DECLINED = HEAD
  + '**Round 6.** From round 3 only findings at Major and above block this pull request.\n\n'
  + '> **Note:** 1 finding matched a declined finding and was not posted:\n'
  + '> - `` `odd`.java:7 `` (Major): same thing again\n\n'
  + 'Summary.\n\n---\n**Reconciliation:** 2 closed · 1 still open.\n\n'
  + '**Declined (4):** `src/A.java:10` (Major), withdrawn after a reply by `alice`; `src/B.java:3` (Minor), thread '
  + 'resolved by a person; `src/C.java:5` (Minor), declined in the thread by `bob`; `src/D.java:9` (Minor), declined, and 2 more.';

test('a Code Spire review is a round in every state; anything else is not', () => {
  assert.equal(isRound({ state: 'COMMENTED', body: LIMIT_HOLD }), true);
  assert.equal(isRound({ state: 'DISMISSED', body: HEAD + 'Summary.' }), true);
  assert.equal(isRound({ state: 'COMMENTED', body: 'Thanks!' }), false);
  assert.equal(isRound({ state: 'APPROVED', body: '' }), false);
});

test('a body from before the slices gives nulls, never zeros', () => {
  const f = reviewFacts(HEAD + 'Summary.\n\n**Findings:** 2\n');
  for (const key of ['round', 'atLimit', 'levelFrom', 'openBelowMajor', 'deltaFrom', 'verdict', 'notPostedOffDelta',
    'notPostedAtLimit', 'matchedDeclined', 'notCompared', 'declined', 'holdMarker']) {
    assert.equal(f[key], null, key);
  }
  assert.equal(f.findings, 2);
  assert.equal(modeOf(f), 'full');
});

test('the round limit line, its note and its list', () => {
  const f = reviewFacts(LIMIT_HOLD);
  assert.equal(f.round, 8);
  assert.equal(f.atLimit, true);
  assert.equal(f.deltaFrom, 'd6e12d3');
  assert.equal(f.verdict, 'approve');
  assert.equal(f.notPostedAtLimit, 3);
  assert.equal(f.notPostedOffDelta, null);
  assert.equal(modeOf(f), 'limit');
  const { items, notes } = listedItems(LIMIT_HOLD);
  assert.deepEqual(items.map((i) => [i.path, i.line, i.severity, i.source]), [
    ['src/main/java/com/rounds/Coupons.java', 28, 'MAJOR', 'atLimit'],
    ['src/main/java/com/rounds/Coupons.java', 23, 'MINOR', 'atLimit'],
  ]);
  assert.match(items[0].message, /List<String>$/);
  assert.deepEqual(notes.atLimit, { said: 3, listed: 2, unlisted: 1 });
});

test('the off-delta note, the raised level and a list cut short', () => {
  const f = reviewFacts(OFF_DELTA);
  assert.equal(f.round, 4);
  assert.equal(f.atLimit, false);
  assert.equal(f.levelFrom, 3);
  assert.equal(f.openBelowMajor, 2);
  assert.equal(f.notPostedOffDelta, 12);
  assert.equal(f.notPostedAtLimit, null);
  assert.equal(modeOf(f), 'raised');
  const { items, notes } = listedItems(OFF_DELTA);
  assert.deepEqual(items.map((i) => i.severity), ['MINOR', 'UNKNOWN']);
  assert.deepEqual(notes.offDelta, { said: 12, listed: 2, more: 10, unlisted: 10 });
});

test('the early off-delta variant names "below Major"', () => {
  const f = reviewFacts(HEAD + '> **Note:** 1 new finding below Major was not posted: it is off the changed lines.');
  assert.equal(f.notPostedOffDelta, 1);
});

test('the declined list, every way of declining, and the matched note', () => {
  const f = reviewFacts(DECLINED);
  assert.equal(f.levelFrom, 3);
  assert.equal(f.openBelowMajor, 0);
  assert.equal(f.matchedDeclined, 1);
  assert.equal(f.reconciledClosed, 2);
  assert.equal(f.reconciledOpen, 1);
  assert.equal(f.declined.total, 4);
  assert.deepEqual(f.declined.entries.map((e) => [e.path, e.line, e.severity, e.how]), [
    ['src/A.java', 10, 'MAJOR', 'reply'],
    ['src/B.java', 3, 'MINOR', 'resolved'],
    ['src/C.java', 5, 'MINOR', 'reconcile'],
    ['src/D.java', 9, 'MINOR', 'declined'],
  ]);
  const { items } = listedItems(DECLINED);
  assert.deepEqual(items.map((i) => [i.path, i.line, i.source]), [['`odd`.java', 7, 'declinedMatch']]);
});

test('a round line inside model text is not a round line', () => {
  assert.equal(reviewFacts(HEAD + 'The model wrote **Round 3.** in prose.').round, null);
});

test('a note that is not about posting lists nothing', () => {
  const body = HEAD + '> **Note:** 2 findings were left out because they named no concrete failure scenario.\n'
    + '> - `x.ts:1` (Minor): not a dropped finding\n';
  assert.deepEqual(listedItems(body).items, []);
});

test('severities of a comment holding two findings', () => {
  assert.deepEqual(severities('**MAJOR** one\n\n---\n\n**MINOR** two'), ['MAJOR', 'MINOR']);
  assert.equal(severities('**MINOR** two\n\n---\n\n**BLOCKER** one').some(isMajorOrAbove), true);
  assert.equal(severities('**MINOR** only').some(isMajorOrAbove), false);
});

test('a reference is owner/repo#N, and any other form is refused by name', () => {
  assert.deepEqual(parseRef('artyomsv/spire-test#119'), { owner: 'artyomsv', repo: 'spire-test', n: 119 });
  assert.throws(() => parseRef('artyomsv/spire-test/119'), /not owner\/repo#N: artyomsv\/spire-test\/119/);
});

test('the lines a patch adds, on the new side, across hunks', () => {
  const patch = ['@@ -1,3 +1,4 @@', ' a', '-b', '+B', '+C', ' d', '@@ -10,2 +11,2 @@', ' x', '\\ No newline at end of file', '+y'].join('\n');
  assert.deepEqual([...addedLines(patch)], [2, 3, 12]);
  assert.equal(addedLines(undefined), null);
});

test('a thread belongs to its own review, else to the first round at or after it', () => {
  const rounds = [{ id: 1, at: '2026-12-01T10:00:00Z' }, { id: 2, at: '2026-12-01T12:00:00Z' }];
  const threads = [
    { reviewId: 2, at: '2026-12-01T09:00:00Z' },
    { reviewId: null, at: '2026-12-01T11:00:00Z' },
    { reviewId: 99, at: '2026-12-01T10:01:00Z' },
  ];
  assert.deepEqual(assignRounds(rounds, threads), [2, 2, 1]);
});

test('outcomes: native states, holds, degraded and the ambiguous limit round', () => {
  const comment = (body) => ({ state: 'COMMENTED', body });
  // A repository that may approve: every Verdict-approve Comment is a hold.
  assert.deepEqual(outcomes([
    { state: 'CHANGES_REQUESTED', body: HEAD },
    comment(HEAD + '**Verdict:** approve\n\nSummary.'),
    { state: 'APPROVED', body: HEAD },
  ]), ['changes', 'hold', 'approve']);
  // A repository that never approves natively.
  assert.deepEqual(outcomes([
    comment(HEAD + '**Verdict:** changes requested\n\nx'),
    comment(HEAD + '**Verdict:** approve\n\n**CI had not finished when this review started.** x'),
    comment(LIMIT_HOLD),
    comment(LIMIT_HOLD.replace('(Major)', '(Minor)')),
    comment(HEAD + 'Degraded.'),
    { state: 'DISMISSED', body: HEAD + 'x' },
    comment(HEAD + '**Verdict:** approve\n\nClean.'),
  ]), ['changes', 'hold', 'hold', 'ambiguous', 'degraded', 'unknown', 'approve']);
});

test('a dismissed review takes the state it had before the dismissal', () => {
  assert.deepEqual(outcomes([
    { state: 'CHANGES_REQUESTED', body: HEAD },
    { state: 'DISMISSED', dismissedAs: 'APPROVED', body: HEAD },
    { state: 'DISMISSED', dismissedAs: 'CHANGES_REQUESTED', body: HEAD },
    { state: 'DISMISSED', body: HEAD },
  ]), ['changes', 'approve', 'changes', 'unknown']);
  // A dismissed native verdict still tells the repository approves natively: a Verdict-approve Comment is a hold.
  assert.deepEqual(outcomes([
    { state: 'DISMISSED', dismissedAs: 'APPROVED', body: HEAD },
    { state: 'COMMENTED', body: HEAD + '**Verdict:** approve\n\nx' },
  ]), ['approve', 'hold']);
});

test('median of an odd and an even count', () => {
  assert.equal(median([5, 1, 3]), 3);
  assert.equal(median([4, 1, 3, 2]), 2.5);
  assert.equal(median([]), null);
});

const at = (h) => `2026-12-01T${String(h).padStart(2, '0')}:00:00Z`;
const round = (id, h, state, body) => ({ id, at: at(h), state, head: `h${id}`, body });
const thread = (reviewId, sev, extra = {}) => ({
  path: 'src/A.java', line: 10, originalLine: 10, resolved: false, at: at(reviewId), reviewId,
  severities: [sev], replies: [], ...extra,
});

test('a held round then an approval: rounds to approval is the approval, the hold is a limit hold', () => {
  const pr = {
    ref: 'o/r#1',
    rounds: [
      round(1, 1, 'CHANGES_REQUESTED', HEAD + 'x'),
      round(2, 2, 'COMMENTED', LIMIT_HOLD),
      round(3, 3, 'APPROVED', HEAD + '**Round 3.** From round 3 only findings at Major and above block this pull request; 1 open finding below Major does not.'),
    ],
    threads: [thread(1, 'MAJOR'), thread(3, 'MINOR'), thread(3, 'MAJOR')],
  };
  const m = measurePr(pr);
  assert.equal(m.roundsToApproval, 3);
  assert.equal(m.limitHeld, true);
  assert.equal(m.from, 3);
  assert.equal(m.roundsFromN, 1);
  assert.equal(m.blocking, 1);
  assert.equal(m.nonBlocking, 1);
  assert.deepEqual(m.openBelow, { findings: 1, source: 'body' });
  assert.equal(m.roundMismatch, 1); // round 2's body says round 8
});

test('approved with no level sentence counts open below-Major threads opened before it', () => {
  const pr = {
    ref: 'o/r#2',
    rounds: [round(1, 1, 'CHANGES_REQUESTED', HEAD), round(2, 2, 'APPROVED', HEAD)],
    threads: [thread(1, 'MINOR'), thread(1, 'MINOR', { resolved: true }), thread(1, 'MAJOR')],
  };
  assert.deepEqual(measurePr(pr).openBelow, { findings: 1, source: 'threads' });
});

test('"Still open" after a withdrawal counts only replies at or after the round that lists it', () => {
  const still = (h) => ({ by: 'code-spire-mole', at: at(h), text: '**Still open after `abc1234`:** no.' });
  const pr = {
    ref: 'o/r#3',
    rounds: [round(1, 1, 'CHANGES_REQUESTED', HEAD), round(2, 5, 'CHANGES_REQUESTED', DECLINED)],
    threads: [
      thread(1, 'MAJOR', { replies: [still(2), still(3)] }), // two before the withdrawal: not counted there
      thread(1, 'MAJOR', { path: 'src/A.java', line: null, originalLine: 10, replies: [still(6)] }),
    ],
  };
  const m = measurePr(pr);
  assert.equal(m.stillOpenAfterWithdrawal, 1);
  assert.equal(m.threadsWithTwoStillOpen, 1);
});

test('the table over pull requests', () => {
  const approvedAt = (k) => ({
    ref: `o/r#${k}`, threads: [],
    rounds: Array.from({ length: k }, (_, i) => round(i + 1, i + 1, i + 1 === k ? 'APPROVED' : 'CHANGES_REQUESTED', HEAD)),
  });
  const never = { ref: 'o/r#9', threads: [], rounds: Array.from({ length: 9 }, (_, i) => round(i + 1, i + 1, 'CHANGES_REQUESTED', HEAD)) };
  const t = measure([approvedAt(2), approvedAt(5), never]).total;
  assert.equal(t.medianRoundsToApproval, 3.5);
  assert.equal(t.approved, 2);
  assert.equal(t.neverApproved, 1);
  assert.equal(t.reachedNine, 1);
  assert.equal(t.reachedNineLimitHeld, 0);
  assert.equal(t.roundsFromN, 0 + 3 + 7);
});

// RoundLimitScope.withNote and ReviewPostSettings.limitLine from 2026-12-16: the limit counts what it does not post.
const LIMIT_COUNT = HEAD
  + '**Verdict:** changes requested\n\n'
  + '**Round 9, round limit.** From this round only a new Blocker, or a new Major on a changed line, is posted. '
  + 'Reviewed the changes since `d6e12d3`.\n\n'
  + 'Summary.\n\n'
  + '> **Note:** 4 new findings were not posted: from the round limit (round 9) only a new Blocker, or a new Major on a '
  + 'line changed since `d6e12d3`, is posted. They do not block.\n';

test('the round limit note from 2026-12-16 is counted at the limit and lists nothing', () => {
  const f = reviewFacts(LIMIT_COUNT);
  assert.equal(f.round, 9);
  assert.equal(f.atLimit, true);
  assert.equal(f.notPostedAtLimit, 4);
  assert.equal(f.notPostedOffDelta, null);
  const { items, notes } = listedItems(LIMIT_COUNT);
  assert.deepEqual(items, []);
  assert.deepEqual(notes.atLimit, { said: 4, listed: 0, unlisted: 4 });
});
