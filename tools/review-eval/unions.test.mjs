import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { prepareAgentUnions } from './unions.mjs';

const HEAD = '456-abcdef1-1';
const quiet = () => {};

function answer(message) {
  const finding = { path: 'src/A.java', line: 1, severity: 'MAJOR', message, category: 'CORRECTNESS' };
  return { summary: 'TEST', findings: [finding] };
}

/** A runs folder with the given agents' answers for one head; removed after the body. */
function withRuns(agents, body) {
  const dir = mkdtempSync(join(tmpdir(), 'TEST-unions-'));
  try {
    for (const agent of agents) {
      writeFileSync(join(dir, `${HEAD}@${agent}.json`), JSON.stringify(answer(`TEST ${agent}`)));
    }
    body(dir);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

test('a union built from the same agents and answers is reused with its matches', () => {
  withRuns(['security'], (dir) => {
    assert.deepEqual(prepareAgentUnions(dir, ['security'], quiet), [`${HEAD}.json`]);
    const union = readFileSync(join(dir, `${HEAD}.json`), 'utf8');
    writeFileSync(join(dir, `${HEAD}.matches.json`), '{}');

    assert.deepEqual(prepareAgentUnions(dir, ['security'], quiet), [`${HEAD}.json`]);
    assert.equal(readFileSync(join(dir, `${HEAD}.json`), 'utf8'), union, 'the union is kept');
    assert.equal(readFileSync(join(dir, `${HEAD}.matches.json`), 'utf8'), '{}', 'and its matches');
  });
});

// Review of PR #506 (M-2): a union matched for one selection was scored as another's.
test('another agent selection over an existing matched union refuses and says to regenerate', () => {
  withRuns(['security', 'tests'], (dir) => {
    prepareAgentUnions(dir, ['security'], quiet);
    writeFileSync(join(dir, `${HEAD}.matches.json`), '{}');

    assert.throws(() => prepareAgentUnions(dir, ['security', 'tests'], quiet),
      /other answers than --agents security,tests\. Delete .*regenerate the union, then match it again/);
  });
});

test('a changed agent answer under an existing union refuses', () => {
  withRuns(['security'], (dir) => {
    prepareAgentUnions(dir, ['security'], quiet);
    writeFileSync(join(dir, `${HEAD}@security.json`), JSON.stringify(answer('TEST changed')));

    assert.throws(() => prepareAgentUnions(dir, ['security'], quiet), /other agents or other answers/);
  });
});

test('a match file whose union is gone refuses rather than matching a new union', () => {
  withRuns(['security'], (dir) => {
    writeFileSync(join(dir, `${HEAD}.matches.json`), '{}');

    assert.throws(() => prepareAgentUnions(dir, ['security'], quiet), /has no union beside it/);
    assert.equal(existsSync(join(dir, `${HEAD}.json`)), false);
  });
});

// Review of PR #506 (M-2): a waiting head fell through to the union it had from before.
test('a head waiting for an agent is not scored, even with a union from before', () => {
  withRuns(['security'], (dir) => {
    prepareAgentUnions(dir, ['security'], quiet);
    const lines = [];

    assert.deepEqual(prepareAgentUnions(dir, ['security', 'tests'], (line) => lines.push(line)), []);
    assert.match(lines.join('\n'), /agents tests not answered or not checked yet, not scored/);
  });
});

test('a head whose agent answer waits for a person is not scored', () => {
  withRuns(['security'], (dir) => {
    writeFileSync(join(dir, `${HEAD}@security.check`), 'TEST');

    assert.deepEqual(prepareAgentUnions(dir, ['security'], quiet), []);
    assert.equal(existsSync(join(dir, `${HEAD}.json`)), false);
  });
});
