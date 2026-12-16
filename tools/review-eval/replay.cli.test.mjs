import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { chmodSync, existsSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const REPLAY = join(dirname(fileURLToPath(import.meta.url)), 'replay.mjs');

/** Fake gh, git and codex that only leave a marker, so the test can never spend usage or touch a forge. */
function fakeTools(dir, marker) {
  for (const tool of ['gh', 'git', 'codex']) {
    const script = join(dir, tool);
    writeFileSync(script, `#!/bin/sh\necho "${tool} $*" >> "${marker}"\nexit 0\n`);
    chmodSync(script, 0o755);
    writeFileSync(`${script}.cmd`, `@echo ${tool} %* >> "${marker}"\r\n`);
  }
}

test('a replay without --yes-spend refuses before any gh, git or codex call', () => {
  const root = mkdtempSync(join(tmpdir(), 'TEST-consent-'));
  try {
    const marker = join(root, 'calls.txt');
    fakeTools(root, marker);
    const result = spawnSync(process.execPath, [REPLAY, '--pr', '486', '--tag', 'TEST-consent'], {
      encoding: 'utf8', env: { PATH: root, Path: root, SystemRoot: process.env.SystemRoot ?? '' },
    });
    assert.notEqual(result.status, 0);
    assert.match(result.stderr, /Add --yes-spend once the operator has agreed/);
    assert.equal(existsSync(marker), false, 'no tool was called');
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

/** Runs replay.mjs with fake tools only; the tag names no folder that exists, so every head is pending. */
function replayWith(args) {
  const root = mkdtempSync(join(tmpdir(), 'TEST-agents-'));
  try {
    const marker = join(root, 'calls.txt');
    fakeTools(root, marker);
    const result = spawnSync(process.execPath, [REPLAY, '--pr', '486', '--tag', `TEST-agents-${process.pid}`,
      '--yes-spend', ...args], { encoding: 'utf8', env: { PATH: root, Path: root, SystemRoot: process.env.SystemRoot ?? '' } });
    return { result, called: existsSync(marker) };
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
}

test('a per-agent replay without --max-runs refuses before any tool call', () => {
  const { result, called } = replayWith(['--agents', 'security,tests']);
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /needs --max-runs/);
  assert.equal(called, false, 'no tool was called');
});

test('a per-agent replay with more runs pending than agreed refuses and names the count', () => {
  const { result, called } = replayWith(['--agents', 'security,tests', '--max-runs', '1']);
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /2 runs are pending, more than --max-runs 1/);
  assert.equal(called, false, 'no tool was called');
});

test('a per-agent replay still needs --yes-spend', () => {
  const root = mkdtempSync(join(tmpdir(), 'TEST-agents-consent-'));
  try {
    const result = spawnSync(process.execPath, [REPLAY, '--pr', '486', '--tag', 'TEST-x', '--agents', 'tests',
      '--max-runs', '9'], { encoding: 'utf8' });
    assert.notEqual(result.status, 0);
    assert.match(result.stderr, /Add --yes-spend once the operator has agreed/);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});
