import { throwResponse } from '../../api';
import { apiFetch } from '../../auth';

/** An item's place in the line for a build slot. `reason` is `waiting_for_slot`, `no_run_worker` or `held_on_another_host`; a newer server may send another. */
export interface QueuePlace {
  position: number;
  waiting: number;
  reason: string;
}

/** One run worker that reported in the last 90 seconds. */
export interface QueueWorker {
  readonly arm: string;
  readonly slots: number;
  readonly seenAt: string;
}

/** The build slots and the line for them. `slots` is null when no run worker ever reported: nothing waits then. */
export interface FactoryQueue {
  readonly slots: number | null;
  readonly inUse: number;
  readonly waiting: number;
  readonly workers: readonly QueueWorker[];
}

export async function getFactoryQueue(): Promise<FactoryQueue> {
  const response = await apiFetch('/api/factory-queue');
  if (!response.ok) return throwResponse(response, 'Failed to load the build slots');
  return response.json();
}
