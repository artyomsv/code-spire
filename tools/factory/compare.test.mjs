import assert from 'node:assert/strict'
import test from 'node:test'
import { compare } from './compare.mjs'

// Synthetic parser inputs only. No production request frequencies are encoded here.
function sample(n) {
  const lines = []
  for (const caller of ['setup', 'discovery', 'resume', 'unchanged-1', 'unchanged-2',
    'activity-1', 'activity-2', 'control-1', 'control-2', 'delivery-TEST-I1',
    'redelivery-TEST-I1', 'delivery-TEST-A', 'redelivery-TEST-A', 'observe', 'effect', 'effect-replay']) {
    if (/^(discovery|unchanged)/.test(caller)) lines.push(`TEST_SWEEPS ${caller} ${n}`)
    for (let i = 0; i <= 12; i++) {
      const id = i === 0 ? 'TEST-shared' : i === 12 ? 'TEST-A' : 'TEST-I' + i
      const value = caller === 'unchanged-1' && i === 11 ? n : 0
      lines.push(`TEST_HTTP | ${caller} | ${id} | 0 | 0 | ${value} | 0 | ${value} | 0 | 0 | ${2 * value} |`)
      if (caller.startsWith('control')) lines.push(`TEST_PORT ${caller} ${id} ${i ? 'activities' : 'clients'} ${n}`)
    }
  }
  return lines.join('\n')
}

const a = sample(7)
const b = sample(3)

test('reports one window per revision and keeps port and sweep counts outside HTTP', () => {
  const report = compare(a, a.replaceAll('\n', '\r\n'), b, b)
  assert.match(report, /unchanged-1 \| TEST-I11 .*7 → 3 \(-4\).*7 → 3 \(-4\)/)
  assert.match(report, /All \| All .*14 → 6 \(-8\)/)
  assert.match(report, /TEST_PORT control-2 TEST-A activities \| 7 → 3/)
  assert.match(report, /TEST_SWEEPS discovery \| 7 → 3/)
  assert.match(report, /effect-replay \| TEST-shared \| 0 → 0 \(0\)/)
})

test('rejects unstable, incomplete or unexpected data without printing input', () => {
  assert.throws(() => compare(a, b, b, b), /Repeats disagree/)
  assert.throws(() => compare(a, a, a, b), /Repeats disagree/)
  assert.throws(() => compare(a, a, b, b.slice(b.indexOf('\n'))), /Missing/)
  assert.throws(() => compare(a, a, b, b + '\n' + b), /duplicate/)
  assert.throws(() => compare(a, a, b, b.replace('| 6 |', '| 5 |')), /total mismatch/)
  assert.throws(() => compare(a, a, b, b + '\nprivate'), { message: 'Unexpected, invalid or duplicate trace row' })
})

test('sums safe rows and subtracts totals exactly beyond the safe integer range', () => {
  const large = sample(0).replace(
    'setup | TEST-shared | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 |',
    'setup | TEST-shared | 9007199254740991 | 0 | 0 | 0 | 0 | 0 | 0 | 9007199254740991 |')
  const larger = large.replace(
    'discovery | TEST-shared | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 |',
    'discovery | TEST-shared | 2 | 0 | 0 | 0 | 0 | 0 | 0 | 2 |')
  assert.match(compare(large, large, larger, larger), /All \| All .*9007199254740991 → 9007199254740993 \(\+2\)/)
})
