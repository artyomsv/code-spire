import test from 'node:test'
import assert from 'node:assert/strict'
import {ready, run} from './runner.mjs'

function fixture(fault) {
  let time = 0, trials = 0
  const events = []
  const log = row => events.push(row)
  function create() {
    const trial = ++trials
    let marker, offset = -1, polls = 0
    return {
      backlog: fault === 'backlog', log, now: () => time,
      sleep(ms) { time += ms },
      open() {
        log({event: 'open', trial})
        if (fault === 'setup') throw Error('setup')
      },
      stop() { log({event: 'stop', marker, time}) },
      start() { log({event: 'start', time}) },
      ready() { return true },
      close() { log({event: 'close', trial}) },
      request(input, event, timeout) {
        assert.ok(timeout > 0 && timeout <= 30000)
        if (event === 'held' || event === 'released') return log({event})
        if (event === 'published') {
          if (fault === 'publish' && input.endsWith('after')) throw Error('no ack')
          marker = input
          log({event, marker})
          return {marker, offset: ++offset}
        }
        assert.equal(input, 'sample')
        const after = marker.endsWith('after')
        if (after && fault === 'timeout') throw Error('snapshot-timeout')
        const waiting = after && trial === 1 && (['unread', 'missing', 'frozen'].includes(fault) ||
          (fault === 'late' && time < 300000))
        const position = waiting ? offset : offset + 1
        const row = {event, marker: waiting ? 'TEST-1-before' : marker, offset: position - 1,
          committed: fault === 'commit' ? offset : position, position,
          assigned: true, group: 'STABLE', membersAssigned: 1,
          polls: fault === 'frozen' ? 1 : ++polls, end: fault === 'missing' && after ? 'missing' : offset + 1}
        log(row)
        return row
      }
    }
  }
  return {events, execute: schedule => run(create, log, schedule),
    outcomes: () => events.filter(e => e.event === 'result').map(e => e.outcome),
    count: name => events.filter(e => e.event === name).length, elapsed: () => time}
}

test('proves next offset before each stop and waits for readiness before publishing again', async () => {
  const f = fixture()
  assert.equal(await f.execute(), true)
  assert.equal(f.count('open'), 1)
  assert.equal(f.count('close'), 1)
  assert.deepEqual(f.events.filter(e => e.event === 'startRequested').map(e => e.stoppedMs),
    [240000, 330000, 420000])
  for (const [i, row] of f.events.entries()) {
    if (row.event === 'stop') {
      assert.match(row.marker, /-before$/)
      assert.equal(f.events[i-2].committed, f.events[i-2].offset + 1)
      assert.deepEqual(f.events.slice(i+1, i+7).map(e => e.event),
        ['stopped', 'startRequested', 'start', 'ready', 'snapshot', 'published'])
      assert.equal(f.events[i+6].marker, row.marker.replace('before', 'after'))
    }
  }
  assert.deepEqual(f.events.at(-1), {event: 'total', successes: 3, attempts: 3})
})

test('unread sample survives a fresh independent trial', async () => {
  const f = fixture('unread')
  assert.equal(await f.execute([240, 240]), false)
  assert.deepEqual(f.outcomes(), ['after-unread', 'success'])
  assert.equal(f.elapsed(), 540000)
  assert.equal(f.count('open'), 2)
  assert.equal(f.count('close'), 2)
  assert.ok(f.events.some(e => e.end === 2 && e.position === 1 && e.committed === 1))
})

for (const [fault, expected, elapsed] of [
  ['setup', 'setup-failure', 0],
  ['commit', 'before-receipt-commit-or-state-unconfirmed', 30000],
  ['publish', 'after-publication-unconfirmed', 240000],
  ['missing', 'after-delivery-unconfirmed', 300000],
  ['frozen', 'after-delivery-unconfirmed', 300000],
  ['late', 'after-late-receipt', 300000],
  ['timeout', 'instrumentation-or-broker-failure', 240000]
]) {
  test(fault + ' is distinct from proven unread delivery and cleans up', async () => {
    const f = fixture(fault)
    assert.equal(await f.execute([240]), false)
    assert.deepEqual(f.outcomes(), [expected])
    assert.equal(f.count('close'), 1)
    assert.equal(f.count('stop'), elapsed === 0 || fault === 'commit' ? 0 : 1)
    assert.equal(f.elapsed(), elapsed)
  })
}

test('readiness retries have a finite deadline', async () => {
  let time = 0
  await assert.rejects(ready({now: () => time, ready: () => false, sleep(ms) { time += ms }}),
    /readiness-timeout/)
  assert.equal(time, 90000)
})

test('backlog mode queues a distinct marker before the outage and releases after readiness', async () => {
  const f = fixture('backlog')
  assert.equal(await f.execute([240]), true)
  assert.deepEqual(f.events.filter(e => ['published', 'held', 'released', 'stop', 'ready'].includes(e.event))
    .map(e => e.event === 'published' ? e.marker : e.event),
    ['TEST-1-before', 'held', 'TEST-1-queued', 'stop', 'ready', 'released', 'TEST-1-after'])
})
