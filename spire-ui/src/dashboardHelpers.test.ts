import { describe, expect, it } from 'vitest';
import { roundBuckets } from './components/dashboard/DashboardReviewCards';
import { level } from './components/dashboard/ReviewCalendar';
import { bucketStarts } from './components/dashboard/TokenArea';
import { dashboardKeys, parseScope, repositoryNamer, sameScope, scopeParam } from './dashboardApi';
import { changeWord, compactTokens, largest, tokenColor } from './dashboardFormat';
import { isResetPassed, otherNumbers, resetsIn, seatWindows } from './seatWindows';

describe('the repository in the address', () => {
  it('keeps a slash inside a GitLab workspace or slug on its own side of the boundary', () => {
    for (const scope of [
      { repositoryId: null, providerType: 'gitlab', workspace: 'TEST-group', slug: 'TEST-sub/TEST-app' },
      { repositoryId: null, providerType: 'gitlab', workspace: 'TEST-group/TEST-sub', slug: 'TEST-app' },
    ]) {
      expect(parseScope(scopeParam(scope))).toEqual(scope);
    }
    expect(scopeParam({ repositoryId: null, providerType: 'gitlab', workspace: 'TEST-group', slug: 'TEST-sub/TEST-app' }))
      .toBe('gitlab:TEST-group/TEST-sub%2FTEST-app');
  });

  it('carries the forge of an unregistered repository, so two forges of one name are two scopes', () => {
    const x = { repositoryId: null, providerType: 'gitlab', workspace: 'TEST-g', slug: 'TEST-a',
      forgeOrigin: 'https://TEST-x.invalid' };
    expect(scopeParam(x)).toBe('gitlab:TEST-g/TEST-a@https%3A%2F%2FTEST-x.invalid');
    expect(parseScope(scopeParam(x))).toEqual(x);
    expect(sameScope(x, { ...x, forgeOrigin: 'https://TEST-y.invalid' })).toBe(false);
    expect(parseScope('gitlab:TEST-g/TEST-a@')).toBeNull();
  });

  it('names a registered repository by its id, and compares by id', () => {
    const id = '00000000-0000-4000-8000-000000000001';
    const scope = parseScope(`id:${id}`);
    expect(scope).toEqual({ repositoryId: id, providerType: '', workspace: '', slug: '' });
    expect(scopeParam(scope!)).toBe(`id:${id}`);
    const named = { repositoryId: id, providerType: 'gitlab', workspace: 'TEST-g', slug: 'TEST-a' };
    expect(sameScope(scope, named)).toBe(true);
    expect(sameScope({ ...named, repositoryId: '00000000-0000-4000-8000-000000000002' }, named)).toBe(false);
  });

  it('adds the forge host to a name only when another listed repository has the same coordinates', () => {
    const one = { repositoryId: 'TEST-1', forgeOrigin: 'https://TEST-a.invalid', providerType: 'gitlab',
      workspace: 'TEST-g', slug: 'TEST-app' };
    const two = { ...one, repositoryId: 'TEST-2', forgeOrigin: 'https://TEST-b.invalid' };
    expect(repositoryNamer([one])(one)).toBe('TEST-app');
    expect(repositoryNamer([one, two])(one)).toBe('TEST-app · test-a.invalid'); // a host is case-insensitive; URL lowers it
    const plain = { ...one, repositoryId: 'TEST-3', forgeOrigin: 'http://TEST-a.invalid' };
    expect(repositoryNamer([one, plain])(plain)).toBe('TEST-app · http://TEST-a.invalid');
    // A GitHub and a GitLab north/app read the same on screen, so they are told apart too.
    const github = { ...one, repositoryId: 'TEST-4', providerType: 'github', forgeOrigin: 'https://api.github.com' };
    expect(repositoryNamer([one, github])(github)).toBe('TEST-app · api.github.com');
  });

  it.each([null, '', 'TEST-WS/TEST-REPO', ':TEST-WS/TEST-REPO', 'github:TEST-REPO', 'github:/TEST-REPO', 'github:TEST-WS/',
    'gitlab:TEST-a/TEST-b/TEST-c', 'github:TEST-WS/%E0%A4%A', 'github:%20/TEST-app', 'github:TEST-WS/%20',
    'id:TEST-not-a-uuid'])(
    'reads %s as the whole deployment', value => {
      expect(parseScope(value)).toBeNull();
    });

  it('keys every period and scope under one prefix', () => {
    const one = dashboardKeys.read('7d', parseScope('github:TEST-WS/TEST-REPO'));
    expect(one.slice(0, 1)).toEqual([...dashboardKeys.all]);
    expect(dashboardKeys.read('7d', null)).not.toEqual(one);
    expect(sameScope(null, null)).toBe(true);
    expect(sameScope(parseScope('github:TEST-WS/a'), parseScope('gitlab:TEST-WS/a'))).toBe(false);
  });
});

describe('number words', () => {
  it.each([[1, '1'], [1_000, '1.00k'], [12_345, '12.3k'], [1_000_000, '1.00M'], [1_000_000_000, '1.00B']])(
    'writes %d as %s', (n, word) => {
      expect(compactTokens(n)).toBe(word);
    });

  it('compares with the previous period in words', () => {
    expect(changeWord(0, 0)).toBeNull();
    expect(changeWord(1, 0)).toBe('new this period');
    expect(changeWord(2, 2)).toBe('same as previous');
    expect(changeWord(3, 2)).toBe('+50 % vs previous');
    expect(changeWord(1, 2)).toBe('−50 % vs previous');
  });

  it('gives an unknown token type the muted colour, never a series one', () => {
    expect(tokenColor('INPUT')).toBe('var(--series-1)');
    expect(tokenColor('TEST-TYPE')).toBe('var(--muted)');
  });
});

describe('chart shapes', () => {
  it('finds the largest of a list too long to spread into Math.max', () => {
    const many = Array.from({ length: 300_000 }, (_, i) => i);
    expect(largest(many, 1)).toBe(299_999);
    expect(largest([], 1)).toBe(1);
  });

  it('draws one bucket per UTC day, idle days included', () => {
    // [from, to): a period ending at midnight has no bucket starting at that midnight.
    expect(bucketStarts('1970-01-01T12:00:00Z', '1970-01-03T00:00:00Z', 'DAY')).toEqual([0, 86_400_000]);
    expect(bucketStarts('1970-01-01T12:00:00Z', '1970-01-03T00:00:01Z', 'DAY'))
      .toEqual([0, 86_400_000, 2 * 86_400_000]);
  });

  it('counts pull requests by rounds, five and more together', () => {
    expect(roundBuckets([1, 1, 2, 5, 9])).toEqual([2, 1, 0, 0, 2]);
  });

  it('shades an idle day as level 0 and the busiest day as the top level', () => {
    expect(level(0, 4)).toBe(0);
    expect(level(1, 4)).toBe(1);
    expect(level(4, 4)).toBe(4);
  });
});

describe('seat windows', () => {
  const report = (numbers: Record<string, number>) => ({ observedAt: '1970-01-01T00:00:00Z', numbers });

  it('names a window by its length when the vendor gave one', () => {
    const [w] = seatWindows(report({ 'x-codex-primary-used-percent': 1, 'x-codex-primary-window-minutes': 300 }));
    expect(w.label).toBe('5 h window');
    expect(seatWindows(report({ 'x-codex-secondary-used-percent': 1, 'x-codex-secondary-window-minutes': 10_080 }))[0].label)
      .toBe('Weekly window');
  });

  it('shows no window without its percentage, and lists the rest raw', () => {
    const r = report({ 'x-codex-primary-reset-at': 1, 'x-codex-TEST-other': 1 });
    expect(seatWindows(r)).toEqual([]);
    expect(otherNumbers(r)).toEqual(['x-codex-primary-reset-at: 1', 'x-codex-TEST-other: 1']);
  });

  it('shows no window of 0 minutes with nothing used: the seat has none', () => {
    const r = report({ 'x-codex-secondary-used-percent': 0, 'x-codex-secondary-window-minutes': 0,
      'x-codex-secondary-reset-after-seconds': 0 });
    expect(seatWindows(r)).toEqual([]);
    expect(otherNumbers(r)).toHaveLength(3);
  });

  it('shows a used-up window even when its length came as 0', () => {
    const [w] = seatWindows(report({ 'x-codex-secondary-used-percent': 100, 'x-codex-secondary-window-minutes': 0 }));
    expect(w.usedPercent).toBe(100);
    expect(w.label).toBe('Secondary window');
  });

  it('knows when a window has started again since the report', () => {
    const [reported] = seatWindows(report({ 'x-codex-primary-used-percent': 1, 'x-codex-primary-reset-after-seconds': 60 }));
    expect(isResetPassed(reported, new Date(59_999))).toBe(false);
    expect(isResetPassed(reported, new Date(60_000))).toBe(true);
    const [silent] = seatWindows(report({ 'x-codex-primary-used-percent': 1 }));
    expect(isResetPassed(silent, new Date(60_000))).toBe(false);
  });

  it('says when a reset comes', () => {
    const now = new Date(0);
    expect(resetsIn(new Date(0), now)).toBe('now');
    expect(resetsIn(new Date(5 * 60_000), now)).toBe('in 5 m');
    expect(resetsIn(new Date(65 * 60_000), now)).toBe('in 1 h 05 m');
    expect(resetsIn(new Date(3 * 24 * 3_600_000), now)).toBe('in 3 d');
  });
});
