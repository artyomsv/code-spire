import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import { deferred, item, mockListReads, showList } from '../../test/workItemsList';

// The list's pages, filters and rows.
beforeEach(mockListReads);

it('resets pagination when choosing a filter', async () => {
  vi.spyOn(api, 'getWorkItems').mockImplementation(async ({ offset = 0, limit = 50 } = {}) => ({ items: [item(offset)], total: 100, offset, limit }));
  showList();
  fireEvent.click(await screen.findByRole('button', { name: 'Next page' }));
  await waitFor(() => expect(api.getWorkItems).toHaveBeenLastCalledWith({ offset: 50, limit: 50, statuses: [], repo: '' }));
  fireEvent.click(screen.getByRole('button', { name: /^Needs you/ }));
  await waitFor(() => expect(api.getWorkItems).toHaveBeenLastCalledWith({ offset: 0, limit: 50, statuses: ['waiting_approval', 'awaiting_input', 'suspended'], repo: '' }));
});

it('loads the second persisted page rather than filtering a fixed window', async () => {
  const first = Array.from({ length: 50 }, (_, index) => item(index));
  vi.spyOn(api, 'getWorkItems').mockImplementation(async ({ offset = 0 } = {}) => ({
    items: offset === 0 ? first : [item(50)], total: 51, offset, limit: 50,
  }));
  showList();
  await screen.findByText('TEST-0');
  expect(screen.getByRole('button', { name: 'Previous page' })).toBeDisabled();
  fireEvent.click(screen.getByRole('button', { name: 'Next page' }));
  await screen.findByText('TEST-50');
  expect(api.getWorkItems).toHaveBeenLastCalledWith({ offset: 50, limit: 50, statuses: [], repo: '' });
  expect(screen.queryByText('TEST-0')).toBeNull();
  expect(screen.getByRole('button', { name: 'Next page' })).toBeDisabled();
  fireEvent.click(screen.getByRole('button', { name: 'Previous page' }));
  await screen.findByText('TEST-0');
  expect(api.getWorkItems).toHaveBeenLastCalledWith({ offset: 0, limit: 50, statuses: [], repo: '' });
});

it('opens on the page the URL names, so Back and a shared link land on the same rows', async () => {
  vi.spyOn(api, 'getWorkItems').mockImplementation(async ({ offset = 0, limit = 50 } = {}) => ({ items: [item(offset)], total: 100, offset, limit }));
  showList('/?page=2');
  expect(await screen.findByText('51–51 of 100')).toBeInTheDocument();
  expect(api.getWorkItems).toHaveBeenLastCalledWith({ offset: 50, limit: 50, statuses: [], repo: '' });
});

it('ignores an older list response after refresh', async () => {
  const old = deferred<api.WorkItemPage>();
  vi.spyOn(api, 'getWorkItems').mockReturnValueOnce(old.promise)
    .mockResolvedValue({ items: [item(1)], total: 1, offset: 0, limit: 50 });
  showList();
  fireEvent.click(screen.getByRole('button', { name: /^Running/ }));
  await screen.findByText('TEST-1');
  await act(async () => old.resolve({ items: [item(0)], total: 1, offset: 0, limit: 50 }));
  expect(screen.getByText('TEST-1')).toBeInTheDocument();
  expect(screen.queryByText('TEST-0')).toBeNull();
});

it('ignores an older list error after refresh', async () => {
  const old = deferred<api.WorkItemPage>();
  vi.spyOn(api, 'getWorkItems').mockReturnValueOnce(old.promise)
    .mockResolvedValue({ items: [item(1)], total: 1, offset: 0, limit: 50 });
  showList();
  fireEvent.click(screen.getByRole('button', { name: /^Running/ }));
  await screen.findByText('TEST-1');
  await act(async () => old.reject(new Error('TEST-old failure')));
  expect(screen.queryByRole('alert')).toBeNull();
  expect(screen.getByText('TEST-1')).toBeInTheDocument();
});

it('renders an unknown workflow status as unknown and refused', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [{ ...item(), workflowStatus: 'TEST-future' }], total: 1, offset: 0, limit: 50 });
  showList();
  expect(await screen.findByText('Unknown (TEST-future)')).toHaveClass('refused');
  // The filter may offer Completed; an unknown result must never render a successful status pill.
  expect(screen.queryByText('Completed', { selector: '.pill' })).toBeNull();
});

// The band says how many items wait on a person across every page, and takes the reader to them.
it('counts the items that need a person and shows them on request', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 4, offset: 0, limit: 50, counts: { waiting_approval: 1, awaiting_input: 2, active: 1 } });
  showList();
  expect(await screen.findByRole('region', { name: 'Needs you' })).toHaveTextContent('3 items need you');
  expect(screen.getByRole('button', { name: /^Needs you/ })).toHaveTextContent('3');
  expect(screen.getByRole('button', { name: /^All/ })).toHaveTextContent('4');
  fireEvent.click(screen.getByRole('button', { name: 'Show them' }));
  await waitFor(() => expect(api.getWorkItems).toHaveBeenLastCalledWith({ offset: 0, limit: 50, statuses: ['waiting_approval', 'awaiting_input', 'suspended'], repo: '' }));
});

// A ticket titled as a fault read as a fault the dashboard reported (artyomsv/code-spire#613).
it('keeps the count, the ticket and the action of the band apart', async () => {
  const waiting = { ...item(), workflowStatus: 'suspended' };
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [waiting], total: 1, offset: 0, limit: 50, counts: { suspended: 1 } });
  vi.mocked(api.getWorkItemTracker).mockResolvedValue({ title: 'TEST-the scan fails', body: 'TEST-body', trackerStatus: 'open' });
  showList();
  const band = within(await screen.findByRole('region', { name: 'Needs you' }));
  expect((await band.findByText('TEST-the scan fails')).tagName).toBe('Q');
  expect(band.getByText('1 item needs you')).toBeInTheDocument();
  expect(band.getByText('Ticket TEST-0 · TEST-owner/TEST-repo')).toBeInTheDocument();
  const action = band.getByRole('link', { name: 'Resume, ticket TEST-0 in TEST-owner/TEST-repo' });
  expect(action.textContent).toBe('Resume');
  expect(action).toHaveAttribute('href', '/work-items/TEST-item-0');
});

it('tells two tickets with one number in two repositories apart', async () => {
  const waiting = (index: number, repository: string) => ({ ...item(index), issueKey: '42', repository, workflowStatus: 'suspended' });
  const items = [waiting(0, 'TEST-owner/TEST-a'), waiting(1, 'TEST-owner/TEST-b')];
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items, total: 2, offset: 0, limit: 50, counts: { suspended: 2 } });
  showList();
  const band = within(await screen.findByRole('region', { name: 'Needs you' }));
  expect(band.getByRole('link', { name: 'Resume, ticket 42 in TEST-owner/TEST-a' })).toHaveAttribute('href', '/work-items/TEST-item-0');
  expect(band.getByRole('link', { name: 'Resume, ticket 42 in TEST-owner/TEST-b' })).toHaveAttribute('href', '/work-items/TEST-item-1');
  expect(band.getByText('Ticket 42 · TEST-owner/TEST-b')).toBeInTheDocument();
});

it('names an item whose draft could not be started, with a way to it', async () => {
  const failed = { ...item(), reason: 'specification_to_write', preparing: false,
    preparationHealth: { reason: 'preparation_failed', attempts: 1, lastAt: '2026-12-24T00:00:00Z', retryAfter: '2026-12-24T00:00:30Z' } };
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [failed], total: 1, offset: 0, limit: 50, counts: { awaiting_input: 1 } });
  showList();
  const band = within(await screen.findByRole('region', { name: 'Needs you' }));
  expect(band.getByRole('link', { name: 'View item, ticket TEST-0 in TEST-owner/TEST-repo' })).toHaveAttribute('href', '/work-items/TEST-item-0');
});

it('counts an item that the factory prepares as running and shows no band for it', async () => {
  const preparing = { ...item(), reason: 'specification_required', preparing: true };
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [preparing], total: 1, offset: 0, limit: 50, counts: { preparing: 1 } });
  showList();
  expect(await screen.findByText('Preparing')).toHaveClass('pill');
  expect(screen.queryByRole('region', { name: 'Needs you' })).toBeNull();
  expect(screen.queryByRole('link', { name: 'Prepare the task' })).toBeNull();
  expect(screen.getByRole('button', { name: /^Needs you/ })).toHaveTextContent('0');
  expect(screen.getByRole('button', { name: /^Running/ })).toHaveTextContent('1');
  expect(screen.getByRole('button', { name: /^All/ })).toHaveTextContent('1');
});

it('shows no band when nobody is needed', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 1, offset: 0, limit: 50, counts: { active: 1 } });
  showList();
  await screen.findByText('TEST-0');
  expect(screen.queryByRole('region', { name: 'Needs you' })).toBeNull();
});

it('heads a row with its ticket title once the tracker answers', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 1, offset: 0, limit: 50 });
  vi.mocked(api.getWorkItemTracker).mockResolvedValue({ title: 'TEST-row title', body: 'TEST-body', trackerStatus: 'open' });
  showList();
  expect(await screen.findByRole('link', { name: 'TEST-row title' })).toHaveAttribute('href', '/work-items/TEST-item-0');
  expect(screen.getByText('TEST-0 · TEST-owner/TEST-repo')).toBeInTheDocument();
});

it('says a cost is unknown rather than showing the priced part as the total', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [{ ...item(), progress: { costMillicents: 9521, usageUnknown: true } }], total: 1, offset: 0, limit: 50 });
  showList();
  expect(await screen.findByText('unknown')).toBeInTheDocument();
  expect(screen.queryByText('$0.095')).toBeNull();
});

// Review finding: each page turn started three more title reads while the old page's kept going.
it('keeps the tracker read limit across page turns', async () => {
  vi.mocked(api.getWorkItemTracker).mockReturnValue(new Promise(() => {}));
  vi.spyOn(api, 'getWorkItems').mockImplementation(async ({ offset = 0 } = {}) => ({
    items: Array.from({ length: 5 }, (_, index) => item(offset + index)), total: 100, offset, limit: 50 }));
  showList();
  await screen.findByText('TEST-0');
  await waitFor(() => expect(api.getWorkItemTracker).toHaveBeenCalledTimes(3));
  fireEvent.click(screen.getByRole('button', { name: 'Next page' }));
  await screen.findByText('TEST-50');
  await act(async () => {});
  expect(api.getWorkItemTracker).toHaveBeenCalledTimes(3);
});

// The workflow's own reason is a phase sentence: "a specification is required" is equally true of an
// empty ticket and of a repository with no build setup. The health reason names which one it is.
it('says in the list why the factory could not prepare, not the phase sentence', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [{ ...item(), reason: 'A specification is required.',
    preparationHealth: { reason: 'build_defaults_missing', attempts: 2, lastAt: '2026-09-16T10:00:00Z', retryAfter: '2026-09-16T10:05:00Z' } }],
    total: 1, offset: 0, limit: 50 });
  showList();

  expect(await screen.findByText(/This repository has no build setup yet/)).toBeInTheDocument();
  expect(screen.queryByText('A specification is required.')).not.toBeInTheDocument();
});
