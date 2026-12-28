import { expect, it } from 'vitest';
import { costsOf, groupRuns, runState } from './runGroups';
import type { WorkItemRun } from './workItemTypes';
import type { ReviewFixView, StepRow } from './workPreparationApi';

const run = (runId: string, overrides: Partial<WorkItemRun> = {}): WorkItemRun =>
  ({ runId, kind: 'BUILD', cost: { millicents: 100 }, listCost: null, status: 'succeeded', generation: 2, stepIndex: null, ...overrides });
const step = (index: number): StepRow => ({ index, title: `TEST-step-${index + 1}`, state: 'passed', head: null, summaryState: null, summary: null });
const round = (runId: string, overrides: Partial<ReviewFixView> = {}): ReviewFixView => ({ id: `TEST-${runId}`, round: 3, pullRequest: 901, reviewedHead: 'b'.repeat(40),
  fixedHead: null, state: 'done', targetKind: 'findings', reason: null, note: null, targets: [], left: [], stillOpen: null, sameModel: false,
  createdAt: '1970-01-01T00:00:00Z', runId, verification: null, ...overrides });

const facts = (runs: WorkItemRun[], rounds: ReviewFixView[] = []) => ({ runs, generation: 2, steps: [step(0)], rounds });
const shape = (runs: WorkItemRun[], rounds: ReviewFixView[] = []) =>
  groupRuns(facts(runs, rounds)).map(group => [group.title, group.rows.map(row => [row.run.runId, row.type, row.purpose])]);

it('puts every run in exactly one group, by what it was for', () => {
  const runs = [run('TEST-spec', { kind: 'SPEC' }), run('TEST-plan', { kind: 'PLAN' }), run('TEST-1', { stepIndex: 0 }), run('TEST-1-again', { stepIndex: 0 }),
    run('TEST-2', { stepIndex: 1 }), run('TEST-round'), run('TEST-land-fix'), run('TEST-fix', { kind: 'FIX' }), run('TEST-old', { generation: 1, stepIndex: 4 })];
  expect(shape(runs, [round('TEST-round')])).toEqual([
    ['Plan steps', [['TEST-1', 'Build', '1. TEST-step-1'], ['TEST-1-again', 'Build', '1. TEST-step-1'], ['TEST-2', 'Build', 'Step 2']]],
    ['Repairs after the build', [['TEST-round', 'Fix findings', 'Round 3'], ['TEST-land-fix', 'Fix', ''], ['TEST-fix', 'Fix', '']]],
    ['Specification and plan', [['TEST-spec', 'Specification', ''], ['TEST-plan', 'Plan', '']]],
    ['Earlier attempts', [['TEST-old', 'Build', 'Attempt 1, step 5']]],
  ]);
});

it.each([['checks', 'Fix checks'], ['conflict', 'Fix conflict']] as const)('names a round that repaired %s', (targetKind, words) => {
  expect(shape([run('TEST-round')], [round('TEST-round', { targetKind })])).toEqual([['Repairs after the build', [['TEST-round', words, 'Round 3']]]]);
});

it('keeps an earlier attempt apart also when a round names its run', () => {
  expect(shape([run('TEST-round', { generation: 1 })], [round('TEST-round')])).toEqual([['Earlier attempts', [['TEST-round', 'Build', 'Attempt 1']]]]);
});

it('calls the runs of an item without a plan builds, also from a server that names no attempt', () => {
  const old = { runId: 'TEST-old-server', kind: 'BUILD', cost: { millicents: null }, listCost: null };
  expect(shape([run('TEST-build'), old])).toEqual([['Builds', [['TEST-build', 'Build', ''], ['TEST-old-server', 'Build', '']]]]);
});

it('adds up what each payer paid and counts a price that is not known', () => {
  const seat = (amount: number | null) => ({ cost: { millicents: 0 }, listCost: { millicents: amount } });
  expect(costsOf([run('a'), run('b', { cost: { millicents: null } }), run('c', seat(700)), run('d', seat(null))])).toMatchObject({ costMillicents: 100,
    seatCost: { apiCalls: 2, unpricedApiCalls: 1, seatCalls: 2, unlistedSeatCalls: 1, listCostMillicents: 700 } });
});

it('gives a run of unknown cost beside seats alone to the seat, and does not count work that still runs', () => {
  const seat = run('a', { cost: { millicents: 0 }, listCost: { millicents: 700 } });
  const unknown = run('b', { status: 'failed', cost: { millicents: null } });
  const running = run('c', { status: 'running', cost: { millicents: null } });
  expect(costsOf([seat, unknown, running]).seatCost).toEqual({ apiCalls: 0, unpricedApiCalls: 0, seatCalls: 2, unlistedSeatCalls: 1, listCostMillicents: 700 });
});

it('counts no missing price for a run that ended before it could call a model', () => {
  const early = run('b', { status: 'failed', cost: { millicents: null }, charged: false });
  expect(costsOf([run('a'), early]).seatCost).toMatchObject({ apiCalls: 1, unpricedApiCalls: 0 });
  expect(costsOf([run('a'), { ...early, charged: true }]).seatCost).toMatchObject({ apiCalls: 2, unpricedApiCalls: 1 });
});

it('says Built for a build that waits for its delivery, and names a status it does not know', () => {
  expect(runState('awaiting_delivery')).toEqual({ label: 'Built', pill: 'completed' });
  expect(runState('failed')?.label).toBe('Failed');
  expect(runState('TEST-new')?.label).toBe('Unknown (TEST-new)');
  expect(runState(undefined)).toBeNull();
});
