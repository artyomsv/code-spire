import { expect, it } from 'vitest';
import { numbers } from '../../test/raiseLimitsFixture';
import { numbersAfter } from './raiseLimitsNumbers';

it('stops at the largest exact number of a browser, as the server does', () => {
  const base = { ...numbers, maxRunsPerItem: Number.MAX_SAFE_INTEGER };
  expect(numbersAfter(base, 15, 5).maxRunsPerItem).toBe(9_007_199_254_740_991);
  expect(numbersAfter({ ...base, maxRunsPerItem: 9_007_199_254_740_980 }, 15, 5).maxRunsPerItem).toBe(9_007_199_254_740_985);
});
