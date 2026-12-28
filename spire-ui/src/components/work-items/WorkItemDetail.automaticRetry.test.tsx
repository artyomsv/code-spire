import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';
import { stopped } from '../../test/raiseLimitsFixture';
import { SIGNED_IN } from '../../test/workItemsList';
import WorkItemDetail from './WorkItemDetail';

beforeEach(() => {
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(auth, 'apiFetch').mockImplementation(async () => Response.json({ reason: 'TEST-no other reads' }, { status: 404 }));
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: '', trackerStatus: 'open' });
});

function show(overrides: Partial<api.WorkItemDetail>) {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...stopped, reason: 'review_fix_checks_left', limitStop: null, ...overrides });
  render(<MemoryRouter initialEntries={['/work-items/TEST-item']}><Routes>
    <Route path="/work-items/:id" element={<WorkItemDetail />} />
  </Routes></MemoryRouter>, { wrapper: queryWrapper() });
}

it.each([
  ['retry_new_conflict', 'The factory tried again by itself: the pull request conflicts with its base branch'],
  ['retry_review_passed', 'The factory went on by itself: the review of this commit passed'],
  ['retry_land_cause_gone', 'The factory went on by itself: nothing blocks the merge any more'],
])('tells an automatic try in the history as a sentence that names no person: %s', async (reason, text) => {
  show({ events: [{ sequence: 4, type: 'AUTOMATIC_RETRY', reason, occurredAt: '1970-01-01T00:00:00Z', operator: null }] });
  // The whole text of the entry, so neither the milestone nor an actor stands beside the sentence.
  expect(await screen.findByText(text)).toBeInTheDocument();
});

it('says where the item stands what the factory waits for', async () => {
  show({ automaticRetry: { state: 'waiting', waitsFor: ['conflict'], change: null, at: null } });
  const step = await screen.findByRole('region', { name: 'Where it stands' });
  expect(step).toContainElement(screen.getByRole('group', { name: 'Automatic try' }));
});
