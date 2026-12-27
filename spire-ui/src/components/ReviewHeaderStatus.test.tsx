import { render, screen } from '@testing-library/react';
import { expect, it } from 'vitest';
import type { ReviewDetail } from '../api';
import ReviewHeaderStatus from './ReviewHeaderStatus';

const waiting = { status: 'waiting_for_checks', openFindings: 0, openBlockers: 0 } as ReviewDetail;

it('names the conflict in the header in place of the checks that cannot start', () => {
  render(<ReviewHeaderStatus review={{ ...waiting, waitsOnConflict: true }} />);
  expect(screen.getByText('Pull request conflicts: checks cannot start')).toHaveClass('pill', 'waiting_for_checks');
  expect(screen.queryByText('Waiting for checks')).toBeNull();
});

it('keeps the outcome badge without a conflict', () => {
  render(<ReviewHeaderStatus review={waiting} />);
  expect(screen.getByText('Waiting for checks')).toBeInTheDocument();
});
