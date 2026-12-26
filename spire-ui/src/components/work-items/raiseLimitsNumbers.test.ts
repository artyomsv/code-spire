import { expect, it } from 'vitest';
import { numbers, planPreview, preview, used } from '../../test/raiseLimitsFixture';
import { numbersAfter, raiseDecision } from './raiseLimitsNumbers';

it('stops at the largest exact number of a browser, as the server does', () => {
  const base = { ...numbers, maxRunsPerItem: Number.MAX_SAFE_INTEGER };
  expect(numbersAfter(base, planPreview(), 5).maxRunsPerItem).toBe(9_007_199_254_740_991);
  expect(numbersAfter({ ...base, maxRunsPerItem: 9_007_199_254_740_980 }, planPreview(), 5).maxRunsPerItem).toBe(9_007_199_254_740_985);
});

it('gives more repairs to a repair, counted from the used ones, and leaves the builds of the plan', () => {
  expect(numbersAfter(numbers, preview({ used: { ...used, repairs: 16 } }), 5)).toEqual({ ...numbers, maxRepairsPerItem: 21 });
  expect(numbersAfter(numbers, planPreview(), 5)).toEqual({ ...numbers, maxRunsPerItem: 20 });
});

const untouched = { adoptChoice: null, typedBuilds: null };
const zero = { ...numbers, maxRunsPerItem: 0 };

it.each([['a repair', preview], ['a build of the plan', planPreview]])('suggests no builds and the limits of the profile when the maximum is 0 before %s', (_, stop) => {
  const decision = raiseDecision(stop({ limit: 'maxRunsPerItem', stepsLeft: 7, now: zero, adopted: numbers, used: { ...used, runs: 3, repairs: 3 } }), untouched);
  expect(decision).toMatchObject({ buildsText: '0', isAdopted: true, after: numbers, blocked: [] });
});

it('counts used-up builds of the plan and used-up repairs only where they come next', () => {
  const none = { adoptChoice: null, typedBuilds: '0' };
  expect(raiseDecision(preview(), none).blocked).toEqual(['maxRepairsPerItem']);
  expect(raiseDecision(planPreview({ used }), none).blocked).toEqual(['maxRunsPerItem']);
  expect(raiseDecision(preview({ limit: 'maxRunsPerItem', now: zero, adopted: zero }), none).blocked).toEqual(['maxRunsPerItem', 'maxRepairsPerItem']);
});
