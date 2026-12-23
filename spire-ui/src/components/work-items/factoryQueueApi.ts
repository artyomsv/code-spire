import { throwResponse } from '../../api';
import { apiFetch } from '../../auth';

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
