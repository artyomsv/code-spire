import { expect, it } from 'vitest';
import { numbers, planPreview, preview, used } from '../../test/raiseLimitsFixture';
import { adoptLabel, blockedText, raiseSubtitle } from './raiseLimitsText';

it('names every profile, the ceiling and the admitted profile', () => {
  expect(adoptLabel(preview())).toBe('Use the limits of profile TEST-large v4 and ceiling TEST-team v2. This item was admitted with TEST-small v3.');
  expect(adoptLabel(preview({ admitted: { name: 'TEST-large', version: 4 } }))).toBe('Use the limits of profile TEST-large v4 and ceiling TEST-team v2.');
  expect(adoptLabel(preview({ admitted: null, profiles: [{ name: 'TEST-a', version: 1 }, { name: 'TEST-b', version: 2 }] })))
    .toBe('Use the lowest limits of profiles TEST-a v1 and TEST-b v2, and of ceiling TEST-team v2.');
});

it('sends the operator to every source that can hold a used-up limit', () => {
  const cost = preview({ limit: 'maxCostMillicents', used: { ...used, costMillicents: 2_000_000 } });
  expect(blockedText('maxCostMillicents', cost, cost.now))
    .toBe('Cost is used up. A profile, the ceiling or the limits at admission can hold it. Raise it in each profile and ceiling that is too low first.');
});

it('sends the operator to the choice on screen when that frees the limit', () => {
  const cost = preview({ limit: 'maxCostMillicents', used: { ...used, costMillicents: 2_000_000 }, adopted: { ...numbers, maxCostMillicents: 2_000_001 } });
  expect(blockedText('maxCostMillicents', cost, cost.now)).toBe('Cost is used up. Use the limits of the profile and the ceiling above.');
  expect(blockedText('maxRunsPerItem', planPreview(), numbers)).toBe('Builds of the plan are used up. Add more builds.');
  expect(blockedText('maxRepairsPerItem', preview(), numbers)).toBe('Repairs per item are used up. Add more repairs.');
});

it('never asks for more builds while the maximum is 0', () => {
  const zero = { ...numbers, maxRunsPerItem: 0 };
  const start = 'The limit for builds of the plan is 0, which stops every build, repairs too.';
  const low = planPreview({ now: zero, adopted: { ...numbers, maxRunsPerItem: 5 } });
  expect(blockedText('maxRunsPerItem', planPreview({ now: zero, adopted: zero }), zero)).toContain(`${start} A profile, the ceiling`);
  expect(blockedText('maxRunsPerItem', low, zero)).toBe(`${start} Use the limits of the profile and the ceiling above.`);
  // With the profile's 5 the 15 used builds are the obstacle, and there more builds help.
  expect(blockedText('maxRunsPerItem', low, low.adopted)).toBe('Builds of the plan are used up. Add more builds.');
  expect(raiseSubtitle(low)).toBe('This item stopped: the limit for builds of the plan is 0, which stops every build, repairs too.');
});
