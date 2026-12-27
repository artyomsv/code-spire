import { fireEvent, render, screen } from '@testing-library/react';
import { Link, MemoryRouter, useLocation, useNavigate } from 'react-router';
import { expect, vi } from 'vitest';
import * as api from '../api';
import * as auth from '../auth';
import WorkItems from '../components/work-items/WorkItems';
import * as sources from '../components/work-items/workSourcesApi';
import { queryWrapper } from './queryWrapper';
import { mockFeedAndQueue } from './workItemFeed';

/** A signed-in viewer, a fake change feed and no ticket titles, work sources or run worker. */
export function mockRepositoryReads() {
  vi.spyOn(auth, 'apiFetch').mockImplementation(async () => Response.json([]));
  mockFeedAndQueue();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({
    authEnabled: true, authenticated: true, user: 'TEST-viewer', roles: ['spire-viewer'],
  });
  vi.spyOn(api, 'getWorkItemTracker').mockRejectedValue(new Error('TEST-no title'));
  vi.spyOn(sources, 'fetchWorkSources').mockResolvedValue([]);
}

/** The first page of the Running filter in repository TEST-a, as the list asks for it. */
export const running = { offset: 0, limit: 50, statuses: ['active', 'preparing'], repo: 'TEST-a' };

export function page(repo: string, active: number, offset = 0): api.WorkItemPage {
  return {
    items: active > offset ? [{
      id: repo + '-item', sourceId: 'TEST-source', repositoryId: repo, repository: 'TEST-owner/' + repo,
      issueKey: repo + '-ticket', trackerUrl: 'https://example.invalid/TEST-ticket', generation: 1,
      phase: 'spec', workflowStatus: 'active', reason: 'phase_started', profile: null,
      revision: 1, updatedAt: '2026-09-13T12:00:00Z',
    }] : [],
    total: active, offset, limit: 50, counts: { all: active, active },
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

export function show(search = '?repo=TEST-a&filter=running') {
  return render(<MemoryRouter initialEntries={['/work-items' + search]}>
    <History /><WorkItems />
  </MemoryRouter>, { wrapper: queryWrapper() });
}

export function click(name: string | RegExp) {
  fireEvent.click(screen.getByRole('button', { name }));
}

/** A filter button's label and count without spaces, so the whole count is compared and not a part of a longer one. */
function chipText(name: RegExp) {
  return screen.getByRole('button', { name }).textContent?.replace(/\s/g, '');
}

export function expectCounts(all: number, needs: number) {
  expect(chipText(/^All/)).toBe('All' + all);
  expect(chipText(/^Needs you/)).toBe('Needsyou' + needs);
}
