import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router';
import App from './App';
import { queryWrapper } from './test/queryWrapper';
import { reviewPage } from './test/reviewPage';
import { emptyDashboard, emptyUsage } from './test/routePayloads';

/**
 * The start page moved: Reviews lived at `/` and Usage at `/usage` until the dashboard took `/`. Both old addresses
 * still land where they meant, and the address bar says where they landed. Kept apart from App.routes.test.tsx, whose
 * route table covers every screen; this file needs only the two screens a start-page address can open.
 */

/** jsdom has no WebSocket; App opens its feeds on mount, and nothing here pushes a frame. */
class SilentSocket {
  onmessage: ((ev: { data: string }) => void) | null = null;
  onclose: (() => void) | null = null;
  onerror: (() => void) | null = null;
  constructor(public url: string) {}
  close() {}
}

const SESSION = { authEnabled: true, authenticated: true, user: 'dev-operator', roles: ['spire-admin', 'spire-viewer'] };

/** The two screens' reads by shape; any other read gets the empty list a list screen renders as empty. */
function payloadFor(url: string): unknown {
  if (/\/api\/me$/.test(url)) return SESSION;
  if (/\/api\/reviews\?/.test(url)) return reviewPage([]);
  if (/\/api\/usage$/.test(url)) return emptyUsage;
  if (url.startsWith('/api/dashboard?')) return emptyDashboard;
  return [];
}

const jsonResponse = (payload: unknown) => ({
  ok: true, status: 200, json: async () => payload, text: async () => JSON.stringify(payload),
});

function LocationProbe() {
  const location = useLocation();
  return <span data-testid="url">{location.pathname + location.search}</span>;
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

describe('App — the start page\'s old addresses', () => {
  // The location is compared whole: `toHaveTextContent('/')` would match any path.
  it.each([
    ['/usage', '/', 'Dashboard'],
    ['/?filter=failed&archived=1', '/reviews?filter=failed&archived=1', 'Reviews'],
    ['/?period=7d', '/?period=7d', 'Dashboard'],
  ])('sends %s to %s', async (from, to, title) => {
    render(
      <MemoryRouter initialEntries={[from]}>
        <App />
        <LocationProbe />
      </MemoryRouter>,
      { wrapper: queryWrapper() },
    );

    await waitFor(() => expect(screen.getByTestId('url').textContent).toBe(to));
    expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent(title);
  });
});
