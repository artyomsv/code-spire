import { fireEvent, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { beforeEach, expect, it, vi } from 'vitest';
import * as dashboardApi from '../../dashboardApi';
import type { Dashboard as DashboardView, DashboardTotals } from '../../dashboardApi';
import * as usageApi from '../../usageApi';
import type { UsageSeat, UsageView } from '../../usageApi';
import { renderWithQuery } from '../../test/queryWrapper';
import Dashboard from './Dashboard';

/** Who is signed in; a test that needs a viewer swaps the roles, and `beforeEach` puts the admin back. */
const session = vi.hoisted(() => ({ roles: ['spire-admin'], loading: false }));
vi.mock('../../hooks/useMe', () => ({
  // Authentication on: with it off every caller holds every role (auth.ts `hasRole`), and a viewer could not be tested.
  useMe: () => (session.loading ? { me: null, loading: true } : {
    me: { authEnabled: true, authenticated: true, subject: 'TEST-me', user: 'TEST-me', roles: session.roles },
    loading: false }),
}));

const seat = (over: Partial<UsageSeat> = {}): UsageSeat => ({
  id: 'TEST-seat-1', label: 'TEST-seat-1', harness: 'codex', enabled: true, identified: true,
  restingUntil: null, rejectedAt: null, lastUsedAt: null, usage: null, ...over,
});

const usage = (over: Partial<UsageView> = {}): UsageView => ({
  asOf: '1970-01-01T00:00:00Z',
  caps: {
    windowMinutes: 1, ledgerReadable: true, calls: { used: 0, cap: 1 },
    spendMillicents: { used: 0, cap: 1 }, returnsNotBefore: null,
  },
  spend: { api: { millicents: 0, calls: 0, unknownCostCalls: 0 }, seats: { calls: 0 } },
  seats: [seat()],
  ...over,
});

const totals = (over: Partial<DashboardTotals> = {}): DashboardTotals => ({
  reviews: 0, rounds: 0, tokens: 0, apiMillicents: 0, listMillicents: 0, seatCalls: 0, apiCalls: 0, unpricedApiCalls: 0,
  unlistedSeatCalls: 0, ...over,
});

const REPO = { repositoryId: null, providerType: 'github', workspace: 'TEST-WS', slug: 'TEST-REPO' };
const PRICED = { apiMillicents: 0, listMillicents: 0, unpriced: 0, unlisted: 0 };

const view = (over: Partial<DashboardView> = {}): DashboardView => ({
  asOf: '1970-01-01T00:00:00Z',
  period: { name: '30d', from: '1970-01-01T00:00:00Z', to: '1970-01-31T00:00:00Z', bucket: 'DAY' },
  scope: null,
  repositories: [{ ...REPO, ...PRICED, reviews: 1, rounds: 2, tokens: 1 }],
  totals: totals({ reviews: 1, rounds: 2, tokens: 1 }),
  previous: totals(),
  tokens: [{ at: '1970-01-01T00:00:00Z', tokenType: 'INPUT', tokens: 1 }],
  models: [{ ...PRICED, model: 'TEST-MODEL', calls: 1, tokens: 1 }],
  kinds: [{ kind: 'REVIEW', tokenType: 'INPUT', tokens: 1 }],
  credentials: [{ ...PRICED, ref: 'TEST-ref-1', label: 'TEST-seat-1', retired: false, kind: 'seat', calls: 1, tokens: 1,
    listMillicents: 1 }],
  calendar: { from: '1970-01-01', to: '1970-01-31', days: [{ day: '1970-01-01', rounds: 2 }] },
  roundsPerReview: [2],
  authors: [{ key: 'github:TEST-1', author: 'TEST-author', pullRequests: 1, rounds: 2 }],
  severities: [{ severity: 'BLOCKER', raised: 1, resolved: 1, dismissed: 0, superseded: 0, open: 0 }],
  files: [{ ...REPO, path: 'TEST/a.ts', blockerOrMajor: 1, minor: 0, infoOrNit: 0 }],
  pullRequests: [],
  ...over,
});

const serveUsage = (value: UsageView) => vi.spyOn(usageApi, 'fetchUsage').mockResolvedValue(value);
const serveDashboard = (value: DashboardView) => vi.spyOn(dashboardApi, 'fetchDashboard').mockResolvedValue(value);

function show(path = '/') {
  return renderWithQuery(<MemoryRouter initialEntries={[path]}><Dashboard /></MemoryRouter>);
}

beforeEach(() => {
  session.roles = ['spire-admin'];
  session.loading = false;
  vi.restoreAllMocks();
  serveDashboard(view());
  serveUsage(usage());
});

it('reads the last 30 days of the whole deployment by default', async () => {
  show();
  await screen.findByText('TEST-author');
  expect(dashboardApi.fetchDashboard).toHaveBeenCalledWith('30d', null);
});

it('reads the period and repository the address names', async () => {
  show('/?period=7d&repo=github:TEST-WS/TEST-REPO');
  await screen.findByText('TEST-author');
  expect(dashboardApi.fetchDashboard).toHaveBeenCalledWith('7d', REPO);
});

it('reads another period when one is picked', async () => {
  show();
  await screen.findByText('TEST-author');
  fireEvent.click(screen.getByRole('button', { name: '24h' }));
  await waitFor(() => expect(dashboardApi.fetchDashboard).toHaveBeenCalledWith('24h', null));
});

it('narrows to a repository picked in the rail', async () => {
  show();
  fireEvent.click(await screen.findByRole('button', { name: /^TEST-REPO/ }));
  await waitFor(() => expect(dashboardApi.fetchDashboard).toHaveBeenCalledWith('30d', REPO));
});

it('Refresh reads the limits and the dashboard again', async () => {
  show();
  await screen.findByText('TEST-author');
  expect(usageApi.fetchUsage).toHaveBeenCalledTimes(1);
  fireEvent.click(screen.getByRole('button', { name: /Refresh/ }));
  await waitFor(() => expect(usageApi.fetchUsage).toHaveBeenCalledTimes(2));
  await waitFor(() => expect(dashboardApi.fetchDashboard).toHaveBeenCalledTimes(2));
});

it('says the ledger could not be read, never zero', async () => {
  serveUsage(usage({ caps: { ...usage().caps, ledgerReadable: false, calls: { used: null, cap: 1 }, spendMillicents: { used: null, cap: 1 } } }));
  show();
  expect(await screen.findByText('The ledger could not be read')).toBeInTheDocument();
  expect(screen.queryByRole('img', { name: /^API calls/ })).toBeNull();
});

it('shows No cap when a cap is unset', async () => {
  serveUsage(usage({ caps: { ...usage().caps, calls: { used: 1, cap: null } } }));
  show();
  expect(await screen.findByText('No cap')).toBeInTheDocument();
  expect(screen.getByRole('img', { name: 'API calls: —' })).toBeInTheDocument();
});

it('names a resting seat with its time', async () => {
  serveUsage(usage({ seats: [seat({ restingUntil: '2999-01-01T00:00:00Z' })] }));
  show();
  expect(await screen.findByText(/^Resting until /)).toBeInTheDocument();
});

it('shows a dash for a seat with no report', async () => {
  show();
  expect(await screen.findByText('No limits reported yet')).toBeInTheDocument();
  expect(screen.getByRole('img', { name: 'Seat: —' })).toBeInTheDocument();
});

it('shows a reported window with its reset', async () => {
  serveUsage(usage({ seats: [seat({ usage: { observedAt: '1970-01-01T00:00:00Z', numbers: {
    'x-codex-primary-used-percent': 1, 'x-codex-primary-reset-after-seconds': 1 } } })] }));
  show();
  expect(await screen.findByRole('img', { name: 'Seat · Primary window: 1 %' })).toBeInTheDocument();
  expect(screen.getByText(/^resets /)).toBeInTheDocument();
});

it('lists an unknown usage name raw', async () => {
  serveUsage(usage({ seats: [seat({ usage: { observedAt: '1970-01-01T00:00:00Z', numbers: { 'x-codex-TEST-other': 1 } } })] }));
  show();
  fireEvent.mouseEnter(await screen.findByText('1 other value'));
  expect(await screen.findByRole('tooltip')).toHaveTextContent('x-codex-TEST-other');
});

it('offers sign-in when there is no seat', async () => {
  serveUsage(usage({ seats: [] }));
  show();
  const link = await screen.findByRole('link', { name: 'Sign in a seat' });
  expect(link).toHaveAttribute('href', '#/settings/harness-credentials');
});

it('lists repositories for the whole deployment and pull requests for one', async () => {
  const first = show();
  expect(await screen.findByRole('heading', { name: 'Repositories' })).toBeInTheDocument();
  first.unmount();
  serveDashboard(view({ scope: REPO, pullRequests: [{ ...PRICED, reviewId: 'TEST-review', prId: 1, title: 'TEST-title',
    htmlUrl: null, status: 'completed', verdict: 'APPROVE', rounds: 2, tokens: 1, lastAt: '1970-01-01T00:00:00Z' }] }));
  show('/?repo=github:TEST-WS/TEST-REPO');
  expect(await screen.findByRole('heading', { name: 'Pull requests in TEST-WS/TEST-REPO' })).toBeInTheDocument();
  expect(screen.getByRole('link', { name: '#1' })).toHaveAttribute('href', '/r/TEST-WS/TEST-REPO/1');
  expect(screen.getByText('Approve')).toBeInTheDocument();
});

it('shows a spend whose calls came back unpriced as unknown, never as $0', async () => {
  serveDashboard(view({ totals: totals({ reviews: 1, apiCalls: 1, unpricedApiCalls: 1 }) }));
  show();
  // The cap card above is labelled API spend too; the tile is the one inside the period's tiles.
  const tileOf = () => screen.queryAllByText('API spend').map(label => label.closest('.db-tile')).filter(Boolean);
  await waitFor(() => expect(tileOf()).toHaveLength(1));
  const tile = tileOf()[0];
  expect(tile).toHaveTextContent('—');
  expect(tile).not.toHaveTextContent('$0.000');
});

it('links a pull request in a GitLab subgroup with each part encoded', async () => {
  const nested = { repositoryId: null, providerType: 'gitlab', workspace: 'TEST-group', slug: 'TEST-sub/TEST-app' };
  serveDashboard(view({ scope: nested, pullRequests: [{ ...PRICED, reviewId: 'TEST-review', prId: 1, title: null,
    htmlUrl: null, status: 'completed', verdict: null, rounds: 1, tokens: 1, lastAt: '1970-01-01T00:00:00Z' }] }));
  show('/?repo=gitlab:TEST-group/TEST-sub%252FTEST-app');
  expect(await screen.findByRole('link', { name: '#1' })).toHaveAttribute('href', '/r/TEST-group/TEST-sub%2FTEST-app/1');
  expect(dashboardApi.fetchDashboard).toHaveBeenCalledWith('30d', nested);
});

it('tells apart two forges that hold a repository of the same name, and picks one by its id', async () => {
  const id = (n: number) => `00000000-0000-4000-8000-00000000000${n}`;
  const twin = (n: number) => ({ ...REPO, ...PRICED, repositoryId: id(n), forgeOrigin: `https://TEST-${n}.invalid`,
    reviews: 1, rounds: 1, tokens: n });
  serveDashboard(view({ repositories: [twin(2), twin(1)] }));
  show();
  fireEvent.click(await screen.findByRole('button', { name: /^TEST-REPO · test-1\.invalid/ }));
  await waitFor(() => expect(dashboardApi.fetchDashboard).toHaveBeenCalledWith('30d',
    { repositoryId: id(1), providerType: '', workspace: '', slug: '' }));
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

it('marks an erased payer whose label a new member may now hold', async () => {
  serveDashboard(view({ credentials: [{ ...PRICED, ref: 'TEST-ref-old', label: 'TEST-seat', retired: true, kind: 'seat',
    calls: 1, tokens: 1 }, { ...PRICED, ref: 'TEST-ref-new', label: 'TEST-seat', retired: false, kind: 'seat', calls: 1,
    tokens: 1 }] }));
  show();
  expect(await screen.findByText('TEST-seat (erased)')).toBeInTheDocument();
  expect(screen.getByText('TEST-seat')).toBeInTheDocument();
});

it('says why a period has nothing rather than drawing empty charts', async () => {
  serveDashboard(view({ repositories: [], tokens: [], models: [], kinds: [], credentials: [], roundsPerReview: [],
    authors: [], severities: [], files: [], totals: totals(), calendar: { from: '1970-01-01', to: '1970-01-31', days: [] } }));
  show();
  expect(await screen.findByText('No model was called in this period.')).toBeInTheDocument();
  expect(screen.getByText('No reviews in this period.')).toBeInTheDocument();
  expect(screen.getByText('Nothing was reviewed in this period.')).toBeInTheDocument();
});

it('shows a failed read as an error, not as zeroes', async () => {
  vi.spyOn(dashboardApi, 'fetchDashboard').mockRejectedValue(new Error('TEST-refused'));
  show();
  expect(await screen.findByRole('alert')).toHaveTextContent('TEST-refused');
  expect(screen.queryByText('Reviews')).toBeNull();
});
