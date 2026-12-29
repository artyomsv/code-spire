import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import App from './App';
import { queryWrapper } from './test/queryWrapper';
import { jsonResponse, LocationProbe, SilentSocket } from './test/appHarness';

/** There is no Approvals page: its old address leads to the work items that need a person. */

const SESSION = { authEnabled: true, authenticated: true, user: 'dev-operator', roles: ['spire-admin', 'spire-viewer'] };

function payloadFor(url: string): unknown {
  if (/\/api\/me$/.test(url)) return SESSION;
  if (/\/api\/work-items(\?|$)/.test(url)) return { items: [], total: 0, offset: 0, limit: 50, counts: { all: 0 } };
  return [];
}

beforeEach(() => {
  vi.stubGlobal('WebSocket', SilentSocket);
  vi.stubGlobal('matchMedia', vi.fn().mockReturnValue({
    matches: false, addEventListener: () => {}, removeEventListener: () => {},
  }));
  vi.stubGlobal('fetch', vi.fn((url: string) => Promise.resolve(jsonResponse(payloadFor(url)))));
});

afterEach(() => {
  // Unmount while this test's globals still exist, so no pending effect reaches a native fetch.
  cleanup();
  vi.unstubAllGlobals();
});

it('sends the old Approvals address to the items that need a person', async () => {
  render(
    <MemoryRouter initialEntries={['/approvals']}>
      <App />
      <LocationProbe />
    </MemoryRouter>,
    { wrapper: queryWrapper() },
  );

  await waitFor(() => expect(screen.getByTestId('url').textContent).toBe('/work-items?filter=needs-you'));
  expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent('Work items');
  expect(document.querySelector('.nav a.active')).toHaveTextContent('Work items');
  await waitFor(() => expect(document.querySelector('main .content')).toBeInTheDocument());
});
