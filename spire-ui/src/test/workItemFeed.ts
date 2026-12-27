import { vi } from 'vitest';
import * as queueApi from '../components/work-items/factoryQueueApi';
import { FakeSocket } from './fakeSocket';

/** What every screen with work items starts from: a fake change feed, and no run worker, so the list's head shows no slots. */
export function mockFeedAndQueue() {
  vi.spyOn(queueApi, 'getFactoryQueue').mockResolvedValue({ slots: null, inUse: 0, waiting: 0, workers: [] });
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
}
