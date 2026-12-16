import { test } from 'node:test';
import assert from 'node:assert/strict';
import { distinctUnmatched, noiseKey } from './noise.mjs';

const finding = (path, category) => ({ path, line: 1, severity: 'MINOR', message: 'TEST', category });

test('one unmatched defect repeated on every head is one distinct group', () => {
  const sizeRule = finding('src/A.java', 'RULES');
  const runs = [1, 2, 3].map(() => ({ findings: [sizeRule], matches: { matched: [], rejectedFindingIndexes: [] } }));
  assert.deepEqual(distinctUnmatched(0, runs), { unmatched: 3, distinct: 1, groups: new Map([['0|src/A.java|RULES', 3]]) });
});

test('groups split by file and category, and matched findings under either rule are not noise', () => {
  const runs = [
    { findings: [finding('src/A.java', 'RULES'), finding('src/A.java', 'CORRECTNESS'), finding('src/B.java', 'RULES')],
      matches: { matched: [{ issueId: 'I1', findingIndex: 1 }], rejectedFindingIndexes: [] } },
    { findings: [finding('src/A.java', 'CORRECTNESS'), finding('src/A.java', undefined)],
      matches: { matched: [], rejectedFindingIndexes: [0], laterMatched: [{ issueId: 'I1', findingIndex: 0 }] } },
  ];
  const result = distinctUnmatched(0, runs);
  assert.equal(result.unmatched, 3);
  assert.equal(result.distinct, 3);
  assert.deepEqual([...result.groups.keys()], ['0|src/A.java|RULES', '0|src/B.java|RULES', '0|src/A.java|UNCATEGORISED']);
});

test('the group key names the pull request, so two pull requests never share a group', () => {
  assert.notEqual(noiseKey(1, finding('src/A.java', 'RULES')), noiseKey(2, finding('src/A.java', 'RULES')));
});
