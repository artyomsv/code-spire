import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { item } from '../../test/decisionPanelFixture';
import * as approvalsApi from './approvalsApi';
import { workKeys } from './workQueries';
import { preview, stopped as atLimit } from '../../test/raiseLimitsFixture';
import * as limits from './raiseLimitsApi';
import * as review from './workReviewApi';
import { waiting, session, needs, button, noActions } from './terminalFixture';

const explanation = 'The ticket was closed outside the factory.';

async function checkDetail(phase: string) {
  const reviewing = phase === 'review';
  await screen.findByRole('button', { name: 'Re-admit under current policy' });
  expect(screen.getByText('Completed')).toBeInTheDocument();
  expect(screen.getByText(explanation)).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /resume|raise limits/i })).toBeNull();
  expect(button(reviewing ? /^Step 7: Review/ : /^Step 3: Plan/)).toHaveAttribute('aria-current', 'true');
  fireEvent.click(button(/^Step 8: Land, not started/));
  expect(screen.getByText('The ticket closed before this step started.')).toBeInTheDocument();
  if (reviewing) {
    fireEvent.click(button(/^Step 6: Deliver/));
    expect(screen.getByText(/Pull request #901 is closed/)).toBeInTheDocument();
  }
}

it.each([
  ['plan', 'awaiting_input', 'plan_invalid'],
  ['plan', 'suspended', 'human_takeover'],
  ['plan', 'stopped', 'gate_expired'],
  ['review', 'stopped', 'pr_closed_by_human'],
])('moves %s %s (%s) to Finished on a scan notice', async (phase, workflowStatus, reason) => {
  const stopped = workflowStatus === 'stopped';
  const reviewing = phase === 'review';
  vi.spyOn(review, 'workItemReview').mockResolvedValue({ review: null });
  const prior: api.WorkItemDetail = { ...item, phase, workflowStatus, reason, gate: null,
    pullRequest: reviewing ? { number: 901, url: 'https://TEST.example/pull/901', draft: false } : null,
    events: [{ sequence: item.revision, generation: item.generation, occurredAt: item.updatedAt, phase, reason,
      type: reviewing ? 'PULL_REQUEST_CLOSED' : 'WORK_ITEM_REFUSED' }] };
  const { closeTicket } = session(prior, stopped ? '/work-items?filter=stopped' : needs);
  await screen.findByRole('link', { name: prior.issueKey });
  expect(button(stopped ? /^Stopped/ : /^Needs you/)).toHaveTextContent('1');
  closeTicket();
  await screen.findByText('No work items match this filter.');
  expect(button(/^Needs you/)).toHaveTextContent('0');
  expect(button(/^Stopped/)).toHaveTextContent('0');
  expect(button(/^Finished/)).toHaveTextContent('1');
  expect(screen.queryByRole('region', { name: 'Needs you' })).toBeNull();
  fireEvent.click(button(/^Finished/));
  await screen.findByText(explanation);
  expect(screen.getByText('Completed')).toBeInTheDocument();
  expect(screen.queryByLabelText('All phases done')).toBeNull();
  expect(screen.queryByRole('link', { name: /resume|raise limits/i })).toBeNull();
  fireEvent.click(screen.getByRole('link', { name: prior.issueKey }));
  await checkDetail(phase);
});

it('closes a stale limits form and removes resume as soon as the item completes', async () => {
  vi.spyOn(limits, 'readLimitRaise').mockResolvedValue(preview());
  const { closeTicket } = session(atLimit, '/work-items/' + atLimit.id);
  fireEvent.click(await screen.findByRole('button', { name: 'Raise limits' }));
  await screen.findByRole('button', { name: 'Raise limits and continue' });
  closeTicket();
  await screen.findByText(explanation);
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(screen.queryByRole('button', { name: /resume|raise limits/i })).toBeNull();
});

it('withdraws an open approval from an administrator on external completion', async () => {
  const { client, closeTicket } = session(waiting, '/work-items/' + waiting.id + '?decide=1');
  await screen.findByRole('button', { name: 'Reject' });
  closeTicket();
  await waitFor(() => expect(client.getQueryData(workKeys.openApproval(waiting.id))).toEqual([]));
  await waitFor(() => noActions());
  expect(client.getQueryData(workKeys.item(waiting.id))).toMatchObject({ workflowStatus: 'completed', gate: null });
});

it('withdraws the live decision and refreshes the open detail for a viewer', async () => {
  vi.mocked(auth.fetchMe).mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-viewer', roles: ['spire-viewer'] });
  const { client, closeTicket } = session(waiting, '/work-items/' + waiting.id);
  await screen.findByText('Your decision is needed');
  closeTicket();
  await screen.findByText(explanation);
  expect(client.getQueryData(workKeys.item(waiting.id))).toMatchObject({ workflowStatus: 'completed', gate: null });
  expect(screen.queryByRole('button', { name: /Re-admit|resume|raise limits|Review the plan decision/i })).toBeNull();
});

it('replaces a pending decision with its history even during the first history read', async () => {
  const { client, closeTicket } = session(waiting, needs);
  await screen.findByText('1 item needs you');
  let finish!: (rows: approvalsApi.Approval[]) => void;
  vi.mocked(approvalsApi.approvals).mockReturnValueOnce(new Promise(resolve => { finish = resolve; }));
  fireEvent.click(button('Past decisions'));
  await screen.findByText('Loading past decisions…');
  closeTicket();
  await act(async () => finish([]));
  await screen.findByText('superseded');
  expect(client.getQueryData(workKeys.approvals(true))).toMatchObject([{ gate: { state: 'SUPERSEDED' } }]);
});

it('keeps earlier land evidence after closure interrupts a repair at build', async () => {
  const prior: api.WorkItemDetail = { ...item, phase: 'build', workflowStatus: 'suspended', reason: 'human_takeover', gate: null,
    events: [{ sequence: 1, generation: item.generation, occurredAt: item.updatedAt, phase: 'land',
      type: 'GATE_RESOLVED', reason: 'approved', gateState: 'APPROVED', resolver: 'TEST-admin' }] };
  const { closeTicket } = session(prior, '/work-items/' + prior.id);
  await screen.findByRole('button', { name: /^Step 4: Build/ });
  closeTicket();
  await screen.findByText(explanation);
  fireEvent.click(button(/^Step 8: Land, previously attempted/));
  expect(screen.getByText(/land decision: approved by/)).toBeInTheDocument();
  expect(screen.queryByText('The ticket closed before this step started.')).toBeNull();
});

it('keeps earlier external merges distinct from the newest closed delivery after reload', async () => {
  const earlier = { number: 901, url: 'https://TEST.example/pull/901', merged: true };
  const latest = { number: 902, url: 'https://TEST.example/pull/902', merged: false };
  const prior: api.WorkItemDetail = { ...item, phase: 'plan', gate: null, workflowStatus: 'suspended',
    land: { state: 'handed', reason: 'land_blocked', message: null, checks: null, method: 'squash', ticketRule: 'comment',
      branchDeleted: null, note: 'land_checks_failed', threadsResolved: 2, attempt: 1, attemptsAllowed: 3,
      fixInProgress: false, handedOver: true, stoppable: false },
    reason: 'human_takeover', pullRequest: { number: latest.number, url: latest.url, draft: false },
    pullRequestState: { number: latest.number, state: 'open', merged: false, draft: false, readAt: item.updatedAt,
      headSha: 'TEST-head', headBranch: 'TEST-branch', baseBranch: 'main', conflict: null, checks: null, size: null } };
  const list = session(prior, needs);
  await screen.findByRole('link', { name: /^Resume, ticket/ });
  list.closeTicket([earlier, latest]);
  await screen.findByText('No work items match this filter.');
  fireEvent.click(button(/^Finished/));
  await screen.findByText('Completed');
  expect(screen.queryByRole('link', { name: /resume/i })).toBeNull();
  fireEvent.click(screen.getByRole('link', { name: prior.issueKey }));
  const merged = 'Pull request #901 was merged outside the factory.';
  const closed = 'Pull request #902 was closed without merging.';
  await screen.findByText(merged);
  list.unmount();

  const cold = session(list.snapshot(), '/work-items/' + prior.id);
  expect(cold.client).not.toBe(list.client);
  await screen.findByText(explanation);
  expect(screen.getByText(merged)).toBeInTheDocument();
  expect(screen.getByText(closed)).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /resume/i })).toBeNull();
  fireEvent.click(button(/^Step 6: Deliver/));
  const deliver = screen.getByRole('region', { name: 'Step 6: Deliver' });
  expect(deliver).toHaveTextContent(merged);
  expect(deliver).toHaveTextContent(closed);
  expect(within(deliver).getByText('Closed')).toBeInTheDocument();
  expect(deliver).not.toHaveTextContent(/#902 (is|was) merged|is open/i);
  fireEvent.click(button(/^Step 8: Land/));
  const land = screen.getByRole('region', { name: 'Step 8: Land' });
  expect(land).toHaveTextContent(merged);
  expect(land).toHaveTextContent('2 review threads resolved with this approval');
  expect(land).toHaveTextContent('It was fixing a failed check.');
  expect(land).not.toHaveTextContent('#902');
  expect(land).not.toHaveTextContent(/merged .* by|branch deleted|needs you/i);
});

it('uses a single confirmed merge over a previous close in Deliver', async () => {
  const pull = { number: 901, url: 'https://TEST.example/pull/901', draft: false };
  session({ ...item, gate: null, workflowStatus: 'completed', reason: 'ticket_closed_externally',
    pullRequest: pull, closureDeliveries: [{ ...pull, merged: true }],
    events: [{ sequence: 1, generation: item.generation, occurredAt: item.updatedAt, phase: 'review',
      type: 'PULL_REQUEST_CLOSED', reason: 'pr_closed_by_human' }] }, '/work-items/' + item.id + '?step=deliver');
  const deliver = await screen.findByRole('region', { name: 'Step 6: Deliver' });
  expect(deliver).toHaveTextContent('Pull request #901 was merged outside the factory.');
  expect(within(deliver).getByText('Merged')).toBeInTheDocument();
  expect(deliver).not.toHaveTextContent(/is closed|closed without merging/i);
});
