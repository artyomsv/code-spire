import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { ChangelogError, checkRelease, compareVersions, release, sectionOf } from '../changelog.mjs';

const HEADER = '# Changelog\n\nTEST header.\n\n<!-- changelog:releases -->\n';

function repo(fragments, { changelog = HEADER, releases = { releases: [] } } = {}) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'changelog-release-'));
  fs.mkdirSync(path.join(root, 'changelog.d'));
  fs.writeFileSync(path.join(root, 'changelog.d', 'README.md'), '# Rules\n');
  for (const [name, text] of Object.entries(fragments)) fs.writeFileSync(path.join(root, 'changelog.d', name), text);
  fs.writeFileSync(path.join(root, 'CHANGELOG.md'), changelog);
  fs.mkdirSync(path.join(root, 'spire-ui', 'src', 'changelog'), { recursive: true });
  fs.writeFileSync(path.join(root, 'spire-ui', 'src', 'changelog', 'releases.json'), JSON.stringify(releases));
  return root;
}

const read = (root, file) => fs.readFileSync(path.join(root, file), 'utf8');
const json = (root) => JSON.parse(read(root, 'spire-ui/src/changelog/releases.json'));
const fragment = (headline, body = '- TEST body.') => `---\nheadline: ${headline}\n---\n${body}\n`;

function problemsOf(fn) {
  try {
    fn();
  } catch (e) {
    if (e instanceof ChangelogError) return e.problems.join('\n');
    throw e;
  }
  assert.fail('expected a ChangelogError');
}

test('writes both files and deletes the fragments', () => {
  const root = repo({ 'fixed-a.md': fragment('TEST fixed'), 'none-b.md': 'TEST' });
  release(root, '1.0.0', '1970-01-01');
  assert.match(read(root, 'CHANGELOG.md'), /## \[1\.0\.0\] - 1970-01-01\n\n### Fixed\n\n- \*\*TEST fixed\*\*\n {2}- TEST body\./);
  assert.deepEqual(json(root).releases[0].entries, [{ type: 'fixed', headline: 'TEST fixed', refs: [] }]);
  assert.deepEqual(fs.readdirSync(path.join(root, 'changelog.d')), ['README.md']);
});

test('orders sections Added, Changed, Deprecated, Removed, Fixed, Security, Internal', () => {
  const root = repo({
    'internal-a.md': '- TEST internal.\n',
    'security-b.md': fragment('TEST security'),
    'fixed-c.md': fragment('TEST fixed'),
    'removed-d.md': fragment('TEST removed'),
    'deprecated-e.md': fragment('TEST deprecated'),
    'changed-f.md': fragment('TEST changed'),
    'added-g.md': fragment('TEST added'),
  });
  release(root, '1.0.0', '1970-01-01');
  const headings = read(root, 'CHANGELOG.md').split('\n').filter((l) => l.startsWith('### '));
  assert.deepEqual(headings, ['### Added', '### Changed', '### Deprecated', '### Removed', '### Fixed', '### Security', '### Internal']);
  assert.deepEqual(json(root).releases[0].entries.map((e) => e.type), ['added', 'changed', 'deprecated', 'removed', 'fixed', 'security']);
});

test('a release of only none fragments reads No user-facing changes', () => {
  const root = repo({ 'none-a.md': 'TEST' });
  release(root, '1.0.0', '1970-01-01');
  assert.match(read(root, 'CHANGELOG.md'), /## \[1\.0\.0\] - 1970-01-01\n\n_No user-facing changes\._/);
  assert.deepEqual(json(root).releases[0].entries, []);
});

test('releases.json omits internal and none', () => {
  const root = repo({ 'internal-a.md': '- TEST internal.\n', 'none-b.md': 'TEST', 'added-c.md': fragment('TEST added') });
  release(root, '1.0.0', '1970-01-01');
  assert.deepEqual(json(root).releases[0].entries.map((e) => e.type), ['added']);
  assert.match(read(root, 'CHANGELOG.md'), /### Internal\n\n- TEST internal\./);
});

test('refs are kept in both files', () => {
  const root = repo({ 'fixed-a.md': '---\nheadline: TEST fixed\nrefs: artyomsv/code-spire#1\n---\n' });
  release(root, '1.0.0', '1970-01-01');
  assert.match(read(root, 'CHANGELOG.md'), /- \*\*TEST fixed\*\* \(artyomsv\/code-spire#1\)/);
  assert.deepEqual(json(root).releases[0].entries[0].refs, ['artyomsv/code-spire#1']);
});

test('newest release first after two releases', () => {
  const root = repo({ 'added-a.md': fragment('TEST first') });
  release(root, '1.0.9', '1970-01-01');
  fs.writeFileSync(path.join(root, 'changelog.d', 'added-b.md'), fragment('TEST second'));
  release(root, '1.0.10', '1970-01-02');
  assert.deepEqual(json(root).releases.map((r) => r.version), ['1.0.10', '1.0.9']);
  const headings = read(root, 'CHANGELOG.md').split('\n').filter((l) => l.startsWith('## ['));
  assert.deepEqual(headings, ['## [1.0.10] - 1970-01-02', '## [1.0.9] - 1970-01-01']);
  assert.equal(read(root, 'CHANGELOG.md').startsWith(HEADER), true);
});

test('compares versions as numbers', () => {
  assert.ok(compareVersions('0.2.10', '0.2.9') > 0);
  assert.ok(compareVersions('1.0.0', '0.99.99') > 0);
  assert.equal(compareVersions('0.2.18', '0.2.18'), 0);
});

test('refuses 0.2.9 after 0.2.10', () => {
  const root = repo({}, { releases: { releases: [{ version: '0.2.10', date: '1970-01-01', entries: [] }] } });
  assert.match(problemsOf(() => release(root, '0.2.9', '1970-01-02')), /not greater than the newest recorded release, 0\.2\.10/);
});

test('refuses an already recorded version', () => {
  const root = repo({}, { releases: { releases: [{ version: '1.0.0', date: '1970-01-01', entries: [] }] } });
  assert.match(problemsOf(() => release(root, '1.0.0', '1970-01-02')), /already recorded/);
});

test('refuses 0.2.18-rc1 with a message naming X.Y.Z', () => {
  assert.match(problemsOf(() => release(repo({}), '0.2.18-rc1', '1970-01-01')), /not X\.Y\.Z/);
  assert.match(problemsOf(() => checkRelease(repo({}), '0.2.18-rc1')), /not X\.Y\.Z/);
});

test('writes nothing when a fragment is invalid', () => {
  const root = repo({ 'fixed-a.md': '- no headline\n', 'added-b.md': fragment('TEST added') });
  const before = read(root, 'CHANGELOG.md');
  assert.match(problemsOf(() => release(root, '1.0.0', '1970-01-01')), /fixed-a\.md/);
  assert.equal(read(root, 'CHANGELOG.md'), before);
  assert.deepEqual(json(root).releases, []);
  assert.equal(fs.existsSync(path.join(root, 'changelog.d', 'added-b.md')), true);
});

test('check-release passes on a released commit', () => {
  const root = repo({ 'added-a.md': fragment('TEST added') });
  release(root, '1.0.0', '1970-01-01');
  assert.deepEqual(checkRelease(root, '1.0.0'), []);
});

test('check-release passes with a fragment merged after the cut, and names it', () => {
  const root = repo({ 'added-a.md': fragment('TEST added') });
  release(root, '1.0.0', '1970-01-01');
  // A pull request merged while the release pull request was open: its fragment is in the merge commit.
  fs.writeFileSync(path.join(root, 'changelog.d', 'fixed-late.md'), fragment('TEST late'));
  assert.deepEqual(checkRelease(root, '1.0.0'), ['fixed-late.md']);
});

test('check-release still refuses an invalid pending fragment', () => {
  const root = repo({ 'added-a.md': fragment('TEST added') });
  release(root, '1.0.0', '1970-01-01');
  fs.writeFileSync(path.join(root, 'changelog.d', 'fixed-late.md'), '- no headline\n');
  assert.match(problemsOf(() => checkRelease(root, '1.0.0')), /fixed-late\.md/);
});

test('check-release fails for a version that is not the newest', () => {
  const root = repo({ 'added-a.md': fragment('TEST added') });
  release(root, '1.0.0', '1970-01-01');
  assert.match(problemsOf(() => checkRelease(root, '1.0.1')), /newest release in .* is 1\.0\.0, not 1\.0\.1/);
});

test('check-release fails when the two files disagree', () => {
  const root = repo({ 'added-a.md': fragment('TEST added') });
  release(root, '1.0.0', '1970-01-01');
  fs.writeFileSync(path.join(root, 'spire-ui', 'src', 'changelog', 'releases.json'), JSON.stringify({ releases: [] }));
  assert.match(problemsOf(() => checkRelease(root, '1.0.0')), /list different versions/);
});

test('section prints only that version', () => {
  const root = repo({ 'added-a.md': fragment('TEST first') });
  release(root, '1.0.0', '1970-01-01');
  fs.writeFileSync(path.join(root, 'changelog.d', 'fixed-b.md'), fragment('TEST second'));
  release(root, '1.1.0', '1970-01-02');
  const section = sectionOf(root, '1.0.0');
  assert.match(section, /TEST first/);
  assert.doesNotMatch(section, /TEST second|## \[/);
});
