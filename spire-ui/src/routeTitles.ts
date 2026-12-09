// The topbar heading for each screen, kept beside the routes in App.tsx rather than inside it.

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
  ['/reviews', 'Reviews'],
  // The old Usage address redirects to the dashboard; its first render says where it goes.
  ['/usage', 'Dashboard'],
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
export function titleFor(pathname: string): string {
  if (pathname === '/') return 'Dashboard';
  return TITLES.find(([prefix]) => pathname.startsWith(prefix))?.[1] ?? 'Not found';
}
