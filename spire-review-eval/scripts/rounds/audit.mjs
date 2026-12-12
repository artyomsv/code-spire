// The hand audit of spec section 9, "Missed real bugs": every finding a body listed and did not post, Major first,
// newest first within a severity; the first --count go to data/audit.md as a checklist for a person.
// Usage: node audit.mjs [--count 30]
import { readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { isRound, listedItems } from './lib.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const i = process.argv.indexOf('--count');
const count = i < 0 ? 30 : Number(process.argv[i + 1]);
const RANK = { BLOCKER: 0, MAJOR: 1, MINOR: 2, INFO: 3, NIT: 4, UNKNOWN: 5 };

const dir = join(HERE, 'data');
const all = [];
let unlisted = 0;
for (const f of readdirSync(dir).filter((x) => x.endsWith('.json'))) {
  const pr = JSON.parse(readFileSync(join(dir, f), 'utf8'));
  for (const r of pr.rounds.filter(isRound)) {
    const { items, notes } = listedItems(r.body);
    unlisted += Object.values(notes).reduce((a, n) => a + n.unlisted, 0);
    for (const item of items) all.push({ ...item, ref: pr.ref, at: r.at, head: r.head.slice(0, 7) });
  }
}
all.sort((a, b) => (RANK[a.severity] ?? 9) - (RANK[b.severity] ?? 9) || b.at.localeCompare(a.at));

const picked = all.slice(0, count);
const lines = [
  '# Not-posted findings: hand audit',
  '',
  `${all.length} listed across the collected pull requests, ${unlisted} more counted but not listed; ${picked.length} below.`,
  'For each: is it a real bug a user would hit, and did the author fix it anyway? More than 1 in 5 real: raise N or',
  'apply the mitigation in the spec\'s Risks before the next slice.',
  '',
  ...picked.map((x) => `- [ ] ${x.ref} \`${x.head}\` ${x.source} \`${x.path}:${x.line}\` (${x.severity}): ${x.message}\n  - real bug: ? · fixed anyway: ?`),
  '',
];
writeFileSync(join(dir, 'audit.md'), lines.join('\n'));
console.log(`${all.length} listed, ${unlisted} unlisted; wrote ${picked.length} to data/audit.md`);
