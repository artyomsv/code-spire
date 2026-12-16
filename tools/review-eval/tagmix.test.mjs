import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mixedTag, originOf } from './tagmix.mjs';

const harness = { summary: 'TEST', findings: [] };
const api = (replay) => ({ summary: 'TEST', findings: [], replay: { path: 'api', ...replay } });

test('API replays at two efforts are refused, naming the conflicting files', () => {
  const refused = mixedTag('TEST-tag', [
    { file: '1-0123456-1.json', answer: api({ reasoningEffort: 'low' }) },
    { file: '1-89abcde-1.json', answer: api({ reasoningEffort: 'high' }) },
  ]);
  assert.match(refused, /reasoning effort low: 1-0123456-1\.json/);
  assert.match(refused, /reasoning effort high: 1-89abcde-1\.json/);
});

test('an unrecorded effort and a recorded none are their own efforts', () => {
  assert.notEqual(originOf(api({})), originOf(api({ reasoningEffort: null })));
  assert.notEqual(originOf(api({})), originOf(api({ reasoningEffort: 'medium' })));
  assert.ok(mixedTag('TEST-tag', [
    { file: '1-0123456-1.json', answer: api({}) },
    { file: '1-89abcde-1.json', answer: api({ reasoningEffort: 'medium' }) },
  ]));
});

test('API replays beside harness answers are refused', () => {
  const refused = mixedTag('TEST-tag', [
    { file: '1-0123456-1.json', answer: harness },
    { file: '1-89abcde-1.json', answer: api({ reasoningEffort: 'medium' }) },
  ]);
  assert.match(refused, /harness answer \(no replay block\): 1-0123456-1\.json/);
});

test('one origin scores: harness answers only, or API replays at one effort', () => {
  assert.equal(mixedTag('TEST-tag', [
    { file: '1-0123456-1.json', answer: harness },
    { file: '1-89abcde-1.json', answer: harness },
  ]), null);
  assert.equal(mixedTag('TEST-tag', [
    { file: '1-0123456-1.json', answer: api({}) },
    { file: '1-89abcde-1.json', answer: api({}) },
  ]), null);
  assert.equal(mixedTag('TEST-tag', []), null);
});

test('a replay block that is not an API replay is its own origin', () => {
  assert.match(originOf({ replay: { reasoningEffort: 'low' } }), /unknown origin/);
});
