import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { JOB, problems, recheck } from '../order.mjs';

const orchestrator = (name) => `spire-orchestrator/src/main/resources/db/migration/${name}`;
const worker = (name) => `spire-run-worker/src/main/resources/db/migration/${name}`;
const base = [orchestrator('V9__test.sql'), orchestrator('V10__test.sql'), worker('V3__test.sql'), 'README.md'];

test('a migration below the highest number of the base is refused, with the next free number', () => {
  const found = problems(base, [...base, orchestrator('V8__late.sql')]);
  assert.equal(found.length, 1);
  assert.match(found[0], /V8__late\.sql: V8 is not above V10/);
  assert.match(found[0], /next free number is V11/);
});

test('the same number as the highest is refused as well', () => {
  assert.equal(problems(base, [...base, orchestrator('V10__other.sql')]).length, 1);
});

test('a migration above it passes', () => {
  assert.deepEqual(problems(base, [...base, orchestrator('V11__test.sql')]), []);
});

test('each service is counted alone', () => {
  assert.deepEqual(problems(base, [...base, worker('V4__test.sql')]), []);
  assert.match(problems(base, [...base, worker('V2__test.sql')])[0], /V2 is not above V3.*V4\./);
  assert.deepEqual(problems(base, [...base, 'spire-new/src/main/resources/db/migration/V1__test.sql']), []);
});

test('several refused files get different numbers, and none that another new file has', () => {
  const found = problems(base, [...base, orchestrator('V7__b.sql'), orchestrator('V6__a.sql'), orchestrator('V11__c.sql')]);
  assert.match(found[0], /V6__a\.sql.*V12\.$/);
  assert.match(found[1], /V7__b\.sql.*V13\.$/);
});

test('a branch that is behind the base adds nothing, and an unreadable name is refused', () => {
  assert.deepEqual(problems(base, [orchestrator('V9__test.sql')]), []);
  assert.match(problems(base, [...base, orchestrator('V11_test.sql')])[0], /must be V<number>__<text>\.sql/);
});

function api(states, files) {
  const rerun = [];
  return {
    rerun,
    openPullRequests: () => Object.keys(files).map((number) => ({ number: Number(number), head: `TEST-${number}` })),
    newFiles: (number) => files[number],
    lastRun: (head) => (states[head].length > 1 ? states[head].shift() : states[head][0]),
    jobs: (id) => [{ id: id * 10 + 1, name: 'dashboard' }, { id: id * 10 + 2, name: JOB }],
    rerunJob: (id) => rerun.push(id),
  };
}

test('only the pull requests that are refused now are checked again, a running one after it ended', async () => {
  const done = (id) => ({ id, status: 'completed' });
  const calls = api({
    'TEST-1': [done(1)], 'TEST-2': [done(2)], 'TEST-3': [{ id: 3, status: 'in_progress' }, done(3)], 'TEST-4': [undefined],
  }, { 1: [orchestrator('V8__a.sql')], 2: [orchestrator('V11__b.sql')], 3: [orchestrator('V10__c.sql')], 4: [orchestrator('V7__d.sql')] });
  let waits = 0;
  assert.equal(await recheck(calls, base, { wait: async () => { waits++; }, log: () => {} }), true);
  assert.deepEqual(calls.rerun, [12, 32]);
  assert.equal(waits, 1);
});

test('a run that never ends is reported and not waited for without end', async () => {
  const calls = api({ 'TEST-1': [{ id: 1, status: 'in_progress' }] }, { 1: [orchestrator('V8__a.sql')] });
  const said = [];
  assert.equal(await recheck(calls, base, { wait: async () => {}, log: (line) => said.push(line) }), false);
  assert.match(said.at(-1), /not checked again: 1/);
});

test('ci.yml holds the job that is run again, with the check in it', () => {
  const ci = readFileSync(new URL('../../../.github/workflows/ci.yml', import.meta.url), 'utf8').replace(/\r\n/g, '\n');
  const job = ci.split(/\n(?=  [a-z-]+:\n)/).find((each) => each.includes(`name: ${JOB}\n`));
  assert.match(job, /tools\/migrations\/order\.mjs check/);
});
