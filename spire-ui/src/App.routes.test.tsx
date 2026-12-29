import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { cleanup, render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import App from './App';
import { queryWrapper } from './test/queryWrapper';
import { jsonResponse, LocationProbe, SilentSocket } from './test/appHarness';
import { RETURN_ROUTE_KEY } from './auth';
import { runPage, runView } from './test/liveRuns';
import { reviewPage } from './test/reviewPage';
import { buildStoreOnDisk, dashboardPayload, emptyCatalog, emptyMemory } from './test/routePayloads';
import type { WorkItemDetail } from './api';

/**
 * `App` is composition — a rail, a topbar and a `Routes` table — so this covers the one piece of
 * logic it actually owns: the topbar title, computed from the pathname through an eight-branch
 * ternary. A route added to the table without a matching title branch silently renders "Reviews",
 * which looks like a working page on the wrong screen rather than like a bug.
 *
 * It doubles as a smoke test: every route here has to mount its screen without throwing.
 */

/**
 * Self-labelling fixture (TEST-* throughout) for the one route that needs a real object rather than
 * an empty list: the detail screen renders a six-step pipeline from `stages`, so an empty payload
 * throws rather than degrading. Kept minimal — only what the shell needs to mount.
 */
const detail = {
  id: 'review::TEST-WS/TEST-REPO#1',
  workspace: 'TEST-WS',
  slug: 'TEST-REPO',
  repo: 'TEST-REPO',
  pr: 1,
  title: 'TEST fixture pull request',
  author: 'TEST-AUTHOR',
  authorId: 'TEST-0',
  branch: 'TEST-branch',
  base: 'main',
  sha: 'TESTSHA00000',
  htmlUrl: 'https://example.invalid/TEST-WS/TEST-REPO/pull/1',
  providerType: 'github',
  prState: 'OPEN',
  status: 'completed',
  stage: 5,
  findings: 0,
  blockerCount: 0,
  costMillicents: 0,
  model: '',
  llmType: '',
  updatedAt: '2026-08-02T00:00:00Z',
  unpricedCalls: 0,
  openFindings: 0,
  openBlockers: 0,
  openBlocking: 0,
  blockApprovalAt: 'BLOCKER',
  attempt: 1,
  stages: ['done', 'done', 'done', 'done', 'done', 'done'],
  timings: ['', '', '', '', '', ''],
  findingsList: [],
  chargeLines: [],
  note: null,
  errorDetail: null,
  events: [],
};

/**
 * Every screen loads through the same global fetch on an `/api/...` path, so one stub serves all of
 * them — but rendering the whole shell pulls in each child's own endpoint too, and a payload of the
 * wrong SHAPE crashes rather than degrading. An empty array is the right default (a list screen
 * renders its empty state; an object screen reads undefined fields and renders placeholders, while
 * the reverse default `{}` would crash any `.map`/`.filter`); the object-shaped endpoints the detail
 * screen and its cards need are named explicitly.
 */
/**
 * Who the shell thinks is signed in. Mutable because the rail and the settings routes are gated on
 * it: an admin sees the Configure section, a viewer must not, and both have to be renderable from
 * the same fixture. Defaults to an admin so the route table below covers every screen.
 */
const ADMIN_SESSION = {
  authEnabled: true,
  authenticated: true,
  user: 'dev-operator',
  roles: ['spire-admin', 'spire-viewer'],
};
const VIEWER_SESSION = { authEnabled: true, authenticated: true, user: 'dev-viewer', roles: ['spire-viewer'] };
let session: unknown = ADMIN_SESSION;

function payloadFor(url: string): unknown {
  if (url.startsWith('/api/work-items?')) return { items: [], total: 0, offset: 0, limit: 50 };
  if (url === '/api/work-items/TEST-item/tracker') return { title: 'TEST-ticket', body: 'TEST-body', trackerStatus: 'open' };
  if (url === '/api/work-items/TEST-item/preparation/options') return { harnesses: ['TEST-harness'], buildHarnesses: ['TEST-harness'], subscriptionHarnesses: [] };
  if (url === '/api/work-items/TEST-item') return { id: 'TEST-item', sourceId: 'TEST-source', repositoryId: 'TEST-repository',
    issueKey: 'TEST-1', repository: 'TEST-WS/TEST-REPO', revision: 1, updatedAt: '2026-09-13T12:00:00Z',
    trackerUrl: 'https://example.invalid/TEST/1', generation: 1, phase: 'spec', workflowStatus: 'awaiting_input',
    reason: 'TEST-specification required', profile: null, ignoredLabels: [], events: [],
    effectiveModes: {}, admittedModes: {}, policyReason: 'no_eligible_label', ceiling: null, appliedLabels: [] } satisfies WorkItemDetail;
  if (url === `/api/runs/${encodeURIComponent(runView().runId)}`) return runView();
  if (/\/api\/runs(\?|$)/.test(url)) return runPage([]);
  if (/\/api\/me$/.test(url)) return session;
  // The worker owns /wk — its own prefix, so its session cookie never reaches the other services.
  if (/\/wk\/review-context\//.test(url)) {
    return { items: [], contributingSources: [], missingSources: [] };
  }
  if (/\/description$/.test(url)) return { description: null };
  if (/\/api\/reviews\/[^/]+\/[^/]+\/\d+$/.test(url)) return detail;
  if (/\/api\/reviews\?/.test(url)) return reviewPage([]);
  // The memory view is an OBJECT, and the fallback below is a list. A
  // screen handed the wrong shape throws while rendering, React unmounts the whole tree, and the
  // route then looks like one that never mounted -- so an absent fixture reads as a routing fault.
  if (/\/api\/memory\/preferences$/.test(url)) return emptyMemory;
  const dashboardRead = dashboardPayload(url);
  if (dashboardRead !== undefined) return dashboardRead;
  if (url === '/api/settings/build-store') return buildStoreOnDisk;
  // The Models tab reads two OBJECTS: the catalog state and the default review model.
  if (url === '/api/llm-catalog') return emptyCatalog;
  if (url === '/api/settings/llm-default-model') return { provider: null, model: null };
  return [];
}

const renderAt = (path: string) =>
  render(
    <MemoryRouter initialEntries={[path]}>
      <App />
    </MemoryRouter>,
    { wrapper: queryWrapper() },
  );

const renderAtWithProbe = (path: string) =>
  render(
    <MemoryRouter initialEntries={[path]}>
      <App />
      <LocationProbe />
    </MemoryRouter>,
    { wrapper: queryWrapper() },
  );

/**
 * Every route, because the `main .content` assertion below is also the padding check.
 *
 * <p>Each screen supplies its own `.content` wrapper, which is where the page's padding lives. The
 * four screens added for P4 did not, so they rendered edge-to-edge against the rail — and this list
 * is why nobody noticed: the check that would have caught it existed and was never extended to the
 * new routes. A route missing from here is a screen with no coverage at all, so treat adding a
 * `<Route>` and adding a row here as one action.
 */
const ROUTES: ReadonlyArray<{ path: string; title: string; nav: string }> = [
  { path: '/work-items', title: 'Work items', nav: 'Work items' },
  { path: '/work-items/TEST-item', title: 'Work item detail', nav: 'Work items' },
  { path: '/runs', title: 'Runs', nav: 'Runs' },
  { path: `/runs/${runView().runId}`, title: 'Run detail', nav: 'Runs' },
  { path: '/', title: 'Dashboard', nav: 'Dashboard' },
  { path: '/reviews', title: 'Reviews', nav: 'Reviews' },
  { path: '/settings/accounts', title: 'Accounts', nav: 'Accounts' },
  { path: '/settings/memory', title: 'Memory', nav: 'Memory' },
  { path: '/settings/general', title: 'General', nav: 'General' },
  { path: '/settings/context', title: 'Context', nav: 'Context' },
  { path: '/settings/profiles', title: 'Profiles', nav: 'Profiles' },
  // Approvals is the needs-you view of Work items; the old address redirects there and lights Approvals.
  { path: '/approvals', title: 'Work items', nav: 'Approvals' },
  { path: '/settings/repositories', title: 'Repositories', nav: 'Repositories' },
  { path: '/settings/ai-providers', title: 'AI providers', nav: 'AI providers' },
  { path: '/settings/ai-providers?tab=models', title: 'AI providers', nav: 'AI providers' },
  { path: '/settings/ai-providers?tab=harnesses', title: 'AI providers', nav: 'AI providers' },
  { path: '/settings/prompts', title: 'Prompts', nav: 'Prompts' },
  { path: '/settings/dlq', title: 'Dead-letter', nav: 'Dead-letter' },
];

beforeEach(() => {
  session = ADMIN_SESSION;
  sessionStorage.clear();
  vi.stubGlobal('WebSocket', SilentSocket);
  vi.stubGlobal('matchMedia', vi.fn().mockReturnValue({
    matches: false, addEventListener: () => {}, removeEventListener: () => {},
  }));
  vi.stubGlobal('fetch', vi.fn((url: string) => Promise.resolve(jsonResponse(payloadFor(url)))));
});

afterEach(() => {
  // Unmount while this test's globals still exist: pending passive effects must not fall through
  // to native fetch or a later test's stub. The setup-file cleanup otherwise runs after this hook.
  cleanup();
  vi.unstubAllGlobals();
  sessionStorage.clear();
});

describe('App — routing shell', () => {
  it('gives each work navigation page an icon beside its name', async () => {
    renderAtWithProbe('/settings/profiles');
    await screen.findByText('No profiles yet');
    const rail = document.querySelector('nav.nav') as HTMLElement;
    for (const name of ['Profiles', 'Work items', 'Dashboard']) {
      expect(within(rail).getByRole('link', { name }).querySelector('svg.ic')).not.toBeNull();
    }
  });
  it.each(ROUTES)('renders $title at $path', async ({ path, title, nav }) => {
    renderAt(path);

    expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent(title);
    // The rail marks exactly the screen being shown, so a mismatched title and highlight can't pass.
    const active = document.querySelector('.nav a.active');
    expect(active).toHaveTextContent(nav);
    // The title and the highlight are both derived from the pathname, so they would still look
    // right if the <Route> itself were missing and nothing mounted. Every screen roots at
    // `.content` -- which is also where the page's padding lives -- so this is what actually
    // proves the route matched AND that the screen is inset from the rail.
    //
    // Waiting for the skeletons to clear first is what makes it discriminating. `RequireRole`
    // renders its own `.content` while `/api/me` is in flight, and it calls `useMe()` a SECOND
    // time (the hook holds no cache), so on the eight admin routes that skeleton was still on
    // screen at this line and satisfied the query no matter what the screen itself rendered.
    // Verified by mutation: dropping a screen's wrapper used to leave this green.
    await waitFor(() => expect(screen.queryByText('Loading…')).not.toBeInTheDocument());
    if (path === '/work-items/TEST-item') {
      // The shell's Loading… is not the page's Loading work item…. Await both actual responses
      // so a malformed detail payload cannot pass against the wrapper's initial loading render.
      // The detail heads with the ticket title; the key stays beside it as the subtitle.
      expect(await screen.findByRole('heading', { level: 2, name: 'TEST-ticket' })).toBeInTheDocument();
      expect(await screen.findByText(/^TEST-1 · TEST-WS\/TEST-REPO · /)).toBeInTheDocument();
      expect(await screen.findByText('TEST-body')).toBeInTheDocument();
    }
    // A moved address renders nothing itself; the screen it moved to mounts after the redirect.
    if (path === '/approvals') await waitFor(() => expect(document.querySelector('main .content')).toBeInTheDocument());
    expect(document.querySelector('main .content')).toBeInTheDocument();
  });

  /** The changelog has no rail entry: the top bar's icon opens it, for a viewer as well as an admin. */
  it('renders the changelog page for a viewer', async () => {
    session = VIEWER_SESSION;
    renderAt('/changelog');
    expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent('Changelog');
    await waitFor(() => expect(document.querySelector('main .content')).toBeInTheDocument());
    expect(await screen.findByRole('heading', { level: 2, name: 'Changelog' })).toBeInTheDocument();
  });

  it('the top bar links to the changelog', async () => {
    session = VIEWER_SESSION;
    renderAt('/');
    const link = await screen.findByRole('link', { name: 'Changelog' });
    expect(link).toHaveAttribute('href', '/changelog');
    expect(link.closest('header.topbar')).not.toBeNull();
  });

  /** The detail route carries params; its title is fixed rather than derived from the repo. */
  it('renders the detail title and screen for a review route', async () => {
    renderAt('/r/TEST-WS/TEST-REPO/1');
    expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent('Review detail');
    await waitFor(() => expect(document.querySelector('main .content')).toBeInTheDocument());
    expect(await screen.findByText('TEST fixture pull request')).toBeInTheDocument();
  });

  /**
   * Registering from a settings screen has to land the operator on the reviews list, or the review
   * they just created is created invisibly — the dialog closes onto the page they were already on.
   */
  it('navigates to the reviews list when a PR is registered from a settings screen', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string) => Promise.resolve({
        ok: true,
        status: 200,
        json: async () => url === '/api/repositories' ? [{ id: 'TEST-repository', scmType: 'github', forgeOrigin: 'https://api.github.com', workspace: 'TEST-WS', slug: 'TEST-REPO', enabled: true, revision: 1, reviewer: null, factory: null }]
          : url === '/api/reviews/register' ? { reviewId: 'TEST-review-1', workspace: 'TEST-WS', slug: 'TEST-REPO', pr: 1 } : payloadFor(url),
        text: async () => '{}',
      })),
    );
    renderAt('/settings/accounts');
    expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent('Accounts');

    fireEvent.click(screen.getByRole('button', { name: /register pr/i }));
    const dialog = await screen.findByRole('dialog');
    const form = within(dialog);
    await form.findByRole('option', { name: /TEST-WS\/TEST-REPO/ });
    fireEvent.change(form.getByLabelText('Registered repository'), { target: { value: 'TEST-repository' } });
    fireEvent.change(form.getByLabelText(/pr #/i), { target: { value: '1' } });
    fireEvent.click(form.getByRole('button', { name: /^register$/i }));

    await waitFor(() =>
      expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Reviews'),
    );
  });
});

/**
 * The three renamed screens keep their old addresses working. Preserving the query is not
 * cosmetic: an attention row deep-links to one record with `?edit=<id>`, and the screens open it
 * through `useEditDeepLink` — a redirect that dropped the query would land on the page and open
 * nothing, which reads as the row having been fixed.
 */
describe('App — old settings routes redirect', () => {
  it.each([
    ['/settings/providers?edit=TEST-id-1', '/settings/accounts?edit=TEST-id-1', 'Accounts'],
    ['/settings/operators', '/settings/accounts', 'Accounts'],
    ['/settings/accounts/people', '/settings/accounts', 'Accounts'],
    ['/settings/webhooks?edit=TEST-id-2', '/settings/webhooks?edit=TEST-id-2', 'Webhooks'],
    // Work policy became Profiles; Work sources moved into each repository's Factory tab.
    ['/settings/work-policy', '/settings/profiles', 'Profiles'],
    ['/settings/work-sources', '/settings/repositories', 'Repositories'],
    // LLM and Harness credentials became one screen; every other parameter rides along.
    ['/settings/llm?edit=TEST-id-3&models=openai', '/settings/ai-providers?edit=TEST-id-3&models=openai', 'AI providers'],
    ['/settings/harness-credentials', '/settings/ai-providers?tab=harnesses', 'AI providers'],
    ['/settings/harness-credentials?edit=TEST-id-4', '/settings/ai-providers?edit=TEST-id-4&tab=harnesses', 'AI providers'],
  ])('sends %s to %s', async (from, to, title) => {
    renderAtWithProbe(from);

    await waitFor(() => expect(screen.getByTestId('url')).toHaveTextContent(to));
    expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent(title);
  });
});

/**
 * A viewer operates the dashboard; they do not see how it is wired. The API is the authority and
 * refuses every configuration read with a 403 — these cover the interface's side of that, which is
 * not to leave a viewer looking at controls and pages that can only fail.
 */
describe('App — rail highlighting', () => {
  /**
   * Exactly one rail entry is highlighted at a time.
   *
   * <p>Reviews used to be styled by NEGATION -- active whenever the path was not a settings route.
   * That was right while the rail had two sections and silently wrong the moment a third entry arrived:
   * both entries lit up, so the nav stopped telling an operator where they were.
   */
  it.each([
    ['/', 'Dashboard'],
    ['/reviews', 'Reviews'],
    ['/r/TEST-WS/TEST-REPO/1', 'Reviews'],
  ])('highlights only %s in the rail', async (path, expected) => {
    render(
      <MemoryRouter initialEntries={[path]}>
        <App />
      </MemoryRouter>,
      { wrapper: queryWrapper() },
    );

    await waitFor(() => expect(document.querySelector('nav.nav')).toBeTruthy());
    const active = Array.from(document.querySelectorAll('nav.nav a.active')).map((a) =>
      (a.textContent ?? '').trim(),
    );
    expect(active).toEqual([expected]);
  });

  // Approvals shipped as the one rail entry without an icon, which reads as an unfinished screen.
  // Asserted over every entry, so the next entry added cannot repeat it.
  it('gives every rail entry an icon', async () => {
    render(
      <MemoryRouter initialEntries={['/work-items']}>
        <App />
      </MemoryRouter>,
      { wrapper: queryWrapper() },
    );

    await waitFor(() => expect(document.querySelector('nav.nav a[href="#/work-items?filter=needs-you"]')).toBeTruthy());
    const missing = Array.from(document.querySelectorAll('nav.nav a'))
      .filter((entry) => !entry.querySelector('.ic'))
      .map((entry) => (entry.textContent ?? '').trim());
    expect(missing).toEqual([]);
  });

  it('has one entry for the providers, their keys and the harnesses', async () => {
    renderAt('/settings/ai-providers');

    await waitFor(() => expect(document.querySelector('nav.nav a[href="#/settings/ai-providers"]')).toBeTruthy());
    const entries = Array.from(document.querySelectorAll('nav.nav a')).map((a) => (a.textContent ?? '').trim());
    expect(entries.filter((name) => name === 'AI providers')).toHaveLength(1);
    expect(entries.filter((name) => /LLM|Harness/.test(name))).toEqual([]);
  });

  // The rail reads item, then decision, then execution. A run carries out what was approved.
  it('lists Work items, Approvals and Runs in that order', async () => {
    render(
      <MemoryRouter initialEntries={['/work-items']}>
        <App />
      </MemoryRouter>,
      { wrapper: queryWrapper() },
    );

    await waitFor(() => expect(document.querySelector('nav.nav a[href="#/work-items?filter=needs-you"]')).toBeTruthy());
    const entries = Array.from(document.querySelectorAll('nav.nav a')).map((a) => (a.textContent ?? '').trim());
    expect(entries.filter((name) => ['Work items', 'Approvals', 'Runs'].includes(name))).toEqual(['Work items', 'Approvals', 'Runs']);
  });
});

describe('App — what a viewer may see', () => {
  beforeEach(() => {
    session = VIEWER_SESSION;
  });

  const rail = () => document.querySelector('.nav') as HTMLElement;

  it('shows Reviews but not the Configure section', async () => {
    renderAt('/');

    // Wait on the section going away rather than on its absence: `admin` starts true while /api/me
    // is in flight, so asserting immediately would pass against the pre-answer render and never
    // exercise the gate at all.
    await waitFor(() => expect(within(rail()).queryByText('Configure')).not.toBeInTheDocument());
    expect(within(rail()).getByText('Reviews')).toBeInTheDocument();
    for (const label of ['General', 'Context', 'Profiles', 'Accounts', 'Repositories', 'AI providers', 'Prompts', 'Dead-letter']) {
      expect(within(rail()).queryByText(label)).not.toBeInTheDocument();
    }
  });

  /** Spending money is admin, and so is the mode switch — its GET is refused too, so it cannot render a state. */
  it('offers neither Register PR nor the review-mode toggle', async () => {
    renderAt('/');

    // Wait for the RAIL, not for the absence. The shell renders a placeholder until the session
    // arrives, so asserting straight away would pass against a screen with nothing on it at all.
    await waitFor(() => expect(rail()).toBeInTheDocument());
    expect(screen.queryByRole('button', { name: /register pr/i })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /observe|active/i })).not.toBeInTheDocument();
  });

  /**
   * The nav is a courtesy; the routes are the reachable surface. A bookmark, a pasted link or the
   * back button arrives at a settings path without ever passing the rail. Said plainly rather than
   * redirected: a silent bounce to another screen is indistinguishable from a broken link.
   */
  it.each(['/settings/general', '/settings/accounts', '/settings/ai-providers', '/settings/dlq', '/settings/profiles'])(
    'tells a viewer at %s that the page is not theirs',
    async (path) => {
      renderAt(path);

      expect(await screen.findByText('Not available to your role')).toBeInTheDocument();
      // The screen itself must not have mounted — a guard that renders the page and then covers it
      // has already fired its requests. Both names: Accounts adds an account, AI providers adds a provider.
      expect(screen.queryByRole('button', { name: /add (account|provider)/i })).not.toBeInTheDocument();
    },
  );

  /** The same paths still render for an admin — so the guard is a boundary and not a blanket. */
  it('still renders a configuration screen for an admin', async () => {
    session = ADMIN_SESSION;
    renderAt('/settings/ai-providers');

    expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent('AI providers');
    await waitFor(() => expect(within(rail()).getByText('Configure')).toBeInTheDocument());
    expect(screen.queryByText('Not available to your role')).not.toBeInTheDocument();
  });
});

/**
 * The regression this exists for: with `/api/me` unanswered, the shell used to render as though the
 * operator were an admin and withdraw it all a fraction of a second later — so a viewer saw, and
 * could click, every administrative control. Nothing privileged may appear before the role is known,
 * for anybody.
 */
describe('App — before the session is known', () => {
  beforeEach(() => {
    // /api/me never settles, holding the shell in its unknown state for the whole test. Every other
    // endpoint answers normally, so anything privileged that renders here did so on an assumption.
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string) =>
        /\/api\/me$/.test(url) ? new Promise(() => {}) : Promise.resolve(jsonResponse(payloadFor(url))),
      ),
    );
  });

  it('renders no dashboard at all, privileged or otherwise', async () => {
    renderAt('/');

    // Not "the admin controls are hidden" but "there is no shell yet". The previous behaviour
    // rendered the whole dashboard here and corrected itself once the answer arrived, which is what
    // made an unauthenticated visit flash the interface before jumping to the identity provider.
    expect(await screen.findByText('Loading…')).toBeInTheDocument();
    expect(document.querySelector('.nav')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /register pr/i })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /observe|active/i })).not.toBeInTheDocument();
    expect(screen.queryByRole('heading', { level: 1 })).not.toBeInTheDocument();
  });

  /**
   * The reported glitch: an unauthenticated visit showed the dashboard for a fraction of a second and
   * then jumped to the identity provider. `/api/me` had already said a login was needed — nothing acted
   * on it, so the redirect waited for a REST call to be refused or a socket to close, whichever lost.
   */
  it('shows no dashboard and heads for a login when nobody is signed in', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { assign, protocol: 'http:', host: 'localhost' });
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string) =>
        Promise.resolve(
          jsonResponse(/\/api\/me$/.test(url) ? { authEnabled: true, authenticated: false, user: '', roles: [] } : payloadFor(url)),
        ),
      ),
    );

    renderAt('/');

    // Chained: nobody is signed in, so all three prefixes need a session, and asking for them in one
    // redirect sequence is what keeps the dashboard from booting and discarding a render per prefix.
    await waitFor(() => expect(assign).toHaveBeenCalledWith('/api/auth/login?chain=1'));
    expect(screen.getByText('Signing in…')).toBeInTheDocument();
    expect(document.querySelector('.nav')).not.toBeInTheDocument();
    expect(screen.queryByRole('heading', { level: 1 })).not.toBeInTheDocument();
  });

  /** A guarded route waits rather than guessing in either direction — no page, and no accusation. */
  it('neither renders nor refuses a configuration screen until the role is known', async () => {
    renderAt('/settings/ai-providers');

    await waitFor(() => expect(screen.getByText('Loading…')).toBeInTheDocument());
    expect(screen.queryByText('Not available to your role')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /add provider/i })).not.toBeInTheDocument();
  });
});

/**
 * The other half of the same report: after the services restarted, the operator was returned to
 * Reviews rather than to the screen they had been on. Every login ends at `/` because the server's
 * login endpoint takes no redirect target from the caller — a client-supplied one is an open redirect
 * — so the route is carried in the browser and spent here, on arrival.
 */
describe('App — returning to the screen the login left', () => {
  it('sends the operator back to the route the login took them away from', async () => {
    sessionStorage.setItem(RETURN_ROUTE_KEY, '#/settings/accounts');

    renderAtWithProbe('/');

    await waitFor(() => expect(screen.getByTestId('url')).toHaveTextContent('/settings/accounts'));
    expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent('Accounts');
    // Spent, not kept: a route left in place would bounce every later visit to Reviews off the rail.
    expect(sessionStorage.getItem(RETURN_ROUTE_KEY)).toBeNull();
  });
});
