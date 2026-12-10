import { expect, it } from 'vitest';
import { opensAbove } from './Tooltip';

// A trigger near the bottom of an 800 px window: the review's case (PR #530).
it('opens above a trigger with too little room below and more above', () => {
  expect(opensAbove({ top: 780, bottom: 796 }, 800)).toBe(true);
});

it('opens below a trigger with room below', () => {
  expect(opensAbove({ top: 100, bottom: 116 }, 800)).toBe(false);
});

it('stays below when there is even less room above', () => {
  expect(opensAbove({ top: 10, bottom: 26 }, 60)).toBe(false);
});

it('stays below with no window to measure', () => {
  expect(opensAbove({ top: 780, bottom: 796 }, 0)).toBe(false);
});
