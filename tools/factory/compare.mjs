import { readFileSync } from 'node:fs'
import { pathToFileURL } from 'node:url'

const scans = ['discovery', 'unchanged-1', 'unchanged-2']
const controls = ['control-1', 'control-2']
const callers = ['setup', 'discovery', 'resume', ...scans.slice(1), 'activity-1', 'activity-2',
  ...controls, 'delivery-TEST-I1', 'redelivery-TEST-I1', 'delivery-TEST-A', 'redelivery-TEST-A',
  'observe', 'effect', 'effect-replay']
const fixtures = ['TEST-shared', ...Array.from({ length: 11 }, (_, i) => 'TEST-I' + (i + 1)), 'TEST-A']
const metrics = ['Metadata GET', 'List GET', 'Issue GET', 'Timeline GET p1', 'Timeline GET p2',
  'Comment GET', 'Comment POST', 'HTTP total']

// Construct the entire expected journal so a missing zero row cannot look like a saving.
function parse(trace) {
  const rows = new Map()
  for (const caller of callers) {
    if (scans.includes(caller)) rows.set('TEST_SWEEPS ' + caller, undefined)
    for (const id of fixtures) {
      rows.set('TEST_HTTP ' + caller + ' ' + id, undefined)
      if (controls.includes(caller)) {
        rows.set('TEST_PORT ' + caller + ' ' + id + (id === 'TEST-shared' ? ' clients' : ' activities'), undefined)
      }
    }
  }
  for (const line of trace.trim().split(/\r?\n/)) {
    const fields = line.trim().split(/\s*\|\s*|\s+/)
    const http = fields[0] === 'TEST_HTTP'
    const key = fields.splice(0, http ? 3 : fields[0] === 'TEST_PORT' ? 4 : 2).join(' ')
    if (http && fields.pop() !== '') throw Error('Malformed HTTP row')
    if (!rows.has(key) || rows.get(key) || fields.length !== (http ? metrics.length : 1)
        || fields.some(s => !/^\d+$/.test(s) || !Number.isSafeInteger(Number(s)))) {
      throw Error('Unexpected, invalid or duplicate trace row')
    }
    const values = fields.map(BigInt)
    if (http && values.at(-1) !== values.slice(0, -1).reduce((a, b) => a + b)) {
      throw Error('HTTP total mismatch for ' + key)
    }
    rows.set(key, values)
  }
  for (const [key, values] of rows) if (!values) throw Error('Missing ' + key)
  return rows
}

function repeat(first, second) {
  const rows = parse(first)
  const again = parse(second)
  for (const [key, values] of rows) {
    if (values.join() !== again.get(key).join()) throw Error('Repeats disagree for ' + key)
  }
  return rows
}

function cell(before, after) {
  const delta = after - before
  return before + ' → ' + after + ' (' + (delta > 0n ? '+' : '') + delta + ')'
}

export function compare(...traces) {
  if (traces.length !== 4) throw Error('Supply before-1 before-2 after-1 after-2')
  const before = repeat(...traces.slice(0, 2))
  const after = repeat(...traces.slice(2))
  const http = ['| Caller | Fixture | ' + metrics.join(' | ') + ' |', '|---|---|' + '---:|'.repeat(metrics.length)]
  const other = ['| Counter | Before → after (change) |', '|---|---:|']
  const totals = metrics.map(() => [0n, 0n])
  for (const [key, old] of before) {
    const next = after.get(key)
    if (!key.startsWith('TEST_HTTP ')) {
      other.push('| ' + key + ' | ' + cell(old[0], next[0]) + ' |')
      continue
    }
    const [, caller, id] = key.split(' ')
    const cells = old.map((value, i) => {
      totals[i][0] += value
      totals[i][1] += next[i]
      return cell(value, next[i])
    })
    http.push('| ' + caller + ' | ' + id + ' | ' + cells.join(' | ') + ' |')
  }
  http.push('| All | All | ' + totals.map(pair => cell(...pair)).join(' | ') + ' |')
  return [...http, '', ...other].join('\n')
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  console.log(compare(...process.argv.slice(2).map(path => readFileSync(path, 'utf8'))))
}
