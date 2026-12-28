import { act, cleanup, fireEvent, screen } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import type { WorkItemDetail as Detail } from '../../api';
import { item, detail, showDetail, deliveredExecution, readmitOffered, SIGNED_IN } from './workItemTestFixture';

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
  fireEvent.click(screen.getByRole('button', { name: /^Step 4: Build/ }));
  expect(screen.getByText(/push confirmed after Stop/)).toBeInTheDocument();
  expect(screen.getByText(/^GATE_RESOLVED:/)).toHaveTextContent('TEST-Pat');
  expect(screen.getByText(/^WORK_ITEM_STOPPED:/)).toHaveTextContent('TEST-Pat');
});
