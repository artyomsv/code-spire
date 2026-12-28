import { expect, it } from 'vitest';
import { costsOf, firstRepairAt, groupRuns, totalTime } from './runGroups';
import type { WorkItemRun } from './workItemTypes';
import type { ReviewFixView, StepRow } from './workPreparationApi';

const run = (runId: string, overrides: Partial<WorkItemRun> = {}): WorkItemRun =>
  ({ runId, kind: 'BUILD', cost: { millicents: 100 }, listCost: null, status: 'succeeded', generation: 2, stepIndex: null, ...overrides });
const step = (index: number): StepRow => ({ index, title: `TEST-step-${index + 1}`, state: 'passed', head: null, summaryState: null, summary: null });
const round = (runId: string, overrides: Partial<ReviewFixView> = {}): ReviewFixView => ({ id: `TEST-${runId}`, round: 3, pullRequest: 901, reviewedHead: 'b'.repeat(40),
  fixedHead: null, state: 'done', targetKind: 'findings', reason: null, note: null, targets: [], left: [], stillOpen: null, sameModel: false,
  createdAt: '1970-01-01T00:00:00Z', runId, verification: null, ...overrides });

const facts = (runs: WorkItemRun[], rounds: ReviewFixView[] = []) => ({ runs, generation: 2, steps: [step(0)], rounds, repairsFrom: null });
const shape = (runs: WorkItemRun[], rounds: ReviewFixView[] = []) =>
  groupRuns(facts(runs, rounds)).map(group => [group.title, group.rows.map(row => [row.run.runId, row.type, row.purpose])]);

it('puts every run in exactly one group, by what it was for', () => {
  const runs = [run('TEST-spec', { kind: 'SPEC' }), run('TEST-plan', { kind: 'PLAN' }), run('TEST-1', { stepIndex: 0 }), run('TEST-1-again', { stepIndex: 0 }),
    run('TEST-2', { stepIndex: 1 }), run('TEST-round'), run('TEST-land-fix'), run('TEST-fix', { kind: 'FIX' }), run('TEST-old', { generation: 1, stepIndex: 4 })];
  expect(shape(runs, [round('TEST-round')])).toEqual([
    ['Plan steps', [['TEST-1', 'Build step', '1. TEST-step-1'], ['TEST-1-again', 'Build step', '1. TEST-step-1'], ['TEST-2', 'Build step', 'Step 2']]],
    ['Repairs after review', [['TEST-round', 'Fix findings', 'Round 3'], ['TEST-land-fix', 'Fix', ''], ['TEST-fix', 'Fix', '']]],
    ['Specification and plan', [['TEST-spec', 'Specification', ''], ['TEST-plan', 'Plan', '']]],
    ['Earlier attempts', [['TEST-old', 'Build', 'Attempt 1, step 5']]],
  ]);
});

it.each([['checks', 'Fix checks'], ['conflict', 'Fix conflict']] as const)('names a round that repaired %s', (targetKind, words) => {
  expect(shape([run('TEST-round')], [round('TEST-round', { targetKind })])).toEqual([['Repairs after review', [['TEST-round', words, 'Round 3']]]]);
});

it('keeps an earlier attempt apart also when a round names its run', () => {
  expect(shape([run('TEST-round', { generation: 1 })], [round('TEST-round')])).toEqual([['Earlier attempts', [['TEST-round', 'Build', 'Attempt 1']]]]);
});

it('calls the runs of an item without a plan builds, also from a server that names no attempt', () => {
  const old = { runId: 'TEST-old-server', kind: 'BUILD', cost: { millicents: null }, listCost: null };
  expect(shape([run('TEST-build'), old])).toEqual([['Builds', [['TEST-build', 'Build', ''], ['TEST-old-server', 'Build', '']]]]);
});

const nothing = { apiCalls: 0, seatCalls: 0, listCostMillicents: 0, unlistedSeatCalls: 0, unpricedApiCalls: 0 };
const paid = (costMillicents: number, seatCost: Partial<typeof nothing>) => ({ paid: { costMillicents, seatCost: { ...nothing, ...seatCost } } });

it('adds up the known part of each cost and counts the calls without a price', () => {
  expect(costsOf([run('a', paid(100, { apiCalls: 2, unpricedApiCalls: 1 })), run('b', paid(0, { seatCalls: 1, listCostMillicents: 700, unlistedSeatCalls: 1 })), run('c', paid(0, {})),
    run('d', paid(5, { apiCalls: 1 }))])).toMatchObject({ costMillicents: 105,
    seatCost: { apiCalls: 3, unpricedApiCalls: 1, seatCalls: 1, unlistedSeatCalls: 1, listCostMillicents: 700 } });
});

it('gives no sum when an older server sends no parts', () => {
  expect(costsOf([run('a', paid(100, { apiCalls: 1 })), run('b')])).toBeUndefined();
});

it('keeps every run of a retried repair with its round, and the last one of an older server', () => {
  const runs = [run('TEST-first'), run('TEST-again')];
  const placed = [['Repairs after review', [['TEST-first', 'Fix findings', 'Round 3'], ['TEST-again', 'Fix findings', 'Round 3']]]];
  expect(shape(runs, [round('TEST-again', { runIds: ['TEST-first', 'TEST-again'] })])).toEqual(placed);
  expect(shape(runs, [round('TEST-again')])).toEqual([['Builds', [['TEST-first', 'Build', '']]], ['Repairs after review', [['TEST-again', 'Fix findings', 'Round 3']]]]);
});

it('adds up the working time, and gives none while a run has not ended', () => {
  const twelve = { startedAt: '1970-01-01T00:00:00Z', endedAt: '1970-01-01T00:12:03Z' };
  const later = { startedAt: '1970-01-02T00:00:00Z', endedAt: '1970-01-02T00:01:00Z' };
  expect(totalTime([run('a', twelve), run('b', later)])).toBe('13 min');
  expect(totalTime([run('a', twelve), run('b', { ...later, endedAt: null })])).toBe('—');
  expect(totalTime([])).toBe('—');
});

it('says Passed for the last run of a passed step only', () => {
  const held = { stepIndex: 0, status: 'awaiting_delivery' };
  const [steps] = groupRuns(facts([run('TEST-first', held), run('TEST-again', held), run('TEST-other', { ...held, stepIndex: 1 })]));
  expect(steps.rows.map(row => row.outcome?.label)).toEqual(['Built', 'Passed', 'Built']);
});

it('says what a round had to fix', () => {
  const target = (number: number, key: string) => ({ number, key, severity: 'BLOCKER', location: 'TEST', message: 'TEST', threadRef: null, blocking: true });
  expect(shape([run('TEST-round')], [round('TEST-round', { targetKind: 'checks', targets: [target(1, 'check:1'), target(2, 'check:2'), target(3, 'conflict')] })]))
    .toEqual([['Repairs after review', [['TEST-round', 'Fix checks', 'Round 3: 2 failed checks, 1 conflict']]]]);
});

it('takes only a request for a repair of this attempt as the start of the repairs', () => {
  const event = (type: string, hour: number, generation = 2) => ({ type, generation, occurredAt: `1970-01-01T0${hour}:00:00Z` });
  const before = [event('REVIEW_FIX_REQUESTED', 1, 1), event('PHASE_STARTED', 2), event('REVIEW_FIX_HANDED', 3)];
  expect(firstRepairAt(before, 2)).toBeNull();
  expect(firstRepairAt([...before, event('LAND_FIX_REQUESTED', 4), event('REVIEW_FIX_REQUESTED', 5)], 2)).toBe('1970-01-01T04:00:00Z');
});
