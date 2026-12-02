import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import Pager from './Pager';

afterEach(cleanup);

it('cannot go back from the first page and says which rows are shown', () => {
  render(<Pager offset={0} limit={50} total={120} shown={50} onOffset={vi.fn()} />);

  expect(screen.getByRole('button', { name: 'Previous page' })).toBeDisabled();
  expect(screen.getByText('1–50 of 120')).toBeInTheDocument();
});

it('cannot go on from the last page', () => {
  render(<Pager offset={100} limit={50} total={120} shown={20} onOffset={vi.fn()} />);

  expect(screen.getByText('101–120 of 120')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Next page' })).toBeDisabled();
});

it('says "0 items" and offers no page when nothing matches', () => {
  render(<Pager offset={0} limit={50} total={0} shown={0} onOffset={vi.fn()} />);

  expect(screen.getByText('0 items')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Previous page' })).toBeDisabled();
  expect(screen.getByRole('button', { name: 'Next page' })).toBeDisabled();
});

it('asks for the next and the previous page', () => {
  const onOffset = vi.fn();
  render(<Pager offset={50} limit={50} total={120} shown={50} onOffset={onOffset} />);

  fireEvent.click(screen.getByRole('button', { name: 'Next page' }));
  fireEvent.click(screen.getByRole('button', { name: 'Previous page' }));

  expect(onOffset.mock.calls).toEqual([[100], [0]]);
});
