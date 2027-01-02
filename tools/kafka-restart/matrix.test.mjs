import test from 'node:test'
import assert from 'node:assert/strict'
import {matrix, runtimeFor, checkClient, checkBroker, summarize} from './matrix.mjs'

test('each comparison changes only one version from the reported pair', () => {
  assert.deepEqual(matrix.map(p => [p.broker, p.client]), [
    ['v26.1.12', null], ['v26.1.12', '4.2.1'], ['v26.1.11', '4.2.1'], ['v26.1.12', '4.2.0']
  ])
  assert.equal(new Set(matrix.map(p => p.id)).size, matrix.length)
})

test('exported platform classpath changes only at the Kafka jar', () => {
  const base = '/a:/libs/kafka-clients-4.2.1.jar:/connector.jar'
  assert.equal(runtimeFor(base).classpath, base)
  assert.equal(runtimeFor(base, '4.2.1').classpath, base)
  assert.deepEqual(runtimeFor(base, '4.2.0', '/other/kafka-clients-4.2.0.jar'), {
    baseline: '4.2.1', expected: '4.2.0', classpath: '/a:/other/kafka-clients-4.2.0.jar:/connector.jar'
  })
  assert.throws(() => runtimeFor(base, '4.2.0', '/libs/kafka-clients-4.2.1.jar'), /unresolved/)
  assert.throws(() => runtimeFor(base + ':kafka-clients-4.2.0.jar'), /one Kafka/)
  assert.throws(() => runtimeFor('/connector.jar'), /one Kafka/)
})

test('rejects silent fallback to platform client or inconsistent loaded metadata', () => {
  const started = {client: 'kafka-clients-4.2.1.jar', version: '4.2.1'}
  checkClient('4.2.1', started)
  assert.throws(() => checkClient('4.2.0', started), /mismatch/)
  assert.throws(() => checkClient('4.2.0', {...started, version: '4.2.0'}), /mismatch/)
  assert.throws(() => checkClient('4.2.1', {...started, version: 'unknown'}), /mismatch/)
})

test('checks the container image ID and exact binary version', () => {
  const running = {imageId: 'id', binary: 'v26.1.12 - build'}
  checkBroker('v26.1.12', 'id', running)
  assert.throws(() => checkBroker('v26.1.12', 'other', running), /mismatch/)
  assert.throws(() => checkBroker('v26.1.1', 'id', running), /mismatch/)
})

const attempt = number => ({event: 'attempt', number, fresh: number === 1})
const verified = {event: 'verified', fetchLogging: true}
const stop = [{event: 'stopped'}, {event: 'startRequested', stoppedMs: 240003}]
const received = {event: 'received', marker: 'TEST-1-after', deliveryMs: 15}
const success = {event: 'result', outcome: 'success'}
const fence = {event: 'fetch', code: 'FENCED_LEADER_EPOCH'}

test('counts confirmed deliveries, retains first latency and ordered errors even on failure', () => {
  const report = summarize([attempt(1), verified, ...stop, fence, received, {...received, deliveryMs: 19},
    success, attempt(2), ...stop, fence, {event: 'fetch', code: 'NOT_LEADER_OR_FOLLOWER'}, fence,
    {event: 'result', outcome: 'after-unread'}, {...attempt(3), fresh: true}, {event: 'stopped'}])
  assert.equal(report.stops, 3)
  assert.equal(report.successes, 1)
  assert.deepEqual(report.attempts.map(a => a.outcome), ['success', 'after-unread', 'incomplete'])
  assert.deepEqual(report.attempts.map(a => a.firstDeliveryMs), [15, null, null])
  assert.deepEqual(report.attempts.map(a => a.fetch),
    [[fence.code], [fence.code, 'NOT_LEADER_OR_FOLLOWER', fence.code], null])
  assert.equal(report.attempts[0].stoppedMs, 240003)
})

test('unrun, unverified, incomplete and incompatible trials cannot pass', () => {
  const skipped = summarize([{event: 'setup-failure'}])
  assert.equal(skipped.successes, 0)
  assert.equal(skipped.stops, 0)
  assert.deepEqual(skipped.attempts.map(a => a.seconds), [240, 330, 420])
  assert.ok(skipped.attempts.every(a => a.outcome === 'unrun'))
  for (const rows of [[...stop, received, success], [verified, ...stop, success],
    [verified, ...stop, received], [{event: 'result', outcome: 'setup-failure'}]]) {
    assert.equal(summarize([attempt(1), ...rows]).successes, 0)
  }
})

test('repaired delivery requires an uninterrupted sequence and measures the permit boundary separately', () => {
  const series = ['before', 'queued', 'after'].flatMap((phase, i) =>
    ['received', 'published'].map(event => ({event, marker: 'TEST-1-' + phase, offset: i, deliveryMs: 30000})))
  const report = entries => summarize([{event: 'repair', backlog: true}, attempt(1), verified,
    ...stop, ...entries, success]).attempts[0]
  assert.equal(report(series).outcome, 'success')
  assert.equal(report(series).withinPermit, false)
  assert.equal(report(series.map(row => ({...row, deliveryMs: 29999}))).withinPermit, true)
  assert.equal(report(series.filter((_, i) => i !== 2)).outcome, 'sequence-mismatch')
  assert.equal(report([...series, series[2]]).outcome, 'sequence-mismatch')
  assert.equal(report(series.map(row => row.offset === 2 ? {...row, offset: 3} : row)).outcome, 'sequence-mismatch')
})
