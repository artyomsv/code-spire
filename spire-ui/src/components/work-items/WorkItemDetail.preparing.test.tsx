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

// Review finding: the pill said Preparing while the step below it asked for a specification.
it('says that the factory prepares the task and still lets a person do it by hand', async () => {
  const preparing: api.WorkItemDetail = { ...item(), reason: 'specification_required', preparing: true, effectiveModes: { PLAN: 'approve' },
    admittedModes: { PLAN: 'approve' }, policyReason: 'TEST-policy', ceiling: null, appliedLabels: [], ignoredLabels: [], events: [] };
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(preparing);
  renderWithQuery(<MemoryRouter initialEntries={['/work-items/TEST-item-0']}>
    <Routes><Route path="/work-items/:id" element={<WorkItemDetail />} /></Routes>
  </MemoryRouter>);
  const step = await screen.findByRole('listitem', { name: 'Step 2: Specification' });
  expect(step).toHaveTextContent('The factory is preparing this task from its ticket.');
  expect(step).not.toHaveTextContent('A specification is required');
  expect(within(step).getByRole('button', { name: 'Prepare the task' })).toBeInTheDocument();
});
