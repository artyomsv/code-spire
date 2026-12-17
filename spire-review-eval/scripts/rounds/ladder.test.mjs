import { test } from 'node:test';
import assert from 'node:assert/strict';
import { firstApproval, isDocument, replay } from './ladder.mjs';
import { MOLE, listedItems, modeOf, reviewFacts } from './lib.mjs';

const HEAD = '### Code Spire review (`2d2b2ce6a5dd0b90e30ac3873b51eb94c0394f8e`)\n\n';
const at = (round) => `2026-01-01T0${round}:00:00Z`;

function thread(round, severity, { path = 'src/TEST-A.java', fixedIn = null } = {}) {
  return {
    path, line: round, originalLine: round, at: at(round), reviewId: round, severities: [severity], text: 'TEST',
    replies: fixedIn ? [{ by: MOLE, at: at(fixedIn), text: '**Fixed in `1111111`.**' }] : [],
  };
}

const pullRequest = (count, threads) => ({
  ref: 'TEST/TEST#1', threads,
  rounds: Array.from({ length: count }, (_, i) => ({ id: i + 1, at: at(i + 1), body: `${HEAD}TEST` })),
});

test('a Minor blocks in round 1 only, and a later one is kept back', () => {
  const rows = replay(pullRequest(2, [thread(1, 'MINOR'), thread(2, 'MINOR')]));
  assert.deepEqual(rows, [
    { round: 1, posted: 1, deferred: 0, openBlocking: 1 },
    { round: 2, posted: 0, deferred: 1, openBlocking: 0 },
  ]);
  assert.equal(firstApproval(rows), 2);
});

test('an open Major from round 3 still blocks in round 4, and a new one there does not', () => {
  const old = [thread(1, 'MAJOR', { fixedIn: 2 }), thread(2, 'MAJOR', { fixedIn: 3 }), thread(3, 'MAJOR')];
  assert.equal(firstApproval(replay(pullRequest(4, old))), null);
  const fixed = [...old.slice(0, 2), thread(3, 'MAJOR', { fixedIn: 4 }), thread(4, 'MAJOR')];
  assert.equal(firstApproval(replay(pullRequest(4, fixed))), 4);
});

test('a later body that says 0 still open closes every older finding, and none of its own round', () => {
  const pr = pullRequest(3, [thread(1, 'MAJOR'), thread(2, 'MAJOR')]);
  pr.rounds[1].body += '\n**Reconciliation:** 1 closed · 0 still open';
  assert.deepEqual(replay(pr).map((row) => row.openBlocking), [1, 1, 1]);
  pr.rounds[2].body += '\n**Reconciliation:** 1 closed · 0 still open';
  assert.equal(firstApproval(replay(pr)), 3);
});

test('a document Major blocks only where documents may', () => {
  const runbook = pullRequest(1, [thread(1, 'MAJOR', { path: 'docs/TEST-runbook.md' })]);
  assert.equal(firstApproval(replay(runbook)), 1);
  assert.equal(firstApproval(replay(runbook, { majorFrom: 2, blockersFrom: 4, documentsBlock: true })), null);
});

test('documents, as DocumentPaths has them', () => {
  for (const path of ['docs/a.md', 'README.md', 'notes.txt']) assert.equal(isDocument(path), true, path);
  for (const path of ['CLAUDE.md', '.codespire.md', 'requirements-dev.txt', '.claude/rules/a.md', '.github/a.md', 'tools/prompts/a.txt',
    'x/src/main/resources/prompt.txt', 'src/A.java', null]) assert.equal(isDocument(path), false, String(path));
});

test('the ladder lines of a body', () => {
  const major = reviewFacts(`${HEAD}**Verdict:** approve\n\n**Round 2.** From round 2 only `
    + 'findings at Major and above are posted and block this pull request; 2 open findings below Major do not.\n\nTEST\n\n'
    + '> **Note:** 5 new findings were not posted. They do not block and need no change in this pull request.');
  assert.equal(major.verdict, 'approve');
  assert.deepEqual([major.round, major.levelFrom, major.openBelowMajor, major.notPostedByLadder], [2, 2, 2, 5]);
  assert.deepEqual([major.notPostedOffDelta, major.notPostedAtLimit], [null, null]);

  const blockers = reviewFacts(`${HEAD}**Verdict:** changes requested\n\n**Round 4.** From this round only a new Blocker `
    + 'is posted. An open Major from an earlier round still blocks.\n\nTEST');
  assert.equal(blockers.verdict, 'changes requested');
  assert.equal(modeOf(blockers), 'blockers');
  assert.equal(reviewFacts(`${HEAD}**Round 2.** From round 2 only findings at Major and above are posted.\n\nTEST`).levelFrom, 2);
});

test('the ladder note counts and lists nothing', () => {
  const { items, notes } = listedItems('> **Note:** 1 new finding was not posted. It does not block and needs no change in '
    + 'this pull request.');
  assert.deepEqual(items, []);
  assert.deepEqual(notes.ladder, { said: 1, listed: 0, unlisted: 1 });
});
