import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { cleanup, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import App from './App';
import { jsonResponse, SilentSocket } from './test/appHarness';
import { queryWrapper } from './test/queryWrapper';
import { dashboardPayload } from './test/routePayloads';

/** The route, the rail entry and the role of Settings → Image registries. App.routes.test.tsx has the other screens. */

const PATH = '/settings/image-registries';
const ADMIN = ['spire-admin', 'spire-viewer'];
const VIEWER = ['spire-viewer'];

const rail = () => within(document.querySelector('nav.nav') as HTMLElement);

/** Opens the app on the page, and gives the addresses that it asked for until now. */
function openAs(roles: string[]) {
  const session = { authEnabled: true, authenticated: true, user: 'TEST-operator', roles };
  const fetched = vi.fn((url: string) => Promise.resolve(jsonResponse(url.endsWith('/api/me') ? session : dashboardPayload(url) ?? [])));
  vi.stubGlobal('fetch', fetched);
  render(<MemoryRouter initialEntries={[PATH]}><App /></MemoryRouter>, { wrapper: queryWrapper() });
  return () => fetched.mock.calls.map(([url]) => String(url)).filter(url => url.includes('image-registries'));
}

beforeEach(() => {
  sessionStorage.clear();
  vi.stubGlobal('WebSocket', SilentSocket);
});

afterEach(() => {
  // Unmount while the globals of this test still exist, so that no late effect reaches the real fetch.
  cleanup();
  vi.unstubAllGlobals();
  sessionStorage.clear();
});

it('shows an administrator the page, its title and its place in the rail', async () => {
  const asked = openAs(ADMIN);
  expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent('Image registries');
  expect(await screen.findByText('No image registry yet')).toBeInTheDocument();
  expect(document.querySelector('main .content')).toBeInTheDocument();
  const entry = rail().getByRole('link', { name: 'Image registries' });
  expect(entry).toHaveAttribute('href', `#${PATH}`);
  expect(entry.querySelector('svg.ic')).not.toBeNull();
  expect([...document.querySelectorAll('nav.nav a.active')]).toEqual([entry]);
  expect(asked().length).toBeGreaterThan(0);
});

it('tells a viewer that the page is not theirs, and never asks for the list', async () => {
  const asked = openAs(VIEWER);
  expect(await screen.findByText('Not available to your role')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Save registry', hidden: true })).toBeNull();
  // A page that is drawn and covered sends its read when it is mounted, so a moment later is late enough.
  await new Promise(resolve => setTimeout(resolve, 0));
  expect(asked()).toEqual([]);
});

it('has no rail entry for a viewer', async () => {
  openAs(VIEWER);
  await waitFor(() => expect(rail().getByRole('link', { name: 'Reviews' })).toBeInTheDocument());
  expect(rail().queryByText('Image registries')).toBeNull();
});
