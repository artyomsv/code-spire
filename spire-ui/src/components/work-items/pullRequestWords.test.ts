import { expect, it } from 'vitest';
import { checkParts, shortChecks } from './pullRequestWords';

const checks = (overrides: object = {}) => ({ state: 'PENDING', done: 28, total: 33, failed: 0, inconclusive: 0, ...overrides });

it('splits the checks into parts that add up to the total', () => {
  const parts = checkParts(checks({ failed: 3, inconclusive: 2 }));
  expect(parts).toEqual([{ kind: 'passed', count: 23 }, { kind: 'inconclusive', count: 2 }, { kind: 'failed', count: 3 }, { kind: 'running', count: 5 }]);
  expect(parts?.reduce((sum, { count }) => sum + count, 0)).toBe(33);
  expect(checkParts(checks())).toEqual([{ kind: 'passed', count: 28 }, { kind: 'running', count: 5 }]);
});

it.each([['not all were read', { state: 'INCOMPLETE' }], ['more failed than the server names', { failed: 20 }], ['there is none', { done: 0, total: 0 }]])(
  'draws no parts when %s', (_, overrides) => {
    expect(checkParts(checks(overrides))).toBeNull();
  });

it.each([
  [{}, '28 of 33 checks passed', 'iris'],
  [{ failed: 2 }, '2 of 33 checks failed', 'crit'],
  [{ state: 'PASSED', done: 33 }, '33 of 33 checks passed', 'good'],
  [{ state: 'PASSED', done: 33, inconclusive: 1 }, '32 of 33 checks passed', 'good'],
  [{ state: 'PASSED', done: 1, total: 1, inconclusive: 1 }, '0 of 1 checks passed', 'muted'],
  [{ state: 'PASSED', done: 0, total: 0 }, 'No checks', 'muted'],
  [{ failed: 20 }, '20 or more of 33 checks failed', 'crit'],
  [{ state: 'INCOMPLETE' }, 'Not all checks could be read', 'muted'],
])('says %o in short', (overrides, label, tone) => {
  expect(shortChecks(checks(overrides))).toEqual({ label, tone });
});
