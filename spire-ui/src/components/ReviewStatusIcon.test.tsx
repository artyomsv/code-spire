import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { ReviewStatus } from '../api';
import type { CheckCounts } from '../reviewListTypes';
import { statusCell } from '../render';
import { listStatusCell } from './ReviewStatusIcon';

/**
 * The reviews list draws a review's status as one coloured icon; the review header keeps the word badge. The icon's
 * accessible name and tooltip are the header's full word, so nothing the badge said is lost, and the list cell holds
 * no badge text at all (PR #457: "Skipped: checks failed" ran into the PR icon).
 */
interface Case {
  status: ReviewStatus;
  findings?: number;
  blockerCount?: number;
  degraded?: boolean;
  label: string;
  tone: string;
}

const CASES: Case[] = [
  { status: 'completed', label: 'Passed', tone: 'good' },
  { status: 'completed', findings: 2, blockerCount: 1, label: 'Changes', tone: 'crit' },
  { status: 'completed', findings: 2, label: 'Suggestions', tone: 'blue' },
  { status: 'completed', degraded: true, label: 'No result', tone: 'warn' },
  { status: 'reviewing', label: 'Reviewing', tone: 'spin' },
  { status: 'failed', label: 'Attention', tone: 'crit' },
  { status: 'waiting_for_checks', label: 'Waiting for checks', tone: 'muted' },
  { status: 'skipped', label: 'Skipped: checks failed', tone: 'warn' },
  { status: 'refused', label: 'Refused', tone: 'crit' },
  { status: 'cancelled', label: 'Cancelled', tone: 'muted' },
  { status: 'superseded', label: 'Superseded', tone: 'muted' },
  { status: 'observed', label: 'Observed', tone: 'muted' },
];

const row = (c: Case) => ({
  status: c.status, findings: c.findings ?? 0, blockerCount: c.blockerCount ?? 0, degraded: c.degraded,
});

describe('the reviews list status icon', () => {
  it('names the conflict in place of the checks that cannot start', () => {
    render(<>{listStatusCell({ ...row({ status: 'waiting_for_checks', label: '', tone: '' }), waitsOnConflict: true })}</>);
    expect(screen.getByRole('img', { name: 'Pull request conflicts: checks cannot start' })).toBeInTheDocument();
  });

  it('keeps the numbers beside the conflict, in words too', () => {
    const checks: CheckCounts = { done: 2, failed: 1, total: 3, scope: 'REQUIRED' };
    render(<>{listStatusCell({ ...row({ status: 'waiting_for_checks', label: '', tone: '' }), waitsOnConflict: true, checks })}</>);
    expect(screen.getByRole('img', {
      name: 'Pull request conflicts: checks cannot start. Required checks: 1 of 3 passed, 1 failed',
    })).toHaveTextContent('1/3');
  });

  it.each(CASES)('draws $status as "$label" in its own colour, with no word badge', (c) => {
    const { container } = render(<>{listStatusCell(row(c))}</>);

    const icon = screen.getByRole('img', { name: c.label });
    expect(icon).toHaveClass('status-icon', `st-icon-${c.tone}`);
    expect(icon).not.toHaveAttribute('tabindex');
    expect(container.querySelector('.pill')).toBeNull();
    expect(container).toHaveTextContent(/^$/);

    fireEvent.mouseEnter(icon);
    expect(screen.getByRole('tooltip')).toHaveTextContent(c.label);
  });

  it('keeps the responding icon beside the status icon', () => {
    render(<>{listStatusCell({ status: 'completed', findings: 0, blockerCount: 0, answering: true })}</>);

    expect(screen.getByRole('img', { name: 'Passed' })).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'Responding to a reply…' })).toBeInTheDocument();
  });
});

describe('the check numbers beside the status icon', () => {
  const counted = (status: ReviewStatus, checks: CheckCounts | null) =>
    render(<>{listStatusCell({ status, findings: 0, blockerCount: 0, checks })}</>).container;

  it.each([
    { done: 0, failed: 0, total: 9, text: '0/9', words: 'Waiting for checks: 0 of 9 passed' },
    { done: 4, failed: 0, total: 9, text: '4/9', words: 'Waiting for checks: 4 of 9 passed' },
    { done: 5, failed: 1, total: 9, text: '4/9', words: 'Waiting for checks: 4 of 9 passed, 1 failed' },
  ])('shows $text passed while waiting', ({ text, words, ...checks }) => {
    expect(counted('waiting_for_checks', checks).textContent).toBe(text);
    expect(screen.getByRole('img', { name: words })).toBeInTheDocument();
  });

  it.each([
    { failed: 2, total: 9, text: '2', words: 'Skipped: 2 of 9 checks failed' },
    { failed: 20, total: 50, text: '20+', words: 'Skipped: 20+ of 50 checks failed' },
  ])('shows $text failed when skipped', ({ text, words, failed, total }) => {
    expect(counted('skipped', { done: total, failed, total }).textContent).toBe(text);
    expect(screen.getByRole('img', { name: words })).toBeInTheDocument();
  });

  /** The set the numbers count is named (V151): the required checks, or all of them, the fallback included. */
  it.each([
    { status: 'waiting_for_checks' as const, scope: 'REQUIRED' as const, done: 1, failed: 0, total: 2,
      words: 'Waiting for checks (Required checks): 1 of 2 passed' },
    { status: 'waiting_for_checks' as const, scope: 'ALL' as const, done: 4, failed: 0, total: 9,
      words: 'Waiting for checks (All checks): 4 of 9 passed' },
    { status: 'skipped' as const, scope: 'ALL' as const, done: 9, failed: 1, total: 9,
      words: 'Skipped (All checks): 1 of 9 checks failed' },
  ])('names $scope for $status', ({ status, words, ...checks }) => {
    counted(status, checks);
    expect(screen.getByRole('img', { name: words })).toBeInTheDocument();
  });

  /** The server names 20 failed checks at most, so past that the passed ones cannot be worked out. */
  it('shows no number it does not know', () => {
    expect(counted('waiting_for_checks', null).textContent).toBe('');
    expect(counted('waiting_for_checks', { done: 30, failed: 20, total: 50 }).textContent).toBe('');
    expect(counted('skipped', null).textContent).toBe('');
    expect(counted('reviewing', { done: 9, failed: 0, total: 9 }).textContent).toBe('');
  });
});

describe('the review header status badge', () => {
  it.each(CASES)('still says "$label" in full as a word', (c) => {
    const { container } = render(<>{statusCell(row(c), 0)}</>);

    const badge = container.querySelector('.pill');
    expect(badge?.textContent).toBe(c.label);
    expect(badge).not.toHaveAttribute('aria-label');
  });
});
