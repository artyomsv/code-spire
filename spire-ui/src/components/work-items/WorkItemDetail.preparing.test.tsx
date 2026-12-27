import { screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { renderWithQuery } from '../../test/queryWrapper';
import { mockFeedAndQueue } from '../../test/workItemFeed';
import { SIGNED_IN, item } from '../../test/workItemsList';
import WorkItemDetail from './WorkItemDetail';

beforeEach(() => {
  mockFeedAndQueue();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(api, 'getWorkItemTracker').mockRejectedValue(new Error('TEST-no tracker'));
});

const preparing: api.WorkItemDetail = { ...item(), reason: 'specification_required', preparing: true, effectiveModes: { PLAN: 'approve' },
  admittedModes: { PLAN: 'approve' }, policyReason: 'TEST-policy', ceiling: null, appliedLabels: [], ignoredLabels: [], events: [] };

function open(detail: api.WorkItemDetail) {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail);
  renderWithQuery(<MemoryRouter initialEntries={['/work-items/TEST-item-0']}>
    <Routes><Route path="/work-items/:id" element={<WorkItemDetail />} /></Routes>
  </MemoryRouter>);
}

it('does not call a wait for the rate limit a failure', async () => {
  open({ ...preparing, preparationHealth: { reason: 'tracker_rate_limited', attempts: 0, lastAt: '2026-12-24T00:00:00Z', retryAfter: '2026-12-24T00:10:00Z' } });
  expect(await screen.findByText(/The factory waits for that and then goes on/)).toBeInTheDocument();
  expect(screen.queryByText(/could not prepare this task/)).not.toBeInTheDocument();
});

// Review finding: the pill said Preparing while the step below it asked for a specification.
it('says that the factory prepares the task and still lets a person do it by hand', async () => {
  open(preparing);
  const step = await screen.findByRole('listitem', { name: 'Step 2: Specification' });
  expect(step).toHaveTextContent('The factory is preparing this task from its ticket.');
  expect(step).not.toHaveTextContent('A specification is required');
  expect(within(step).getByRole('button', { name: 'Prepare the task' })).toBeInTheDocument();
});
