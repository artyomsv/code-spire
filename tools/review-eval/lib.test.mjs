import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  candidateMatches, extractJson, fillPrompt, headline, hunkTouches, hunkAddsLine, issuesInScope, labelFinding, locateLine, meanRecall, score,
  touchedAfter,
} from './lib.mjs';

test('a resolved finding whose lines changed is fixed', () => {
  assert.equal(labelFinding({ resolved: true, replied: false, touched: true }), 'fixed');
});

test('a resolved or answered finding whose lines did not change is rejected', () => {
  assert.equal(labelFinding({ resolved: true, replied: false, touched: false }), 'rejected');
  assert.equal(labelFinding({ resolved: false, replied: true, touched: false }), 'rejected');
});

test('an open finding, or one whose file is gone, is unclear', () => {
  assert.equal(labelFinding({ resolved: false, replied: false, touched: true }), 'unclear');
  assert.equal(labelFinding({ resolved: true, replied: false, touched: null }), 'unclear');
});

test('a hunk touches a line inside its old-side range, with slack', () => {
  const diff = 'diff --git a/x b/x\n@@ -10,3 +10,4 @@\n-a\n+b\n';
  assert.equal(hunkTouches(diff, 11, 0), true);
  assert.equal(hunkTouches(diff, 20, 3), false);
  assert.equal(hunkTouches(diff, 14, 2), true);
});

test('candidates pair the same path within the line window only', () => {
  const issues = [{ id: 'I1', class: 'correctness', findingIds: ['F1'] }];
  const known = [{ id: 'F1', path: 'src/A.java', line: 40 }];
  const replay = [
    { path: 'src/A.java', line: 48 },
    { path: 'src/B.java', line: 40 },
    { path: 'src/A.java', line: 70 },
  ];
  assert.deepEqual(candidateMatches(issues, known, replay, 10), [{ issueId: 'I1', findingIndex: 0 }]);
});

test('a filled prompt keeps no token, artifact or /inputs path', () => {
  const template = 'Review pull request #{{PR}} in {{WORKSPACE}}/{{SLUG}} at {{HEAD}} on refs/spire-base/{{TARGET}}.\n'
    + 'Read /inputs/context.md first.\n'
    + 'Write your answer as the whole content of the file named by $SPIRE_ARTIFACT: one JSON object.\n'
    + "In the contract above, 'respond' means the file named by $SPIRE_ARTIFACT, and so on.";
  const filled = fillPrompt(template, {
    pr: 7, workspace: 'TEST-WS', slug: 'TEST-REPO', head: 'TEST-HEAD', target: 'TEST-main', inputsDir: '/tmp/TEST-inputs',
  });
  assert.equal(filled.includes('{{'), false);
  assert.equal(filled.includes('$SPIRE_ARTIFACT'), false);
  assert.equal(filled.includes('/inputs/'), false);
  assert.match(filled, /#7 in TEST-WS\/TEST-REPO/);
  assert.match(filled, /\/tmp\/TEST-inputs\/context\.md/);
});

test('score gives recall per issue and the rejected share of the replay findings', () => {
  const set = {
    findings: [{ id: 'F1', presentAtFirstHead: true }, { id: 'F2', presentAtFirstHead: true }],
    issues: [{ id: 'I1', class: 'rules', findingIds: ['F1'] }, { id: 'I2', class: 'tests', findingIds: ['F2'] }],
  };
  const result = score(set, { matched: [{ issueId: 'I1', findingIndex: 0 }], rejectedFindingIndexes: [3] }, 4);
  assert.equal(result.recall, 0.5);
  assert.equal(result.rejectedShare, 0.25);
  assert.deepEqual(result.recallByClass, { rules: 1, tests: 0 });
});

test('headline reads either bot format', () => {
  assert.deepEqual(headline('**[rules/H-1] HIGH** — Keep the constructor small\n\nbody'),
    { severity: 'HIGH', title: 'Keep the constructor small' });
  assert.equal(headline('**MAJOR** · CORRECTNESS — Seat rest is not idempotent').severity, 'MAJOR');
});

test('extractJson finds the object in a final message, or gives null', () => {
  assert.deepEqual(extractJson('Here:\n{"summary":"s","findings":[]}\n'), { summary: 's', findings: [] });
  assert.equal(extractJson('no json'), null);
});

test('a file gone at the merged head makes the finding unclear, not fixed', () => {
  const deletion = '@@ -1,40 +0,0 @@\n-a\n';
  assert.equal(touchedAfter({ existsAtMergedHead: false, diff: deletion, line: 12, slack: 3 }), null);
  assert.equal(labelFinding({ resolved: true, replied: false,
    touched: touchedAfter({ existsAtMergedHead: false, diff: deletion, line: 12, slack: 3 }) }), 'unclear');
  assert.equal(touchedAfter({ existsAtMergedHead: true, diff: deletion, line: 12, slack: 3 }), true);
});

test('a distinctive cited line is located at its nearest copy in the first-head file', () => {
  const file = 'class A {\n    int count = 1;\n}\n\nclass B {\n    int count = 1;\n}\n';
  assert.equal(locateLine('  int count = 1;  ', file, 7), 6);
  assert.equal(locateLine('  int count = 1;  ', file, 1), 2);
  assert.equal(locateLine('int total = 2;', file, 2), null);
});

test('a short or punctuation-only line proves nothing and is never located', () => {
  const file = 'class A {\n}\n    return x;\n';
  assert.equal(locateLine('}', file, 2), null);
  assert.equal(locateLine('   ', file, 1), null);
  assert.equal(locateLine('return x;', file, 3), null);
});

test('a line is in the change only when a hunk adds it on the new side', () => {
  const diff = '@@ -10,2 +10,3 @@\n a\n+b\n c\n@@ -40 +41,0 @@\n-gone\n';
  assert.equal(hunkAddsLine(diff, 11), true);
  assert.equal(hunkAddsLine(diff, 41), false);
  assert.equal(hunkAddsLine(diff, 30), false);
});

test("a person's inScope on an issue overrides the automatic check", () => {
  const set = {
    findings: [{ id: 'F1', presentAtFirstHead: true }, { id: 'F2', presentAtFirstHead: false }],
    issues: [
      { id: 'I1', class: 'correctness', findingIds: ['F1'], inScope: false },
      { id: 'I2', class: 'correctness', findingIds: ['F2'], inScope: true },
    ],
  };
  assert.deepEqual(issuesInScope(set).map((issue) => issue.id), ['I2']);
});

test('the mean recall leaves out pull requests with no in-scope issue', () => {
  const results = [{ recall: 1, inScope: 2 }, { recall: 0, inScope: 0 }, { recall: 0.5, inScope: 4 }];
  assert.equal(meanRecall(results), 0.75);
  assert.equal(meanRecall([{ recall: 0, inScope: 0 }]), null);
});

test('candidates use the anchor remapped to the first head', () => {
  const issues = [{ id: 'I1', class: 'correctness', findingIds: ['F1'] }];
  const known = [{ id: 'F1', path: 'src/A.java', line: 140, firstHeadLine: 40 }];
  const replay = [{ path: 'src/A.java', line: 42 }, { path: 'src/A.java', line: 141 }];
  assert.deepEqual(candidateMatches(issues, known, replay, 10), [{ issueId: 'I1', findingIndex: 0 }]);
});

test('only issues with a finding present at the first-reviewed head are scored', () => {
  const set = {
    findings: [
      { id: 'F1', presentAtFirstHead: true },
      { id: 'F2', presentAtFirstHead: false },
    ],
    issues: [
      { id: 'I1', class: 'correctness', findingIds: ['F1'] },
      { id: 'I2', class: 'correctness', findingIds: ['F2'] },
    ],
  };
  assert.deepEqual(issuesInScope(set).map((issue) => issue.id), ['I1']);
  const result = score(set, { matched: [{ issueId: 'I1', findingIndex: 0 }], rejectedFindingIndexes: [] }, 1);
  assert.equal(result.recall, 1);
  assert.equal(result.inScope, 1);
});
