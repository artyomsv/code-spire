import { fireEvent, screen, within } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { PAGE_SIZE } from '../../hooks/useListParams';
import { mockListReads } from '../../test/workItemsList';
import { renderWithQuery } from '../../test/queryWrapper';
import WorkItems from './WorkItems';

beforeEach(() => {
  mockListReads();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({
    authEnabled: true, authenticated: true, user: 'TEST-reader', roles: ['spire-viewer'],
  });
});

function LocationProbe() {
  const { pathname, search } = useLocation();
  return <span data-testid="location">{pathname}{search}</span>;
}

function mount(url: string) {
  return renderWithQuery(<MemoryRouter initialEntries={[url]}><LocationProbe /><WorkItems /></MemoryRouter>);
}

function filtersGroup() {
  return within(screen.getByRole('group', { name: 'Filter work items' }));
}

// The count is in a nested span. Its accessible name may join the label without a space.
function chipName(label: 'All' | 'Needs you' | 'Not eligible', count: number) {
  return (name: string) => name === `${label} ${count}` || name === `${label}${count}`;
}

function show(page: api.WorkItemPage, url = '/work-items') {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(page);
  mount(url);
  return filtersGroup();
}

const row: api.WorkItemSummary = {
  id: 'TEST-item', sourceId: 'TEST-source', repositoryId: 'TEST-repository',
  repository: 'TEST-owner/TEST-repo', issueKey: 'TEST-1', trackerUrl: 'https://example.invalid/TEST-1',
  generation: 1, phase: 'spec', workflowStatus: 'active', reason: 'phase_started',
  profile: null, revision: 1, updatedAt: '2026-09-13T12:00:00Z',
};

it('uses the supplied All count and named buckets while the pager follows Running', async () => {
  // Deliberately partial buckets so summing them cannot reproduce the supplied aggregate.
  const filters = show({
    items: [row], offset: 50, limit: 50, total: 51,
    counts: { all: 83, not_eligible: 594, active: 51, completed: 3, awaiting_input: 2, suspended: 1 },
  }, '/work-items?filter=running&page=2');
  expect(await filters.findByRole('button', { name: chipName('All', 83) })).toBeInTheDocument();
  expect(filters.getByRole('button', { name: chipName('Not eligible', 594) })).toBeInTheDocument();
  expect(filters.getByRole('button', { name: chipName('Needs you', 3) })).toBeInTheDocument();
  expect(screen.getByRole('region', { name: 'Needs you' })).toHaveTextContent('3 items need you');
  expect(screen.getByRole('group', { name: 'Pages' })).toHaveTextContent('51–51 of 51');
});

it('shows a zero aggregate when every item is ineligible', async () => {
  const filters = show({ items: [], offset: 0, limit: 50, total: 0, counts: { all: 0, not_eligible: 2 } });
  expect(await filters.findByRole('button', { name: chipName('All', 0) })).toBeInTheDocument();
  expect(filters.getByRole('button', { name: chipName('Not eligible', 2) })).toBeInTheDocument();
});

it('leaves All unnumbered when an older server supplies only status buckets', async () => {
  const filters = show({ items: [], offset: 0, limit: 50, total: 0, counts: { not_eligible: 2 } });
  await filters.findByRole('button', { name: chipName('Not eligible', 2) });
  expect(filters.getByRole('button', { name: 'All' })).toBeInTheDocument();
});

const counts = { all: PAGE_SIZE + 2, active: PAGE_SIZE + 2, not_eligible: PAGE_SIZE + 5 };

async function listResponse(url: string) {
  const params = new URL(url, 'https://example.invalid').searchParams;
  const offset = Number(params.get('offset'));
  const limit = Number(params.get('limit'));
  const workflowStatus = params.get('status') === 'not_eligible' ? 'not_eligible' : 'active';
  const total = counts[workflowStatus];
  const items = Array.from({ length: Math.min(limit, total - offset) }, (_, i) => ({
    ...row, workflowStatus, id: `TEST-item-${offset + i}`, issueKey: `TEST-${offset + i}`,
  }));
  return Response.json({ items, offset, limit, total, counts });
}

function currentUrl() {
  return screen.getByTestId('location').textContent ?? '';
}

async function expectPage(filter: 'all' | 'ignored', offset: number) {
  const ignored = filter === 'ignored';
  const total = ignored ? counts.not_eligible : counts.all;
  const end = Math.min(offset + PAGE_SIZE, total);
  const range = await screen.findByText(`${offset + 1}–${end} of ${total}`);
  const pager = screen.getByRole('group', { name: 'Pages' });
  expect(pager).toContainElement(range);

  const filters = filtersGroup();
  expect(filters.getAllByRole('button', { name: /^Not eligible/ })).toHaveLength(1);
  const all = filters.getByRole('button', { name: chipName('All', counts.all), pressed: !ignored });
  const excluded = filters.getByRole('button', { name: chipName('Not eligible', counts.not_eligible), pressed: ignored });

  const status = ignored ? '&status=not_eligible' : '';
  expect(auth.apiFetch).toHaveBeenCalledTimes(1);
  expect(auth.apiFetch).toHaveBeenCalledWith(`/api/work-items?offset=${offset}&limit=${PAGE_SIZE}${status}`);
  vi.mocked(auth.apiFetch).mockClear();
  return { all, excluded, pager };
}

it('restores a shared Not eligible link and resets both filter changes to page one', async () => {
  vi.spyOn(auth, 'apiFetch').mockImplementation(listResponse);
  const initial = mount('/work-items?page=2');
  const second = await expectPage('all', PAGE_SIZE);
  fireEvent.click(second.excluded);
  await expectPage('ignored', 0);
  const shared = currentUrl();
  expect(shared).toBe('/work-items?filter=ignored');
  initial.unmount();

  mount(shared);
  const restored = await expectPage('ignored', 0);
  expect(currentUrl()).toBe(shared);
  fireEvent.click(within(restored.pager).getByRole('button', { name: 'Next page' }));
  const last = await expectPage('ignored', PAGE_SIZE);
  expect(currentUrl()).toBe(`${shared}&page=2`);

  fireEvent.click(last.all);
  await expectPage('all', 0);
  expect(currentUrl()).toBe('/work-items');
});
