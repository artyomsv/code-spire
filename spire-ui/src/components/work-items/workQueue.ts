import type { QueuePlace } from '../../api';
import type { FactoryQueue } from './factoryQueueApi';

/**
 * The words for work that waits for a build slot. The list, the detail and the journey strip take them from here, so
 * they cannot disagree.
 */

interface Queued {
  workflowStatus: string;
  queue?: QueuePlace | null;
}

/**
 * The place of an item that waits for a slot, or null. Only an active item can wait for one: the server reads the line
 * and the item one after the other, so an item that just stopped can still carry its old place.
 */
export function queuePlace(item: Queued): QueuePlace | null {
  return item.workflowStatus === 'active' ? item.queue ?? null : null;
}

/** 1st, 2nd, 3rd, 4th, 11th, 12th, 13th, 21st. */
export function ordinal(value: number): string {
  const teens = value % 100;
  if (teens >= 11 && teens <= 13) return `${value}th`;
  switch (value % 10) {
    case 1: return `${value}st`;
    case 2: return `${value}nd`;
    case 3: return `${value}rd`;
    default: return `${value}th`;
  }
}

/** What the item waits for and where it stands. A reason this dashboard does not know is named, not guessed. */
export function queueText(place: QueuePlace): string {
  const line = `${ordinal(place.position)} of ${place.waiting}`;
  switch (place.reason) {
    case 'waiting_for_slot': return `Waiting for a slot, ${line}`;
    case 'no_run_worker': return `Waiting for a run worker, ${line}`;
    default: return `Waiting (${place.reason}), ${line}`;
  }
}

/** What has to happen before the work starts, and what a person can check. */
export function queueHint(place: QueuePlace): string {
  switch (place.reason) {
    case 'waiting_for_slot': return 'It starts by itself when a build slot is free and its turn comes. Its place can change.';
    case 'no_run_worker': return 'No run worker takes factory work now. Check that a run worker is running and that its build lane is on'
      + ' (SPIRE_RUN_BUILD_LANE). The work then starts by itself.';
    default: return 'It has not started yet. This dashboard does not know the reason that the server gave.';
  }
}

/** The line in the list's head; null when no run worker ever reported, because nothing waits for a slot then. */
export function slotsText({ slots, inUse, waiting }: Pick<FactoryQueue, 'slots' | 'inUse' | 'waiting'>): string | null {
  if (typeof slots !== 'number') return null;
  if (slots === 0) return `No run worker takes factory work now, ${waiting} waiting`;
  return `${inUse} of ${slots} build ${slots === 1 ? 'slot' : 'slots'} in use, ${waiting} waiting`;
}
