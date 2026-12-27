import { fireEvent, screen, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { FakeSocket } from '../../test/fakeSocket';
import { click, expectCounts, mockRepositoryReads, page, show } from '../../test/workItemRepositories';
import * as sources from './workSourcesApi';

// The Repository menu on Work items: what it offers, and what choosing does to the address and the list.
beforeEach(mockRepositoryReads);

const choices = [
  { key: 'TEST-a', workspace: 'team', slug: 'app', providerType: 'github', forgeHost: 'github.example' },
  { key: 'TEST-b', workspace: 'team', slug: 'app', providerType: 'gitlab', forgeHost: 'one.example' },
  { key: 'TEST-c', workspace: 'team', slug: 'app', providerType: 'gitlab', forgeHost: 'two.example' },
  // Only a disabled source, with no items. Source settings never reach the dashboard.
  { key: 'TEST-empty', workspace: 'team', slug: 'empty', providerType: 'github', forgeHost: 'github.example' },
];
const APP_A = 'team/app · github';
const APP_B = 'team/app · gitlab · one.example';
const LATER = '?repo=TEST-a&filter=running&page=2';

function repository() {
  return screen.getByRole('combobox', { name: 'Repository' });
}

function address() {
  return screen.getByTestId('address').textContent;
}

function choose(name: string) {
  fireEvent.click(repository());
  expect(screen.getAllByRole('option').map(option => option.textContent)).toEqual([
    'All repositories', APP_A, APP_B, 'team/app · gitlab · two.example', 'team/empty',
  ]);
  fireEvent.click(screen.getByRole('option', { name }));
}

/** One page of the repository the request names; each repository has its own counts. */
function answer(path: string): Response {
  const params = new URL(path, 'https://example.invalid').searchParams;
  const repo = params.get('repo');
  const offset = Number(params.get('offset'));
  if (repo === 'TEST-empty') return Response.json(page(repo, 0, offset));
  const active = repo ? 51 : 102;
  const suspended = repo === 'TEST-a' ? 1 : repo ? 2 : 3;
  const waiting_approval = repo ? 1 : 2;
  return Response.json({
    ...page((repo ?? 'global') + '-' + offset, active, offset),
    counts: { all: active + suspended + waiting_approval, active, suspended, waiting_approval },
  });
}

/** Opens the second page of TEST-a as `role` and answers every list request from then on. */
async function openLaterPage(role: string) {
  vi.mocked(auth.fetchMe).mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-user', roles: [role] });
  const requests: string[] = [];
  vi.mocked(auth.apiFetch).mockImplementation(async path => {
    if (path === '/api/work-items/repositories') return Response.json(choices);
    requests.push(path);
    return answer(path);
  });
  show(LATER);
  await screen.findByText('TEST-a-50-ticket');
  await waitFor(() => expect(repository()).toHaveTextContent(APP_A));
  return requests;
}

function expectNoSourceReads() {
  const paths = vi.mocked(auth.apiFetch).mock.calls.map(([path]) => path);
  expect(paths.filter(path => path === '/api/work-items/repositories')).toHaveLength(1);
  expect(paths.some(path => path.startsWith('/api/work-sources'))).toBe(false);
  expect(sources.fetchWorkSources).not.toHaveBeenCalled();
}

const ROLES = ['spire-viewer', 'spire-admin'];

it.each(ROLES)('lets %s switch repositories from a later page and return through history', async role => {
  const requests = await openLaterPage(role);
  expect(requests).toEqual(['/api/work-items?offset=50&limit=50&status=active%2Cpreparing&repo=TEST-a']);
  expectCounts(53, 2);
  expect(screen.getByText('2 items need you')).toBeVisible();

  choose(APP_B);
  await screen.findByText('TEST-b-0-ticket');
  expect(address()).toBe('?repo=TEST-b&filter=running');
  expect(requests[requests.length - 1]).toBe('/api/work-items?offset=0&limit=50&status=active%2Cpreparing&repo=TEST-b');
  expectCounts(54, 3);
  expect(screen.getByText('3 items need you')).toBeVisible();

  click('Back');
  await screen.findByText('TEST-a-50-ticket');
  expect(address()).toBe(LATER);
  expect(repository()).toHaveTextContent(APP_A);
  expectCounts(53, 2);
  click('Forward');
  await screen.findByText('TEST-b-0-ticket');
  expect(repository()).toHaveTextContent(APP_B);
  expectCounts(54, 3);
  expectNoSourceReads();
});

it.each(ROLES)('lets %s clear the repository from a later page', async role => {
  const requests = await openLaterPage(role);
  choose('All repositories');
  await screen.findByText('global-0-ticket');
  expect(address()).toBe('?filter=running');
  expect(requests[requests.length - 1]).toBe('/api/work-items?offset=0&limit=50&status=active%2Cpreparing');
  expect(repository()).toHaveTextContent('All repositories');
  expectCounts(107, 5);
  expect(screen.getByText('5 items need you')).toBeVisible();
  expectNoSourceReads();
});

it.each(ROLES)('lets %s choose a repository with no items and leave it again', async role => {
  await openLaterPage(role);
  choose('team/empty');
  await screen.findByText('No work items match this filter.');
  expect(repository()).toHaveTextContent('team/empty');
  expectCounts(0, 0);
  expect(screen.queryByRole('region', { name: 'Needs you' })).toBeNull();
  choose(APP_A);
  await screen.findByText('TEST-a-0-ticket');
  expectNoSourceReads();
});

/** The first choices read fails; the next one answers. */
function failFirstChoices() {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(page('TEST-a', 0));
  vi.mocked(auth.apiFetch).mockRejectedValueOnce(new Error('TEST-choices unavailable'))
    .mockResolvedValueOnce(Response.json(choices));
}

it('keeps a linked key on a failed choices read and restores its name on a shared notice', async () => {
  failFirstChoices();
  show();
  expect(repository()).toHaveTextContent('TEST-a');
  await screen.findByText(/TEST-choices unavailable/);
  expect(repository()).toHaveTextContent('TEST-a');
  FakeSocket.push({ changed: '*' });
  await waitFor(() => expect(repository()).toHaveTextContent(APP_A));
  expect(address()).toBe('?repo=TEST-a&filter=running');
});

it('reads the choices again on Refresh after a failed read, with no change notice', async () => {
  failFirstChoices();
  show();
  await screen.findByText(/TEST-choices unavailable/);
  fireEvent.click(await screen.findByRole('button', { name: 'Refresh work items' }));
  await waitFor(() => expect(repository()).toHaveTextContent(APP_A));
  expect(screen.queryByText(/TEST-choices unavailable/)).toBeNull();
});
