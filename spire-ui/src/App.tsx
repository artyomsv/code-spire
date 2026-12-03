import WorkPolicies from './components/work-items/WorkPolicies';
import { useEffect, useState, type ReactElement } from 'react';
import { Navigate, Route, Routes, useLocation, useNavigate } from 'react-router';
import { BarChart3, Bot, Brain, ClipboardCheck, FileText, Gauge, GitPullRequest, KeyRound, ListTodo, SlidersHorizontal, UserRound, UsersRound } from 'lucide-react';
import Tooltip from './components/Tooltip';
import AttentionBell from './components/AttentionBell';
import SessionMenu from './components/SessionMenu';
import ReviewsList from './components/ReviewsList';
import ReviewDetail from './components/ReviewDetail';
import RegisterPrDialog from './components/RegisterPrDialog';
import ReviewModeToggle from './components/ReviewModeToggle';
import SettingsGeneral from './components/SettingsGeneral';
import SettingsProviders from './components/SettingsProviders';
import SettingsLlmProviders from './components/SettingsLlmProviders';
import SettingsHarnessCredentials from './components/SettingsHarnessCredentials';
import SettingsContextProviders from './components/SettingsContextProviders';
import SettingsWebhookRepos from './components/SettingsWebhookRepos';
import RepositoryRegistryPage from './components/repositories/RepositoryRegistryPage';
import SettingsDlq from './components/SettingsDlq';
import PromptsSettings from './components/PromptsSettings';
import PromptDetail from './components/PromptDetail';
import RequireRole from './components/RequireRole';
import RedirectKeepingQuery from './components/RedirectKeepingQuery';
import Runs from './components/Runs';
import RunDetail from './components/RunDetail';
import WorkItems from './components/work-items/WorkItems';
import WorkItemDetail from './components/work-items/WorkItemDetail';
import UsageAndLimits from './components/UsageAndLimits';
import { AnalyticsOverview, AnalyticsRepo, MyAnalytics } from './components/Analytics';
import { SettingsOperators } from './components/SettingsOperators';
import { SettingsMemory } from './components/SettingsMemory';
import { useReviewChanges } from './useReviewChanges';
import { useMe } from './hooks/useMe';
import { canAdminister, ensureServiceSessions, goToFullLogin, needsLogin, takeReturnRoute } from './auth';

function toggleTheme() {
  const root = document.documentElement;
  const cur =
    root.getAttribute('data-theme') ||
    (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light');
  root.setAttribute('data-theme', cur === 'dark' ? 'light' : 'dark');
}

/**
 * The topbar heading, longest matching prefix first.
 *
 * <p>This replaced a nested ternary whose final branch was `'Reviews'`, so a path it did not know
 * fell into a branch naming a REAL screen: the header said <b>Reviews</b> while Analytics, My
 * activity, Memory or Operators was on screen. That is the ADR-025 `refused` shape once more — an
 * unhandled case defaulting into the reassuring answer rather than an honest one.
 *
 * <p>Order is significant: `/analytics/me` must precede `/analytics`.
 */
const TITLES: ReadonlyArray<readonly [string, string]> = [
  ['/work-items/', 'Work item detail'],
  ['/work-items', 'Work items'],
  // The old address redirects to the needs-you view of Work items; its first render says where it goes.
  ['/approvals', 'Work items'],
  ['/settings/profiles', 'Profiles'],
  ['/runs/', 'Run detail'],
  ['/runs', 'Runs'],
  ['/r/', 'Review detail'],
  ['/analytics/me', 'My activity'],
  ['/analytics', 'Analytics'],
  ['/usage', 'Usage and limits'],
  ['/settings/accounts', 'Accounts'],
  ['/settings/memory', 'Memory'],
  ['/settings/general', 'General'],
  ['/settings/llm', 'LLM'],
  ['/settings/harness-credentials', 'Harness credentials'],
  ['/settings/context', 'Context'],
  ['/settings/repositories', 'Repositories'],
  ['/settings/webhooks', 'Webhooks'],
  ['/settings/prompts', 'Prompts'],
  ['/settings/dlq', 'Dead-letter'],
];

/** A path nobody claimed gets a neutral word, never the name of a screen it is not showing. */
function titleFor(pathname: string): string {
  if (pathname === '/') return 'Reviews';
  return TITLES.find(([prefix]) => pathname.startsWith(prefix))?.[1] ?? 'Dashboard';
}

export default function App() {
  // One reviews feed for the whole app: the list, the review page and its run link all re-read on its notices.
  useReviewChanges();
  const location = useLocation();
  const navigate = useNavigate();
  const onGeneral = location.pathname.startsWith('/settings/general');
  const onAccounts = location.pathname.startsWith('/settings/accounts');
  const onLlm = location.pathname.startsWith('/settings/llm');
  const onHarnessCredentials = location.pathname.startsWith('/settings/harness-credentials');
  const onContext = location.pathname.startsWith('/settings/context');
  const onRepositories = location.pathname.startsWith('/settings/repositories');
  const onDlq = location.pathname.startsWith('/settings/dlq');
  const onPrompts = location.pathname.startsWith('/settings/prompts');
  const onMemory = location.pathname.startsWith('/settings/memory');
  // '/analytics/me' is its own screen, so the overview flag must exclude it -- otherwise both nav
  // entries highlight at once and neither tells the operator where they are.
  const onMyActivity = location.pathname === '/analytics/me';
  const onAnalytics = location.pathname.startsWith('/analytics') && !onMyActivity;
  const onRuns = location.pathname.startsWith('/runs');
  // Approvals is the "needs you" view of the work items list, not a page of its own, so the rail
  // lights exactly one of the two entries for the same path.
  const onApprovals = location.pathname.startsWith('/approvals')
    || location.pathname === '/work-items' && new URLSearchParams(location.search).get('filter') === 'needs-you';
  const onWorkItems = location.pathname.startsWith('/work-items') && !onApprovals;
  // Reviews owns the list and every review detail page -- a POSITIVE test. It used to be styled as
  // "not settings", which was right while the rail had two sections and silently wrong the moment
  // Analytics arrived: both entries lit up at once.
  const onReviews = location.pathname === '/' || location.pathname.startsWith('/r/');
  const title = titleFor(location.pathname);
  const { me, loading: sessionLoading } = useMe();
  /**
   * Go to a login as soon as `/api/me` says one is needed — the answer the app already has.
   *
   * Previously nothing acted on it: the redirect happened when a REST call was refused or a socket
   * closed, whichever lost first. So an unauthenticated visit rendered the whole dashboard and then
   * jumped to the identity provider a fraction of a second later, which reads as the application
   * having second thoughts. The session state was known before any of that; it simply was not used.
   */
  useEffect(() => {
    if (needsLogin(me)) goToFullLogin('/api/me reports no session');
  }, [me]);

  /**
   * Put the operator back on the screen the login took them away from.
   *
   * Every login ends at `/`, and that is the server's decision rather than an oversight: its login
   * endpoint accepts no redirect target from the caller, because a client-supplied one is an open
   * redirect pointed at whoever asks for it. The cost was silent — a session lapsing on Accounts
   * dropped the operator on Reviews with nothing to say they had been moved.
   *
   * So the route is carried on this side instead. `startLogin` writes it before the window leaves and
   * this reads it back once; the value never crosses the wire, and `takeReturnRoute` returns nothing
   * that is not a `#/…` route of this app. Only from `/`, because that is where a login lands — a
   * deliberate visit to any other screen is not a return and must not be redirected.
   */
  useEffect(() => {
    if (!me || (me.authEnabled && !me.authenticated)) return;
    if (location.pathname !== '/') return;
    const route = takeReturnRoute();
    if (route) navigate(route.replace(/^#/, ''), { replace: true });
  }, [me, location.pathname, navigate]);

  /**
   * Obtain the gateway's and the worker's sessions as soon as we know we have our own.
   *
   * Each service is a separate OIDC client with a cookie scoped to its own prefix (ADR-022), so
   * signing in to the dashboard mints `/api` and nothing else. Every call to `/gw` or `/wk` then
   * answered with a redirect that `fetch` cannot follow — the Repositories screen reported "failed
   * to fetch", a review's Context card failed alone on an otherwise working page, and the attention
   * socket declared the gateway down. Done here, once, rather than on first use: the attention panel
   * opens its gateway socket on every page, so first use is immediately.
   */
  useEffect(() => {
    if (!me?.authEnabled || !me.authenticated) return;
    void ensureServiceSessions();
  }, [me]);
  /**
   * False until the session is known, not true. Every admin control below is gated on this, so the
   * shell opens with nothing privileged offered and adds it once the role is in hand — never the
   * reverse. Showing the admin surface to a viewer for the ~200ms before `/api/me` answers, then
   * withdrawing it, looks like the application malfunctioning.
   */
  const admin = canAdminister(me);
  const [registerOpen, setRegisterOpen] = useState(false);

  /**
   * A configuration screen behind its role. Hiding the nav is not enough on its own — a bookmark, a
   * pasted link or the back button reaches a route without ever passing the rail — and every one of
   * these screens loads by calling an endpoint a viewer is refused, so unguarded they would render as
   * a page of failed requests. {@link RequireRole} owns the three-state logic; this is only shorthand
   * for the eight routes that share the same requirement.
   */
  const configure = (screen: ReactElement) => <RequireRole role="spire-admin">{screen}</RequireRole>;

  /**
   * Nothing of the dashboard until we know whose it is.
   *
   * Every hook above has already run, so this is a render decision only — the early return is what
   * stops protected content existing on screen before the session is established. Two states share
   * it: the answer has not arrived, and the answer was "log in first" (the effect above is already
   * navigating). Rendering the shell in either case is what produced the flash.
   */
  if (sessionLoading || needsLogin(me)) {
    return (
      <div className="app">
        <main className="main">
          <section className="content">
            <div style={{ color: 'var(--text-3)', fontSize: 13 }}>
              {needsLogin(me) ? 'Signing in…' : 'Loading…'}
            </div>
          </section>
        </main>
      </div>
    );
  }

  return (
    <div className="app">
      <aside className="rail">
        <div className="brand">
          <svg width="22" height="24" viewBox="0 0 22 24" fill="none" aria-hidden="true">
            <path d="M11 1 L15 15 L11 13 L7 15 Z" fill="var(--iris)" />
            <path d="M11 13 L15 15 L11 23 L7 15 Z" fill="var(--iris)" opacity="0.45" />
          </svg>
          <span className="word">
            code<b>·</b>spire
          </span>
        </div>
        <nav className="nav">
          <div className="label">Operate</div>
          {/* Highlighted by a POSITIVE test, not by "not settings". The negation was right while
              the rail had two sections and silently wrong the moment Analytics was added: both
              entries lit up at once, so the nav no longer told an operator where they were. */}
          <a className={onReviews ? 'active' : ''} href="#/">
            <svg className="ic" viewBox="0 0 16 16" fill="none">
              <rect x="1.5" y="2.5" width="13" height="3" rx="1" stroke="currentColor" strokeWidth="1.4" />
              <rect x="1.5" y="7" width="13" height="3" rx="1" stroke="currentColor" strokeWidth="1.4" />
              <rect x="1.5" y="11.5" width="13" height="2.5" rx="1" stroke="currentColor" strokeWidth="1.4" />
            </svg>
            Reviews
          </a>
          {/* Analytics is viewer-readable: it reports on the reviews a viewer can already see,
              and the per-author lens refuses anyone but its owner server-side. */}
          <a className={onAnalytics ? 'active' : ''} href="#/analytics">
            <BarChart3 className="ic" size={16} />
            Analytics
          </a>
          <a className={location.pathname.startsWith('/usage') ? 'active' : ''} href="#/usage">
            <Gauge className="ic" size={16} />
            Usage
          </a>
          <a className={onWorkItems ? 'active' : ''} href="#/work-items">
            <ListTodo className="ic" size={16} />
            Work items
          </a>
          {/* Item, then decision, then execution: an approval belongs to the work item above it,
              and the run below it carries out what was approved. Every entry carries an icon — an
              entry without one reads as unfinished, which is how Approvals shipped. */}
          <a className={onApprovals ? 'active' : ''} href="#/work-items?filter=needs-you">
            <ClipboardCheck className="ic" size={16} />
            Approvals
          </a>
          {/* Viewer-readable for the same reason: GET /api/runs is viewer-and-admin, matching the
              run detail endpoint beside it. Dispatching is the privilege that matters and stays
              admin-only on the POST. */}
          <a className={onRuns ? 'active' : ''} href="#/runs">
            <Bot className="ic" size={16} />
            Runs
          </a>
          <a className={onMyActivity ? 'active' : ''} href="#/analytics/me">
            <UserRound className="ic" size={16} />
            My activity
          </a>
          {/* Configuration is admin-only in full, reads included — the registries describe every
              repository, inference endpoint and context source this deployment reaches. A viewer
              gets Reviews and nothing else here. Hidden rather than shown-and-refused: the API
              answers 403 regardless of what is rendered, so a nav entry that can only lead to a
              refusal is noise. */}
          {admin && (
          <>
          <div className="label">Configure</div>
          <a className={onMemory ? 'active' : ''} href="#/settings/memory">
            <Brain className="ic" size={16} />
            Memory
          </a>
          <a className={onAccounts ? 'active' : ''} href="#/settings/accounts">
            <UsersRound className="ic" size={16} />
            Accounts
          </a>
          <a className={onGeneral ? 'active' : ''} href="#/settings/general">
            <svg className="ic" viewBox="0 0 16 16" fill="none">
              <path d="M2 4h9M2 8h12M2 12h6" stroke="currentColor" strokeWidth="1.4" strokeLinecap="round" />
              <circle cx="13" cy="4" r="1.6" stroke="currentColor" strokeWidth="1.4" />
              <circle cx="9" cy="12" r="1.6" stroke="currentColor" strokeWidth="1.4" />
            </svg>
            General
          </a>
          {/* Work sources left the rail: where tickets come from, and who may start work, are part of a
              repository's Factory tab now. Profiles stay here because every repository shares them. */}
          <a className={location.pathname.startsWith('/settings/profiles') ? 'active' : ''} href="#/settings/profiles">
            <SlidersHorizontal className="ic" size={16} aria-hidden="true" />Profiles</a>
          <a className={onContext ? 'active' : ''} href="#/settings/context">
            <svg className="ic" viewBox="0 0 16 16" fill="none">
              <ellipse cx="8" cy="3.6" rx="5" ry="2.1" stroke="currentColor" strokeWidth="1.4" />
              <path d="M3 3.6v8.8c0 1.16 2.24 2.1 5 2.1s5-.94 5-2.1V3.6" stroke="currentColor" strokeWidth="1.4" />
              <path d="M3 8c0 1.16 2.24 2.1 5 2.1s5-.94 5-2.1" stroke="currentColor" strokeWidth="1.4" />
            </svg>
            Context
          </a>
          <a className={onRepositories ? 'active' : ''} href="#/settings/repositories">
            <svg className="ic" viewBox="0 0 16 16" fill="none">
              <circle cx="4" cy="3.5" r="1.9" stroke="currentColor" strokeWidth="1.4" />
              <circle cx="4" cy="12.5" r="1.9" stroke="currentColor" strokeWidth="1.4" />
              <circle cx="12" cy="3.5" r="1.9" stroke="currentColor" strokeWidth="1.4" />
              <path d="M4 5.4v5.2" stroke="currentColor" strokeWidth="1.4" strokeLinecap="round" />
              <path d="M12 5.4c0 3.4-3.5 3.6-6 5.1" stroke="currentColor" strokeWidth="1.4" strokeLinecap="round" />
            </svg>
            Repositories
          </a>
          <a className={onLlm ? 'active' : ''} href="#/settings/llm">
            <svg
              className="ic"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              strokeWidth="2.1"
              strokeLinecap="round"
              strokeLinejoin="round"
            >
              <path d="M12 8V4H8" />
              <rect width="16" height="12" x="4" y="8" rx="2" />
              <path d="M2 14h2" />
              <path d="M20 14h2" />
              <path d="M15 13v2" />
              <path d="M9 13v2" />
            </svg>
            LLM
          </a>
          <a className={onHarnessCredentials ? 'active' : ''} href="#/settings/harness-credentials">
            <KeyRound className="ic" size={16} />
            Harness keys
          </a>
          <a className={onPrompts ? 'active' : ''} href="#/settings/prompts">
            <FileText className="ic" />
            Prompts
          </a>
          {/* A dead-letter row carries the raw payload of the message that failed — a wire record
              quoting source or carrying a brokered credential. It was admin-only before the rest of
              this section was, and for a second reason: not merely configuration, but disclosure. */}
          <a className={onDlq ? 'active' : ''} href="#/settings/dlq">
            <svg
              className="ic"
              viewBox="0 0 16 16"
              fill="none"
              stroke="currentColor"
              strokeWidth="1.4"
              strokeLinecap="round"
              strokeLinejoin="round"
            >
              <rect x="2" y="2" width="12" height="12" rx="2.5" />
              <path d="M8 5.4v3.4" />
              <circle cx="8" cy="11" r="0.8" fill="currentColor" stroke="none" />
            </svg>
            Dead-letter
          </a>
          </>
          )}
        </nav>
        <div className="spacer"></div>
        {/* Reads as well as writes: the mode endpoint is admin-only, so for a viewer this control
            could only render an error where a state belongs. */}
        {admin && <ReviewModeToggle />}
        <div className="foot">
          spire-orchestrator
          <br />
          <span className="mono">:34080</span> · connected
        </div>
      </aside>

      <main className="main">
        <header className="topbar">
          <h1 id="topTitle">{title}</h1>
          <span className="live" id="liveBadge">
            <span className="dot"></span>LIVE
          </span>
          <div className="grow"></div>
          {/* Registering a pull request starts a review, which spends money — admin only. Hidden
              rather than disabled: a control that is always refused is noise, and the API is still
              the authority (it answers 403 regardless of what is rendered). */}
          {admin && (
            <Tooltip label="Register PR">
              <button className="iconbtn pr" aria-label="Register PR" onClick={() => setRegisterOpen(true)}>
                <GitPullRequest size={17} />
              </button>
            </Tooltip>
          )}
          <AttentionBell />
          {/* Replaced a bare sign-out icon that rendered only when `authEnabled && authenticated`.
              It answered neither question an operator actually has: with authentication off it
              showed nothing at all, so there was no way to tell what mode the dashboard was in, and
              with it on it never named the account -- the identity lived in a tooltip. */}
          <SessionMenu me={me} />
          <Tooltip label="Toggle theme">
            <button className="iconbtn" id="themeBtn" aria-label="Toggle theme" onClick={toggleTheme}>
              <svg width="16" height="16" viewBox="0 0 16 16" fill="none">
                <path
                  d="M13 9.5A5.5 5.5 0 0 1 6.5 3a5.5 5.5 0 1 0 6.5 6.5Z"
                  stroke="currentColor"
                  strokeWidth="1.3"
                  fill="none"
                />
              </svg>
            </button>
          </Tooltip>
        </header>

        <Routes>
          <Route
            path="/"
            element={<ReviewsList />}
          />
          <Route path="/r/:workspace/:slug/:pr" element={<ReviewDetail />} />
          <Route path="/runs" element={<Runs />} />
          <Route path="/runs/*" element={<RunDetail />} />
          <Route path="/approvals" element={<Navigate to="/work-items?filter=needs-you" replace />} />
          <Route path="/settings/profiles" element={configure(<WorkPolicies />)} />
          <Route path="/settings/work-policy" element={<RedirectKeepingQuery to="/settings/profiles" />} />
          <Route path="/work-items" element={<WorkItems />} />
          <Route path="/work-items/:id" element={<WorkItemDetail />} />
          <Route path="/usage" element={<UsageAndLimits />} />
          <Route path="/analytics" element={<AnalyticsOverview />} />
          {/* Before the :workspace/:slug route, or "me" would be read as a workspace. */}
          <Route path="/analytics/me" element={<MyAnalytics subject={me?.subject} />} />
          <Route path="/analytics/:workspace/:slug" element={<AnalyticsRepo />} />
          <Route path="/settings/accounts" element={configure(<SettingsProviders />)} />
          <Route path="/settings/accounts/people" element={configure(<SettingsOperators />)} />
          <Route path="/settings/memory" element={configure(<SettingsMemory />)} />
          <Route path="/settings/general" element={configure(<SettingsGeneral />)} />
          <Route path="/settings/repositories" element={configure(<RepositoryRegistryPage />)} />
          <Route path="/settings/repositories/registry" element={<RedirectKeepingQuery to="/settings/repositories" />} />
          {/* The three screens moved on 2026-09-07. Old addresses live in bookmarks and in attention
              rows emitted by a service not yet upgraded; the query rides along because ?edit=<id> is
              what opens the named record. */}
          <Route path="/settings/providers" element={<RedirectKeepingQuery to="/settings/accounts" />} />
          <Route path="/settings/operators" element={<RedirectKeepingQuery to="/settings/accounts/people" />} />
          <Route path="/settings/webhooks" element={configure(<SettingsWebhookRepos />)} />
          <Route path="/settings/llm" element={configure(<SettingsLlmProviders />)} />
          <Route path="/settings/harness-credentials" element={configure(<SettingsHarnessCredentials />)} />
          <Route path="/settings/work-sources" element={<RedirectKeepingQuery to="/settings/repositories" />} />
          <Route path="/settings/context" element={configure(<SettingsContextProviders />)} />
          <Route path="/settings/prompts" element={configure(<PromptsSettings />)} />
          <Route path="/settings/prompts/:kind" element={configure(<PromptDetail />)} />
          <Route path="/settings/dlq" element={configure(<SettingsDlq />)} />
        </Routes>
      </main>

      {registerOpen && (
        <RegisterPrDialog
          onClose={() => setRegisterOpen(false)}
          onRegistered={() => {
            // Registering from anywhere but the Reviews list — jump there so the
            // new review is visible in the live list once the dialog closes.
            if (!onReviews) navigate('/');
          }}
        />
      )}
    </div>
  );
}
