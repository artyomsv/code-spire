import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync, unlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { scorePullRequest } from './lib.mjs';
import { gitLinesUnchanged, laterCandidates, laterIssues, scoreWithLaterHeads, validateLaterMatches } from './laterheads.mjs';

const SET = {
  pr: 0,
  heads: ['TEST-h1', 'TEST-h2', 'TEST-h3'],
  findings: [
    { id: 'F1', commit: 'TEST-h1', path: 'src/A.java', line: 40, label: 'fixed' },
    { id: 'F2', commit: 'TEST-h2', path: 'src/B.java', line: 7, label: 'fixed' },
    { id: 'F3', commit: 'TEST-h1', path: 'src/C.java', line: 3, label: 'fixed' },
    { id: 'F4', commit: 'TEST-h2', path: 'src/C.java', line: 3, label: 'fixed' },
  ],
  issues: [
    { id: 'I1', class: 'tests', findingIds: ['F1'] },
    { id: 'I2', class: 'correctness', findingIds: ['F2'] },
    { id: 'I3', class: 'rules', findingIds: ['F3', 'F4'] },
  ],
};

const run = (head, matched, laterMatched, findingCount = 2) => ({
  head, findingCount, matches: { matched, rejectedFindingIndexes: [], ...(laterMatched ? { laterMatched } : {}) },
});

test('only an issue raised on an earlier head, and not on this one, may be credited on a later head', () => {
  assert.deepEqual(laterIssues(SET, 'TEST-h1').map((issue) => issue.id), []);
  assert.deepEqual(laterIssues(SET, 'TEST-h2').map((issue) => issue.id), ['I1'], 'I3 is raised on TEST-h2 itself');
  assert.deepEqual(laterIssues(SET, 'TEST-h3').map((issue) => issue.id), ['I1', 'I2', 'I3']);
});

test('a later match is credited only when the issue lines are unchanged since the head it was raised on', () => {
  const runs = [run('TEST-h1', []), run('TEST-h2', [], [{ issueId: 'I1', findingIndex: 0 }]), run('TEST-h3', [])];
  const calls = [];
  const unchanged = (from, to, path, line) => {
    calls.push([from, to, path, line]);
    return true;
  };
  const credited = scoreWithLaterHeads(SET, runs, unchanged);
  assert.deepEqual(calls, [['TEST-h1', 'TEST-h2', 'src/A.java', 40]]);
  assert.equal(credited.found, 1);
  assert.equal(credited.recallByClass.tests, 1);
  assert.deepEqual(credited.notCredited, []);

  const changed = scoreWithLaterHeads(SET, runs, () => false);
  assert.equal(changed.found, 0);
  assert.deepEqual(changed.notCredited, [{ head: 'TEST-h2', issueId: 'I1', why: 'changed' }]);

  const unreadable = scoreWithLaterHeads(SET, runs, () => null);
  assert.equal(unreadable.found, 0);
  assert.deepEqual(unreadable.notCredited, [{ head: 'TEST-h2', issueId: 'I1', why: 'unreadable' }]);
});

test('the strict score ignores later matches, so earlier reports stay reproducible', () => {
  const plain = [run('TEST-h1', []), run('TEST-h2', [{ issueId: 'I2', findingIndex: 1 }]), run('TEST-h3', [])];
  const withLater = [plain[0], plain[1], run('TEST-h3', [], [{ issueId: 'I1', findingIndex: 0 }])];
  assert.deepEqual(scorePullRequest(SET, withLater), scorePullRequest(SET, plain));
  assert.equal(scorePullRequest(SET, withLater).found, 1);
  assert.equal(scoreWithLaterHeads(SET, withLater, () => true).found, 2);
});

test('a later match must name an issue raised only on an earlier head and a finding of the replay', () => {
  const at = (laterMatched) => ({ matched: [], rejectedFindingIndexes: [], laterMatched });
  assert.deepEqual(validateLaterMatches(SET, 'TEST-h2', { matched: [], rejectedFindingIndexes: [] }, 2), []);
  assert.match(validateLaterMatches(SET, 'TEST-h2', at([{ issueId: 'I3', findingIndex: 0 }]), 2)[0], /I3: not an issue/);
  assert.match(validateLaterMatches(SET, 'TEST-h1', at([{ issueId: 'I2', findingIndex: 0 }]), 2)[0], /I2: not an issue/);
  assert.match(validateLaterMatches(SET, 'TEST-h3', at([{ issueId: 'I1', findingIndex: 2 }]), 2)[0], /findingIndex 2/);
  assert.throws(() => scoreWithLaterHeads(SET, [run('TEST-h2', [], [{ issueId: 'I3', findingIndex: 0 }])], () => true),
    /head TEST-h2: later match I3/);
});

test('later-head candidates follow the file rule against earlier anchors only', () => {
  const findings = [{ path: 'src/A.java', line: 48 }, { path: 'src/A.java', line: 60 }, { path: 'src/C.java', line: 1 }];
  assert.deepEqual(laterCandidates(SET, 'TEST-h3', findings, 10).map(({ issueId, findingIndex, anchors }) =>
    [issueId, findingIndex, anchors.map((anchor) => anchor.id)]), [['I1', 0, ['F1']], ['I3', 2, ['F3', 'F4']]]);
  assert.deepEqual(laterCandidates(SET, 'TEST-h1', findings, 10), []);
});

const IDENTITY = ['-c', 'user.name=TEST', '-c', 'user.email=test@example.invalid', '-c', 'commit.gpgsign=false'];

function git(dir, args) {
  return execFileSync('git', ['-C', dir, ...IDENTITY, ...args], { encoding: 'utf8' }).trim();
}

function commitAll(dir) {
  git(dir, ['add', '-A']);
  git(dir, ['commit', '--quiet', '-m', 'TEST']);
  return git(dir, ['rev-parse', 'HEAD']);
}

test('the git check reads a line as unchanged when no hunk comes within three lines of it', () => {
  const dir = mkdtempSync(join(tmpdir(), 'TEST-laterheads-'));
  try {
    execFileSync('git', ['init', '--quiet', dir]);
    const lines = Array.from({ length: 30 }, (_, index) => `TEST line ${index + 1}`);
    writeFileSync(join(dir, 'a.txt'), `${lines.join('\n')}\n`);
    writeFileSync(join(dir, 'b.txt'), 'TEST\n');
    const first = commitAll(dir);
    lines[19] = 'TEST line 20 changed';
    writeFileSync(join(dir, 'a.txt'), `${lines.join('\n')}\n`);
    unlinkSync(join(dir, 'b.txt'));
    const second = commitAll(dir);

    const { unchanged, missing } = gitLinesUnchanged(dir);
    assert.equal(unchanged(first, second, 'a.txt', 5), true);
    assert.equal(unchanged(first, second, 'a.txt', 16), true, 'four lines away is outside the slack');
    assert.equal(unchanged(first, second, 'a.txt', 17), false, 'three lines away is inside it');
    assert.equal(unchanged(first, second, 'a.txt', 20), false);
    assert.equal(unchanged(first, second, 'b.txt', 1), false, 'a deleted file is changed');
    const absent = 'f'.repeat(40);
    assert.equal(unchanged(first, absent, 'a.txt', 5), null);
    assert.deepEqual([...missing], [absent]);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

/**
 * Review of PR #509 (beaver M-1): an anchor's line is on its own head, a finding's on the later one. Lines added far
 * above an unchanged defect move it past the window, so the anchor is moved into the later head's lines first.
 */
test('a later-head candidate is found after lines added above an unchanged issue shift it past the window', () => {
  const dir = mkdtempSync(join(tmpdir(), 'TEST-laterheads-'));
  try {
    execFileSync('git', ['init', '--quiet', dir]);
    const lines = Array.from({ length: 60 }, (_, index) => `TEST line ${index + 1}`);
    writeFileSync(join(dir, 'A.java'), `${lines.join('\n')}\n`);
    const first = commitAll(dir);
    lines.splice(10, 0, ...Array.from({ length: 20 }, (_, index) => `TEST added ${index + 1}`));
    writeFileSync(join(dir, 'A.java'), `${lines.join('\n')}\n`);
    const second = commitAll(dir);
    const set = {
      pr: 0, heads: [first, second],
      findings: [{ id: 'F1', commit: first, path: 'A.java', line: 40, label: 'fixed' }],
      issues: [{ id: 'I1', class: 'correctness', findingIds: ['F1'] }],
    };
    const { unchanged, lineAt } = gitLinesUnchanged(dir);
    const findings = [{ path: 'A.java', line: 60 }];

    assert.equal(unchanged(first, second, 'A.java', 40), true, 'the issue lines are unchanged');
    assert.equal(lineAt(first, second, 'A.java', 40), 60, 'line 40 moved to line 60');
    assert.deepEqual(laterCandidates(set, second, findings, 10), [], 'without the move it is outside the window');
    assert.deepEqual(laterCandidates(set, second, findings, 10, lineAt).map((pair) => [pair.issueId, pair.findingIndex]),
      [['I1', 0]]);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
