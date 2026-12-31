// The topbar heading for each screen, kept beside the routes in App.tsx rather than inside it.

/**
 * The topbar heading, longest matching prefix first.
 *
 * <p>This replaced a nested ternary whose final branch was `'Reviews'`, so a path it did not know
 * fell into a branch naming a REAL screen: the header said <b>Reviews</b> while Memory or
 * another screen was shown. That is the ADR-025 `refused` shape once more — an
 * unhandled case defaulting into the reassuring answer rather than an honest one.
 *
 * <p>Order is significant: `/runs/` must precede `/runs`.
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
  ['/reviews', 'Reviews'],
  ['/changelog', 'Changelog'],
  // The old Usage and Analytics addresses redirect to the dashboard; their first render says where they go.
  ['/usage', 'Dashboard'],
  ['/analytics', 'Dashboard'],
  ['/settings/accounts', 'Accounts'],
  ['/settings/memory', 'Memory'],
  ['/settings/general', 'General'],
  ['/settings/ai-providers', 'AI providers'],
  // The two screens that became AI providers; their first render says where they go.
  ['/settings/llm', 'AI providers'],
  ['/settings/harness-credentials', 'AI providers'],
  ['/settings/image-registries', 'Image registries'],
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
