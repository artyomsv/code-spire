import { screen } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as dashboardApi from '../../dashboardApi';
import { forgeRequests, serveDashboard, serveForgeRequests, serveUsage, show, usage, view } from './dashboardTestData';

/**
 * Who may see what: the author ranking is an admin's (ADR-027), and the dashboard reads nothing until the session says
 * who is asking, so an earlier person's cached answer is never shown.
 */

/** Who is signed in; a test that needs a viewer swaps the roles, and `beforeEach` puts the admin back. */
const session = vi.hoisted(() => ({ roles: ['spire-admin'], loading: false }));
vi.mock('../../hooks/useMe', () => ({
  // Authentication on: with it off every caller holds every role (auth.ts `hasRole`), and a viewer could not be tested.
  useMe: () => (session.loading ? { me: null, loading: true } : {
    me: { authEnabled: true, authenticated: true, subject: 'TEST-me', user: 'TEST-me', roles: session.roles },
    loading: false }),
}));

beforeEach(() => {
  session.roles = ['spire-admin'];
  session.loading = false;
  vi.restoreAllMocks();
  serveDashboard(view());
  serveUsage(usage());
  serveForgeRequests(forgeRequests());
});

it('shows no author ranking when the server sends none, as it does to a viewer', async () => {
  serveDashboard(view({ authors: null }));
  show();
  expect(await screen.findByText('Paid with')).toBeInTheDocument();
  expect(screen.queryByText('TEST-author')).toBeNull();
  expect(screen.queryByRole('heading', { name: /authors/i })).toBeNull();
});

it('never draws an author ranking for a viewer, even from a response that carries one', async () => {
  session.roles = ['spire-viewer'];
  serveDashboard(view());
  show();
  expect(await screen.findByText('Paid with')).toBeInTheDocument();
  expect(screen.queryByText('TEST-author')).toBeNull();
});

it('reads nothing until the session says who is asking', async () => {
  session.loading = true;
  serveDashboard(view());
  show();
  expect(await screen.findByText('Loading…')).toBeInTheDocument();
  expect(dashboardApi.fetchDashboard).not.toHaveBeenCalled();
  expect(screen.queryByText('TEST-author')).toBeNull();
});
