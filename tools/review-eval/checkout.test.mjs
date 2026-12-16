import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { restrictedCheckout } from './checkout.mjs';

const IDENTITY = ['-c', 'user.name=TEST', '-c', 'user.email=test@example.invalid', '-c', 'commit.gpgsign=false'];

function git(dir, args) {
  return execFileSync('git', ['-C', dir, ...IDENTITY, ...args], { encoding: 'utf8' }).trim();
}

function commit(dir, file, text) {
  writeFileSync(join(dir, file), text);
  git(dir, ['add', file]);
  git(dir, ['commit', '--quiet', '-m', `TEST ${file}`]);
  return git(dir, ['rev-parse', 'HEAD']);
}

test('a replay checkout holds only the head and its base, never a later fix or another branch', () => {
  const root = mkdtempSync(join(tmpdir(), 'TEST-checkout-'));
  try {
    const source = join(root, 'source');
    execFileSync('git', ['init', '--quiet', '-b', 'master', source]);
    const base = commit(source, 'a.txt', 'base\n');
    git(source, ['checkout', '--quiet', '-b', 'feature']);
    const head = commit(source, 'a.txt', 'head with a defect\n');
    const laterFix = commit(source, 'a.txt', 'head with the defect fixed\n');
    git(source, ['checkout', '--quiet', '-b', 'answers', base]);
    const answers = commit(source, 'answers.json', '{"TEST":"ground truth"}\n');

    const dir = join(root, 'replay');
    restrictedCheckout({ source, head, base, baseName: 'master', dir });

    assert.equal(git(dir, ['rev-parse', 'HEAD']), head);
    assert.equal(git(dir, ['rev-parse', 'refs/spire-base/master']), base);
    for (const hidden of [laterFix, answers]) {
      assert.throws(() => git(dir, ['cat-file', '-e', hidden]), `object ${hidden} must not be in the replay`);
    }
    assert.equal(git(dir, ['remote']), '', 'no remote to fetch the rest from');
    assert.equal(git(dir, ['for-each-ref', '--format=%(refname)']), 'refs/spire-base/master');
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});
