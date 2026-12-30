import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import { FakeSocket } from '../../test/fakeSocket';
import { openWideWindow } from '../../test/wideWindow';
import { click, expectCounts, mockRepositoryReads, page, running, show } from '../../test/workItemRepositories';
import * as sources from './workSourcesApi';

// The list narrowed by the address: pages, counts, history and live updates stay in one repository.
beforeEach(mockRepositoryReads);

it('restores a scoped page on first read and reload, keeping repo on page and status changes', async () => {
  const read = vi.spyOn(api, 'getWorkItems').mockImplementation(async ({ offset } = {}) => page('TEST-a', 51, offset));
  const address = '?repo=TEST-a&filter=running&page=2';
  const first = show(address);
  await screen.findByText('51–51 of 51');
  expect(read).toHaveBeenNthCalledWith(1, { ...running, offset: 50 });
  first.unmount();
  show(address);
  await screen.findByText('51–51 of 51');
  expect(read).toHaveBeenNthCalledWith(2, { ...running, offset: 50 });
  click('Previous page');
  await screen.findByText('1–1 of 51');
  expect(read).toHaveBeenLastCalledWith(running);
  click('Next page');
  await screen.findByText('51–51 of 51');
  click(/^All/);
  await waitFor(() => expect(read).toHaveBeenLastCalledWith({ ...running, statuses: [] }));
  expect(screen.getByTestId('address').textContent).toBe('?repo=TEST-a');
});

it('clamps an empty status page within the repository and keeps all-status counts and banner', async () => {
  const empty = { ...page('TEST-a', 0), counts: { all: 7, suspended: 2, waiting_approval: 1, completed: 4 } };
  const read = vi.spyOn(api, 'getWorkItems').mockResolvedValueOnce({ ...empty, offset: 50 }).mockResolvedValue(empty);
  show('?repo=TEST-a&filter=running&page=2');
  await waitFor(() => expect(read).toHaveBeenLastCalledWith(running));
  await screen.findByText('No work items match this filter.');
  expect(screen.getByRole('combobox', { name: 'Repository' })).toHaveTextContent('TEST-a');
  expect(screen.getByTestId('address').textContent).toBe('?repo=TEST-a&filter=running');
  expectCounts(7, 3);
  expect(screen.getByText('3 items need you')).toBeVisible();
  click('Show them');
  await waitFor(() => expect(read).toHaveBeenLastCalledWith({
    ...running, statuses: ['waiting_approval', 'awaiting_input', 'suspended'],
  }));
  expect(screen.getByTestId('address').textContent).toBe('?repo=TEST-a&filter=needs-you');
});

function pendingPage() {
  let resolve!: (result: api.WorkItemPage) => void;
  const promise = new Promise<api.WorkItemPage>(done => { resolve = done; });
  return { promise, resolve };
}

it('isolates rows, totals and counts at the same offset and status through Back and Forward', async () => {
  const pending = pendingPage();
  const a = { ...page('TEST-a', 9), counts: { all: 11, active: 9, suspended: 2 } };
  const read = vi.spyOn(api, 'getWorkItems').mockResolvedValueOnce(a).mockReturnValueOnce(pending.promise)
    .mockImplementation(async ({ repo } = {}) => repo === 'TEST-a' ? a : page('TEST-b', 1));
  show();
  await screen.findByText('TEST-a-ticket');
  expectCounts(11, 2);
  fireEvent.click(screen.getByText('TEST-b link'));
  await screen.findByText('Loading work items…');
  expect(read).toHaveBeenLastCalledWith({ ...running, repo: 'TEST-b' });
  expect(screen.queryByText('TEST-a-ticket')).toBeNull();
  expect(screen.queryByText('1–1 of 9')).toBeNull();
  expect(screen.queryByRole('region', { name: 'Needs you' })).toBeNull();
  expect(screen.getByRole('group', { name: 'Filter work items' })).not.toHaveTextContent(/\d/);
  await act(async () => pending.resolve(page('TEST-b', 1)));
  await screen.findByText('TEST-b-ticket');
  expectCounts(1, 0);
  click('Back');
  await screen.findByText('TEST-a-ticket');
  expectCounts(11, 2);
  click('Forward');
  await screen.findByText('TEST-b-ticket');
  expectCounts(1, 0);
});

it('ignores a late response from the previous repository', async () => {
  const late = pendingPage();
  const read = vi.spyOn(api, 'getWorkItems').mockReturnValueOnce(late.promise).mockResolvedValue(page('TEST-b', 1));
  show();
  await waitFor(() => expect(read).toHaveBeenCalledWith(running));
  fireEvent.click(screen.getByText('TEST-b link'));
  await screen.findByText('TEST-b-ticket');
  await act(async () => late.resolve({ ...page('TEST-a', 9), counts: { all: 9, suspended: 9 } }));
  expect(screen.queryByText('TEST-a-ticket')).toBeNull();
  expect(screen.getByText('TEST-b-ticket')).toBeVisible();
  expectCounts(1, 0);
  expect(screen.queryByRole('region', { name: 'Needs you' })).toBeNull();
});

it('re-reads the current scope on viewer Refresh, socket open and item changes', async () => {
  let total = 0;
  const read = vi.spyOn(api, 'getWorkItems').mockImplementation(async () => page('TEST-b', ++total));
  show('?repo=TEST-b&filter=running');
  await screen.findByText('1–1 of 1');
  click('Refresh work items');
  await screen.findByText('1–1 of 2');
  FakeSocket.open();
  await screen.findByText('1–1 of 3');
  FakeSocket.push({ changed: ['TEST-other'] });
  await screen.findByText('1–1 of 4');
  expectCounts(4, 0);
  expect(read.mock.calls).toEqual(Array(4).fill([{ ...running, repo: 'TEST-b' }]));
  expect(sources.fetchWorkSources).not.toHaveBeenCalled();
});

it('keeps the repository on decision links from the banner and the table', async () => {
  const waiting = page('TEST-a', 1);
  waiting.counts = { waiting_approval: 1 };
  waiting.items[0].workflowStatus = 'waiting_approval';
  waiting.items[0].gate = {
    id: 'TEST-gate', version: 1, state: 'OPEN', phase: 'plan', generation: 1, itemRevision: 1,
    policyRevision: 1, artifact: null, openedAt: '2026-09-13T12:00:00Z', expiresAt: '2999-01-01T00:00:00Z',
    resolver: null, channel: null, note: null,
  };
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(waiting);
  openWideWindow();
  show('?repo=TEST-a');
  const links = await screen.findAllByRole('link', { name: /Review the plan decision/ });
  expect(links).toHaveLength(2);
  for (const link of links) {
    expect(link).toHaveAttribute('href', '/work-items?filter=needs-you&decide=TEST-a-item&repo=TEST-a');
  }
  const pages = screen.getAllByRole('link', { name: /Open the plan/ });
  expect(pages.map(link => link.getAttribute('href'))).toEqual(Array(2).fill('/work-items/TEST-a-item?step=plan'));
});
