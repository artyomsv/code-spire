/**
 * The dashboard's model of the recorded releases (`releases.json`, written by the release step of
 * `tools/changelog/changelog.mjs`) and the rule that decides when "What's new" opens.
 *
 * Design: docs/superpowers/specs/2026-12-16-changelog-fragments-and-whats-new-design.md.
 */

export type ChangelogEntryType = 'added' | 'changed' | 'deprecated' | 'removed' | 'fixed' | 'security';

export interface ChangelogEntry {
  type: ChangelogEntryType;
  headline: string;
  refs: string[];
}

export interface ChangelogRelease {
  version: string;
  date: string;
  entries: ChangelogEntry[];
}

export interface ChangelogFile {
  releases: ChangelogRelease[];
}

export type EntryGroupLabel = 'Added' | 'Changed' | 'Security' | 'Fixed';

export interface EntryGroup {
  label: EntryGroupLabel;
  headlines: string[];
}

export type WhatsNewDecision =
  | { kind: 'none' }
  | { kind: 'mark'; version: string }
  | { kind: 'show'; version: string; from: string; releases: ChangelogRelease[] };

export interface WhatsNewInput {
  signedIn: boolean;
  path: string;
  seen: string;
  releases: ChangelogRelease[];
}

const VERSION = /^(\d+)\.(\d+)\.(\d+)$/;

const GROUP_OF: Record<ChangelogEntryType, EntryGroupLabel> = {
  added: 'Added',
  changed: 'Changed',
  deprecated: 'Changed',
  removed: 'Changed',
  security: 'Security',
  fixed: 'Fixed',
};

const GROUP_ORDER: EntryGroupLabel[] = ['Added', 'Changed', 'Security', 'Fixed'];

/** Negative, zero or positive, comparing `X.Y.Z` versions part by part as numbers; null when either is not one. */
export function compareVersions(a: string, b: string): number | null {
  const x = VERSION.exec(a);
  const y = VERSION.exec(b);
  if (!x || !y) return null;
  for (let i = 1; i <= 3; i++) {
    const diff = Number(x[i]) - Number(y[i]);
    if (diff !== 0) return diff;
  }
  return 0;
}

/** The releases with `seen < version <= newest` that have entries, in the order given (newest first). */
export function releasesAfter(releases: ChangelogRelease[], seen: string, newest: string): ChangelogRelease[] {
  return releases.filter((r) => {
    const afterSeen = compareVersions(r.version, seen);
    const upToNewest = compareVersions(r.version, newest);
    return afterSeen !== null && afterSeen > 0 && upToNewest !== null && upToNewest <= 0 && r.entries.length > 0;
  });
}

/** Headlines in the order Added, Changed (with deprecated and removed), Security, Fixed; each headline once. */
export function groupEntries(releases: ChangelogRelease[]): EntryGroup[] {
  const byLabel = new Map<EntryGroupLabel, string[]>(GROUP_ORDER.map((label) => [label, []]));
  for (const release of releases) {
    for (const entry of release.entries) {
      const headlines = byLabel.get(GROUP_OF[entry.type]);
      if (headlines && !headlines.includes(entry.headline)) headlines.push(entry.headline);
    }
  }
  return GROUP_ORDER.map((label) => ({ label, headlines: byLabel.get(label) ?? [] })).filter((g) => g.headlines.length > 0);
}

/**
 * Whether to open "What's new". An empty marker is a fresh operator (or the first load after this
 * feature shipped): mark the newest release and show nothing, so nobody is handed the whole history.
 */
export function decideWhatsNew({ signedIn, path, seen, releases }: WhatsNewInput): WhatsNewDecision {
  const newest = releases[0]?.version;
  if (!signedIn || path === '/changelog' || !newest) return { kind: 'none' };
  if (seen === '') return { kind: 'mark', version: newest };
  const order = compareVersions(newest, seen);
  if (order === null || order <= 0) return { kind: 'none' };
  const unseen = releasesAfter(releases, seen, newest);
  if (unseen.length === 0) return { kind: 'mark', version: newest };
  return { kind: 'show', version: newest, from: seen, releases: unseen };
}

/** The bundled releases, newest first, loaded as their own chunk so the first paint does not carry them. */
export async function loadReleases(): Promise<ChangelogRelease[]> {
  const file = (await import('./releases.json')).default as ChangelogFile;
  return file.releases;
}
