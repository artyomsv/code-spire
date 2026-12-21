import { act, cleanup, fireEvent, screen, waitFor } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import type { WorkItemDetail as Detail } from '../../api';
import { item, detail, showDetail, deliveredExecution, readmitOffered, SIGNED_IN } from './workItemTestFixture';

it('never offers resume or readmission for a retired identity', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...detail(), workflowStatus: 'retired' });
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: 'TEST-body', trackerStatus: 'open' });
  showDetail();await screen.findByText('TEST-title');await act(async () => {});
  expect(screen.queryByRole('button', { name: 'Recheck and resume' })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Re-admit under current policy' })).not.toBeInTheDocument();
});

it('offers no resume for a suspended item with nothing to re-observe, and says why', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...detail(), workflowStatus: 'suspended', preparation: null });
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: 'TEST-body', trackerStatus: 'open' });
  showDetail();
  expect(await screen.findByText(/has no branch to re-observe/)).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Recheck and resume' })).toBeNull();
});
// Review finding: a finished journey has no current step, so re-admission had nowhere to appear.
it('keeps re-admission reachable once every step is done', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...detail(), phase: 'complete', workflowStatus: 'completed', reason: 'all_phases_completed' });
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: 'TEST-body', trackerStatus: 'open' });
  showDetail();
  expect(await screen.findByRole('button', { name: 'Re-admit under current policy' })).toBeInTheDocument();
});
// M4 land (spec §7.9): a merged pull request cannot be built again beside itself, and a handed item goes on with Retry land.
it.each([
  { cause: 'deletion', generated: false },
  { cause: 'transfer', generated: true },
])('keeps a stopped source retired after reload following $cause', async ({ cause, generated }) => {
  const stopped: Detail = { ...detail(), workflowStatus: 'stopped', generated, reason: 'work_item_stopped_by_operator',
    revision: 3, events: [...detail().events,
      { sequence: 1, type: 'WORK_ITEM_RETIRED', reason: 'issue_retired', occurredAt: item().updatedAt, note: 'Confirmed issue ' + cause },
      { sequence: 2, type: 'WORK_ITEM_STOPPED', reason: 'work_item_stopped_by_operator', occurredAt: item().updatedAt, operator: 'TEST-admin', note: 'TEST-stop' }] };
  expect(await readmitOffered(stopped)).toBe(false);
  cleanup();
  showDetail('?prepare=1');
  await screen.findByText('TEST-title');
  await act(async () => {});
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(screen.getByText(/^WORK_ITEM_STOPPED:/)).toHaveTextContent('An operator stopped this work item. · TEST-admin · TEST-stop');
  expect(screen.getByText('WORK_ITEM_RETIRED: Confirmed issue ' + cause)).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /Re-admit|Recheck and resume|Prepare again|Prepare the task/ })).toBeNull();
  expect(screen.queryByRole('checkbox', { name: /Regenerate/ })).toBeNull();
});

it('allows explicit readmission after an ordinary Stop', async () => {
  expect(await readmitOffered({ ...detail(), workflowStatus: 'stopped', reason: 'work_item_stopped_by_operator' })).toBe(true);
});

it('offers no re-admission for a landed item', async () => {
  expect(await readmitOffered({ ...detail(), phase: 'complete', workflowStatus: 'completed', reason: 'landed', progress: { execution: deliveredExecution(true) } })).toBe(false);
});
it('offers no re-admission while an item waits at land for the operator', async () => {
  expect(await readmitOffered({ ...detail(), phase: 'land', workflowStatus: 'awaiting_input', reason: 'land_blocked', progress: { execution: deliveredExecution(false) } })).toBe(false);
});
// Review of slice 8: waiting at land for any other reason still keeps the delivered pull request open, so readmit stays hidden (A8);
// Recheck is what answers it.
it('offers Recheck but no re-admission while an item waits at land on unknown usage', async () => {
  expect(await readmitOffered({ ...detail(), phase: 'land', workflowStatus: 'awaiting_input', reason: 'run_usage_unknown', progress: { execution: deliveredExecution(false) } })).toBe(false);
  expect(screen.getByRole('button', { name: 'Recheck and resume' })).toBeInTheDocument();
});
it('offers no re-admission while an item waits at land for a capability', async () => {
  expect(await readmitOffered({ ...detail(), phase: 'land', workflowStatus: 'capability_unavailable', reason: 'land_capability_unavailable', progress: { execution: deliveredExecution(false) } })).toBe(false);
});
// M4 land fix (Review Focus 15): readmit there would build a second pull request beside the open one, and the history that says so is the server's.
it('offers no re-admission while a land fix is in progress', async () => {
  expect(await readmitOffered({ ...detail(), phase: 'build', workflowStatus: 'awaiting_input', reason: 'run_usage_unknown', progress: { execution: deliveredExecution(false) },
    land: { state: 'fixing', reason: 'land_checks_failed', message: null, checks: null, method: 'merge', ticketRule: 'comment', branchDeleted: null, note: null,
      attempt: 1, attemptsAllowed: 3, fixInProgress: true, handedOver: false, stoppable: false } })).toBe(false);
});
// M4 slice 3 (§6.11, A7): readmit reuses a generated item's approved specification and plan; Regenerate writes them again.
it('the readmit dialog offers Regenerate only for generated items', async () => {
  const finished: Detail = { ...detail(), phase: 'complete', workflowStatus: 'completed', reason: 'all_phases_completed' };
  expect(await readmitOffered(finished)).toBe(true);
  expect(screen.queryByRole('checkbox', { name: 'Regenerate specification and plan' })).toBeNull();
  cleanup();
  vi.spyOn(api, 'resumeWorkItem').mockResolvedValue({ reason: 'specification_to_write' });
  const generated: Detail = { ...finished, generated: true };
  expect(await readmitOffered(generated)).toBe(true);
  fireEvent.click(screen.getByRole('checkbox', { name: 'Regenerate specification and plan' }));
  fireEvent.click(screen.getByRole('button', { name: 'Re-admit under current policy' }));
  await waitFor(() => expect(api.resumeWorkItem).toHaveBeenCalledWith(generated, true, undefined, true));
});
// M4 land slice 8 (spec §7.6, A3): a handed item goes on with Retry land or Stop, both with a note; Recheck would reopen land without one.
/** The hand-off flag controls Retry land. Stop ignores the legacy stoppable flag. */

it.each(['work_item_stopped_by_operator', 'verify_stopped_by_operator', 'gate_rejected',
  'land_stopped_by_operator', 'review_fix_stopped_by_operator'])('blocks preparation after %s', async reason => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...detail(), workflowStatus: 'stopped', reason });
  showDetail('?prepare=1');
  await screen.findByRole('button', { name: 'Re-admit under current policy' });
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(screen.queryByRole('button', { name: /Prepare/ })).toBeNull();
});

it('shows a late landing without offering to rebuild it', async () => {
  expect(await readmitOffered({ ...detail(), phase: 'land', workflowStatus: 'stopped', reason: 'land_stopped_by_operator',
    progress: { execution: deliveredExecution(true) } })).toBe(false);
  expect(screen.getByText('Merged ccccccc by the factory, branch kept')).toBeInTheDocument();
});

it('shows the late push and names the people in full history', async () => {
  const event = detail().events[0];
  await readmitOffered({ ...detail(), phase: 'deliver', workflowStatus: 'stopped', reason: 'work_item_stopped_by_operator',
    pushObservedAfterStop: true, progress: { execution: { ...deliveredExecution(false), pullRequest: null } },
    operators: [{ subject: 'TEST-subject', username: 'TEST-admin', displayName: 'TEST-Pat' }],
    events: [{ ...event, type: 'GATE_RESOLVED', resolver: 'TEST-subject' },
      { ...event, sequence: 1, type: 'WORK_ITEM_STOPPED', operator: 'TEST-subject' }] });
  expect(screen.getByText(/push confirmed after Stop/)).toBeInTheDocument();
  expect(screen.getByText(/^GATE_RESOLVED:/)).toHaveTextContent('TEST-Pat');
  expect(screen.getByText(/^WORK_ITEM_STOPPED:/)).toHaveTextContent('TEST-Pat');
});
