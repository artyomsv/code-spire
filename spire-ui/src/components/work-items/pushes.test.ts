import { expect, it } from 'vitest';
import { pushesOf, type PushFacts } from './pushes';
import type { WorkItemRun } from './workItemTypes';
import type { ReviewFixView, StepRow, WorkExecution } from './workPreparationApi';

const sha = (letter: string) => letter.repeat(40);
const run = (runId: string, minute: number, overrides: Partial<WorkItemRun> = {}): WorkItemRun => ({ runId, kind: 'BUILD', cost: { millicents: 0 }, listCost: null,
  status: 'succeeded', generation: 2, stepIndex: null, endedAt: `1970-01-01T00:0${minute}:00Z`, ...overrides });
const step = (index: number, head: string | null, state: StepRow['state'] = 'passed'): StepRow => ({ index, title: 'TEST-step', state, head, summaryState: null, summary: null });
const round = (number: number, reviewedHead: string, fixedHead: string | null, overrides: Partial<ReviewFixView> = {}): ReviewFixView => ({ id: `TEST-${number}`, round: number,
  pullRequest: 901, reviewedHead, fixedHead, state: 'done', targetKind: 'findings', reason: null, note: null, targets: [], left: [], stillOpen: null, sameModel: false,
  createdAt: '1970-01-01T00:00:00Z', runId: `TEST-round-${number}`, verification: null, ...overrides });
const execution = (head: string, overrides: Partial<WorkExecution> = {}): WorkExecution => ({ runId: 'TEST-last', head, verificationAttempt: null, reviewId: null,
  build: { workItemId: 'TEST-item', generation: 2, buildAttemptId: 'TEST-attempt', preparationBinding: 'TEST' }, pullRequest: { number: 901, url: 'https://forge.example.test/901', draft: null }, ...overrides });
const pushes = (facts: Partial<PushFacts>) => pushesOf({ steps: [], rounds: [], runs: [], generation: 2, execution: null, landFixes: 0, ...facts });

it('starts with the last built step of the plan, then each round that pushed', () => {
  const runs = [run('TEST-old', 1, { generation: 1, stepIndex: 1 }), run('TEST-1', 2, { stepIndex: 0 }), run('TEST-2', 3, { stepIndex: 1 }), run('TEST-round-1', 4), run('TEST-round-2', 5)];
  expect(pushes({ steps: [step(0, sha('a')), step(1, sha('b')), step(2, sha('b'), 'empty')], runs,
    rounds: [round(1, sha('b'), sha('c'), { state: 'ci_failed' }), round(2, sha('c'), sha('d'), { targetKind: 'checks', state: 'conflicted' }), round(3, sha('d'), null, { state: 'handed' })] })).toEqual([
    { head: sha('b'), what: '2 plan steps', at: '1970-01-01T00:03:00Z', result: 'reviewed' },
    { head: sha('c'), what: 'Round 1: findings', at: '1970-01-01T00:04:00Z', result: 'ci_failed' },
    { head: sha('d'), what: 'Round 2: checks', at: '1970-01-01T00:05:00Z', result: 'conflicted' },
  ]);
});

it('names the only build of an item without plan steps, also after a round replaced its commit', () => {
  const runs = [run('TEST-first', 1), run('TEST-round-1', 2)];
  expect(pushes({ runs, execution: execution(sha('a')) })).toEqual([{ head: sha('a'), what: 'First build', at: '1970-01-01T00:01:00Z', result: null }]);
  expect(pushes({ runs, execution: execution(sha('b')), rounds: [round(1, sha('a'), sha('b'), { targetKind: 'checks' })] }).map(push => [push.head, push.what, push.result]))
    .toEqual([[sha('a'), 'First build', 'ci_failed'], [sha('b'), 'Round 1: checks', 'reviewed']]);
});

it('says of a land fix only what the newest build proves', () => {
  const runs = [run('TEST-first', 1), run('TEST-last', 2)];
  expect(pushes({ runs, landFixes: 1, execution: execution(sha('b')) })).toEqual([{ head: sha('b'), what: 'Land fix', at: '1970-01-01T00:02:00Z', result: null }]);
  expect(pushes({ steps: [step(0, sha('a'))], landFixes: 1, execution: execution(sha('a')) }).map(push => push.what)).toEqual(['1 plan step']);
});

it('counts no build that is not delivered, and none of another attempt', () => {
  expect(pushes({ execution: execution(sha('a'), { pullRequest: null }) })).toEqual([]);
  expect(pushes({ landFixes: 1, execution: execution(sha('a'), { pullRequest: null }) })).toEqual([]);
  const other = execution(sha('a'));
  const earlier = { ...other, build: { ...other.build, generation: 1 } };
  expect(pushes({ landFixes: 1, execution: earlier })).toEqual([]);
  expect(pushes({ execution: earlier })).toEqual([]);
});
