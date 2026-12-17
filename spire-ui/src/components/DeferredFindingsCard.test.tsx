import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import DeferredFindingsCard from './DeferredFindingsCard';
import type { DeferredFinding } from '../api';

const finding = (line: number, message: string): DeferredFinding => ({
  round: 4, commit: 'abcdef1234567890', path: 'src/TEST-A.java', line, severity: 'warning', message,
});

describe('DeferredFindingsCard', () => {
  it('shows the count, and each place, commit and message', () => {
    render(<DeferredFindingsCard findings={[finding(3, 'TEST first'), finding(9, 'TEST second')]} />);

    expect(screen.getByRole('heading', { name: 'Not posted (2)' })).toBeTruthy();
    expect(screen.getByText('These findings do not block. A later commit may have fixed them.')).toBeTruthy();
    expect(screen.getByText('src/TEST-A.java:3')).toBeTruthy();
    expect(screen.getByText('TEST second')).toBeTruthy();
    expect(screen.getAllByText(/^abcdef1/)).toHaveLength(2);
  });

  it('shows a message as text, never as markup', () => {
    const { container } = render(<DeferredFindingsCard findings={[finding(3, '<img src=x> TEST')]} />);

    expect(container.querySelector('img')).toBeNull();
    expect(screen.getByText('<img src=x> TEST')).toBeTruthy();
  });

  it('is hidden with none, and for an older server that sends no field', () => {
    expect(render(<DeferredFindingsCard findings={[]} />).container.innerHTML).toBe('');
    expect(render(<DeferredFindingsCard />).container.innerHTML).toBe('');
  });
});
