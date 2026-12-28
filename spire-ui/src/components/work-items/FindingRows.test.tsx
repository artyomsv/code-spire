import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import FindingRows from './FindingRows';
import type { ReviewFindingLine } from './workReviewApi';

afterEach(cleanup);

const line = (message: string, overrides: Partial<ReviewFindingLine> = {}): ReviewFindingLine => ({ state: 'new', sev: 'critical', loc: 'TEST-file:9', message,
  blocking: true, url: `https://forge.example.test/${message}`, round: null, ...overrides });
const row = (message: string) => screen.getByText(message).closest('details')!;

it('keeps the finding that a person reads open when a re-review changes its state and its place', () => {
  const { rerender } = render(<FindingRows label="TEST-group" findings={[line('TEST-above'), line('TEST-read')]} isOpen />);
  row('TEST-read').open = true;
  rerender(<FindingRows label="TEST-group" findings={[line('TEST-read', { state: 'still_open' })]} isOpen />);
  expect(row('TEST-read').open).toBe(true);
  expect(screen.queryByText('TEST-above')).toBeNull();
});

it('shows two findings with the same place, text and no comment as two rows', () => {
  render(<FindingRows label="TEST-group" findings={[line('TEST-same', { url: null }), line('TEST-same', { url: null })]} isOpen />);
  expect(screen.getAllByText('TEST-same')).toHaveLength(2);
});
