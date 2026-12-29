import { cleanup, render, screen, within } from '@testing-library/react';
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

it('keeps its content mounted when only the tone changes', () => {
  const { rerender } = render(<AttentionBox label="TEST-region" title="TEST"><input aria-label="TEST-field" /></AttentionBox>);
  const field = screen.getByLabelText('TEST-field');
  rerender(<AttentionBox label="TEST-region" title="TEST" tone="progress"><input aria-label="TEST-field" /></AttentionBox>);
  expect(screen.getByRole('region', { name: 'TEST-region' })).toHaveClass('attention-box-progress');
  expect(screen.getByLabelText('TEST-field')).toBe(field);
});
