import { act, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import type { ProviderView } from '../api';
import * as forgeApiUsageApi from '../forgeApiUsageApi';
import type { ForgeApiBucket, ForgeApiUsage } from '../forgeApiUsageApi';
import { queryWrapper } from '../test/queryWrapper';
import AccountRateLimit from './AccountRateLimit';

const provider = (over: Partial<ProviderView> = {}): ProviderView =>
  ({ id: 'TEST-p1', name: 'TEST reviewer', type: 'github', ...over }) as ProviderView;

const bucket = (over: Partial<ForgeApiBucket> = {}): ForgeApiBucket => ({
  resource: 'core', limit: 5000, used: 3100, remaining: 1900, resetAt: new Date(Date.now() + 3_600_000).toISOString(),
  observedAt: '1970-01-01T00:30:00Z', stale: false, ...over,
});

const usage = (accountIds: string[], buckets: ForgeApiBucket[]): ForgeApiUsage => ({
  asOf: '1970-01-01T00:31:00Z', period: '24h', requestTypes: [],
  accounts: [{ source: 'scm|TEST-host|TEST-100', label: 'TEST reviewer', kind: 'scm', accountIds, buckets,
    calls: 5, limitedCalls: 0 }],
});

const serve = (value: ForgeApiUsage) => vi.spyOn(forgeApiUsageApi, 'fetchForgeApiUsage').mockResolvedValue(value);

const show = (shown: ProviderView) =>
  render(<table><tbody><tr><td data-testid="cell"><AccountRateLimit provider={shown} /></td></tr></tbody></table>,
    { wrapper: queryWrapper() });

beforeEach(() => {
  vi.restoreAllMocks();
});

afterEach(() => vi.useRealTimers());

it('shows what GitHub says the account has left', async () => {
  serve(usage(['TEST-p1'], [bucket()]));
  show(provider());

  expect(await screen.findByText(/^1,900 of 5,000 left, resets /)).toBeInTheDocument();
  expect(forgeApiUsageApi.fetchForgeApiUsage).toHaveBeenCalledWith('24h');
});

it('reads the REST bucket, not another one', async () => {
  serve(usage(['TEST-p1'], [bucket({ resource: 'graphql', remaining: 4790 }), bucket({ remaining: 12 })]));
  show(provider());

  expect(await screen.findByText(/^12 of 5,000 left/)).toBeInTheDocument();
});

it('shows the whole limit for a bucket past its reset, never its old number', async () => {
  serve(usage(['TEST-p1'], [bucket({ remaining: 10, used: 4990, stale: true })]));
  show(provider());

  expect(await screen.findByText('5,000 of 5,000 left')).toBeInTheDocument();
  expect(screen.queryByText(/^10 of/)).not.toBeInTheDocument();
});

it('shows the whole limit when the reset time passes while the row is on screen', async () => {
  vi.useFakeTimers({ shouldAdvanceTime: true });
  serve(usage(['TEST-p1'], [bucket({ remaining: 10, used: 4990 })]));
  show(provider());
  expect(await screen.findByText(/^10 of 5,000 left, resets /)).toBeInTheDocument();

  act(() => { vi.advanceTimersByTime(3_660_000); });

  expect(screen.getByText('5,000 of 5,000 left')).toBeInTheDocument();
  expect(screen.queryByText(/^10 of/)).not.toBeInTheDocument();
});

it('shows a dash for an account GitHub has reported nothing for', async () => {
  serve(usage(['TEST-another'], [bucket()]));
  show(provider());

  expect(await screen.findByText('—')).toBeInTheDocument();
  expect(screen.queryByText(/left/)).not.toBeInTheDocument();
});

it('shows a dash when the read fails', async () => {
  vi.spyOn(forgeApiUsageApi, 'fetchForgeApiUsage').mockRejectedValue(new Error('TEST-read-failed'));
  show(provider());

  expect(await screen.findByText('—')).toBeInTheDocument();
});

it('shows nothing for another forge and reads nothing for it', async () => {
  const read = serve(usage(['TEST-p1'], [bucket()]));
  show(provider({ type: 'gitlab' }));

  await Promise.resolve();
  expect(screen.getByTestId('cell')).toBeEmptyDOMElement();
  expect(read).not.toHaveBeenCalled();
});
