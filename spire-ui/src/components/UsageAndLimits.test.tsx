import { fireEvent, screen, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as usageApi from '../usageApi';
import type { UsageSeat, UsageView } from '../usageApi';
import { renderWithQuery } from '../test/queryWrapper';
import UsageAndLimits from './UsageAndLimits';

vi.mock('../hooks/useMe', () => ({
  useMe: () => ({ me: { subject: 'TEST-me', roles: ['spire-admin'] }, loading: false }),
}));

const seat = (over: Partial<UsageSeat> = {}): UsageSeat => ({
  id: 'TEST-seat-1', label: 'TEST-seat-1', harness: 'codex', enabled: true, identified: true,
  restingUntil: null, rejectedAt: null, lastUsedAt: null, usage: null, ...over,
});

const view = (over: Partial<UsageView> = {}): UsageView => ({
  asOf: '2030-01-01T00:00:00Z',
  caps: {
    windowMinutes: 1, ledgerReadable: true, calls: { used: 0, cap: 1 },
    spendMillicents: { used: 0, cap: 1 }, returnsNotBefore: null,
  },
  spend: { api: { millicents: 0, calls: 0, unknownCostCalls: 0 }, seats: { calls: 0 } },
  seats: [seat()],
  ...over,
});

const serve = (value: UsageView) => vi.spyOn(usageApi, 'fetchUsage').mockResolvedValue(value);

beforeEach(() => { vi.restoreAllMocks(); });

it('reads once and Refresh reads again', async () => {
  const spy = serve(view());
  renderWithQuery(<UsageAndLimits />);
  await screen.findByText('Deployment caps (API keys only)');
  expect(spy).toHaveBeenCalledTimes(1);
  fireEvent.click(screen.getByRole('button', { name: /Refresh/ }));
  await waitFor(() => expect(spy).toHaveBeenCalledTimes(2));
});

it('says the ledger could not be read, never zero', async () => {
  serve(view({ caps: { ...view().caps, ledgerReadable: false, calls: { used: null, cap: 1 }, spendMillicents: { used: null, cap: 1 } } }));
  renderWithQuery(<UsageAndLimits />);
  expect(await screen.findByText('The ledger could not be read')).toBeInTheDocument();
  expect(screen.queryByText(/Calls: 0/)).toBeNull();
});

it('shows No cap when a cap is unset', async () => {
  serve(view({ caps: { ...view().caps, calls: { used: 1, cap: null } } }));
  renderWithQuery(<UsageAndLimits />);
  expect(await screen.findByText(/Calls: 1, No cap/)).toBeInTheDocument();
});

it('names a resting seat with its time', async () => {
  serve(view({ seats: [seat({ restingUntil: '2999-01-01T00:00:00Z' })] }));
  renderWithQuery(<UsageAndLimits />);
  expect(await screen.findByText(/^Resting until /)).toBeInTheDocument();
});

it('shows a dash for a seat with no report', async () => {
  serve(view());
  renderWithQuery(<UsageAndLimits />);
  const cell = (await screen.findByText('TEST-seat-1')).closest('tr')!.querySelectorAll('td')[4];
  expect(cell).toHaveTextContent('—');
});

it('shows a reported window with its reset', async () => {
  serve(view({ seats: [seat({ usage: { observedAt: '2030-01-01T00:00:00Z', numbers: {
    'x-codex-primary-used-percent': 1, 'x-codex-primary-reset-after-seconds': 1 } } })] }));
  renderWithQuery(<UsageAndLimits />);
  expect(await screen.findByText(/primary: 1 % used, resets /)).toBeInTheDocument();
  expect(screen.getByText(/^reported /)).toBeInTheDocument();
});

it('lists an unknown usage name raw', async () => {
  serve(view({ seats: [seat({ usage: { observedAt: '2030-01-01T00:00:00Z', numbers: { 'x-codex-TEST-other': 1 } } })] }));
  renderWithQuery(<UsageAndLimits />);
  fireEvent.mouseEnter(await screen.findByText('1 other value'));
  expect(await screen.findByRole('tooltip')).toHaveTextContent('x-codex-TEST-other');
});

it('says "N other values" for more than one unknown name', async () => {
  serve(view({ seats: [seat({ usage: { observedAt: '2030-01-01T00:00:00Z', numbers: { 'x-codex-TEST-a': 1, 'x-codex-TEST-b': 2 } } })] }));
  renderWithQuery(<UsageAndLimits />);
  expect(await screen.findByText('2 other values')).toBeInTheDocument();
});

it('says "minute" for a one-minute window and "minutes" otherwise', async () => {
  serve(view());
  const first = renderWithQuery(<UsageAndLimits />);
  expect(await screen.findByText(/in the last 1 minute$/)).toBeInTheDocument();
  first.unmount();
  serve(view({ caps: { ...view().caps, windowMinutes: 60 } }));
  renderWithQuery(<UsageAndLimits />);
  expect(await screen.findByText(/in the last 60 minutes$/)).toBeInTheDocument();
});

it('offers sign-in when there is no seat', async () => {
  serve(view({ seats: [] }));
  renderWithQuery(<UsageAndLimits />);
  const link = await screen.findByRole('link', { name: 'Sign in a seat' });
  expect(link).toHaveAttribute('href', '#/settings/harness-credentials');
});
