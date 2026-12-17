// Prints spec section 9's table from the files collect.mjs wrote: per pull request, then the total.
// Usage: node measure.mjs [--n 3] [--since YYYY-MM-DD] [--json]
//   --n      the "block from round" value for a pull request whose bodies never name it (default 3)
//   --since  keep pull requests whose first round is on or after this date (the release under test)
import { readdirSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { isRound, measure } from './lib.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const arg = (name) => {
  const i = process.argv.indexOf(name);
  return i < 0 ? null : process.argv[i + 1];
};
const n = Number(arg('--n') ?? 3);
const since = arg('--since');

const dir = join(HERE, 'data');
const prs = readdirSync(dir).filter((f) => f.endsWith('.json'))
  .map((f) => JSON.parse(readFileSync(join(dir, f), 'utf8')))
  .filter((p) => {
    if (!since) return true;
    const first = p.rounds.filter(isRound).map((r) => r.at).sort()[0];
    return first != null && first >= since;
  });

const { per, total } = measure(prs, { n });
if (process.argv.includes('--json')) {
  console.log(JSON.stringify({ per, total }, null, 1));
  process.exit(0);
}

for (const p of per) {
  console.log([p.ref, `rounds=${p.rounds}`, `approvedAt=${p.roundsToApproval ?? '-'}`, `from=${p.from}`,
    `blocking=${p.blocking}`, `nonBlocking=${p.nonBlocking}`, `limitHeld=${p.limitHeld}`,
    `openBelow=${p.openBelow ? `${p.openBelow.findings} (${p.openBelow.source})` : '-'}`,
    `outcomes=${p.outcomes.join(',')}`, `modes=${JSON.stringify(p.modes)}`].join('\t'));
}
const t = total;
const f = (x) => (x == null ? '-' : Number.isInteger(x) ? String(x) : x.toFixed(2));
console.log(`
| Measure | Value |
|---|---|
| Pull requests | ${t.prs} |
| Median rounds to approval | ${f(t.medianRoundsToApproval)} (${t.approved} approved, ${t.neverApproved} not) |
| Reached round 9 | ${t.reachedNine}, of which held by the round limit: ${t.reachedNineLimitHeld} |
| New blocking threads per round, round N and later | ${f(t.blockingPerRoundFromN)} over ${t.roundsFromN} rounds |
| New non-blocking threads per round, round N and later | ${f(t.nonBlockingPerRoundFromN)} |
| Approved with an open finding below Major | ${t.approvedWithOpenBelowMajor.prs} pull requests, ${t.approvedWithOpenBelowMajor.findings} findings |
| "Still open" after a withdrawal | ${t.stillOpenAfterWithdrawal.threads} threads on ${t.stillOpenAfterWithdrawal.prs} pull requests |
| Threads with 2 or more "Still open" replies | ${t.threadsWithTwoStillOpen.threads} threads on ${t.threadsWithTwoStillOpen.prs} pull requests |

Not posted: ${t.notPosted.ladder} by the severity ladder, ${t.notPosted.offDelta} off the delta, ${t.notPosted.atLimit} at the limit, ${t.notPosted.declinedMatch} matched a declined one; ${t.notPosted.unlisted} counted but not listed.
Rounds: ${t.degraded} degraded, ${t.unknown} dismissed with no verdict, ${t.ambiguous} at the limit with no Major held (not counted as approved); ${t.roundMismatch} body round numbers differ from position; ${t.notCompared} could not be compared.
The REVIEW_ROUND_LIMIT attention row is not on the forge: "held by the round limit" is a held round with the limit line.`);
