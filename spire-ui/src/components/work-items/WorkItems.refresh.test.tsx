import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import type { WorkItemSummary } from '../../api';
import * as auth from '../../auth';
import * as sourcesApi from './workSourcesApi';
import { FakeSocket } from '../../test/fakeSocket';
import { SIGNED_IN, dropFeed, item, listOf, mockListReads, showList } from '../../test/workItemsList';

// How the list is read again: the Refresh button, a requested tracker scan and the change feed.
beforeEach(mockListReads);

it('shows a list failure and recovers when refreshed', async () => {
  vi.spyOn(api, 'getWorkItems').mockRejectedValueOnce(new Error('TEST-list failure'))
    .mockResolvedValue({ items: [item()], total: 1, offset: 0, limit: 50 });
  showList();
  expect(await screen.findByRole('alert')).toHaveTextContent('TEST-list failure');
  fireEvent.click(screen.getByRole('button', { name: 'Refresh work items' }));
  await screen.findByText('TEST-0');
  await waitFor(() => expect(screen.queryByRole('alert')).toBeNull());
});

it('says the list is stale when a re-read fails, and keeps the rows', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValueOnce({ items: [item()], total: 1, offset: 0, limit: 50 }).mockRejectedValueOnce(new Error('TEST-list outage'));
  showList();
  fireEvent.click(await screen.findByRole('button', { name: 'Refresh work items' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('TEST-list outage');
  expect(screen.getByText('TEST-0')).toBeInTheDocument();
  expect(screen.getByText(/^Not updated since /)).toBeInTheDocument();
});

function source(id: string, enabled = true): sourcesApi.WorkSource {
  return { id, name: `${id} name`, type: 'GITHUB', origin: 'https://github.example.test', projectId: 'TEST-project', scope: 'TEST-owner/TEST-repo',
    repositoryId: 'TEST-repository', accountId: 'TEST-account', enabled, configuredEnabled: enabled, version: { source: 1, account: 1, repository: 1 },
    cursor: null, health: 'healthy', allowedPeople: [], repository: { workspace: 'TEST-owner', slug: 'TEST-repo' } };
}

async function showAsAdmin() {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  showList();
  await screen.findByText(/when you press Refresh/);
  await screen.findByText('TEST-0');
}

// A source is re-read every 5 minutes; without a requested scan a new ticket waits that long.
it('requests a scan of each enabled source and re-reads the list when refreshed', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 1, offset: 0, limit: 50 });
  vi.spyOn(sourcesApi, 'fetchWorkSources').mockResolvedValue([source('TEST-source-a'), source('TEST-source-off', false), source('TEST-source-b')]);
  vi.spyOn(sourcesApi, 'rescanWorkSource').mockResolvedValue(undefined);
  await showAsAdmin();
  fireEvent.click(screen.getByRole('button', { name: 'Refresh work items' }));
  await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(2));
  expect(sourcesApi.rescanWorkSource).toHaveBeenCalledTimes(2);
  expect(sourcesApi.rescanWorkSource).toHaveBeenCalledWith('TEST-source-a');
  expect(sourcesApi.rescanWorkSource).toHaveBeenCalledWith('TEST-source-b');
  expect(screen.getByRole('status')).toHaveTextContent('Tracker scan requested.');
});

it('re-reads the list and says so when a scan request fails', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 1, offset: 0, limit: 50 });
  vi.spyOn(sourcesApi, 'fetchWorkSources').mockResolvedValue([source('TEST-source-a'), source('TEST-source-b')]);
  vi.spyOn(sourcesApi, 'rescanWorkSource').mockImplementation(async id => { if (id === 'TEST-source-a') throw new Error('TEST-scan refused'); });
  await showAsAdmin();
  fireEvent.click(screen.getByRole('button', { name: 'Refresh work items' }));
  await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(2));
  expect(sourcesApi.rescanWorkSource).toHaveBeenCalledWith('TEST-source-b');
  expect(await screen.findByRole('status')).toHaveTextContent('Could not request a tracker scan of TEST-source-a name.');
  expect(screen.getByText('TEST-0')).toBeInTheDocument();
});

// A viewer may not request a scan, so Refresh re-reads the list without asking for one.
it('only re-reads the list for a viewer', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-viewer', roles: ['spire-viewer'] });
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 1, offset: 0, limit: 50 });
  vi.spyOn(sourcesApi, 'fetchWorkSources').mockResolvedValue([source('TEST-source-a')]);
  showList();
  fireEvent.click(await screen.findByRole('button', { name: 'Refresh work items' }));
  await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(2));
  expect(sourcesApi.fetchWorkSources).not.toHaveBeenCalled();
});

// A read with no visible progress reads as a dead button; the label carries the state.
it('says it is refreshing while the list reloads', async () => {
  let release!: (page: { items: WorkItemSummary[]; total: number; offset: number; limit: number }) => void;
  vi.spyOn(api, 'getWorkItems').mockResolvedValueOnce({ items: [item()], total: 1, offset: 0, limit: 50 })
    .mockReturnValueOnce(new Promise(resolve => { release = resolve; }));
  showList();
  fireEvent.click(await screen.findByRole('button', { name: 'Refresh work items' }));
  expect(await screen.findByRole('button', { name: 'Refreshing…' })).toBeDisabled();
  // The rows stay while the list re-reads; blanking them would lose the place of the reader.
  expect(screen.getByText('TEST-0')).toBeInTheDocument();
  expect(document.querySelector('[aria-busy="true"]')).not.toBeNull();
  await act(async () => release({ items: [item()], total: 1, offset: 0, limit: 50 }));
  expect(await screen.findByRole('button', { name: 'Refresh work items' })).toBeEnabled();
});

it('re-reads the list when the feed names a change, without blanking the rows', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf(item()));
  showList();
  await screen.findByText('TEST-0');
  FakeSocket.open();
  await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(2));
  FakeSocket.push({ changed: ['TEST-item-0'] });
  await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(3));
  expect(screen.getByText('TEST-0')).toBeInTheDocument();
  expect(screen.getByText(/^Updated /)).toBeInTheDocument();
});

// A socket that was down missed its notices, so every open reads the list again.
it('re-reads the list when the feed reconnects', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf(item()));
  vi.useFakeTimers({ shouldAdvanceTime: true });
  try {
    showList();
    await screen.findByText('TEST-0');
    FakeSocket.open();
    await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(2));
    await dropFeed();
    await act(async () => { vi.advanceTimersByTime(1500); });
    expect(FakeSocket.sockets).toHaveLength(2);
    FakeSocket.open();
    await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(3));
  } finally { vi.useRealTimers(); }
});

it('never reads the list on a timer', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf(item()));
  vi.useFakeTimers({ shouldAdvanceTime: true });
  try {
    showList();
    await screen.findByText('TEST-0');
    await act(async () => { vi.advanceTimersByTime(60_000); });
    expect(api.getWorkItems).toHaveBeenCalledTimes(1);
  } finally { vi.useRealTimers(); }
});

// With no poll behind it, a dropped feed would leave old rows looking current.
it('says the list is not live while the feed is down', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(listOf(item()));
  showList();
  await screen.findByText('TEST-0');
  FakeSocket.open();
  await dropFeed();
  expect(await screen.findByText('Live updates paused')).toBeInTheDocument();
});
