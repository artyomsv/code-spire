import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';

const service = 'orders/src/main/resources/db/migration';
const other = 'billing/src/main/resources/db/migration';
const tool = 'tools/migrations/order.mjs';

// Stand in for a fixer following MergedBasePrompt. Only the fixture's simple paths and reference
// formats are supported. The real check supplies the numbers, even when the status suggests another.
function repair(root, branchFiles, diagnostics) {
  for (const [, path, from, to] of diagnostics.matchAll(/"([^"]+)": (V\d+) .*?The next free number is (V\d+)\./g)) {
    assert.ok(branchFiles.includes(path), path);
    renameSync(join(root, path), join(root, path.replace(from + '__', to + '__')));
    for (const file of ['orders/config.js', 'orders/test.js', 'orders/README.md']) {
      const target = join(root, file);
      const text = readFileSync(target, 'utf8');
      writeFileSync(target, text.replaceAll(from, to));
    }
  }
}

function repository(t) {
  const root = mkdtempSync(join(tmpdir(), 'migration-repair-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const options = { cwd: root, encoding: 'utf8' };
  const git = (...args) => execFileSync('git', ['-c', 'user.name=TEST', '-c', 'user.email=test@example.invalid',
    ...args], options).trim();
  const write = (path, text) => {
    mkdirSync(dirname(join(root, path)), { recursive: true });
    writeFileSync(join(root, path), text + '\n');
  };
  const commit = (message) => {
    git('add', '.');
    git('commit', '-qm', message);
    return git('rev-parse', 'HEAD');
  };
  const check = (base, head) => spawnSync(process.execPath, [tool, 'check', '--base', base, '--head', head], options);

  git('init', '-q', '-b', 'main');
  mkdirSync(dirname(join(root, tool)), { recursive: true });
  copyFileSync(new URL('../order.mjs', import.meta.url), join(root, tool));
  return { root, git, write, commit, check };
}

function diverge({ git, write, commit, check }) {
  write(service + '/V41__start.sql', 'SELECT 41;');
  write(other + '/V41__billing.sql', 'SELECT 1;');
  commit('Common base');

  git('checkout', '-qb', 'feature');
  write(service + '/nested/V42__create.sql', 'CREATE TABLE orders (id INT);');
  write(service + '/V43__alter.sql', 'ALTER TABLE orders ADD amount INT;');
  write(other + '/V42__invoice.sql', 'SELECT 2;');
  write('billing/README.md', 'V42 uses V42__invoice.sql');
  write('orders/config.js', 'export const latest = "V43";');
  write('orders/test.js', 'assert.equal(files.V42, "nested/V42__create.sql");');
  write('orders/README.md', 'V42 nested/V42__create.sql then V43 V43__alter.sql');
  const observed = commit('Add migrations and references');

  git('checkout', '-q', 'main');
  write(service + '/V42__customers.sql', 'SELECT 42;');
  const earlier = commit('Add customers');
  const stale = check(earlier, observed);
  assert.equal(stale.status, 1);
  assert.match(stale.stderr, /V42__create.sql.*The next free number is V43\./);
  write(service + '/archive/V43__accounts.sql', 'SELECT 43;');
  const pinned = commit('Add accounts');

  return { observed, pinned };
}

test('a clean merge supersedes the stale V43 suggestion and preserves service boundaries', (t) => {
  const repo = repository(t);
  const { root, git, commit, check } = repo;
  const { observed, pinned } = diverge(repo);
  git('checkout', '-q', 'feature');
  git('merge', '-q', '--no-edit', pinned);
  const merged = git('rev-parse', 'HEAD');
  assert.equal(git('show', '-s', '--format=%P', merged), observed + ' ' + pinned);
  const before = check(pinned, merged);
  assert.equal(before.status, 1, before.stderr);
  assert.match(before.stderr, /V42__create.sql.*above V43.*V44\./);
  assert.match(before.stderr, /V43__alter.sql.*above V43.*V45\./);

  const additions = git('diff', '--name-only', '--diff-filter=A', pinned, observed).split('\n');
  repair(root, additions, before.stderr);
  const repaired = commit('Renumber orders migrations and update references');
  const after = check(pinned, repaired);
  assert.equal(after.status, 0, after.stderr);

  const show = (path) => git('show', repaired + ':' + path);
  assert.equal(show(service + '/nested/V44__create.sql'), 'CREATE TABLE orders (id INT);');
  assert.equal(show(service + '/V45__alter.sql'), 'ALTER TABLE orders ADD amount INT;');
  assert.equal(show('orders/config.js'), 'export const latest = "V45";');
  assert.equal(show('orders/test.js'), 'assert.equal(files.V44, "nested/V44__create.sql");');
  assert.equal(show('orders/README.md'), 'V44 nested/V44__create.sql then V45 V45__alter.sql');
  assert.equal(git('diff', '--name-only', observed, repaired, '--', 'billing'), '');
  assert.deepEqual(git('diff', '--no-renames', '--name-status', pinned, repaired, '--', service).split('\n'), [
    'A\t' + service + '/V45__alter.sql',
    'A\t' + service + '/nested/V44__create.sql',
  ]);
  assert.equal(git('status', '--porcelain'), '');
});
