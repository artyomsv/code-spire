import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as dashboardApi from '../../dashboardApi';
import * as usageApi from '../../usageApi';
import * as forgeApiUsageApi from '../../forgeApiUsageApi';
import {
  forgeRequests, PRICED, REPO, seat, serveDashboard, serveForgeRequests, serveUsage, show, totals, usage, view,
} from './dashboardTestData';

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
    status: 'completed', verdict: 'APPROVE', rounds: 2, tokens: 1, lastAt: '1970-01-01T00:00:00Z' }] }));
  show('/?repo=github:TEST-WS/TEST-REPO');
  expect(await screen.findByRole('heading', { name: 'Pull requests in TEST-WS/TEST-REPO' })).toBeInTheDocument();
  expect(screen.getByRole('link', { name: '#1' })).toHaveAttribute('href', '/r/TEST-WS/TEST-REPO/1');
  expect(screen.getByText('Approve')).toBeInTheDocument();
});

/** The first body row's cells of the table in the card headed `cardHeading`, keyed by their column header's text. */
async function getFirstRowCellsByHeader(cardHeading: string): Promise<Record<string, HTMLTableCellElement>> {
  const card = (await screen.findByRole('heading', { name: cardHeading })).closest('.card') as HTMLElement;
  const table = within(card).getByRole('table') as HTMLTableElement;
  const headers = Array.from(table.tHead!.rows[0].cells).map(c => c.textContent ?? '');
  const cells = Array.from(table.tBodies[0].rows[0].cells);
  expect(cells).toHaveLength(headers.length);
  return Object.fromEntries(headers.map((h, i) => [h, cells[i]]));
}

it('keeps the token bar inside its own cell and puts the seat price under the spend', async () => {
  const mixed = { apiMillicents: 1_000, listMillicents: 2_000, unpriced: 0, unlisted: 0 };
  serveDashboard(view({ repositories: [{ ...REPO, ...mixed, reviews: 1, rounds: 2, tokens: 1 }] }));
  const first = show();
  const repository = await getFirstRowCellsByHeader('Repositories');
  // A td with display:flex drops out of the table's columns; the bar sits in a div inside a plain cell.
  expect(repository.Tokens.querySelector('.db-token-cell')).not.toBeNull();
  expect(repository.Tokens).not.toHaveClass('db-token-cell');
  expect(repository.Cost.querySelector('.cost-pair')?.firstElementChild).toHaveTextContent('$0.010');
  expect(repository.Cost.querySelector('.cost-pair-seat')).toHaveTextContent('$0.020');
  first.unmount();

  serveDashboard(view({ scope: REPO, pullRequests: [{ ...mixed, reviewId: 'TEST-review', prId: 1, title: 'TEST-title',
    status: 'completed', verdict: null, rounds: 1, tokens: 1, lastAt: '1970-01-01T00:00:00Z' }] }));
  show('/?repo=github:TEST-WS/TEST-REPO');
  const pullRequest = await getFirstRowCellsByHeader('Pull requests in TEST-WS/TEST-REPO');
  expect(pullRequest.Cost.querySelector('.cost-pair')?.firstElementChild).toHaveTextContent('$0.010');
  expect(pullRequest.Cost.querySelector('.cost-pair-seat')).toHaveTextContent('$0.020');
});

it('keeps a long author name on one line and opens the full name and the short heading on focus', async () => {
  const long = 'TEST-platform-maintainer-east';
  serveDashboard(view({ authors: [{ key: 'github:TEST-1', author: long, pullRequests: 1, rounds: 2 }] }));
  show();
  const name = await screen.findByText(long);
  expect(name).toHaveClass('db-author-name');
  // Real focus: jsdom moves focus only to a focusable element, so a name without its tabindex fails here.
  // In the Tab order (tabIndex 0; -1 would still take focus() but not Tab), and taking real focus.
  expect(name.tabIndex).toBe(0);
  act(() => name.focus());
  expect(document.activeElement).toBe(name);
  expect(screen.getByRole('tooltip')).toHaveTextContent(long);
  act(() => name.blur());
  const heading = screen.getByText('Rnd/PR');
  expect(heading.tabIndex).toBe(0);
  act(() => heading.focus());
  expect(document.activeElement).toBe(heading);
  expect(screen.getByRole('tooltip')).toHaveTextContent('Rounds per pull request');
  expect(screen.getByRole('columnheader', { name: 'Rounds per pull request' })).toBeInTheDocument();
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
    status: 'completed', verdict: null, rounds: 1, tokens: 1, lastAt: '1970-01-01T00:00:00Z' }] }));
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

it('marks the repository the server read when a bookmark by name resolved to its registration', async () => {
  const id = '00000000-0000-4000-8000-000000000009';
  const registered = { ...REPO, ...PRICED, repositoryId: id, forgeOrigin: 'https://TEST-9.invalid',
    reviews: 1, rounds: 1, tokens: 1 };
  serveDashboard(view({ scope: { ...REPO, repositoryId: id, forgeOrigin: 'https://TEST-9.invalid' },
    repositories: [registered] }));
  show('/?repo=github:TEST-WS/TEST-REPO');
  const rail = await screen.findByRole('navigation', { name: 'Repositories' });
  const row = within(rail).getByRole('button', { name: /^TEST-REPO/ });
  expect(row).toHaveAttribute('aria-pressed', 'true');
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

it('reads the GitHub requests of the picked period and shows them', async () => {
  serveForgeRequests(forgeRequests({
    accounts: [{ source: 'scm|TEST-host|TEST-100', label: 'TEST-mole', kind: 'scm', accountIds: ['TEST-id'],
      buckets: [{ resource: 'core', limit: 5000, used: 3100, remaining: 1900, resetAt: '1970-01-01T01:00:00Z',
        observedAt: '1970-01-01T00:30:00Z', stale: false }], calls: 5, limitedCalls: 0 }],
  }));
  show('/?period=7d');

  expect(await screen.findByText('3,100 / 5,000')).toBeInTheDocument();
  expect(forgeApiUsageApi.fetchForgeApiUsage).toHaveBeenCalledWith('7d');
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
