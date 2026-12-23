import { act, render } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { vi } from 'vitest';
import * as api from '../api';
import type { WorkItemSummary } from '../api';
import * as auth from '../auth';
import * as queueApi from '../components/work-items/factoryQueueApi';
import WorkItems from '../components/work-items/WorkItems';
import { FakeSocket } from './fakeSocket';
import { queryWrapper } from './queryWrapper';

/** What every Work items list test starts from: no repository choices, no ticket titles, no run worker and a fake change feed. */
export function mockListReads() {
  vi.spyOn(api, 'getWorkItemRepositories').mockResolvedValue([]);
  vi.spyOn(api, 'getWorkItemTracker').mockRejectedValue(new Error('TEST-no tracker in list tests'));
  vi.spyOn(queueApi, 'getFactoryQueue').mockResolvedValue({ slots: null, inUse: 0, waiting: 0, workers: [] });
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
}

export function showList(address = '/') {
  return render(<MemoryRouter initialEntries={[address]}><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
}

export const SIGNED_IN: auth.Me = { authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] };

export function item(index = 0): WorkItemSummary {
  return { id: `TEST-item-${index}`, sourceId: 'TEST-source', repositoryId: 'TEST-repository',
    repository: 'TEST-owner/TEST-repo', issueKey: `TEST-${index}`, trackerUrl: `https://github.example.test/TEST/repo/issues/${index}`,
    generation: 1, phase: 'spec', workflowStatus: 'awaiting_input', reason: 'A specification is required.',
    profile: { id: 'TEST-profile', name: 'TEST-suggest', version: 1 }, revision: 1, updatedAt: '2026-09-13T12:00:00Z' };
}

export const listOf = (...rows: WorkItemSummary[]) => ({ items: rows, total: rows.length, offset: 0, limit: 50 });

export function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason: Error) => void;
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no; });
  return { promise, resolve, reject };
}

/** The feed drops while the session is fine, so the hook reports it down and reconnects after 1.5 s. */
export async function dropFeed() {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(auth, 'ensureServiceSessions').mockResolvedValue(false);
  await act(async () => FakeSocket.latest.onclose?.({ code: 1006, reason: '' }));
}
