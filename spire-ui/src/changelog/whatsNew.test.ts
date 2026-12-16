import { describe, expect, it } from 'vitest';
import { compareVersions, decideWhatsNew, groupEntries, releasesAfter, type ChangelogRelease } from './whatsNew';

const release = (version: string, entries: ChangelogRelease['entries'] = [{ type: 'fixed', headline: `TEST ${version}`, refs: [] }]): ChangelogRelease => ({
  version,
  date: '1970-01-01',
  entries,
});

// Newest first, as the release step writes them.
const RELEASES = [release('0.2.18'), release('0.2.17', []), release('0.2.16'), release('0.2.10'), release('0.2.9')];

describe('compareVersions', () => {
  it('0.2.10 is greater than 0.2.9', () => {
    expect(compareVersions('0.2.10', '0.2.9')).toBeGreaterThan(0);
    expect(compareVersions('0.2.9', '0.2.10')).toBeLessThan(0);
    expect(compareVersions('1.0.0', '1.0.0')).toBe(0);
  });

  it('an rc version does not parse', () => {
    expect(compareVersions('0.2.18-rc1', '0.2.17')).toBeNull();
    expect(compareVersions('0.2.18', '')).toBeNull();
  });
});

describe('releasesAfter', () => {
  it('window excludes the seen version and includes the newest', () => {
    expect(releasesAfter(RELEASES, '0.2.10', '0.2.18').map((r) => r.version)).toEqual(['0.2.18', '0.2.16']);
  });

  it('window skips releases with no entries', () => {
    expect(releasesAfter(RELEASES, '0.2.16', '0.2.18').map((r) => r.version)).toEqual(['0.2.18']);
    expect(releasesAfter(RELEASES, '0.2.16', '0.2.17')).toEqual([]);
  });
});

describe('groupEntries', () => {
  it('groups in Added, Changed, Security, Fixed order', () => {
    const groups = groupEntries([release('1.0.0', [
      { type: 'fixed', headline: 'TEST fixed', refs: [] },
      { type: 'security', headline: 'TEST security', refs: [] },
      { type: 'changed', headline: 'TEST changed', refs: [] },
      { type: 'added', headline: 'TEST added', refs: [] },
    ])]);
    expect(groups.map((g) => g.label)).toEqual(['Added', 'Changed', 'Security', 'Fixed']);
  });

  it('deprecated and removed fold into Changed', () => {
    const groups = groupEntries([release('1.0.0', [
      { type: 'deprecated', headline: 'TEST deprecated', refs: [] },
      { type: 'removed', headline: 'TEST removed', refs: [] },
    ])]);
    expect(groups).toEqual([{ label: 'Changed', headlines: ['TEST deprecated', 'TEST removed'] }]);
  });

  it('identical headlines appear once, newest release first', () => {
    const groups = groupEntries([
      release('1.0.1', [{ type: 'fixed', headline: 'TEST newer', refs: [] }, { type: 'fixed', headline: 'TEST same', refs: [] }]),
      release('1.0.0', [{ type: 'fixed', headline: 'TEST same', refs: [] }]),
    ]);
    expect(groups).toEqual([{ label: 'Fixed', headlines: ['TEST newer', 'TEST same'] }]);
  });
});

describe('decideWhatsNew', () => {
  const input = { signedIn: true, path: '/', seen: '0.2.10', releases: RELEASES };

  it('not signed in shows nothing', () => {
    expect(decideWhatsNew({ ...input, signedIn: false })).toEqual({ kind: 'none' });
  });

  it('on /changelog shows nothing', () => {
    expect(decideWhatsNew({ ...input, path: '/changelog' })).toEqual({ kind: 'none' });
  });

  it('an empty marker marks the newest and shows nothing', () => {
    expect(decideWhatsNew({ ...input, seen: '' })).toEqual({ kind: 'mark', version: '0.2.18' });
  });

  it('seen equals newest shows nothing', () => {
    expect(decideWhatsNew({ ...input, seen: '0.2.18' })).toEqual({ kind: 'none' });
  });

  it('a seen version newer than the bundle shows nothing', () => {
    expect(decideWhatsNew({ ...input, seen: '0.3.0' })).toEqual({ kind: 'none' });
  });

  it('an unparseable seen version shows nothing', () => {
    expect(decideWhatsNew({ ...input, seen: 'garbage' })).toEqual({ kind: 'none' });
  });

  it('newer releases with no entries are marked without a dialog', () => {
    expect(decideWhatsNew({ ...input, releases: [release('0.2.18', []), release('0.2.17')], seen: '0.2.17' }))
      .toEqual({ kind: 'mark', version: '0.2.18' });
  });

  it('newer releases with entries open the dialog', () => {
    const decision = decideWhatsNew(input);
    expect(decision.kind).toBe('show');
    if (decision.kind !== 'show') return;
    expect(decision.version).toBe('0.2.18');
    expect(decision.from).toBe('0.2.10');
    expect(decision.releases.map((r) => r.version)).toEqual(['0.2.18', '0.2.16']);
  });

  it('no releases recorded shows nothing', () => {
    expect(decideWhatsNew({ ...input, releases: [] })).toEqual({ kind: 'none' });
  });
});
