import { expect, it } from 'vitest';
import { runOutcome } from './runOutcome';

const left = { left: [{ number: 1, reason: 'TEST' }] };

it.each([
  ['succeeded', {}, 'Passed', 'good'],
  ['awaiting_delivery', { isStepPassed: true }, 'Passed', 'good'],
  // The checks have not said anything yet.
  ['awaiting_delivery', {}, 'Built', 'muted'],
  ['push_gate_refused', {}, 'Push refused', 'crit'],
  ['cancelled', { round: left }, 'Not all fixed', 'warn'],
  ['cancelled', { round: { left: [] } }, 'Cancelled', 'muted'],
  ['failed', { isStepPassed: true }, 'Failed', 'crit'],
] as const)('says how a run ended: %s %j', (status, purpose, label, tone) => {
  expect(runOutcome({ status }, purpose as Parameters<typeof runOutcome>[1])).toEqual({ label, tone });
});

it('says nothing for an older server', () => {
  expect(runOutcome({})).toBeNull();
});
