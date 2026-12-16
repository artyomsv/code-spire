import { test } from 'node:test';
import assert from 'node:assert/strict';
import { headCandidates } from './candidates.mjs';

const SET = {
  heads: ['TEST-h1', 'TEST-h2'],
  findings: [
    { id: 'F1', commit: 'TEST-h1', path: 'src/A.java', line: 40, label: 'fixed' },
    { id: 'F2', commit: 'TEST-h2', path: 'src/B.java', line: 7, label: 'fixed' },
    { id: 'F3', commit: 'TEST-h1', path: 'src/C.java', line: 9, label: 'fixed' },
  ],
  issues: [
    { id: 'I1', class: 'tests', findingIds: ['F1'] },
    { id: 'I2', class: 'correctness', findingIds: ['F2'] },
    { id: 'I3', class: 'rules', findingIds: ['F3'] },
  ],
};

const FINDINGS = [
  { path: 'src/A.java', line: 44 },
  { path: 'src/B.java', line: 9 },
  { path: 'src/C.java', line: 9 },
  { path: 'src/A.java', line: 90 },
];

// Lines of src/A.java are unchanged from TEST-h1 to TEST-h2; those of src/C.java changed.
const unchanged = (from, to, path) => path === 'src/A.java';

test('a head with no match file lists its raised-head and its unchanged later-head candidates', () => {
  const result = headCandidates({ set: SET, head: 'TEST-h2', findings: FINDINGS, matches: null, unchanged, lines: 10 });
  assert.deepEqual(result.raised, [{ issueId: 'I2', findingIndex: 1 }]);
  assert.deepEqual(result.later.map(({ issueId, findingIndex, unchanged: same, anchor }) =>
    [issueId, findingIndex, same, anchor.id]), [['I1', 0, true, 'F1']]);
  assert.equal(result.changed, 1, 'I3 near src/C.java:9 is left out: its lines changed');
});

test('a head with a match file lists only later-head candidates its file does not hold yet', () => {
  const matches = { matched: [{ issueId: 'I2', findingIndex: 1 }], rejectedFindingIndexes: [] };
  const open = headCandidates({ set: SET, head: 'TEST-h2', findings: FINDINGS, matches, unchanged, lines: 10 });
  assert.deepEqual(open.raised, []);
  assert.deepEqual(open.later.map(({ issueId }) => issueId), ['I1']);
  const recorded = headCandidates({ set: SET, head: 'TEST-h2', findings: FINDINGS, lines: 10, unchanged,
    matches: { ...matches, laterMatched: [{ issueId: 'I1', findingIndex: 0 }] } });
  assert.deepEqual(recorded.later, []);
});

test('a later-head candidate whose lines git cannot read is listed as unreadable, not dropped', () => {
  const result = headCandidates({ set: SET, head: 'TEST-h2', findings: FINDINGS, matches: null, unchanged: () => null,
    lines: 10 });
  assert.deepEqual(result.later.map(({ issueId, unchanged: same }) => [issueId, same]), [['I1', null], ['I3', null]]);
  assert.equal(result.changed, 0);
});
