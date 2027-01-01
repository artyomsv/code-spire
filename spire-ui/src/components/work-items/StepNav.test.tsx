import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import StepNav from './StepNav';
import type { SteppedItem } from './useOpenStep';

afterEach(cleanup);

const item: SteppedItem = { phase: 'plan', workflowStatus: 'waiting_approval', effectiveModes: { LAND: 'approve' } };

it('names each step with its state, and marks the open one', () => {
  render(<StepNav item={item} open="spec" choose={vi.fn()} />);
  const steps = screen.getAllByRole('button').map(button => button.getAttribute('aria-label'));
  expect(steps).toHaveLength(8);
  expect(steps.slice(0, 4)).toEqual(['Step 1: Picked up, done', 'Step 2: Specification, done',
    'Step 3: Plan, waiting for a decision, active', 'Step 4: Build, not started']);
  expect(screen.getAllByRole('button').filter(button => button.getAttribute('aria-current') === 'true')
    .map(button => button.getAttribute('aria-label'))).toEqual(['Step 2: Specification, done']);
});

it('keeps completed steps after a rewind and excludes attempts in older generations', () => {
  const event = { sequence: 1, type: 'PHASE_COMPLETED', reason: 'phase_completed', occurredAt: '2026-12-29T00:00:00Z' };
  render(<StepNav item={{ ...item, phase: 'build', workflowStatus: 'completed', reason: 'ticket_closed_externally',
    generation: 2, events: [{ ...event, phase: 'review', generation: 1 }, { ...event, phase: 'verify', generation: 2 }] }}
    open="build" choose={vi.fn()} />);
  expect(screen.getByRole('button', { name: 'Step 5: Verify, done' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Step 7: Review, not started' })).toBeInTheDocument();
});

it('says who decides a later step', () => {
  render(<StepNav item={{ ...item, effectiveModes: { REVIEW: 'auto', DELIVER: 'off', LAND: 'approve' } }} open="plan" choose={vi.fn()} />);
  expect(screen.getByRole('button', { name: 'Step 6: Deliver, not started, off' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Step 7: Review, not started, runs by itself' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Step 8: Land, not started, asks a person' })).toBeInTheDocument();
});

it('says that nothing runs while the item waits for a slot', () => {
  render(<StepNav item={{ ...item, phase: 'build', workflowStatus: 'active', queue: { position: 1, waiting: 1, reason: 'waiting_for_slot' } }} open="build" choose={vi.fn()} />);
  expect(screen.getByRole('button', { name: 'Step 4: Build, waiting to start, active' })).toBeInTheDocument();
});

it('gives no tick to a Verify step that nothing checked', () => {
  const skipped = { sequence: 5, type: 'VERIFY_SKIPPED', reason: 'verify_skipped_no_checks', occurredAt: '1970-01-01T00:00:00Z', generation: 1 };
  const { rerender } = render(<StepNav item={{ ...item, phase: 'review', generation: 1, events: [skipped] }} open="review" choose={vi.fn()} />);
  expect(screen.getByRole('button', { name: 'Step 5: Verify, done without checks' })).toHaveClass('skipped');
  // Another attempt skipped its checks, and this one did not.
  rerender(<StepNav item={{ ...item, phase: 'review', generation: 2, events: [skipped] }} open="review" choose={vi.fn()} />);
  expect(screen.getByRole('button', { name: 'Step 5: Verify, done' })).toHaveClass('done');
});

/** The item at its Verify step, with what the checks of the build of that attempt found. */
function verifying(outcome: string, more: Partial<SteppedItem> = {}, generation = 1): SteppedItem {
  const head = 'b'.repeat(40);
  return { ...item, phase: 'verify', generation: 1, ...more, progress: { execution: { runId: 'TEST-run', head, verificationAttempt: 'TEST-verify', pullRequest: null, reviewId: null,
    build: { workItemId: 'TEST-item', generation, buildAttemptId: 'TEST-attempt', preparationBinding: 'd'.repeat(64) },
    verification: { attemptId: 'TEST-verify', head, outcome, reason: 'TEST-reason', checks: [] } } } } as SteppedItem;
}

it.each<[string, SteppedItem, string, string]>([
  ['red while the decision about a failed check is open', verifying('FAILED'), 'failed', 'Step 5: Verify, a check failed, waiting for a decision, active'],
  ['red when the item stopped after a failed check', verifying('FAILED', { workflowStatus: 'stopped' }), 'failed', 'Step 5: Verify, a check failed, stopped, active'],
  ['red when the item is not eligible any more after a failed check', verifying('FAILED', { workflowStatus: 'not_eligible' }), 'failed', 'Step 5: Verify, a check failed, not eligible, active'],
  ['red when the step itself failed', { ...item, phase: 'verify', workflowStatus: 'failed' }, 'failed', 'Step 5: Verify, failed, active'],
  ['amber when the checks could not run', verifying('UNVERIFIED'), 'missing', 'Step 5: Verify, waiting for a decision, active'],
  ['amber when the failed check is of an earlier attempt', verifying('FAILED', {}, 0), 'missing', 'Step 5: Verify, waiting for a decision, active'],
  ['violet while the checks run', verifying('FAILED', { workflowStatus: 'active' }), 'editing', 'Step 5: Verify, running, active'],
])('is %s', (_, verify, state, name) => {
  render(<StepNav item={verify} open="verify" choose={vi.fn()} />);
  expect(screen.getByRole('button', { name })).toHaveClass('step-tab', state);
});

it('is amber while the plan waits for a decision, and no later step is red for a check of it', () => {
  render(<StepNav item={{ ...verifying('FAILED'), phase: 'plan' }} open="plan" choose={vi.fn()} />);
  expect(screen.getByRole('button', { name: 'Step 3: Plan, waiting for a decision, active' })).toHaveClass('missing');
  expect(screen.getByRole('button', { name: 'Step 5: Verify, not started' })).toHaveClass('later');
});

it('has no active step after the last one', () => {
  render(<StepNav item={{ ...item, phase: 'complete', workflowStatus: 'completed' }} open="land" choose={vi.fn()} />);
  expect(screen.queryByRole('button', { name: /active/ })).toBeNull();
});

it('chooses the step a person clicks', () => {
  const choose = vi.fn();
  render(<StepNav item={item} open="plan" choose={choose} />);
  fireEvent.click(screen.getByRole('button', { name: /^Step 8: Land/ }));
  expect(choose).toHaveBeenCalledWith('land');
});
