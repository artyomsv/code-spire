import { screen, within } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { FakeSocket } from '../../test/fakeSocket';
import type { DraftRetryPhase } from './workItemDetailTypes';
import { detail, showDetail, SIGNED_IN } from './workItemTestFixture';

beforeEach(() => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
});

const earliestStart = '2026-12-30T10:05:00Z';
const phases = ['spec', 'plan'] as const;

function draft(phase: DraftRetryPhase['phase'], used: number, pending: boolean): api.WorkItemDetail {
  return {
    ...detail(), phase, generated: true, preparing: pending, reason: pending ? 'draft_retry_pending' : 'draft_run_failed',
    draftRetries: [{
      phase, used, limit: 2, earliestStart: pending ? earliestStart : null,
      attempts: Array.from({ length: used + 1 }, (_, index): DraftRetryPhase['attempts'][number] => ({
        attemptId: String(index), runId: 'TEST:run:' + index, origin: index ? 'transient' : 'original',
        outcome: 'failed', cause: !pending && !used ? 'CREDENTIAL_REJECTED' : 'IMAGE_UNAVAILABLE',
      })),
    }],
  };
}

it.each(phases)('follows a scheduled %s retry through dispatch and success on item notices', async phase => {
  const pending = draft(phase, 0, true);
  const read = vi.spyOn(api, 'getWorkItem').mockResolvedValue(pending);
  showDetail();
  const section = await screen.findByRole('region', { name: 'Draft runs' });
  expect(section).toHaveTextContent('0 of 2 transient retries used');
  expect(section).toHaveTextContent('Automatic retry pending. Earliest start');
  expect(section.querySelector('time')).toHaveAttribute('datetime', earliestStart);
  expect(section).toHaveTextContent('Original run');
  expect(section).toHaveTextContent('Failed · IMAGE_UNAVAILABLE');
  expect(within(section).getByRole('link')).toHaveAttribute('href', '/runs/TEST%3Arun%3A0');
  expect(screen.getByRole('region', { name: 'Where it stands' })).toHaveTextContent('No action is needed');
  expect(await screen.findByText('Stop this work item')).toBeInTheDocument();
  expect(screen.queryByText('Recheck and resume')).toBeNull();
  expect(screen.queryByText('Re-admit under current policy')).toBeNull();

  function update(outcome: string) {
    const next = draft(phase, 1, false);
    const retry = next.draftRetries![0].attempts[1];
    retry.outcome = outcome;
    retry.cause = null;
    read.mockResolvedValue({ ...next, workflowStatus: 'active', reason: 'phase_started' });
    FakeSocket.push({ changed: [next.id] });
  }
  update('running');
  expect(await within(section).findByText(/Running/)).toBeInTheDocument();
  expect(section).toHaveTextContent('1 of 2 transient retries used');
  expect(section).toHaveTextContent('Automatic retry');
  expect(section.querySelector('time')).toBeNull();
  expect(within(section).getAllByRole('link')[1]).toHaveAttribute('href', '/runs/TEST%3Arun%3A1');
  update('succeeded');
  expect(await within(section).findByText(/Succeeded/)).toBeInTheDocument();
  expect(section).not.toHaveTextContent('Earliest start');
});

it.each(phases)('explains immediate and exhausted %s failures and offers manual recovery', async phase => {
  const terminal = draft(phase, 0, false);
  const read = vi.spyOn(api, 'getWorkItem').mockResolvedValue(terminal);
  showDetail();
  const section = await screen.findByRole('region', { name: 'Draft runs' });
  expect(section).toHaveTextContent('No automatic retry scheduled');
  expect(section).toHaveTextContent('CREDENTIAL_REJECTED');
  expect(section).toHaveTextContent('0 of 2');
  expect(await screen.findByText('Re-admit under current policy')).toBeInTheDocument();
  expect(screen.getByText('Regenerate specification and plan')).toBeInTheDocument();
  read.mockResolvedValue(draft(phase, 2, false));
  FakeSocket.push({ changed: [terminal.id] });
  expect(await within(section).findByText(/Retry limit reached/)).toBeInTheDocument();
  expect(section).toHaveTextContent('2 of 2');
  expect(within(section).getAllByRole('link')).toHaveLength(3);
  expect(section.querySelector('time')).toBeNull();
});

it('hides an obsolete start on cancellation and distinguishes validation attempts', async () => {
  const cancelled = draft('spec', 0, true);
  cancelled.draftRetries![0].attempts.push({
    attemptId: 'second', runId: null, origin: 'validation', outcome: 'cancelled', cause: null,
  });
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...cancelled, workflowStatus: 'stopped', preparing: false });
  showDetail();
  const section = await screen.findByRole('region', { name: 'Draft runs' });
  expect(section).toHaveTextContent('Validation retry · Cancelled');
  expect(section.querySelector('time')).toBeNull();
  expect(within(section).getAllByRole('link')).toHaveLength(1);
});

it('accepts earlier detail responses without draft history', async () => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail());
  showDetail();
  await screen.findByRole('region', { name: 'Where it stands' });
  expect(screen.queryByRole('region', { name: 'Draft runs' })).toBeNull();
});
