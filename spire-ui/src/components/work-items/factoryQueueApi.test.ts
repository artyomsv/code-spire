import { expect, it, vi } from 'vitest';
import * as auth from '../../auth';
import { getFactoryQueue } from './factoryQueueApi';

it('reads the queue', async () => {
  const queue = { slots: 1, inUse: 0, waiting: 0, workers: [{ arm: 'DOCKER', slots: 1, seenAt: '1970-01-01T00:00:00Z' }] };
  const read = vi.spyOn(auth, 'apiFetch').mockResolvedValue(Response.json(queue));
  expect(await getFactoryQueue()).toEqual(queue);
  expect(read).toHaveBeenCalledWith('/api/factory-queue');
});

it('fails when the server refuses', async () => {
  vi.spyOn(auth, 'apiFetch').mockResolvedValue(new Response('', { status: 503 }));
  await expect(getFactoryQueue()).rejects.toThrow('Failed to load the build slots');
});
