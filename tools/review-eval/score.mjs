// Scores the replays of one prompt tag against the labelled set.
// Usage: node tools/review-eval/score.mjs --tag baseline
// A replay with no <pr>-<run>.matches.json yet gets its candidate matches printed for a person to confirm.
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { candidateMatches, issuesInScope, meanRecall, score } from './lib.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const MATCH_WINDOW_LINES = 10;

function argument(name) {
  const index = process.argv.indexOf(`--${name}`);
  return index > 0 ? process.argv[index + 1] : undefined;
}

function readJson(path) {
  return JSON.parse(readFileSync(path, 'utf8'));
}

function mean(values) {
  return values.length === 0 ? 0 : values.reduce((sum, value) => sum + value, 0) / values.length;
}

const tag = argument('tag');
if (!tag) throw new Error('Pass --tag <prompt tag>.');
const runsDir = join(HERE, 'runs', tag);
const byRun = new Map();

for (const file of readdirSync(runsDir).filter((entry) => /^\d+-\d+\.json$/.test(entry))) {
  const [pr, run] = file.replace('.json', '').split('-');
  const set = readJson(join(HERE, 'set', `${pr}.json`));
  const findings = readJson(join(runsDir, file)).findings ?? [];
  const matchFile = join(runsDir, `${pr}-${run}.matches.json`);
  if (!existsSync(matchFile)) {
    const pairs = candidateMatches(issuesInScope(set), set.findings, findings, MATCH_WINDOW_LINES);
    console.log(`#${pr} run ${run}: no match file yet. Candidates:`);
    for (const pair of pairs) {
      const finding = findings[pair.findingIndex];
      console.log(`  ${pair.issueId} <- [${pair.findingIndex}] ${finding.path}:${finding.line} ${finding.message?.slice(0, 100)}`);
    }
    continue;
  }
  const result = score(set, readJson(matchFile), findings.length);
  console.log(`#${pr} run ${run}: recall ${result.recall.toFixed(2)} rejected ${result.rejectedShare.toFixed(2)} `
    + `findings ${result.findings} in-scope issues ${result.inScope} ${JSON.stringify(result.recallByClass)}`);
  byRun.set(run, [...(byRun.get(run) ?? []), result]);
}

for (const [run, results] of byRun) {
  const recall = meanRecall(results);
  const scored = results.filter((r) => r.inScope > 0).length;
  console.log(`run ${run}: mean recall ${recall === null ? 'n/a' : recall.toFixed(3)} over ${scored} PRs with in-scope `
    + `issues; mean rejected ${mean(results.map((r) => r.rejectedShare)).toFixed(3)} over ${results.length} PRs`);
}
