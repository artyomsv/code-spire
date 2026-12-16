import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  agentOutputName, dedupedCount, parseAgents, runCountRefusal, sameDefect, tokensUsed, unionOfAgents,
} from './agents.mjs';

const at = (line, endLine, category, rule = null) => ({ path: 'src/A.java', line, endLine, category, rule });

// The same cases as FindingMergeTest, so the port and the product agree where both are tested.
test('overlapping findings of the same category are one defect', () => {
  assert.equal(sameDefect(at(10, 12, 'CORRECTNESS'), at(12, 14, 'CORRECTNESS')), true);
});

test('the same rule joins findings of different categories', () => {
  assert.equal(sameDefect(at(10, 10, 'CORRECTNESS', '.codespire'), at(10, 10, 'RULES', '.codespire')), true);
});

test('different categories on one line stay two defects', () => {
  assert.equal(sameDefect(at(10, 10, 'CORRECTNESS'), at(10, 10, 'SECURITY')), false);
});

test('adjacent ranges that do not overlap stay two, as do findings on another path', () => {
  assert.equal(sameDefect(at(10, 11, 'CORRECTNESS'), at(12, 13, 'CORRECTNESS')), false);
  assert.equal(sameDefect(at(10, 10, 'CORRECTNESS'), { ...at(10, 10, 'CORRECTNESS'), path: 'src/B.java' }), false);
});

test('a finding that matches two groups joins them', () => {
  assert.equal(dedupedCount([at(10, 10, 'CORRECTNESS'), at(14, 14, 'CORRECTNESS'), at(10, 14, 'CORRECTNESS')]), 1);
  assert.equal(dedupedCount([at(10, 10, 'CORRECTNESS'), at(10, 10, 'SECURITY')]), 2);
});

test('an agent answer file names the head and the agent', () => {
  assert.equal(agentOutputName(486, 'abcdef0123456789', 1, 'tests'), '486-abcdef0-1@tests.json');
});

test('the union tags each finding with the agent whose run reported it', () => {
  const union = unionOfAgents([
    { agent: 'security', answer: { summary: 'TEST-s', findings: [{ ...at(1, 1, 'SECURITY'), agent: 'correctness' }] } },
    { agent: 'tests', answer: { summary: 'TEST-t', findings: [at(2, 2, 'TEST_COVERAGE')] } },
  ]);
  assert.deepEqual(union.findings.map((finding) => finding.agent), ['security', 'tests']);
  assert.equal(union.summary, 'security: TEST-s\ntests: TEST-t');
});

test('only built-in agents are replayed, in the product order', () => {
  assert.deepEqual(parseAgents('tests,security'), ['security', 'tests']);
  assert.throws(() => parseAgents('security,migrations'), /not migrations/);
  assert.throws(() => parseAgents(undefined), /not nothing/);
});

test('a per-agent replay needs a run count the operator agreed to', () => {
  assert.match(runCountRefusal(8, undefined), /needs --max-runs/);
  assert.match(runCountRefusal(9, 8), /9 runs are pending, more than --max-runs 8/);
  assert.equal(runCountRefusal(8, 8), null);
});

test('the token count is read from the transcript when codex prints it', () => {
  assert.equal(tokensUsed('...\ntokens used\n12,345\n'), 12345);
  assert.equal(tokensUsed('no count here'), null);
});
