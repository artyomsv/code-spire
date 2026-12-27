import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import { FakeSocket } from '../../test/fakeSocket';
import { click, expectCounts, mockRepositoryReads, page, running, show } from '../../test/workItemRepositories';
import { deferred } from '../../test/workItemsList';

// The search of the Work items list: the field, the address and what the server is asked.
beforeEach(mockRepositoryReads);

const field = () => screen.getByRole('textbox', { name: 'Search work items' });
const type = (value: string) => fireEvent.change(field(), { target: { value } });
const address = () => screen.getByTestId('address').textContent;

it('sends the words once typing pauses, from the first page, with the filter and the repository', async () => {
  const read = vi.spyOn(api, 'getWorkItems').mockImplementation(async ({ offset } = {}) => page('TEST-a', 60, offset));
  show('?repo=TEST-a&filter=running&page=2');
  await screen.findByText('51–51 of 60');

  type('TEST-words');

  expect(read).not.toHaveBeenCalledWith(expect.objectContaining({ q: 'TEST-words' }));
  await waitFor(() => expect(read).toHaveBeenLastCalledWith({ ...running, q: 'TEST-words' }));
  expect(address()).toBe('?repo=TEST-a&filter=running&q=TEST-words');
});

it('opens on the search the address names and keeps it on a filter and a page', async () => {
  const read = vi.spyOn(api, 'getWorkItems').mockImplementation(async ({ offset } = {}) => page('TEST-a', 60, offset));
  show('?repo=TEST-a&q=TEST-words');
  await screen.findByText('1–1 of 60');
  expect(field()).toHaveValue('TEST-words');
  expect(read).toHaveBeenLastCalledWith({ ...running, statuses: [], q: 'TEST-words' });

  click(/^Running/);
  await waitFor(() => expect(read).toHaveBeenLastCalledWith({ ...running, q: 'TEST-words' }));
  await screen.findByText('1–1 of 60');
  click('Next page');
  await waitFor(() => expect(read).toHaveBeenLastCalledWith({ ...running, offset: 50, q: 'TEST-words' }));
  expect(address()).toBe('?repo=TEST-a&q=TEST-words&filter=running&page=2');
});

it('clears the search with the field', async () => {
  const read = vi.spyOn(api, 'getWorkItems').mockResolvedValue(page('TEST-a', 1));
  show('?repo=TEST-a&q=TEST-words');
  await screen.findByText('TEST-a-ticket');

  type('');

  await waitFor(() => expect(address()).toBe('?repo=TEST-a'));
  await waitFor(() => expect(read).toHaveBeenLastCalledWith({ ...running, statuses: [] }));
});

it('keeps the last rows and counts on screen while the next words are read', async () => {
  const next = deferred<api.WorkItemPage>();
  const read = vi.spyOn(api, 'getWorkItems').mockResolvedValueOnce(page('TEST-a', 3)).mockReturnValue(next.promise);
  show('?repo=TEST-a&filter=running');
  await screen.findByText('TEST-a-ticket');

  type('TEST-words');

  await waitFor(() => expect(read).toHaveBeenLastCalledWith({ ...running, q: 'TEST-words' }));
  expect(screen.getByText('TEST-a-ticket')).toBeVisible();
  expectCounts(3, 0);

  await act(async () => next.resolve({ ...page('TEST-a', 0), counts: { all: 3, active: 3 } }));
  await screen.findByText('No work items match this search.');
  expect(screen.queryByText('TEST-a-ticket')).toBeNull();
  expectCounts(3, 0);
});

it('does not say that nothing matches before the server has answered the new words', async () => {
  const next = deferred<api.WorkItemPage>(), all = deferred<api.WorkItemPage>();
  const none = { ...page('TEST-a', 0), counts: { all: 3, active: 3 } };
  const read = vi.spyOn(api, 'getWorkItems').mockResolvedValueOnce(none).mockReturnValueOnce(next.promise).mockReturnValue(all.promise);
  show('?repo=TEST-a&q=TEST-none');
  await screen.findByText('No work items match this search.');

  type('TEST-other');
  await waitFor(() => expect(read).toHaveBeenLastCalledWith({ ...running, statuses: [], q: 'TEST-other' }));
  expect(screen.queryByText(/^No work items/)).toBeNull();
  expect(screen.getByText('Loading work items…')).toBeVisible();
  expectCounts(3, 0);
  await act(async () => next.resolve(none));
  await screen.findByText('No work items match this search.');

  type('');
  await waitFor(() => expect(read).toHaveBeenLastCalledWith({ ...running, statuses: [] }));
  expect(screen.queryByText(/^No work items/)).toBeNull();
  await act(async () => all.resolve(page('TEST-a', 3)));
  await screen.findByText('TEST-a-ticket');
});

it('shows every waiting item from the banner, without the search', async () => {
  const read = vi.spyOn(api, 'getWorkItems').mockResolvedValue({ ...page('TEST-a', 0), counts: { all: 3, suspended: 3 } });
  show('?repo=TEST-a&filter=needs-you&q=TEST-none');
  await screen.findByText('3 items need you');

  click('Show them');

  await waitFor(() => expect(read).toHaveBeenLastCalledWith({ ...running, statuses: ['waiting_approval', 'awaiting_input', 'suspended'] }));
  expect(address()).toBe('?repo=TEST-a&filter=needs-you');
  expect(field()).toHaveValue('');
  expect(screen.queryByRole('button', { name: 'Show them' })).toBeNull();
});

it('searches again for words that are typed back right after the banner dropped them', async () => {
  const read = vi.spyOn(api, 'getWorkItems').mockResolvedValue({ ...page('TEST-a', 0), counts: { all: 3, suspended: 3 } });
  show('?repo=TEST-a&filter=needs-you&q=TEST-none');
  await screen.findByText('3 items need you');

  click('Show them');
  type('TEST-none');

  await waitFor(() => expect(address()).toBe('?repo=TEST-a&filter=needs-you&q=TEST-none'));
  await waitFor(() => expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ q: 'TEST-none' })));
});

it('offers no other page before the server has answered the new words', async () => {
  const next = deferred<api.WorkItemPage>();
  const read = vi.spyOn(api, 'getWorkItems').mockResolvedValueOnce(page('TEST-a', 150, 50)).mockReturnValue(next.promise);
  show('?repo=TEST-a&filter=running&q=TEST-first&page=2');
  await screen.findByText('51–51 of 150');

  type('TEST-second');
  await waitFor(() => expect(read).toHaveBeenLastCalledWith({ ...running, q: 'TEST-second' }));
  expect(screen.getByText('TEST-a-ticket')).toBeVisible();
  expect(screen.queryByRole('button', { name: 'Next page' })).toBeNull();

  await act(async () => next.resolve(page('TEST-a', 150)));
  await screen.findByText('1–1 of 150');
  click('Next page');
  await waitFor(() => expect(read).toHaveBeenLastCalledWith({ ...running, offset: 50, q: 'TEST-second' }));
});

it('keeps a panel that is opened before the typed words are sent', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(page('TEST-a', 1));
  show('?repo=TEST-a');
  await screen.findByText('TEST-a-ticket');

  type('TEST-words');
  click('Past decisions');

  await waitFor(() => expect(address()).toBe('?repo=TEST-a&history=1&q=TEST-words'));
  expect(screen.getByText('The last 100 answered, expired or replaced decisions')).toBeInTheDocument();
});

it('re-reads the same search when an item changes', async () => {
  const read = vi.spyOn(api, 'getWorkItems').mockResolvedValue(page('TEST-a', 1));
  show('?repo=TEST-a&filter=running&q=TEST-words');
  await screen.findByText('TEST-a-ticket');
  FakeSocket.open();
  await waitFor(() => expect(read).toHaveBeenCalledTimes(2));

  FakeSocket.push({ changed: ['TEST-other'] });

  await waitFor(() => expect(read).toHaveBeenCalledTimes(3));
  expect(read.mock.calls).toEqual(Array(3).fill([{ ...running, q: 'TEST-words' }]));
});

it('shows why the server refused a search', async () => {
  vi.spyOn(api, 'getWorkItems').mockRejectedValue(new Error('Search for at most 200 characters'));
  show('?q=TEST-long');
  expect(await screen.findByRole('alert')).toHaveTextContent('Search for at most 200 characters');
  expect(field()).toHaveValue('TEST-long');
});

it('shows a busy server as an error and reads again on request', async () => {
  const busy = 'Too many searches run at the moment. Try again in a few seconds.';
  const read = vi.spyOn(api, 'getWorkItems').mockRejectedValueOnce(new Error(busy)).mockResolvedValue(page('TEST-a', 1));
  show('?repo=TEST-a&filter=running&q=TEST-words');
  expect(await screen.findByRole('alert')).toHaveTextContent(busy);

  click('Try again');

  await screen.findByText('TEST-a-ticket');
  expect(screen.queryByRole('alert')).toBeNull();
  expect(read.mock.calls).toEqual(Array(2).fill([{ ...running, q: 'TEST-words' }]));
});

it('shows an item whose history cannot be read and offers nothing to do on it', async () => {
  const found = page('TEST-a', 1);
  found.items[0] = { ...found.items[0], workflowStatus: 'suspended', reason: 'history_unreadable' };
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(found);
  show('?repo=TEST-a&q=TEST-words');

  expect(await screen.findByText(/^The stored history of this item cannot be read/)).toBeVisible();
  expect(screen.getByText('TEST-a-ticket')).toBeVisible();
  expect(screen.queryByRole('link', { name: 'Resume' })).toBeNull();
});
