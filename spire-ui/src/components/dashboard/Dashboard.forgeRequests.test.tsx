import { fireEvent, screen, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as forgeApiUsageApi from '../../forgeApiUsageApi';
import { forgeRequests, serveDashboard, serveForgeRequests, serveUsage, show, usage, view } from './dashboardTestData';

/** The GitHub requests block on the dashboard: which read it makes, and that its failure stays its own. */

vi.mock('../../hooks/useMe', () => ({
  useMe: () => ({
    me: { authEnabled: true, authenticated: true, subject: 'TEST-me', user: 'TEST-me', roles: ['spire-admin'] },
    loading: false }),
}));

beforeEach(() => {
  vi.restoreAllMocks();
  serveDashboard(view());
  serveUsage(usage());
  serveForgeRequests(forgeRequests());
});

it('reads the GitHub requests of the picked period and shows them', async () => {
  serveForgeRequests(forgeRequests({
    accounts: [{ source: 'scm|TEST-host|TEST-100', label: 'TEST-mole', kind: 'scm', accountIds: ['TEST-id'],
      buckets: [{ resource: 'core', limit: 5000, used: 3100, remaining: 1900, resetAt: new Date(Date.now() + 3_600_000).toISOString(),
        observedAt: '1970-01-01T00:30:00Z', stale: false }], calls: 5, limitedCalls: 0 }],
  }));
  show('/?period=7d');

  expect(await screen.findByText('3,100 / 5,000')).toBeInTheDocument();
  expect(forgeApiUsageApi.fetchForgeApiUsage).toHaveBeenCalledWith('7d');
});

it('puts the GitHub requests after everything else on the page', async () => {
  show();

  const author = await screen.findByText('TEST-author');
  const block = await screen.findByRole('region', { name: 'GitHub requests' });
  expect(author.compareDocumentPosition(block) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  expect(block.nextElementSibling).toBeNull();
});

it('keeps the rest of the dashboard when the GitHub requests cannot be read', async () => {
  vi.spyOn(forgeApiUsageApi, 'fetchForgeApiUsage').mockRejectedValue(new Error('TEST-forge-read-failed'));
  show();

  expect(await screen.findByText('TEST-forge-read-failed')).toBeInTheDocument();
  expect(await screen.findByText('TEST-author')).toBeInTheDocument();
});

it('reads the GitHub requests again on Refresh', async () => {
  show();
  await screen.findByText('TEST-author');
  const before = vi.mocked(forgeApiUsageApi.fetchForgeApiUsage).mock.calls.length;

  fireEvent.click(screen.getByRole('button', { name: /Refresh/ }));

  await waitFor(() => expect(vi.mocked(forgeApiUsageApi.fetchForgeApiUsage).mock.calls.length).toBeGreaterThan(before));
});
