import {basename, delimiter} from 'node:path'
import {outages} from './runner.mjs'

const reported = 'v26.1.12'
export const matrix = [
  {id: 'master', broker: reported, client: null},
  {id: 'reported', broker: reported, client: '4.2.1'},
  {id: 'alternate-broker', broker: 'v26.1.11', client: '4.2.1'},
  {id: 'alternate-client', broker: reported, client: '4.2.0'}
]

export function runtimeFor(runtime, requested, replacement) {
  const paths = runtime.split(delimiter)
  const clients = paths.filter(p => /^kafka-clients-\d/.test(basename(p)))
  if (clients.length !== 1) throw Error('expected one Kafka client jar')
  const original = clients[0]
  const baseline = /^kafka-clients-(.+)\.jar$/.exec(basename(original))?.[1]
  if (!baseline) throw Error('unknown Kafka client jar')
  const expected = requested ?? baseline
  if (expected !== baseline) {
    if (basename(replacement ?? '') !== 'kafka-clients-' + expected + '.jar')
      throw Error('client override unresolved')
    paths[paths.indexOf(original)] = replacement
  }
  return {baseline, expected, classpath: paths.join(delimiter)}
}

export function checkClient(expected, started) {
  if (started.version !== expected || started.client !== 'kafka-clients-' + expected + '.jar')
    throw Error('loaded client mismatch')
}

export function checkBroker(expected, imageId, container) {
  const version = container.binary.match(/\bv\d+\.\d+\.\d+(?=\s|$)/)?.[0]
  if (!imageId || imageId !== container.imageId || version !== expected)
    throw Error('running broker mismatch')
}

// Replay a single pair's JSONL events, including a truncated last trial.
export function summarize(rows) {
  const attempts = outages.map((seconds, i) => ({
    number: i + 1, seconds, outcome: 'unrun', stoppedMs: null, firstDeliveryMs: null, fetch: null
  }))
  const repair = rows.find(row => row.event === 'repair')
  let receipts, publications
  let current, verified = false, logging = false
  for (const row of rows) {
    if (row.event === 'attempt') {
      receipts = []
      publications = []
      current = attempts[row.number - 1]
      if (row.fresh) verified = logging = false
      current.outcome = 'incomplete'
      if (logging) current.fetch = []
    }
    if (!current) continue
    switch (row.event) {
      case 'verified':
        verified = true
        logging = row.fetchLogging
        if (logging) current.fetch = []
        break
      case 'startRequested': current.stoppedMs = row.stoppedMs; break
      case 'published': publications.push(row); break
      case 'received':
        receipts.push(row)
        if (row.marker === 'TEST-' + current.number + '-after')
          current.firstDeliveryMs ??= row.deliveryMs
        break
      case 'fetch': (current.fetch ??= []).push(row.code); break
      case 'result':
        current.outcome = row.outcome
        if (row.outcome === 'success' && (!verified || !Number.isFinite(current.stoppedMs) ||
            !Number.isFinite(current.firstDeliveryMs))) current.outcome = 'incomplete'
        if (repair) {
          const phases = repair.backlog ? ['before', 'queued', 'after'] : ['before', 'after']
          const first = publications[0]?.offset
          current.contiguous = [publications, receipts].every(series =>
            series.length === phases.length && series.every(({marker, offset}, index) =>
              marker === 'TEST-' + current.number + '-' + phases[index] &&
              Number.isSafeInteger(offset) && offset >= 0 && offset === first + index))
          current.withinPermit = Number.isFinite(current.firstDeliveryMs) ? current.firstDeliveryMs < 30000 : null
          if (!current.contiguous && current.outcome === 'success') current.outcome = 'sequence-mismatch'
        }
        current = undefined
        break
    }
  }
  return {attempts, successes: attempts.filter(a => a.outcome === 'success').length,
    stops: rows.filter(r => r.event === 'stopped').length}
}
