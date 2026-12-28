import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { JOB, markAll, problems } from '../order.mjs';

const TOOL = fileURLToPath(new URL('../order.mjs', import.meta.url));
const orchestrator = (name) => `spire-orchestrator/src/main/resources/db/migration/${name}`;
const worker = (name) => `spire-run-worker/src/main/resources/db/migration/${name}`;
const base = [orchestrator('V9__test.sql'), orchestrator('V10__test.sql'), worker('V3__test.sql'), 'README.md'];
const reasons = (...added) => problems(base, [...base, ...added]).map((each) => each.reason);

test('a migration below the highest number of the base is refused, with the next free number', () => {
  assert.deepEqual(problems(base, [...base, orchestrator('V8__late.sql')]), [{ path: orchestrator('V8__late.sql'),
    reason: 'V8 is not above V10, the highest on the base branch. The next free number is V11.' }]);
});

test('the same number as the highest is refused as well', () => {
  assert.match(reasons(orchestrator('V10__other.sql'))[0], /V10 is not above V10/);
});

test('a migration above it passes, with a gap too', () => {
  assert.deepEqual(reasons(orchestrator('V11__test.sql'), orchestrator('V14__test.sql')), []);
});

test('each service is counted alone', () => {
  assert.deepEqual(reasons(worker('V4__test.sql')), []);
  assert.match(reasons(worker('V2__test.sql'))[0], /V2 is not above V3.*V4\./);
  assert.deepEqual(reasons('spire-new/src/main/resources/db/migration/V1__test.sql'), []);
});

test('a folder below db/migration counts, on both sides', () => {
  assert.match(reasons(orchestrator('old/V8__late.sql'))[0], /V8 is not above V10/);
  assert.equal(problems([orchestrator('old/V12__test.sql')], [orchestrator('V11__late.sql')]).length, 1);
  assert.match(reasons(orchestrator(`old/${orchestrator('V8__late.sql')}`))[0], /V8 is not above V10/);
  assert.match(reasons(orchestrator('o\nld/V8__late.sql'))[0], /V8 is not above V10/);
});

test('the new numbers keep the order of the files, and a later file moves only when it must', () => {
  assert.deepEqual(reasons(orchestrator('V12__alter.sql'), orchestrator('V8__create.sql')).length, 1);
  const moved = reasons(orchestrator('V7__b.sql'), orchestrator('V6__a.sql'), orchestrator('V11__c.sql'));
  assert.match(moved[0], /^V6 .* V11\.$/);
  assert.match(moved[1], /^V7 .* V12\.$/);
  assert.match(moved[2], /^V11 must move too.* V13\.$/);
});

test('two new files with one number are refused', () => {
  assert.match(reasons(orchestrator('V11__a.sql'), orchestrator('V11__b.sql'))[0], /V11 must move too.* V12\./);
  assert.match(reasons(orchestrator('V14__a.sql'), orchestrator('V14__b.sql'))[0], /V14 must move too.* V15\./);
});

test('a branch that is behind the base adds nothing, and an unreadable name is refused', () => {
  assert.deepEqual(problems(base, [orchestrator('V9__test.sql')]), []);
  assert.match(reasons(orchestrator('V11_test.sql'))[0], /must be V<number>__<text>\.sql/);
  assert.match(reasons(orchestrator('V9007199254740993__test.sql'))[0], /must be V<number>/);
});

test('only a refused head is marked, once, and one failure does not stop the others', () => {
  const heads = {
    1: () => { throw new Error('TEST no such ref'); },
    2: () => ({ sha: 'TEST-2', paths: [orchestrator('V8__a.sql'), orchestrator('V7__a.sql')] }),
    3: () => ({ sha: 'TEST-3', paths: [orchestrator('V11__a.sql')] }),
    4: () => ({ sha: 'TEST-4', paths: [orchestrator('V8__a.sql')] }),
    5: () => ({ sha: 'TEST-5', paths: [orchestrator('V11__a.sql')] }),
    6: () => ({ sha: 'TEST-6', paths: [orchestrator('V11__a.sql')] }),
  };
  const red = (description, context = JOB) => [{ context, state: 'failure', description }];
  const statuses = { 'TEST-4': red('Migration order: TEST'), 'TEST-5': red('Migration order: TEST'), 'TEST-6': red('TEST other tool'),
    'TEST-3': [...red('Migration order: TEST', 'TEST other name'), { context: JOB, state: 'success', description: 'Migration order: TEST' }] };
  const marks = [];
  const said = [];
  const api = { openPullRequests: () => [1, 2, 3, 4, 5, 6], head: (number) => heads[number](), statuses: (sha) => statuses[sha] ?? [],
    mark: (...mark) => marks.push(mark) };
  assert.equal(markAll(api, base, (line) => said.push(line)), false);
  assert.deepEqual(marks, [
    ['TEST-2', 'failure', 'Migration order: V7 is not above V10, the highest on the base branch. The next free number is V11.'],
    ['TEST-5', 'success', 'Migration order: every new migration is above the highest one on master.']]);
  assert.match(said[0], /pull request 1 was not checked: TEST no such ref/);
  assert.equal(markAll({ ...api, openPullRequests: () => [3] }, base, () => {}), true);
});

test('a file name of somebody else is no command in the log, and no part of the reason', () => {
  const said = [];
  const marks = [];
  const path = orchestrator('Vbad\n::error::TEST ##[error]TEST.sql');
  markAll({ openPullRequests: () => [1], head: () => ({ sha: 'TEST-1', paths: [path] }), statuses: () => [],
    mark: (...mark) => marks.push(mark) }, base, (line) => said.push(line));
  assert.equal(said[0].split('\n').length, 2);
  assert.ok(!said[0].includes('##['), said[0]);
  assert.equal(marks[0][2], 'Migration order: The name must be V<number>__<text>.sql, with at most 9 digits.');
});

test('the command passes a right branch, refuses a wrong one and names a missing option', () => {
  const root = mkdtempSync(join(tmpdir(), 'migration-order-'));
  try {
    const git = (...args) => execFileSync('git', ['-c', 'user.name=TEST', '-c', 'user.email=test@example.invalid', ...args],
      { cwd: root, encoding: 'utf8' }).trim();
    const commit = (path) => {
      mkdirSync(dirname(join(root, path)), { recursive: true });
      writeFileSync(join(root, path), 'SELECT 1;\n');
      git('add', '.');
      git('commit', '-q', '-m', 'TEST');
      return git('rev-parse', 'HEAD');
    };
    const tool = (...args) => spawnSync(process.execPath, [TOOL, ...args], { cwd: root, encoding: 'utf8' });
    git('init', '-q');
    const from = commit(orchestrator('V10__test.sql'));
    const right = commit(orchestrator('V11__test.sql'));
    const wrong = commit(orchestrator('V8__late.sql'));

    assert.equal(tool('check', '--base', from, '--head', right).status, 0);
    const refused = tool('check', '--base', from, '--head', wrong);
    assert.equal(refused.status, 1);
    assert.match(refused.stderr, /V8__late\.sql": V8 is not above V10/);
    assert.match(tool('check', '--head', right).stderr, /--base is missing/);
    assert.match(tool('check', '--base', '--head', right).stderr, /--base is missing/);
    assert.equal(tool('other').status, 2);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

test('a late second run of the workflow compares with the master of that moment', () => {
  const workflow = readFileSync(new URL('../../../.github/workflows/migration-order.yml', import.meta.url), 'utf8');
  assert.match(workflow, /^ +ref: master\b/m);
});

test('the status has the name of the job of ci.yml that holds the check', () => {
  const ci = readFileSync(new URL('../../../.github/workflows/ci.yml', import.meta.url), 'utf8').replace(/\r\n/g, '\n');
  const job = ci.split(/\n(?=  [a-z-]+:\n)/).find((each) => each.includes(`name: ${JOB}\n`));
  assert.match(job, /tools\/migrations\/order\.mjs check/);
});
