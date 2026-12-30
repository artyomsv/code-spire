import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { expect, it } from 'vitest';
import { openWideWindow } from '../../test/wideWindow';
import NextActionLinks from './NextActionLinks';
import type { NextAction } from './workNavigation';

const decision: NextAction = { label: 'Review the plan decision', to: '/TEST-dialog', page: { label: 'Open the plan', to: '/TEST-page' } };
function hrefs(action: NextAction, ticket?: string) {
  render(<MemoryRouter><NextActionLinks action={action} ticket={ticket} /></MemoryRouter>);
  return screen.getAllByRole('link').map(link => [link.getAttribute('aria-label') ?? link.textContent, link.getAttribute('href')]);
}

it('offers the dialog and the page on a desktop, each with its ticket', () => {
  openWideWindow();
  expect(hrefs(decision, 'ticket 42')).toEqual([['Review the plan decision, ticket 42', '/TEST-dialog'], ['Open the plan, ticket 42', '/TEST-page']]);
});

it('leads to the page alone in a narrow window', () => {
  expect(hrefs(decision)).toEqual([['Review the plan decision', '/TEST-page']]);
});

it('keeps the one link of an action that is no decision', () => {
  openWideWindow();
  expect(hrefs({ label: 'TEST-action', to: '/TEST-action' })).toEqual([['TEST-action', '/TEST-action']]);
});
