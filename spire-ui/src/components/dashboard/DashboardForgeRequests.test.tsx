import { act, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import type { ForgeApiAccount, ForgeApiBucket, ForgeApiRequestType, ForgeApiUsage } from '../../forgeApiUsageApi';
import DashboardForgeRequests, { SHOWN_TYPES } from './DashboardForgeRequests';

const MOLE = 'scm|TEST-host|TEST-100';
const BEAVER = 'scm|TEST-host|TEST-200';

/** An hour from now: a bucket is drawn with its numbers only while its reset is still ahead. */
const laterToday = (): string => new Date(Date.now() + 3_600_000).toISOString();

afterEach(() => vi.useRealTimers());

const bucket = (over: Partial<ForgeApiBucket> = {}): ForgeApiBucket => ({
  resource: 'core', limit: 5000, used: 3100, remaining: 1900, resetAt: laterToday(),
  observedAt: '1970-01-01T00:30:00Z', stale: false, ...over,
});

const account = (over: Partial<ForgeApiAccount> = {}): ForgeApiAccount => ({
  source: MOLE, label: 'TEST-mole', kind: 'scm', accountIds: ['TEST-id-mole'], buckets: [bucket()], calls: 915,
  limitedCalls: 0, ...over,
});

const type = (over: Partial<ForgeApiRequestType> = {}): ForgeApiRequestType => ({
  method: 'GET', pathTemplate: '/repos/{}/{}/pulls/{}/files', callsBySource: { [MOLE]: 820, [BEAVER]: 12 },
  limitedCalls: 0, ...over,
});

const usage = (over: Partial<ForgeApiUsage> = {}): ForgeApiUsage => ({
  asOf: '1970-01-01T00:31:00Z', period: '24h', accounts: [account()], requestTypes: [type()], ...over,
});

const show = (value: ForgeApiUsage | undefined, error = '') =>
  render(<DashboardForgeRequests usage={value} error={error} />);

it('shows each account bucket with the numbers GitHub reported', () => {
  show(usage({
    accounts: [
      account({ buckets: [bucket(), bucket({ resource: 'graphql', used: 210, remaining: 4790 })] }),
      account({ source: BEAVER, label: 'TEST-beaver', buckets: [bucket({ used: 240, remaining: 4760 })] }),
    ],
  }));

  expect(screen.getByText('TEST-mole · REST')).toBeInTheDocument();
  expect(screen.getByText('TEST-mole · GraphQL')).toBeInTheDocument();
  expect(screen.getByText('TEST-beaver · REST')).toBeInTheDocument();
  expect(screen.getByText('3,100 / 5,000')).toBeInTheDocument();
  expect(screen.getByText('210 / 5,000')).toBeInTheDocument();
  expect(screen.getByRole('img', { name: 'TEST-mole · REST: 62 %' })).toBeInTheDocument();
});

it('shows a bucket past its reset with no used number', () => {
  show(usage({ accounts: [account({ buckets: [bucket({ used: null, remaining: null, stale: true })] })] }));

  expect(screen.getByText('— / 5,000')).toBeInTheDocument();
  expect(screen.getByText('no request since the reset')).toBeInTheDocument();
  expect(screen.getByRole('img', { name: 'TEST-mole · REST: —' })).toBeInTheDocument();
  expect(screen.queryByText(/^resets /)).not.toBeInTheDocument();
});

it('never shows a stale bucket\'s old numbers even when the server sent them', () => {
  show(usage({ accounts: [account({ buckets: [bucket({ used: 4990, remaining: 10, stale: true })] })] }));

  expect(screen.getByText('— / 5,000')).toBeInTheDocument();
  expect(screen.queryByText(/4,990/)).not.toBeInTheDocument();
});

it('stops showing a number when the reset time passes while the answer is on screen', () => {
  vi.useFakeTimers();
  show(usage({ accounts: [account({ buckets: [bucket({ used: 4990, remaining: 10 })] })] }));
  expect(screen.getByText('4,990 / 5,000')).toBeInTheDocument();

  act(() => { vi.advanceTimersByTime(3_660_000); });

  expect(screen.getByText('— / 5,000')).toBeInTheDocument();
  expect(screen.queryByText(/4,990/)).not.toBeInTheDocument();
  expect(screen.getByText('no request since the reset')).toBeInTheDocument();
});

it('draws a bucket with a limit of 0 as unknown, never as a broken number', () => {
  show(usage({ accounts: [account({ buckets: [bucket({ limit: 0, used: 0, remaining: 0 })] })] }));

  expect(screen.getByRole('img', { name: 'TEST-mole · REST: —' })).toBeInTheDocument();
  expect(screen.queryByText(/NaN/)).not.toBeInTheDocument();
});

it('shows accounts with no request type in the period without an empty table', () => {
  show(usage({ requestTypes: [] }));

  expect(screen.getByText('3,100 / 5,000')).toBeInTheDocument();
  expect(screen.queryByRole('table')).not.toBeInTheDocument();
});

it('tells sources with one label apart by their host, in the cards and in the table', () => {
  const unknown = (host: string) => account({ source: `unidentified|${host}`, label: 'Unidentified',
    kind: 'unidentified', accountIds: [], buckets: [], calls: 3 });
  show(usage({
    accounts: [unknown('TEST-host-a'), unknown('TEST-host-b'), account()],
    requestTypes: [type({ callsBySource: { 'unidentified|TEST-host-a': 2, 'unidentified|TEST-host-b': 1 } })],
  }));

  expect(screen.getByRole('columnheader', { name: 'Unidentified (TEST-host-a)' })).toBeInTheDocument();
  expect(screen.getByRole('columnheader', { name: 'Unidentified (TEST-host-b)' })).toBeInTheDocument();
  expect(screen.getByRole('columnheader', { name: 'TEST-mole' })).toBeInTheDocument();
  expect(screen.getByRole('img', { name: 'Unidentified (TEST-host-a): —' })).toBeInTheDocument();
});

it('adds the kind when two sources share a label and a host', () => {
  show(usage({
    accounts: [account(), account({ source: 'context|TEST-host|TEST-p', kind: 'context', accountIds: [] })],
  }));

  expect(screen.getByRole('columnheader', { name: 'TEST-mole (scm, TEST-host)' })).toBeInTheDocument();
  expect(screen.getByRole('columnheader', { name: 'TEST-mole (context, TEST-host)' })).toBeInTheDocument();
});

it('says why an unidentified account has no limit, and still counts its requests', () => {
  show(usage({
    accounts: [account({ source: 'unidentified|TEST-host', label: 'Unidentified', kind: 'unidentified',
      accountIds: [], buckets: [], calls: 7 })],
    requestTypes: [],
  }));

  expect(screen.getByText('Limits unknown: save the account again to identify it')).toBeInTheDocument();
  expect(screen.getByText('7 requests')).toBeInTheDocument();
  expect(screen.getByRole('img', { name: 'Unidentified: —' })).toBeInTheDocument();
});

it('says a known account has no limit reported yet', () => {
  show(usage({ accounts: [account({ buckets: [] })], requestTypes: [] }));

  expect(screen.getByText('No limit reported yet')).toBeInTheDocument();
});

it('lists request types with one column per account and 0 for a type an account never sent', () => {
  show(usage({
    accounts: [account(), account({ source: BEAVER, label: 'TEST-beaver' })],
    requestTypes: [type(), type({ method: 'POST', pathTemplate: '/repos/{}/{}/pulls/{}/reviews',
      callsBySource: { [MOLE]: 95 }, limitedCalls: 2 })],
  }));

  const table = screen.getByRole('table');
  expect(within(table).getByRole('columnheader', { name: 'TEST-mole' })).toBeInTheDocument();
  expect(within(table).getByRole('columnheader', { name: 'TEST-beaver' })).toBeInTheDocument();
  const reviews = within(table).getByText('POST /repos/{}/{}/pulls/{}/reviews').closest('tr') as HTMLElement;
  expect(within(reviews).getAllByRole('cell').map(cell => cell.textContent)).toEqual(
    ['POST /repos/{}/{}/pulls/{}/reviews', '95', '0', '2']);
});

it('shows the first request types and all of them on request', () => {
  const many = Array.from({ length: SHOWN_TYPES + 5 }, (_, i) =>
    type({ pathTemplate: `/TEST-type-${i}`, callsBySource: { [MOLE]: 100 - i } }));
  show(usage({ requestTypes: many }));

  expect(screen.getAllByRole('row')).toHaveLength(SHOWN_TYPES + 1);
  fireEvent.click(screen.getByRole('button', { name: `Show all ${SHOWN_TYPES + 5}` }));

  expect(screen.getAllByRole('row')).toHaveLength(SHOWN_TYPES + 5 + 1);
  expect(screen.queryByRole('button', { name: /^Show all/ })).not.toBeInTheDocument();
});

it('says so when nothing was counted', () => {
  show(usage({ accounts: [], requestTypes: [] }));

  expect(screen.getByText('No requests yet')).toBeInTheDocument();
  expect(screen.queryByRole('table')).not.toBeInTheDocument();
});

it('shows a failed read as an error and never as an empty state', () => {
  show(undefined, 'TEST-read-failed');

  expect(screen.getByRole('alert')).toHaveTextContent('TEST-read-failed');
  expect(screen.queryByText('No requests yet')).not.toBeInTheDocument();
});

it('says it is loading before the first answer', () => {
  show(undefined);

  expect(screen.getByText('Loading GitHub requests…')).toBeInTheDocument();
});
