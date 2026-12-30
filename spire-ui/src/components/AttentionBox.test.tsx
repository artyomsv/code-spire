import { cleanup, render, screen, within } from '@testing-library/react';
import { Clock3, UserRound } from 'lucide-react';
import { afterEach, expect, it } from 'vitest';
import AttentionBox from './AttentionBox';

afterEach(cleanup);

it('shows the title, the note, the summary, the aside and the content in one named region', () => {
  render(<AttentionBox label="TEST-region" title="TEST-title" note="TEST-note" summary="TEST-summary" aside={<button type="button">TEST-aside</button>}>
    <ul><li>TEST-row</li></ul>
  </AttentionBox>);
  const box = screen.getByRole('region', { name: 'TEST-region' });
  expect(box).toHaveClass('attention-box-attention');
  expect(box).not.toHaveClass('attention-box-inset');
  for (const text of ['TEST-title', 'TEST-note', 'TEST-summary']) expect(box).toHaveTextContent(text);
  expect(within(box).getByRole('button', { name: 'TEST-aside' })).toBeVisible();
  expect(within(box).getByRole('listitem')).toHaveTextContent('TEST-row');
});

it('keeps its content mounted when only the appearance changes', () => {
  const { rerender } = render(<AttentionBox label="TEST-region" title="TEST" appearance={{ tone: 'attention', icon: UserRound }}><input aria-label="TEST-field" /></AttentionBox>);
  const field = screen.getByLabelText('TEST-field');
  rerender(<AttentionBox label="TEST-region" title="TEST" appearance={{ tone: 'progress', icon: Clock3 }}><input aria-label="TEST-field" /></AttentionBox>);
  expect(screen.getByRole('region', { name: 'TEST-region' })).toHaveClass('attention-box-progress');
  expect(screen.getByLabelText('TEST-field')).toBe(field);
});

it('keeps an inset box off the edges of its card', () => {
  render(<AttentionBox label="TEST-region" title="TEST-title" isInset />);
  expect(screen.getByRole('region', { name: 'TEST-region' })).toHaveClass('attention-box-inset');
});

it('shows a zero as a figure in its own place', () => {
  const { container } = render(<AttentionBox title="TEST-title" note={0} summary={0} aside={0} />);
  for (const part of ['.attention-box-title > span', '.attention-box-summary', '.attention-box-aside'])
    expect(container.querySelector(part)).toHaveTextContent('0');
});

it('draws no empty part', () => {
  const { container } = render(<AttentionBox title="TEST-title" aside={false} />);
  expect(container.querySelector('.attention-box-title > span, .attention-box-summary, .attention-box-aside')).toBeNull();
});
