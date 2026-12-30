import { render, screen } from '@testing-library/react';
import { Link, MemoryRouter, Route, Routes } from 'react-router';
import { vi } from 'vitest';
import * as api from '../../api';
import type { WorkItemDetail as Detail } from '../../api';
import WorkItemDetail from './WorkItemDetail';
import { queryWrapper } from '../../test/queryWrapper';
import { item } from '../../test/workItemsList';

export function detail(): Detail {
  return { ...item(), effectiveModes: { PLAN: 'approve' }, admittedModes: { PLAN: 'approve' }, policyReason: 'policy_clamped',
    ceiling: item().profile, appliedLabels: [{ label: 'TEST-autonomous', actorId: '900123', origin: 'AUDIT_TRAIL', eventId: 'TEST-event', profileId: 'TEST-profile', profileVersion: 1 }],
    ignoredLabels: [], events: [{ sequence: 0, type: 'Admitted', reason: 'Allowed current label.', occurredAt: item().updatedAt }] };
}
export function showDetail(search = '') {
  render(<MemoryRouter initialEntries={['/work-items/TEST-item-0' + search]}><Link to="/work-items/TEST-item-1">TEST-next item</Link><Routes>
    <Route path="/work-items/:id" element={<WorkItemDetail />} />
  </Routes></MemoryRouter>, { wrapper: queryWrapper() });
}

export function trackerAnswers() {
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: 'TEST-body', trackerStatus: 'open' });
}
export async function showTitledDetail() {
  showDetail();
  await screen.findByRole('heading', { level: 2, name: 'TEST-title' });
}
