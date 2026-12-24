import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { evidence, item, row } from '../../test/decisionPanelFixture';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';
import { SIGNED_IN } from '../../test/workItemsList';
import * as approvalsApi from './approvalsApi';
import DecisionPanel from './DecisionPanel';
import WorkItemDetail from './WorkItemDetail';
import * as preparation from './workPreparationApi';

// The title the server keeps on the work item (artyomsv/code-spire#643), on the item's own page and beside a decision.
const stored = { ...item, title: 'TEST-stored title' };

afterEach(cleanup);
beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(stored);
  vi.spyOn(approvalsApi, 'approvals').mockResolvedValue([row]);
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue(evidence);
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
});

function trackerSays(title: string) {
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title, body: 'TEST-body', trackerStatus: 'open' });
}

function showDetail() {
  render(<MemoryRouter initialEntries={['/work-items/' + item.id]}><Routes>
    <Route path="/work-items/:id" element={<WorkItemDetail />} />
  </Routes></MemoryRouter>, { wrapper: queryWrapper() });
}

it('heads the detail with the stored title, also when the tracker cannot be read', async () => {
  vi.spyOn(api, 'getWorkItemTracker').mockRejectedValue(new Error('TEST-forge read failed'));
  showDetail();
  expect(await screen.findByRole('heading', { level: 2, name: 'TEST-stored title' })).toBeInTheDocument();
  expect(await screen.findByText(/Tracker unavailable/)).toBeInTheDocument();
});

// A rename that no scan has seen yet: without the new title, "the ticket changed" would point at an unchanged text.
it('shows the title the ticket has now when it differs from the stored one', async () => {
  trackerSays('TEST-renamed title');
  showDetail();
  expect(await screen.findByText('Title in the tracker now: TEST-renamed title')).toBeInTheDocument();
  expect(screen.getByRole('heading', { level: 2, name: 'TEST-stored title' })).toBeInTheDocument();
});

it('does not repeat a title that is the same', async () => {
  trackerSays('TEST-stored title');
  showDetail();
  await screen.findByText('Tracker status: open');
  expect(screen.queryByText(/Title in the tracker now/)).toBeNull();
});

it('does not repeat the live title when it already heads the page', async () => {
  vi.mocked(api.getWorkItem).mockResolvedValue(item);
  trackerSays('TEST-live title');
  showDetail();
  expect(await screen.findByRole('heading', { level: 2, name: 'TEST-live title' })).toBeInTheDocument();
  expect(screen.queryByText(/Title in the tracker now/)).toBeNull();
});

// A link to a decision can name an item that is not on the open list page.
it('names the ticket of a decision by the stored title when the page gives none', async () => {
  render(<MemoryRouter><DecisionPanel itemId={item.id} title={null} onClose={vi.fn()} onDecided={vi.fn()} /></MemoryRouter>, { wrapper: queryWrapper() });
  expect(await screen.findByText('TEST-stored title · TEST-42 · TEST-owner/TEST-repo')).toBeInTheDocument();
});
