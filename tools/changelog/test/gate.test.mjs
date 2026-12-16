import { test } from 'node:test';
import assert from 'node:assert/strict';
import { gate, isCounted } from '../changelog.mjs';

const change = (status, path) => ({ status, path });

test('passes when only uncounted files change', () => {
  const result = gate([
    change('M', 'docs/HISTORY.md'),
    change('M', 'spire-orchestrator/src/test/java/dev/codespire/X.java'),
    change('A', 'spire-ui/src/changelog/whatsNew.test.ts'),
    change('M', '.github/workflows/ci.yml'),
  ]);
  assert.equal(result.ok, true);
});

test('fails when a counted file changes with no new fragment', () => {
  const result = gate([change('M', 'spire-orchestrator/src/main/java/dev/codespire/X.java')]);
  assert.equal(result.ok, false);
  assert.match(result.reason, /spire-orchestrator\/src\/main\/java\/dev\/codespire\/X\.java/);
});

test('passes when a counted file changes with an added fragment', () => {
  const result = gate([
    change('M', 'spire-ui/src/App.tsx'),
    change('A', 'changelog.d/added-test.md'),
  ]);
  assert.equal(result.ok, true);
});

test('a modified fragment is not a new one', () => {
  const result = gate([
    change('M', 'spire-ui/src/App.tsx'),
    change('M', 'changelog.d/fixed-test.md'),
  ]);
  assert.equal(result.ok, false);
});

test('an added README or stray file is not a fragment', () => {
  assert.equal(gate([change('M', 'spire-ui/src/App.tsx'), change('A', 'changelog.d/README.md')]).ok, false);
  assert.equal(gate([change('M', 'spire-ui/src/App.tsx'), change('A', 'changelog.d/notes.txt')]).ok, false);
});

test('a deleted counted file needs a fragment too', () => {
  assert.equal(gate([change('D', 'spire-gateway/src/main/java/dev/codespire/Y.java')]).ok, false);
});

test('the release pull request needs no fragment', () => {
  const result = gate([
    change('M', 'CHANGELOG.md'),
    change('M', 'spire-ui/src/changelog/releases.json'),
    change('D', 'changelog.d/fixed-test.md'),
  ]);
  assert.equal(result.ok, true);
});

test('shipped files count, test helpers do not', () => {
  assert.equal(isCounted('spire-ui/src/changelog/whatsNew.ts'), true);
  assert.equal(isCounted('deploy/helm/spire/values.yaml'), true);
  assert.equal(isCounted('spire-ui/src/test/queryWrapper.tsx'), false);
  assert.equal(isCounted('spire-arch/src/test/java/dev/codespire/arch/X.java'), false);
});
