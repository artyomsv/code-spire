import { expect, it } from 'vitest';
import { FIRST } from '../../test/imageRegistries';
import { hasPassed, missingIn, needsSecret, refusalText, refusedField, testText } from './registryWords';

const REASONS = [
  'registry_address_invalid', 'registry_not_https', 'registry_address_has_path', 'registry_path_invalid',
  'registry_path_required',
  'registry_username_invalid', 'registry_secret_required', 'registry_revision_required', 'registry_unknown',
  'registry_changed', 'registry_exists',
];
const CAUSES = ['unreachable', 'refused_login', 'refused_write', 'forbidden_address', 'timed_out', 'stopped'];
const UNKNOWN = /that this page does not know/;

it('has its own sentence for each reason of a refusal', () => {
  const sentences = REASONS.map(refusalText);
  expect(new Set(sentences).size).toBe(REASONS.length);
  for (const sentence of sentences) expect(sentence).not.toMatch(UNKNOWN);
});

it('has its own sentence for each cause of a failed test', () => {
  const sentences = CAUSES.map(cause => testText({ ok: false, cause }));
  expect(new Set(sentences).size).toBe(CAUSES.length);
  for (const sentence of sentences) expect(sentence).not.toMatch(UNKNOWN);
});

it('says so when it does not know a name, and names no field', () => {
  expect(refusalText('TEST_new_reason')).toMatch(UNKNOWN);
  expect(refusalText('TEST_new_reason')).toContain('TEST_new_reason');
  expect(refusedField('TEST_new_reason')).toBeNull();
  expect(testText({ ok: false, cause: 'TEST_new_cause' })).toMatch(UNKNOWN);
  expect(testText({ ok: false, cause: null })).toContain('none given');
});

it('counts only a plain yes as a pass, and says no more than the test proves', () => {
  expect(testText({ ok: true, cause: null })).toBe('Test passed: the app can save and read images here.');
  expect(hasPassed({ ok: true, cause: 'refused_write' })).toBe(false);
  expect(hasPassed(JSON.parse('{"ok":"false"}'))).toBe(false);
  expect(hasPassed(JSON.parse('{}'))).toBe(false);
});

it.each([
  ['the address', { address: 'other.example.com' }],
  ['the path', { path: 'other' }],
  ['the user name', { username: 'TEST-other' }],
])('asks for the secret again when %s was changed', (_what, changed) => {
  expect(needsSecret({ ...FIRST, ...changed }, FIRST)).toBe(true);
  expect(missingIn({ ...FIRST, ...changed }, FIRST, false)).toBe('registry_secret_required');
  expect(missingIn({ ...FIRST, ...changed }, FIRST, true)).toBeNull();
});

it('keeps the saved secret for the same login in another spelling', () => {
  const typed = { address: ' https://Registry.example.com/ ', path: '/spired/checks/', username: ' TEST-robot ' };
  expect(needsSecret(typed, FIRST)).toBe(false);
});

it('keeps the saved secret for Docker Hub with its port, and for no other registry', () => {
  const hub = { ...FIRST, address: 'docker.io' };
  expect(needsSecret({ ...hub, address: 'Docker.io:443' }, hub)).toBe(false);
  expect(needsSecret({ ...FIRST, address: `${FIRST.address}:443` }, FIRST)).toBe(true);
});

it('points at the path when Docker Hub needs one', () => {
  expect(refusedField('registry_path_required')).toBe('path');
});

it('cleans a login as the server does, also where JavaScript would trim more or less', () => {
  expect(needsSecret({ ...FIRST, username: 'TEST-robot\u00a0' }, FIRST)).toBe(true);
  expect(needsSecret({ ...FIRST, path: '\u00a0spired/checks' }, FIRST)).toBe(true);
  expect(needsSecret({ ...FIRST, address: 'registry.example.com\ufeff' }, FIRST)).toBe(true);
  expect(needsSecret({ ...FIRST, username: 'TEST-robot\u001c' }, FIRST)).toBe(false);
  expect(missingIn({ ...FIRST, address: '\u001c' }, null, true)).toBe('registry_address_invalid');
  expect(missingIn({ ...FIRST, username: '\u001c' }, null, true)).toBe('registry_username_invalid');
});

it('needs a secret for a new registry and for one whose secret cannot be used', () => {
  expect(needsSecret(FIRST, null)).toBe(true);
  expect(needsSecret(FIRST, { ...FIRST, secretSet: false })).toBe(true);
});

it('names an empty address and an empty user name before the secret', () => {
  expect(missingIn({ address: ' ', path: '', username: '' }, null, false)).toBe('registry_address_invalid');
  expect(missingIn({ address: 'registry.example.com', path: '', username: ' ' }, null, false)).toBe('registry_username_invalid');
});
