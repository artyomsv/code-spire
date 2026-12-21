import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { Link, MemoryRouter, useLocation, useNavigate } from 'react-router';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';
import * as sources from './workSourcesApi';
import WorkItems from './WorkItems';

beforeEach(() => {
  vi.spyOn(auth, 'apiFetch').mockImplementation(async () => Response.json([]));
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({
    authEnabled: true, authenticated: true, user: 'TEST-viewer', roles: ['spire-viewer'],
  });
  vi.spyOn(api, 'getWorkItemTracker').mockRejectedValue(new Error('TEST-no title'));
  vi.spyOn(sources, 'fetchWorkSources').mockResolvedValue([]);
});

const running = { offset: 0, limit: 50, statuses: ['active'], repo: 'TEST-a' };

function page(repo: string, active: number, offset = 0): api.WorkItemPage {
  return {
    items: active > offset ? [{
      id: repo + '-item', sourceId: 'TEST-source', repositoryId: repo, repository: 'TEST-owner/' + repo,
      issueKey: repo + '-ticket', trackerUrl: 'https://example.invalid/TEST-ticket', generation: 1,
      phase: 'spec', workflowStatus: 'active', reason: 'phase_started', profile: null,
      revision: 1, updatedAt: '2026-09-13T12:00:00Z',
    }] : [],
    total: active, offset, limit: 50, counts: { active },
  };
}

function History() {
  const navigate = useNavigate();
  return <>
    <output data-testid="address">{useLocation().search}</output>
    <Link to="?repo=TEST-b&filter=running">TEST-b link</Link>
    <button onClick={() => navigate(-1)}>Back</button>
    <button onClick={() => navigate(1)}>Forward</button>
  </>;
}

function show(search = '?repo=TEST-a&filter=running') {
  return render(<MemoryRouter initialEntries={['/work-items' + search]}>
    <History /><WorkItems />
  </MemoryRouter>, { wrapper: queryWrapper() });
}

function click(name: string | RegExp) {
  fireEvent.click(screen.getByRole('button', { name }));
}

/** A filter button's label and count without spaces, so the whole count is compared and not a part of a longer one. */
function chipText(name: RegExp) {
  return screen.getByRole('button', { name }).textContent?.replace(/\s/g, '');
}

function expectCounts(all: number, needs: number) {
  expect(chipText(/^All/)).toBe('All' + all);
  expect(chipText(/^Needs you/)).toBe('Needsyou' + needs);
}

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
  const empty = { ...page('TEST-a', 0), counts: { suspended: 2, waiting_approval: 1, completed: 4 } };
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
  const a = { ...page('TEST-a', 9), counts: { active: 9, suspended: 2 } };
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
  await act(async () => late.resolve({ ...page('TEST-a', 9), counts: { suspended: 9 } }));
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
  show('?repo=TEST-a');
  const links = await screen.findAllByRole('link', { name: /Review the plan decision/ });
  expect(links).toHaveLength(2);
  for (const link of links) {
    expect(link).toHaveAttribute('href', '/work-items?filter=needs-you&decide=TEST-a-item&repo=TEST-a');
  }
});

const choices = [
  { key: 'TEST-a', workspace: 'team', slug: 'app', providerType: 'github' },
  { key: 'TEST-b', workspace: 'team', slug: 'app', providerType: 'gitlab' },
  // Only a disabled source, with no items. Source settings never reach the dashboard.
  { key: 'TEST-empty', workspace: 'team', slug: 'empty', providerType: 'github' },
];

function repository() {
  return screen.getByRole('combobox', { name: 'Repository' });
}

function choose(name: string) {
  fireEvent.click(repository());
  expect(screen.getAllByRole('option').map(option => option.textContent)).toEqual([
    'All repositories', 'team/app · github', 'team/app · gitlab', 'team/empty',
  ]);
  fireEvent.click(screen.getByRole('option', { name }));
}

it.each(['spire-viewer', 'spire-admin'])('lets %s switch and clear repositories from later pages', async role => {
  vi.mocked(auth.fetchMe).mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-user', roles: [role] });
  const requests: string[] = [];
  const read = vi.mocked(auth.apiFetch).mockImplementation(async path => {
    if (path === '/api/work-items/repositories') return Response.json(choices);
    requests.push(path);
    const params = new URL(path, 'https://example.invalid').searchParams;
    const repo = params.get('repo');
    const offset = Number(params.get('offset'));
    if (repo === 'TEST-empty') return Response.json(page(repo, 0, offset));
    const active = repo ? 51 : 102;
    const suspended = repo === 'TEST-a' ? 1 : repo ? 2 : 3;
    const waiting_approval = repo ? 1 : 2;
    return Response.json({
      ...page((repo ?? 'global') + '-' + offset, active, offset),
      counts: { active, suspended, waiting_approval },
    });
  });
  const address = () => screen.getByTestId('address').textContent;
  const later = '?repo=TEST-a&filter=running&page=2';
  show(later);
  await screen.findByText('TEST-a-50-ticket');
  expect(repository()).toHaveTextContent('team/app · github');
  expect(requests).toEqual(['/api/work-items?offset=50&limit=50&status=active&repo=TEST-a']);
  expectCounts(53, 2);
  expect(screen.getByText('2 items need you')).toBeVisible();

  choose('team/app · gitlab');
  await screen.findByText('TEST-b-0-ticket');
  expect(address()).toBe('?repo=TEST-b&filter=running');
  expect(requests[requests.length - 1]).toBe('/api/work-items?offset=0&limit=50&status=active&repo=TEST-b');
  expectCounts(54, 3);
  expect(screen.getByText('3 items need you')).toBeVisible();

  click('Back');
  await screen.findByText('TEST-a-50-ticket');
  expect(address()).toBe(later);
  expect(repository()).toHaveTextContent('team/app · github');
  expectCounts(53, 2);
  click('Forward');
  await screen.findByText('TEST-b-0-ticket');
  expect(repository()).toHaveTextContent('team/app · gitlab');
  expectCounts(54, 3);

  click('Next page');
  await screen.findByText('TEST-b-50-ticket');
  expect(address()).toBe('?repo=TEST-b&filter=running&page=2');
  choose('All repositories');
  await screen.findByText('global-0-ticket');
  expect(address()).toBe('?filter=running');
  expect(requests[requests.length - 1]).toBe('/api/work-items?offset=0&limit=50&status=active');
  expect(repository()).toHaveTextContent('All repositories');
  expectCounts(107, 5);
  expect(screen.getByText('5 items need you')).toBeVisible();

  choose('team/empty');
  await screen.findByText('No work items match this filter.');
  expect(repository()).toHaveTextContent('team/empty');
  expectCounts(0, 0);
  expect(screen.queryByRole('region', { name: 'Needs you' })).toBeNull();
  choose('team/app · github');
  await screen.findByText('TEST-a-0-ticket');
  expect(read.mock.calls.filter(([url]) => url === '/api/work-items/repositories')).toHaveLength(1);
  expect(read.mock.calls.some(([url]) => url.startsWith('/api/work-sources'))).toBe(false);
  expect(sources.fetchWorkSources).not.toHaveBeenCalled();
});

it('keeps a linked key on a failed choices read and restores its name on a shared notice', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(page('TEST-a', 0));
  vi.mocked(auth.apiFetch).mockRejectedValueOnce(new Error('TEST-choices unavailable'))
    .mockResolvedValueOnce(Response.json(choices));
  show();
  expect(repository()).toHaveTextContent('TEST-a');
  await screen.findByText(/TEST-choices unavailable/);
  expect(repository()).toHaveTextContent('TEST-a');
  FakeSocket.push({ changed: '*' });
  await waitFor(() => expect(repository()).toHaveTextContent('team/app · github'));
  expect(screen.getByTestId('address').textContent).toBe('?repo=TEST-a&filter=running');
});
