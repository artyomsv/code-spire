import { expect, it } from 'vitest';
import { pushesOf } from './pushes';
import type { DeliveredPush } from './workItemDetailTypes';
import type { ReviewFixView } from './workPreparationApi';

const sha = (letter: string) => letter.repeat(40);
const AT = '1970-01-01T00:00:00Z';
const push = (head: string, overrides: Partial<DeliveredPush> = {}): DeliveredPush => ({ head, runId: 'TEST-run', kind: 'BUILD', request: null, at: AT, landFix: null, ...overrides });
const repair = (head: string, request: string) => push(head, { kind: 'REVIEW_FIX', request });
const round = (number: number, reviewedHead: string, overrides: Partial<ReviewFixView> = {}): ReviewFixView => ({ id: `TEST-${number}`, round: number,
  pullRequest: 901, reviewedHead, fixedHead: null, state: 'done', targetKind: 'findings', reason: null, note: null, targets: [], left: [], stillOpen: null, sameModel: false,
  createdAt: AT, runId: null, verification: null, ...overrides });
const lines = (pushes: DeliveredPush[], rounds: ReviewFixView[] = []) => pushesOf(pushes, rounds).map(row => `${row.head[0]} ${row.what} ${row.result?.label ?? null}`);

it('names each push after what asked for it, and says how it ended', () => {
  expect(lines([push(sha('a')), repair(sha('b'), 'TEST-1'), repair(sha('c'), 'TEST-2')],
    [round(1, sha('a'), { state: 'ci_failed' }), round(2, sha('b'), { targetKind: 'checks', state: 'conflicted' })]))
    .toEqual(['a Build Reviewed', 'b Repair round 1 CI failed', 'c Repair round 2 Conflicted with its base']);
});

it('counts what a round had to repair, and the plan steps of the first build', () => {
  const targets = [1, 2, 3, 4].map(number => ({ number, key: `TEST-${number}`, severity: 'BLOCKER', location: 'TEST', message: 'TEST', threadRef: null, blocking: true }));
  const rounds = [round(1, sha('a'), { targetKind: 'checks', targets }), round(2, sha('b'), { targets: targets.slice(0, 1) })];
  const words = (planSteps?: number) => pushesOf([push(sha('a'), { planSteps }), repair(sha('b'), 'TEST-1'), repair(sha('c'), 'TEST-2')], rounds).map(row => row.what);
  expect(words(6)).toEqual(['6 plan steps', 'Repair round 1: 4 failed checks', 'Repair round 2: 1 finding']);
  expect(words()[0]).toBe('Build');
});

it('gives a push without an outcome yet none, also while its round still runs', () => {
  expect(lines([push(sha('a')), repair(sha('b'), 'TEST-1')], [round(1, sha('a'), { targetKind: 'conflict', state: 'fixing' })]))
    .toEqual(['a Build Conflicted with its base', 'b Repair round 1 null']);
});

it('takes the outcome of a land fix from the round after it', () => {
  const landFix = push(sha('b'), { kind: 'LAND_FIX' });
  expect(lines([landFix])).toEqual(['b Land fix null']);
  expect(lines([landFix], [round(1, sha('b'), { targetKind: 'checks' })])).toEqual(['b Land fix CI failed']);
});

it('lists a repair whose round is not known', () => {
  expect(lines([repair(sha('b'), 'TEST-1')])).toEqual(['b Repair null']);
});

it('takes the round that still counts when an earlier one for the same commit was set aside', () => {
  const setAside = round(1, sha('a'), { targetKind: 'checks', superseded: true });
  const newer = round(2, sha('a'), { targetKind: 'conflict' });
  expect(lines([push(sha('a'))], [setAside, newer])).toEqual(['a Build Conflicted with its base']);
  expect(lines([push(sha('a'))], [newer, { ...setAside, superseded: false }, { ...setAside, targetKind: 'findings' }])).toEqual(['a Build Conflicted with its base']);
  expect(lines([push(sha('a'))], [setAside, { ...newer, superseded: true }])).toEqual(['a Build Conflicted with its base']);
});

it.each([['land_checks_failed', 'CI failed'], ['land_conflict', 'Conflicted with its base'], ['land_branch_behind', 'Behind its base'], ['TEST-other', 'null']])(
  'says of a head that needed a land fix for %s: %s', (landFix, words) => {
    expect(lines([push(sha('a'), { landFix })])).toEqual([`a Build ${words}`]);
  });
