import { expect, it } from 'vitest';
import { journeyCells, rowReason } from './workJourney';
import { ordinal, queueHint, queuePlace, queueText, slotsText } from './workQueue';

const place = (reason = 'waiting_for_slot', position = 3) => ({ position, waiting: 5, reason });

it('writes a position as an ordinal, the teens included', () => {
  expect([1, 2, 3, 4, 10, 11, 12, 13, 14, 21, 22, 23, 101, 111, 112, 113, 121].map(ordinal)).toEqual(['1st', '2nd', '3rd', '4th', '10th',
    '11th', '12th', '13th', '14th', '21st', '22nd', '23rd', '101st', '111th', '112th', '113th', '121st']);
});

it('says what the item waits for and where it stands, for each reason', () => {
  expect(queueText(place())).toBe('Waiting for a slot, 3rd of 5');
  expect(queueText(place('no_run_worker'))).toBe('Waiting for a run worker, 3rd of 5');
  expect(queueText(place('held_on_another_host'))).toBe('Waiting for the host that has its build, 3rd of 5');
  expect(queueText(place('TEST-future'))).toBe('Waiting (TEST-future), 3rd of 5');
});

it('says what has to happen, and what to check when no worker takes the work', () => {
  expect(queueHint(place())).toMatch(/^It starts by itself when a build slot is free/);
  expect(queueHint(place('no_run_worker'))).toMatch(/Check that a run worker is running.*SPIRE_RUN_BUILD_LANE/);
  expect(queueHint(place('held_on_another_host'))).toMatch(/can read the finished build takes work now\. .*SPIRE_RUN_TOPIC_PARTITIONS.*new name/);
  expect(queueHint(place('TEST-future'))).toMatch(/does not know the reason/);
});

// The waiting row of an item that just stopped stays in the line until the next pass refuses it.
it('gives a place to an active item only', () => {
  expect(queuePlace({ workflowStatus: 'active', queue: place() })).toEqual(place());
  expect(queuePlace({ workflowStatus: 'stopped', queue: place() })).toBeNull();
  expect(queuePlace({ workflowStatus: 'active', queue: null })).toBeNull();
  expect(queuePlace({ workflowStatus: 'active' })).toBeNull();
});

it('draws an item that waits for a slot as queued, never as running or done', () => {
  const item = { phase: 'build', workflowStatus: 'active', effectiveModes: {} };
  expect(journeyCells({ ...item, queue: place() })[3]).toBe('now-queued');
  expect(journeyCells({ ...item, queue: place('TEST-future') })[3]).toBe('now-queued');
  expect(journeyCells({ ...item, queue: null })[3]).toBe('now-running');
});

it('gives the wait as the reason of a row, and the workflow reason without one', () => {
  const row = { workflowStatus: 'active', reason: 'phase_started', preparationHealth: null };
  expect(rowReason({ ...row, queue: place() })).toBe(queueHint(place()));
  expect(rowReason({ ...row, queue: null })).toBe('This phase has started.');
});

it('says how full the slots are, one or many', () => {
  expect(slotsText({ slots: 3, inUse: 2, waiting: 5 })).toBe('2 of 3 build slots in use, 5 waiting');
  expect(slotsText({ slots: 1, inUse: 1, waiting: 0 })).toBe('1 of 1 build slot in use, 0 waiting');
  // A /fix takes no turn, so more can run than there are slots.
  expect(slotsText({ slots: 1, inUse: 2, waiting: 1 })).toBe('2 of 1 build slot in use, 1 waiting');
});

it('says that no worker takes work when the known ones give no slot, and nothing when none is known', () => {
  expect(slotsText({ slots: 0, inUse: 1, waiting: 2 })).toBe('No run worker takes factory work now, 2 waiting');
  expect(slotsText({ slots: null, inUse: 1, waiting: 2 })).toBeNull();
});
