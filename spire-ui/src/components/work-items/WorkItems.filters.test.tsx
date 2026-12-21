import { screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { FakeSocket } from '../../test/fakeSocket';
import { renderWithQuery } from '../../test/queryWrapper';
import WorkItems from './WorkItems';

beforeEach(() => {
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({
    authEnabled: true, authenticated: true, user: 'TEST-reader', roles: ['spire-viewer'],
  });
  vi.spyOn(api, 'getWorkItemTracker').mockRejectedValue(new Error('TEST-no tracker'));
});

function show(page: api.WorkItemPage, url = '/work-items') {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue(page);
  renderWithQuery(<MemoryRouter initialEntries={[url]}><WorkItems /></MemoryRouter>);
  return within(screen.getByRole('group', { name: 'Filter work items' }));
}

it('uses the supplied All count and named buckets while the pager follows Running', async () => {
  const row: api.WorkItemSummary = {
    id: 'TEST-item', sourceId: 'TEST-source', repositoryId: 'TEST-repository',
    repository: 'TEST-owner/TEST-repo', issueKey: 'TEST-1', trackerUrl: 'https://example.invalid/TEST-1',
    generation: 1, phase: 'spec', workflowStatus: 'active', reason: 'phase_started',
    profile: null, revision: 1, updatedAt: '2026-09-13T12:00:00Z',
  };
  // Deliberately partial buckets so summing them cannot reproduce the supplied aggregate.
  const filters = show({
    items: [row], offset: 50, limit: 50, total: 51,
    counts: { all: 83, not_eligible: 594, active: 51, completed: 3, awaiting_input: 2, suspended: 1 },
  }, '/work-items?filter=running&page=2');
  expect(await filters.findByRole('button', { name: 'All 83' })).toBeInTheDocument();
  expect(filters.getByRole('button', { name: 'Not eligible 594' })).toBeInTheDocument();
  expect(filters.getByRole('button', { name: 'Needs you 3' })).toBeInTheDocument();
  expect(screen.getByRole('region', { name: 'Needs you' })).toHaveTextContent('3 items need you');
  expect(screen.getByRole('group', { name: 'Pages' })).toHaveTextContent('51–51 of 51');
});

it('shows a zero aggregate when every item is ineligible', async () => {
  const filters = show({ items: [], offset: 0, limit: 50, total: 0, counts: { all: 0, not_eligible: 2 } });
  expect(await filters.findByRole('button', { name: 'All 0' })).toBeInTheDocument();
  expect(filters.getByRole('button', { name: 'Not eligible 2' })).toBeInTheDocument();
});

it('leaves All unnumbered when an older server supplies only status buckets', async () => {
  const filters = show({ items: [], offset: 0, limit: 50, total: 0, counts: { not_eligible: 2 } });
  await filters.findByRole('button', { name: 'Not eligible 2' });
  expect(filters.getByRole('button', { name: 'All' })).toBeInTheDocument();
});
