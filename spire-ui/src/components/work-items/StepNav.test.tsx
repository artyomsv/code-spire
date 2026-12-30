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
