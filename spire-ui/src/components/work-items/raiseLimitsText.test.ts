import { expect, it } from 'vitest';
import { numbers, preview, used } from '../../test/raiseLimitsFixture';
import { adoptLabel, blockedText } from './raiseLimitsText';

it('names every profile, the ceiling and the admitted profile', () => {
  expect(adoptLabel(preview())).toBe('Use the limits of profile TEST-large v4 and ceiling TEST-team v2. This item was admitted with TEST-small v3.');
  expect(adoptLabel(preview({ admitted: { name: 'TEST-large', version: 4 } }))).toBe('Use the limits of profile TEST-large v4 and ceiling TEST-team v2.');
  expect(adoptLabel(preview({ admitted: null, profiles: [{ name: 'TEST-a', version: 1 }, { name: 'TEST-b', version: 2 }] })))
    .toBe('Use the lowest limits of profiles TEST-a v1 and TEST-b v2, and of ceiling TEST-team v2.');
});

it('sends the operator to every source that can hold a used-up limit', () => {
  const cost = preview({ limit: 'maxCostMillicents', used: { ...used, costMillicents: 2_000_000 } });
  expect(blockedText('maxCostMillicents', cost))
    .toBe('Cost is used up. A profile, the ceiling or the limits at admission can hold it. Raise it in each profile and ceiling that is too low first.');
});

it('sends the operator to the choice on screen when that frees the limit', () => {
  const cost = preview({ limit: 'maxCostMillicents', used: { ...used, costMillicents: 2_000_000 }, adopted: { ...numbers, maxCostMillicents: 2_000_001 } });
  expect(blockedText('maxCostMillicents', cost)).toBe('Cost is used up. Use the limits of the profile and the ceiling above.');
  expect(blockedText('maxRunsPerItem', preview())).toBe('Runs per item is used up. Add more builds.');
});
