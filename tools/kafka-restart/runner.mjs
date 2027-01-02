export const outages = [240, 330, 420]

export async function ready(io) {
  const deadline = io.now() + 90000
  while (io.now() < deadline) {
    if (await io.ready(Math.min(5000, deadline - io.now()))) return
    await io.sleep(1000)
  }
  throw Error('readiness-timeout')
}

async function marker(io, name, before) {
  const phase = before ? 'before' : 'after'
  let ack
  try {
    ack = await io.request(name, 'published', 30000)
  } catch (error) {
    io.log({event: 'publicationError', marker: name, reason: error.message})
    try {
      await io.request('sample', 'snapshot', 17000)
    } catch {
      io.log({event: 'snapshotMissing', marker: name})
    }
    return phase + '-publication-unconfirmed'
  }
  if (ack.marker !== name || !Number.isSafeInteger(ack.offset) || ack.offset < 0)
    return 'instrumentation-failure'

  let deadline = io.now() + 60000
  let delivered = false
  let last
  while (io.now() < deadline) {
    last = await io.request('sample', 'snapshot', Math.min(17000, deadline - io.now()))
    if (last.marker === name && last.offset === ack.offset) {
      if (!delivered) deadline = io.now() + 30000
      delivered = true
      if (last.committed === ack.offset + 1 && last.assigned && last.position === last.committed &&
          last.end === last.committed && last.group === 'STABLE' && last.membersAssigned === 1)
        return 'confirmed'
    }
    const remaining = deadline - io.now()
    await io.sleep(remaining < 1500 ? Math.max(0, remaining) : 1000)
  }
  if (delivered) {
    io.log({event: 'commitOrStateDeadline', marker: name})
    return phase + '-receipt-commit-or-state-unconfirmed'
  }
  // Cross-check at expiry. A final poll may have completed during the last sleep.
  io.log({event: 'receiptDeadline', marker: name})
  const final = await io.request('sample', 'snapshot', 17000)
  if (final.marker === name && final.offset === ack.offset) return phase + '-late-receipt'
  if (final.assigned && final.group === 'STABLE' && final.membersAssigned === 1 &&
      final.polls > last?.polls && final.end > ack.offset && final.position === ack.offset &&
      final.committed === ack.offset) return phase + '-unread'
  return phase + '-delivery-unconfirmed'
}

export async function attempt(io, number, seconds) {
  const before = await marker(io, 'TEST-' + number + '-before', true)
  if (before !== 'confirmed') return before
  if (io.backlog) {
    await io.request('hold', 'held', 10000)
    const name = 'TEST-' + number + '-queued'
    const queued = await io.request(name, 'published', 30000)
    if (queued.marker !== name || !Number.isSafeInteger(queued.offset) || queued.offset < 0)
      return 'queued-publication-unconfirmed'
  }
  io.log({event: 'stopRequested'})
  await io.stop()
  const stopped = io.now()
  io.log({event: 'stopped'})
  await io.sleep(seconds * 1000)
  io.log({event: 'startRequested', stoppedMs: io.now() - stopped})
  await io.start()
  await ready(io)
  io.log({event: 'ready', recoveryMs: io.now() - stopped})
  await io.request('sample', 'snapshot', 17000)
  if (io.backlog) await io.request('release', 'released', 10000)
  const after = await marker(io, 'TEST-' + number + '-after', false)
  return after === 'confirmed' ? 'success' : after
}

export async function run(create, log, schedule = outages, signal) {
  let io
  let successes = 0
  let attempts = 0
  for (const [index, seconds] of schedule.entries()) {
    const number = index + 1
    attempts++
    log({event: 'attempt', number, seconds, fresh: !io})
    let outcome = 'setup-failure'
    try {
      if (!io) {
        io = create()
        await io.open()
      }
      outcome = 'instrumentation-or-broker-failure'
      outcome = await attempt(io, number, seconds)
    } catch (error) {
      log({event: 'error', reason: error.message})
    } finally {
      log({event: 'result', number, outcome})
      if (outcome === 'success') successes++
      if (outcome !== 'success' || number === schedule.length || signal?.aborted) {
        await io?.close()
        io = undefined
      }
    }
    if (signal?.aborted) break
  }
  log({event: 'total', successes, attempts})
  return successes === schedule.length
}
