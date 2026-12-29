import { fireEvent, render, screen } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import SearchField from './SearchField';

const field = (value: string, onChange = vi.fn()) => {
  render(<SearchField label="TEST search" placeholder="" value={value} onChange={onChange} />);
  return onChange;
};

it('clears the text and puts the cursor back in the box', () => {
  const onChange = field('784');

  fireEvent.click(screen.getByRole('button', { name: 'Clear search' }));

  expect(onChange).toHaveBeenCalledExactlyOnceWith('');
  expect(screen.getByLabelText('TEST search')).toHaveFocus();
});

it('has no clear button while it is empty', () => {
  field('');

  expect(screen.queryByRole('button', { name: 'Clear search' })).not.toBeInTheDocument();
});
