import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';
import { numbers, stopped } from '../../test/raiseLimitsFixture';
import { SIGNED_IN } from '../../test/workItemsList';
import WorkItemDetail from './WorkItemDetail';
import type { WorkItemRaise } from './workItemDetailTypes';

const granted: WorkItemRaise = { from: numbers, to: { ...numbers, maxRepairsPerItem: 20 }, adopted: false, extraRuns: 0, extraRepairs: 5, profiles: [], ceiling: null };
const adopted: WorkItemRaise = { from: numbers, to: { ...numbers, maxCostMillicents: 2_000_001 }, adopted: true, extraRuns: 0, extraRepairs: 0,
  profiles: [{ name: 'TEST-large', version: 4 }], ceiling: { name: 'TEST-team', version: 2 } };

beforeEach(() => {
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(auth, 'apiFetch').mockImplementation(async () => Response.json({ reason: 'TEST-no other reads' }, { status: 404 }));
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: '', trackerStatus: 'open' });
});

function showHistory(...raises: WorkItemRaise[]) {
  const events = raises.map((raise, index): api.WorkItemMilestone => ({ sequence: index + 4, type: 'LIMITS_RAISED', reason: 'review_fix_item_limit_reached',
    occurredAt: '1970-01-01T00:00:00Z', operator: 'TEST-subject', note: 'TEST-why', raise }));
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...stopped, events,
    operators: [{ subject: 'TEST-subject', username: 'TEST-admin', displayName: 'TEST-Ada' }] });
  render(<MemoryRouter initialEntries={['/work-items/TEST-item']}><Routes>
    <Route path="/work-items/:id" element={<WorkItemDetail />} />
  </Routes></MemoryRouter>, { wrapper: queryWrapper() });
}

it('names the operator, both numbers and the source of adopted limits', async () => {
  showHistory(granted, adopted);
  expect(await screen.findByText('Limits raised by TEST-Ada: repairs per item 15 to 20. TEST-why')).toBeInTheDocument();
  expect(screen.getByText('Limits raised by TEST-Ada: cost $20.00000 to $20.00001, with the limits of profile TEST-large v4 and ceiling TEST-team v2. TEST-why')).toBeInTheDocument();
  expect(await screen.findByRole('button', { name: 'Raise limits' })).toBeInTheDocument();
});

it('names every profile that gave the adopted limits', async () => {
  showHistory({ ...adopted, profiles: [{ name: 'TEST-a', version: 1 }, { name: 'TEST-b', version: 2 }, { name: 'TEST-c', version: 3 }] });
  expect(await screen.findByText(/, with the lowest limits of profiles TEST-a v1, TEST-b v2 and TEST-c v3, and of ceiling TEST-team v2\. TEST-why$/)).toBeInTheDocument();
});

it('names the ceiling alone when no profile was recorded', async () => {
  showHistory({ ...adopted, profiles: [] });
  expect(await screen.findByText(/, with the limits of ceiling TEST-team v2\. TEST-why$/)).toBeInTheDocument();
});
