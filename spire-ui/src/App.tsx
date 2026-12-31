import WorkPolicies from './components/work-items/WorkPolicies';
import { useEffect, useState, type ReactElement } from 'react';
import { Navigate, Route, Routes, useLocation, useNavigate } from 'react-router';
import { Bot, GitPullRequest, LayoutDashboard, ListTodo } from 'lucide-react';
import Tooltip from './components/Tooltip';
import AttentionBell from './components/AttentionBell';
import SessionMenu from './components/SessionMenu';
import ReviewsList from './components/ReviewsList';
import ReviewDetail from './components/ReviewDetail';
import RegisterPrDialog from './components/RegisterPrDialog';
import ReviewModeToggle from './components/ReviewModeToggle';
import SettingsNav from './components/SettingsNav';
import SettingsGeneral from './components/SettingsGeneral';
import SettingsProviders from './components/SettingsProviders';
import AiProviders from './components/ai-providers/AiProviders';
import ImageRegistries from './components/image-registries/ImageRegistries';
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
import HomeRoute from './components/dashboard/HomeRoute';
import ChangelogNotice, { ChangelogRoute } from './changelog/ChangelogNotice';
import ThemeToggle from './components/ThemeToggle';
import { SettingsMemory } from './components/SettingsMemory';
import { useReviewChanges } from './useReviewChanges';
import { useMe } from './hooks/useMe';
import { titleFor } from './routeTitles';
import { RailFoot } from './components/RailFoot';
import { canAdminister, ensureServiceSessions, goToFullLogin, needsLogin, takeReturnRoute } from './auth';

export default function App() {
  // One reviews feed for the whole app: the list, the review page and its run link all re-read on its notices.
  useReviewChanges();
  const location = useLocation();
  const navigate = useNavigate();
  const onRuns = location.pathname.startsWith('/runs');
  const onWorkItems = location.pathname.startsWith('/work-items');
  // Reviews owns the list and every review detail page -- a POSITIVE test. It used to be styled as
  // "not settings", which was right while the rail had two sections and silently wrong the moment
  // a third entry arrived: both lit up at once.
  const onReviews = location.pathname.startsWith('/reviews') || location.pathname.startsWith('/r/');
  const onDashboard = location.pathname === '/';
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
          <span className="word">spired</span>
        </div>
        <nav className="nav">
          <div className="label">Operate</div>
          {/* Highlighted by a POSITIVE test, not by "not settings". The negation was right while
              the rail had two sections and silently wrong the moment a third entry was added: both
              entries lit up at once, so the nav no longer told an operator where they were. */}
          <a className={onDashboard ? 'active' : ''} href="#/">
            <LayoutDashboard className="ic" size={16} />
            Dashboard
          </a>
          <a className={onReviews ? 'active' : ''} href="#/reviews">
            <svg className="ic" viewBox="0 0 16 16" fill="none">
              <rect x="1.5" y="2.5" width="13" height="3" rx="1" stroke="currentColor" strokeWidth="1.4" />
              <rect x="1.5" y="7" width="13" height="3" rx="1" stroke="currentColor" strokeWidth="1.4" />
              <rect x="1.5" y="11.5" width="13" height="2.5" rx="1" stroke="currentColor" strokeWidth="1.4" />
            </svg>
            Reviews
          </a>
          <a className={onWorkItems ? 'active' : ''} href="#/work-items">
            <ListTodo className="ic" size={16} />
            Work items
          </a>
          {/* Viewer-readable for the same reason: GET /api/runs is viewer-and-admin, matching the
              run detail endpoint beside it. Dispatching is the privilege that matters and stays
              admin-only on the POST. */}
          <a className={onRuns ? 'active' : ''} href="#/runs">
            <Bot className="ic" size={16} />
            Runs
          </a>
          {/* Configuration is admin-only in full, reads included — the registries describe every
              repository, inference endpoint and context source this deployment reaches. A viewer
              gets Reviews and nothing else here. Hidden rather than shown-and-refused: the API
              answers 403 regardless of what is rendered, so a nav entry that can only lead to a
              refusal is noise. */}
          {admin && <SettingsNav />}
        </nav>
        <div className="spacer"></div>
        {/* Reads as well as writes: the mode endpoint is admin-only, so for a viewer this control
            could only render an error where a state belongs. */}
        {admin && <ReviewModeToggle />}
        <RailFoot me={me} />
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
          <ChangelogNotice me={me} />
          <AttentionBell />
          {/* Replaced a bare sign-out icon that rendered only when `authEnabled && authenticated`.
              It answered neither question an operator actually has: with authentication off it
              showed nothing at all, so there was no way to tell what mode the dashboard was in, and
              with it on it never named the account -- the identity lived in a tooltip. */}
          <SessionMenu me={me} />
          <ThemeToggle />
        </header>

        <Routes>
          <Route path="/" element={<HomeRoute />} />
          <Route path="/reviews" element={<ReviewsList />} />
          <Route path="/r/:workspace/:slug/:pr" element={<ReviewDetail />} />
          <Route path="/runs" element={<Runs />} />
          <Route path="/runs/*" element={<RunDetail />} />
          {/* Not a page: old bookmarks lead to the items that need a person. */}
          <Route path="/approvals" element={<Navigate to="/work-items?filter=needs-you" replace />} />
          <Route path="/settings/profiles" element={configure(<WorkPolicies />)} />
          <Route path="/settings/work-policy" element={<RedirectKeepingQuery to="/settings/profiles" />} />
          <Route path="/work-items" element={<WorkItems />} />
          <Route path="/work-items/:id" element={<WorkItemDetail />} />
          <Route path="/changelog" element={<ChangelogRoute me={me} />} />
          <Route path="/usage" element={<Navigate to="/" replace />} />
          {/* Analytics and My activity were removed on 2026-12-14; old bookmarks land on the dashboard. */}
          <Route path="/analytics/*" element={<Navigate to="/" replace />} />
          <Route path="/settings/accounts" element={configure(<SettingsProviders />)} />
          <Route path="/settings/memory" element={configure(<SettingsMemory />)} />
          <Route path="/settings/general" element={configure(<SettingsGeneral />)} />
          <Route path="/settings/repositories" element={configure(<RepositoryRegistryPage />)} />
          <Route path="/settings/repositories/registry" element={<RedirectKeepingQuery to="/settings/repositories" />} />
          {/* The three screens moved on 2026-09-07. Old addresses live in bookmarks and in attention
              rows emitted by a service not yet upgraded; the query rides along because ?edit=<id> is
              what opens the named record. */}
          <Route path="/settings/providers" element={<RedirectKeepingQuery to="/settings/accounts" />} />
          <Route path="/settings/accounts/people" element={<RedirectKeepingQuery to="/settings/accounts" />} />
          <Route path="/settings/operators" element={<RedirectKeepingQuery to="/settings/accounts" />} />
          <Route path="/settings/webhooks" element={configure(<SettingsWebhookRepos />)} />
          <Route path="/settings/ai-providers" element={configure(<AiProviders />)} />
          <Route path="/settings/image-registries" element={configure(<ImageRegistries />)} />
          <Route path="/settings/llm" element={<RedirectKeepingQuery to="/settings/ai-providers" />} />
          <Route path="/settings/harness-credentials" element={<RedirectKeepingQuery to="/settings/ai-providers?tab=harnesses" />} />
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
            if (!onReviews) navigate('/reviews');
          }}
        />
      )}
    </div>
  );
}
