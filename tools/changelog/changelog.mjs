#!/usr/bin/env node
// Changelog fragments. The rules for authors: changelog.d/README.md.
// The design: docs/superpowers/specs/2026-12-16-changelog-fragments-and-whats-new-design.md.
//
// One file per change:  changelog.d/<type>-<slug>.md
//
// The grammar lives HERE and only here. The pull request gate, the release step and release.yml all
// call this file, so a gate can never disagree with the release it guards.
//
// Commands (run from the repository root):
//   validate                         every file in changelog.d/ is a well-formed fragment
//   gate --base <sha> --head <sha>   a pull request that changes shipped code adds a fragment
//   new <type> <slug> --headline "…" [--refs owner/repo#N,…]
//                                    write a fragment
//
// No dependencies. Exit 0 on success, 1 when the input is refused, 2 on a usage error.

import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

export const FRAGMENT_DIR = 'changelog.d';
export const USER_TYPES = ['added', 'changed', 'deprecated', 'removed', 'fixed', 'security'];
export const TYPES = [...USER_TYPES, 'internal', 'none'];
export const HEADLINE_MAX_BYTES = 100;

// Paths whose change needs no fragment: they ship nothing an operator runs. One list, here.
export const UNCOUNTED = [
  /^docs\//,
  /^techdebt\//,
  /^tools\//,
  /^\.github\//,
  /^\.claude\//,
  /^changelog\.d\//,
  /\.md$/,
  /^spire-ui\/src\/changelog\/releases\.json$/,
  /(^|\/)src\/test\//,
  /^spire-ui\/src\/.*\.test\.[^/]+$/,
  /^spire-e2e\//,
  /^spire-review-eval\//,
  /^spire-arch\//,
];

const SLUG = /^[A-Za-z0-9][A-Za-z0-9._-]*$/;
const REF = /^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+#[0-9]+$/;
const HEADING = /^ {0,3}#{1,6}(\s|$)/;
// C0 controls and DEL; a tab is a control character in a one-line headline too.
const CONTROL = /[\u0000-\u001f\u007f]/;

export class ChangelogError extends Error {
  constructor(problems) {
    super(problems.join('\n'));
    this.problems = problems;
  }
}

/** The type and slug of a fragment file name, or null when the name is not a fragment's. */
export function fragmentName(fileName) {
  if (!fileName.endsWith('.md')) return null;
  const stem = fileName.slice(0, -3);
  for (const type of TYPES) {
    if (stem.startsWith(type + '-')) {
      const slug = stem.slice(type.length + 1);
      return SLUG.test(slug) ? { type, slug } : null;
    }
  }
  return null;
}

/**
 * Parses one fragment. Throws a ChangelogError whose every problem names the file.
 *
 * @returns {{type: string, slug: string, headline: string|null, refs: string[], body: string}}
 */
export function parseFragment(fileName, text) {
  const problems = [];
  const fail = (message) => problems.push(`${FRAGMENT_DIR}/${fileName}: ${message}`);
  const name = fragmentName(fileName);
  if (!name) {
    fail(`not a fragment name: use <type>-<slug>.md with a type of ${TYPES.join(', ')}`);
    throw new ChangelogError(problems);
  }
  const { type, slug } = name;
  const normalised = text.replace(/\r\n/g, '\n');
  if (normalised.trim() === '') {
    fail('the file is empty');
    throw new ChangelogError(problems);
  }
  if (type === 'none') {
    return { type, slug, headline: null, refs: [], body: '' };
  }

  const lines = normalised.split('\n');
  const fields = {};
  let bodyLines = lines;
  if (lines[0] === '---') {
    const end = lines.indexOf('---', 1);
    if (end < 0) {
      fail('the front matter has no closing --- line');
      throw new ChangelogError(problems);
    }
    for (const line of lines.slice(1, end)) {
      if (line.trim() === '') continue;
      const colon = line.indexOf(':');
      if (colon < 1) {
        fail(`front matter line is not "key: value": ${line}`);
        continue;
      }
      const key = line.slice(0, colon).trim();
      const value = line.slice(colon + 1).trim();
      if (key !== 'headline' && key !== 'refs') fail(`unknown key "${key}": only headline and refs are allowed`);
      else if (key in fields) fail(`the key "${key}" appears twice`);
      else fields[key] = value;
    }
    bodyLines = lines.slice(end + 1);
  }

  if (type === 'internal' && lines[0] === '---') {
    fail('an internal fragment has no front matter: write only the body');
  }

  let headline = null;
  if (USER_TYPES.includes(type)) {
    headline = fields.headline ?? '';
    if (headline === '') fail(`a ${type} fragment needs a headline: in its front matter`);
    else if (CONTROL.test(headline)) fail('the headline holds a control character');
    else if (Buffer.byteLength(headline, 'utf8') > HEADLINE_MAX_BYTES) {
      fail(`the headline is ${Buffer.byteLength(headline, 'utf8')} bytes; at most ${HEADLINE_MAX_BYTES}`);
    }
  }

  const refs = [];
  if (fields.refs !== undefined) {
    for (const ref of fields.refs.split(',').map((r) => r.trim()).filter((r) => r !== '')) {
      if (/^#[0-9]+$/.test(ref)) fail(`the ref "${ref}" is a bare number: write owner/repo${ref}`);
      else if (!REF.test(ref)) fail(`the ref "${ref}" is not owner/repo#N`);
      else refs.push(ref);
    }
  }

  for (const line of bodyLines) {
    if (HEADING.test(line)) fail(`the body holds a heading: ${line.trim()}`);
  }
  const body = bodyLines.join('\n').trim();
  if (type === 'internal' && body === '') fail('an internal fragment needs a body');

  if (problems.length) throw new ChangelogError(problems);
  return { type, slug, headline, refs, body };
}

/** Every fragment in `<root>/changelog.d`, sorted by file name. Throws a ChangelogError listing every problem. */
export function readFragments(root) {
  const dir = path.join(root, FRAGMENT_DIR);
  if (!fs.existsSync(dir)) return [];
  const problems = [];
  const fragments = [];
  for (const fileName of fs.readdirSync(dir).sort()) {
    if (fileName === 'README.md') continue;
    const full = path.join(dir, fileName);
    const stat = fs.lstatSync(full);
    if (stat.isSymbolicLink()) {
      problems.push(`${FRAGMENT_DIR}/${fileName}: a symlink is not a fragment`);
      continue;
    }
    if (!stat.isFile()) {
      problems.push(`${FRAGMENT_DIR}/${fileName}: only fragment files belong here`);
      continue;
    }
    try {
      fragments.push({ ...parseFragment(fileName, fs.readFileSync(full, 'utf8')), file: fileName });
    } catch (e) {
      if (!(e instanceof ChangelogError)) throw e;
      problems.push(...e.problems);
    }
  }
  if (problems.length) throw new ChangelogError(problems);
  return fragments;
}

/** Whether a change to this repository-relative path needs a fragment. */
export function isCounted(filePath) {
  const p = filePath.replace(/\\/g, '/');
  return !UNCOUNTED.some((pattern) => pattern.test(p));
}

function isFragmentPath(filePath) {
  const p = filePath.replace(/\\/g, '/');
  if (!p.startsWith(FRAGMENT_DIR + '/')) return false;
  const rest = p.slice(FRAGMENT_DIR.length + 1);
  return !rest.includes('/') && fragmentName(rest) !== null;
}

/**
 * The pull request gate. A pull request whose diff holds a counted file must ADD a fragment; a
 * fragment that was only modified, or deleted, does not count.
 *
 * @param {{status: string, path: string}[]} changes `git diff --name-status --no-renames` lines
 * @returns {{ok: boolean, reason: string}}
 */
export function gate(changes) {
  const counted = changes.filter((c) => isCounted(c.path));
  if (counted.length === 0) return { ok: true, reason: 'no changed file needs a fragment' };
  const added = changes.filter((c) => c.status === 'A' && isFragmentPath(c.path));
  if (added.length > 0) return { ok: true, reason: `adds ${added.map((c) => c.path).join(', ')}` };
  const shown = counted.slice(0, 10).map((c) => `  ${c.path}`).join('\n');
  const more = counted.length > 10 ? `\n  and ${counted.length - 10} more` : '';
  return {
    ok: false,
    reason: `these changes need a changelog fragment, and none was added:\n${shown}${more}\n`
      + 'Add one under changelog.d/ (see changelog.d/README.md); for a change no operator would notice, '
      + 'add changelog.d/none-<slug>.md.',
  };
}

/** Writes a fragment and returns its path. Validates it before it touches the disk. */
export function newFragment(root, type, slug, headline, refs) {
  const fileName = `${type}-${slug}.md`;
  if (type !== 'none' && !headline) throw new ChangelogError([`${FRAGMENT_DIR}/${fileName}: --headline is required`]);
  let text;
  if (type === 'none') text = 'No user-facing change.\n';
  else if (type === 'internal') text = `- ${headline ?? ''}\n`;
  else text = `---\nheadline: ${headline ?? ''}\n${refs ? `refs: ${refs}\n` : ''}---\n`;
  parseFragment(fileName, text);
  const full = path.join(root, FRAGMENT_DIR, fileName);
  if (fs.existsSync(full)) throw new ChangelogError([`${FRAGMENT_DIR}/${fileName}: already exists`]);
  fs.mkdirSync(path.dirname(full), { recursive: true });
  fs.writeFileSync(full, text);
  return full;
}

// --- Release ------------------------------------------------------------------------------------

export const CHANGELOG_FILE = 'CHANGELOG.md';
export const RELEASES_FILE = 'spire-ui/src/changelog/releases.json';
export const RELEASES_MARKER = '<!-- changelog:releases -->';
const SECTION_TITLES = {
  added: 'Added',
  changed: 'Changed',
  deprecated: 'Deprecated',
  removed: 'Removed',
  fixed: 'Fixed',
  security: 'Security',
  internal: 'Internal',
};
const VERSION = /^([0-9]+)\.([0-9]+)\.([0-9]+)$/;
const DATE = /^[0-9]{4}-[0-9]{2}-[0-9]{2}$/;

/** The three numbers of an `X.Y.Z` version, or null. */
export function parseVersion(version) {
  const m = VERSION.exec(version ?? '');
  return m ? m.slice(1, 4).map(Number) : null;
}

/** Negative, zero or positive, comparing two parsed versions part by part as numbers. */
export function compareVersions(a, b) {
  const x = parseVersion(a);
  const y = parseVersion(b);
  if (!x || !y) throw new ChangelogError([`cannot compare "${a}" and "${b}": a version is X.Y.Z`]);
  for (let i = 0; i < 3; i++) if (x[i] !== y[i]) return x[i] - y[i];
  return 0;
}

function readReleases(root) {
  const full = path.join(root, RELEASES_FILE);
  if (!fs.existsSync(full)) return [];
  return JSON.parse(fs.readFileSync(full, 'utf8')).releases;
}

function readChangelog(root) {
  const full = path.join(root, CHANGELOG_FILE);
  const text = fs.existsSync(full) ? fs.readFileSync(full, 'utf8').replace(/\r\n/g, '\n') : '';
  if (!text.includes(RELEASES_MARKER)) {
    throw new ChangelogError([`${CHANGELOG_FILE} has no ${RELEASES_MARKER} line`]);
  }
  return text;
}

function renderSection(version, date, fragments) {
  const lines = [`## [${version}] - ${date}`, ''];
  let any = false;
  for (const type of Object.keys(SECTION_TITLES)) {
    const ofType = fragments.filter((f) => f.type === type);
    if (ofType.length === 0) continue;
    any = true;
    lines.push(`### ${SECTION_TITLES[type]}`, '');
    for (const f of ofType) {
      const refs = f.refs.length ? ` (${f.refs.join(', ')})` : '';
      if (f.headline) lines.push(`- **${f.headline}**${refs}`);
      if (f.body) lines.push(...f.body.split('\n').map((l) => (f.headline ? `  ${l}` : l)));
      else if (!f.headline) lines.push('- (no text)');
    }
    lines.push('');
  }
  if (!any) lines.push('_No user-facing changes._', '');
  return lines.join('\n');
}

/**
 * Writes the release of `version` into CHANGELOG.md and releases.json and deletes the fragments.
 * Validates everything before it writes anything.
 */
export function release(root, version, date) {
  if (!parseVersion(version)) throw new ChangelogError([`the version "${version}" is not X.Y.Z (digits only)`]);
  if (!DATE.test(date)) throw new ChangelogError([`the date "${date}" is not YYYY-MM-DD`]);
  const fragments = readFragments(root);
  const releases = readReleases(root);
  const changelog = readChangelog(root);
  if (releases.some((r) => r.version === version) || changelog.includes(`## [${version}]`)) {
    throw new ChangelogError([`${version} is already recorded`]);
  }
  const newest = releases[0]?.version;
  if (newest && compareVersions(version, newest) <= 0) {
    throw new ChangelogError([`${version} is not greater than the newest recorded release, ${newest}`]);
  }

  const entries = fragments
    .filter((f) => USER_TYPES.includes(f.type))
    .sort((a, b) => USER_TYPES.indexOf(a.type) - USER_TYPES.indexOf(b.type))
    .map((f) => ({ type: f.type, headline: f.headline, refs: f.refs }));
  const nextReleases = [{ version, date, entries }, ...releases];
  const at = changelog.indexOf(RELEASES_MARKER) + RELEASES_MARKER.length;
  const nextChangelog = `${changelog.slice(0, at)}\n\n${renderSection(version, date, fragments)}${changelog.slice(at).replace(/^\n+/, '\n')}`;

  fs.mkdirSync(path.dirname(path.join(root, RELEASES_FILE)), { recursive: true });
  fs.writeFileSync(path.join(root, RELEASES_FILE), `${JSON.stringify({ releases: nextReleases }, null, 2)}\n`);
  fs.writeFileSync(path.join(root, CHANGELOG_FILE), nextChangelog.replace(/\n+$/, '\n'));
  for (const f of fragments) fs.unlinkSync(path.join(root, FRAGMENT_DIR, f.file));
}

/** The `## [version]` section of CHANGELOG.md, without its heading line. */
export function sectionOf(root, version) {
  const lines = readChangelog(root).split('\n');
  const start = lines.findIndex((l) => l.startsWith(`## [${version}] `));
  if (start < 0) throw new ChangelogError([`${CHANGELOG_FILE} has no section for ${version}`]);
  let end = lines.findIndex((l, i) => i > start && l.startsWith('## ['));
  if (end < 0) end = lines.length;
  return `${lines.slice(start + 1, end).join('\n').trim()}\n`;
}

/**
 * Refuses a tagged commit whose changelog does not record exactly this version as the newest, and
 * returns the fragments still pending in it.
 *
 * A pending fragment does not fail the check. A pull request merged while the release pull request
 * was open brings its fragment into the release's merge commit, and that commit can be tagged only as
 * it is: refusing it would leave the version uncuttable, since release-pr refuses a version already
 * recorded. Its change ships in this tag and is announced with the next release.
 *
 * @returns {string[]} the file names of the pending fragments
 */
export function checkRelease(root, version) {
  if (!parseVersion(version)) {
    throw new ChangelogError([`the tag's version "${version}" is not X.Y.Z (digits only); a release tag is vX.Y.Z`]);
  }
  const problems = [];
  const pending = readFragments(root);
  const releases = readReleases(root);
  if (releases[0]?.version !== version) {
    problems.push(`the newest release in ${RELEASES_FILE} is ${releases[0]?.version ?? 'none'}, not ${version}`);
  }
  const headings = readChangelog(root).split('\n')
    .filter((l) => l.startsWith('## ['))
    .map((l) => l.slice(4, l.indexOf(']')));
  if (headings[0] !== version) {
    problems.push(`the newest section in ${CHANGELOG_FILE} is ${headings[0] ?? 'none'}, not ${version}`);
  }
  if (headings.join() !== releases.map((r) => r.version).join()) {
    problems.push(`${CHANGELOG_FILE} and ${RELEASES_FILE} list different versions`);
  }
  if (problems.length) throw new ChangelogError(problems);
  return pending.map((f) => f.file);
}

class UsageError extends Error {}

function option(args, name) {
  const i = args.indexOf(name);
  if (i < 0) return undefined;
  if (i + 1 >= args.length) throw new UsageError(`${name} needs a value`);
  return args[i + 1];
}

function required(args, name) {
  const value = option(args, name);
  if (value === undefined || value === '') throw new UsageError(`${name} is required`);
  return value;
}

function diffChanges(base, head) {
  const out = execFileSync('git', ['diff', '--name-status', '--no-renames', `${base}...${head}`], { encoding: 'utf8' });
  return out.split('\n').filter((l) => l.trim() !== '').map((line) => {
    const [status, ...rest] = line.split('\t');
    return { status: status.charAt(0), path: rest.join('\t') };
  });
}

export function main(argv, root = process.cwd()) {
  const [command, ...args] = argv;
  try {
    switch (command) {
      case 'validate': {
        const fragments = readFragments(root);
        console.log(`${fragments.length} fragment(s) valid`);
        return 0;
      }
      case 'gate': {
        const result = gate(diffChanges(required(args, '--base'), required(args, '--head')));
        (result.ok ? console.log : console.error)(result.reason);
        return result.ok ? 0 : 1;
      }
      case 'new': {
        const [type, slug] = args;
        if (!TYPES.includes(type) || !slug) throw new UsageError(`usage: new <${TYPES.join('|')}> <slug> --headline "…" [--refs …]`);
        console.log(newFragment(root, type, slug, option(args, '--headline'), option(args, '--refs')));
        return 0;
      }
      case 'release': {
        const [version] = args;
        if (!version) throw new UsageError('usage: release <X.Y.Z> [--date YYYY-MM-DD]');
        release(root, version, option(args, '--date') ?? new Date().toISOString().slice(0, 10));
        console.log(`released ${version}`);
        return 0;
      }
      case 'check-release': {
        const [version] = args;
        if (!version) throw new UsageError('usage: check-release <X.Y.Z>');
        const pending = checkRelease(root, version);
        console.log(`${version} is recorded as the newest release`);
        if (pending.length) {
          console.log(`${pending.length} fragment(s) merged after the cut ship in this tag and are announced with the next release: ${pending.join(', ')}`);
        }
        return 0;
      }
      case 'section': {
        const [version] = args;
        if (!version) throw new UsageError('usage: section <X.Y.Z>');
        process.stdout.write(sectionOf(root, version));
        return 0;
      }
      default:
        throw new UsageError('usage: changelog.mjs validate | gate --base <sha> --head <sha> | new <type> <slug> --headline "…"'
          + ' | release <X.Y.Z> [--date YYYY-MM-DD] | check-release <X.Y.Z> | section <X.Y.Z>');
    }
  } catch (e) {
    if (e instanceof ChangelogError) {
      console.error(e.problems.join('\n'));
      return 1;
    }
    if (e instanceof UsageError) {
      console.error(e.message);
      return 2;
    }
    throw e;
  }
}

if (process.argv[1] && fileURLToPath(import.meta.url) === path.resolve(process.argv[1])) {
  process.exitCode = main(process.argv.slice(2));
}
