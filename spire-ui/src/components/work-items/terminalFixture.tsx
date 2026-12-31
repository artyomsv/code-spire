import { QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, expect, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { createQueryClient } from '../../queryClient';
import { evidence, item, row } from '../../test/decisionPanelFixture';
import { mockListReads } from '../../test/workItemsList';
import { FakeSocket } from '../../test/fakeSocket';
import { openWideWindow } from '../../test/wideWindow';
import * as approvalsApi from './approvalsApi';
import * as preparation from './workPreparationApi';
import WorkItemDetail from './WorkItemDetail';
import WorkItems from './WorkItems';

export const operator = 'TEST-admin';
export const note = 'Delivered manually';
export const invalid: api.WorkItemDetail = { ...item, issueKey: 'TEST-627', reason: 'plan_invalid',
  workflowStatus: 'awaiting_input', appliedLabels: [], preparation: null, gate: null };
export const waiting: api.WorkItemDetail = { ...item, issueKey: 'TEST-623', reason: 'policy_changed_requires_new_decision',
  profile: { id: 'TEST-profile', name: 'TEST-saved', version: row.gate.policyRevision + 1 } };

beforeEach(() => {
  mockListReads();
  openWideWindow();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: operator, roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItemTracker').mockRejectedValue(new Error('TEST-tracker offline'));
  vi.spyOn(preparation, 'preparationEvidence').mockResolvedValue(evidence);
});

export function session(initial: api.WorkItemDetail, address: string, firstApproval?: Promise<approvalsApi.Approval[]>) {
  let current = initial;
  let superseded: approvalsApi.Gate | null = null;
  function closeTicket(closureDeliveries?: api.WorkItemDetail['closureDeliveries']) {
    if (initial.gate?.state === 'OPEN') {
      superseded = { ...initial.gate, state: 'SUPERSEDED', version: initial.gate.version + 1 };
    }
    const reason = 'ticket_closed_externally';
    current = { ...initial, closureDeliveries, workflowStatus: 'completed', reason, gate: null, limitStop: null, revision: initial.revision + 1,
      events: [...initial.events, { sequence: initial.revision + 1, phase: initial.phase, generation: initial.generation,
        occurredAt: initial.updatedAt, reason, type: 'TICKET_CLOSED_EXTERNALLY' }] };
    FakeSocket.push({ changed: [initial.id] });
  }
  function commit() {
    const reason = initial.gate ? 'gate_rejected' : 'work_item_stopped_by_operator';
    const gate: approvalsApi.Gate | null = initial.gate ? { ...initial.gate, state: 'REJECTED',
      version: initial.gate.version + 1, resolver: operator, channel: 'dashboard', note } : null;
    current = { ...initial, gate, reason, revision: initial.revision + 1, workflowStatus: 'stopped',
      events: [{ sequence: 2, phase: 'plan', generation: initial.generation, occurredAt: initial.updatedAt, reason,
        ...(gate ? { type: 'GATE_RESOLVED', resolver: operator, gateState: gate.state }
          : { type: 'WORK_ITEM_STOPPED', operator, note }) }] };
  }
  const read = vi.spyOn(api, 'getWorkItem').mockImplementation(async () => current);
  vi.spyOn(api, 'getWorkItems').mockImplementation(async ({ offset = 0, limit = 50, statuses = [] } = {}) => {
    const items = !statuses.length || statuses.includes(current.workflowStatus) ? [current] : [];
    return { offset, limit, items, total: items.length, counts: { [current.workflowStatus]: 1 } };
  });
  const approvals = vi.spyOn(approvalsApi, 'approvals').mockImplementation(async history =>
    history && superseded ? [{ ...row, gate: superseded }] :
    current.gate && (current.gate.state !== 'OPEN') === history ? [{ ...row, issueKey: current.issueKey, gate: current.gate }] : []);
  if (firstApproval) approvals.mockReturnValueOnce(firstApproval);
  vi.spyOn(api, 'stopLand').mockImplementation(async () => { commit(); return { reason: current.reason }; });
  vi.spyOn(approvalsApi, 'answer').mockImplementation(async () => commit());
  const client = createQueryClient();
  const { unmount } = render(<QueryClientProvider client={client}><MemoryRouter initialEntries={[address]}>
    <Routes>
      <Route path="/work-items" element={<WorkItems />} />
      <Route path="/work-items/:id" element={<WorkItemDetail />} />
    </Routes>
  </MemoryRouter></QueryClientProvider>);
  return { client, commit, read, closeTicket, unmount, snapshot: () => current };
}

export const needs = '/work-items?filter=needs-you';
export const button = (name: string | RegExp) => screen.getByRole('button', { name });

export function noActions() {
  expect(screen.queryByRole('button', { name: /^(Stop work item|Review the plan decision|Reject|Approve)$/ })).toBeNull();
}
