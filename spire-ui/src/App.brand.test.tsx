import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import App from './App';
import { queryWrapper } from './test/queryWrapper';
import { jsonResponse, SilentSocket } from './test/appHarness';
import { emptyDashboard, emptyUsage } from './test/routePayloads';

/** The product name in the rail. Kept apart from App.routes.test.tsx, which is over the size limit. */

const SESSION = { authEnabled: true, authenticated: true, user: 'TEST-operator', roles: ['spire-viewer'] };

function payloadFor(url: string): unknown {
  if (/\/api\/me$/.test(url)) return SESSION;
  if (/\/api\/usage$/.test(url)) return emptyUsage;
  if (url.startsWith('/api/dashboard?')) return emptyDashboard;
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
  cleanup();
  vi.unstubAllGlobals();
});

describe('App — the product name', () => {
  it('names the product spired in the rail', async () => {
    render(
      <MemoryRouter initialEntries={['/']}>
        <App />
      </MemoryRouter>,
      { wrapper: queryWrapper() },
    );

    await waitFor(() => expect(document.querySelector('.brand .word')).toBeTruthy());
    expect(document.querySelector('.brand .word')?.textContent).toBe('spired');
  });
});
