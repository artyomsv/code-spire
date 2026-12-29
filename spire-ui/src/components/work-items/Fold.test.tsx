import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import Fold from './Fold';

afterEach(cleanup);

it('stays as the reader left it when a live update changes how it starts', () => {
  const { rerender } = render(<Fold title="TEST-title" isOpen>TEST-body</Fold>);
  rerender(<Fold title="TEST-title">TEST-body</Fold>);
  expect(screen.getByRole('group')).toHaveAttribute('open');
});
