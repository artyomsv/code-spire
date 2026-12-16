// Scores the replays of one prompt tag against the labelled set.
// Usage: node tools/review-eval/score.mjs --tag baseline [--agents security,correctness,rules,tests] [--strict-heads]
//   [--repo <git checkout holding the heads>]
// Recall is printed under both rules (README, "How a replay is scored"): the raised head only, and later heads where
// the issue's lines are unchanged. --strict-heads prints the raised-head rule alone, as reports before it did.
// A head replay with no <pr>-<head>-<run>.matches.json yet gets its candidate matches printed for a person to confirm.
// A pull request is scored for a run once every one of its heads has a match file.
import { execFileSync } from 'node:child_process';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseAgents } from './agents.mjs';
import { candidateMatches, meanRecall, scorePullRequest, validateAnswer } from './lib.mjs';
import { gitLinesUnchanged, scoreWithLaterHeads } from './laterheads.mjs';
import { distinctUnmatched } from './noise.mjs';
import { mixedTag } from './tagmix.mjs';
import { prepareAgentUnions } from './unions.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const MATCH_WINDOW_LINES = 10;
const REPLAY_FILE = /^(\d+)-([0-9a-f]+)-(\d+)\.json$/;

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
const headRuns = new Map(); // "<pr>|<run>" -> [{ head, matches, findingCount, findings }]
const strictHeads = process.argv.includes('--strict-heads');
const git = strictHeads ? null : gitLinesUnchanged(argument('repo')
  ?? execFileSync('git', ['-C', HERE, 'rev-parse', '--show-toplevel'], { encoding: 'utf8' }).trim());
console.log(strictHeads ? 'Rule: an issue counts only on a head it was raised on (--strict-heads).'
  : 'Rules: "raised" counts an issue only on a head it was raised on; "later" also counts a laterMatched finding on a '
    + "later head where the issue's lines are unchanged.");

/**
 * Review agents, increment 3: with --agents, a head's answer is the union of its agents' answers (unions.mjs), and
 * only the unions this selection built or confirmed are scored: a waiting head, or a union of other inputs, never is.
 */
function agentUnionFiles(agents) {
  try {
    return prepareAgentUnions(runsDir, agents);
  } catch (error) {
    console.error(error.message);
    process.exit(1);
  }
}

const replayFiles = process.argv.includes('--agents')
  ? agentUnionFiles(parseAgents(argument('agents')))
  : readdirSync(runsDir).filter((entry) => REPLAY_FILE.test(entry));

// Every head answer in the tag, an agent union included, must have one origin: one reviewer at one effort.
const mixed = mixedTag(tag, readdirSync(runsDir).filter((entry) => REPLAY_FILE.test(entry))
  .map((file) => ({ file, answer: readJson(join(runsDir, file)) })));
if (mixed) {
  console.error(mixed);
  process.exit(1);
}

for (const file of replayFiles) {
  const [, pr, shortHead, run] = REPLAY_FILE.exec(file);
  const set = readJson(join(HERE, 'set', `${pr}.json`));
  const head = set.heads.find((candidate) => candidate.startsWith(shortHead));
  const answer = readJson(join(runsDir, file));
  const invalid = validateAnswer(answer);
  if (invalid.length > 0) {
    console.log(`#${pr} ${shortHead} run ${run}: ${file} is not a completed review, not scored: ${invalid.join('; ')}`);
    continue;
  }
  if (existsSync(join(runsDir, file.replace(/\.json$/, '.check')))) {
    console.log(`#${pr} ${shortHead} run ${run}: an empty answer waits for a person (${file.replace(/\.json$/, '.check')}), not scored`);
    continue;
  }
  const { findings } = answer;
  const matchFile = join(runsDir, file.replace('.json', '.matches.json'));
  if (!existsSync(matchFile)) {
    console.log(`#${pr} ${shortHead} run ${run}: no match file yet. Candidates:`);
    for (const pair of candidateMatches(set, head, findings, MATCH_WINDOW_LINES)) {
      const finding = findings[pair.findingIndex];
      console.log(`  ${pair.issueId} <- [${pair.findingIndex}] ${finding.path}:${finding.line} ${finding.message?.slice(0, 100)}`);
    }
    continue;
  }
  const key = `${pr}|${run}`;
  headRuns.set(key, [...(headRuns.get(key) ?? []), { head, matches: readJson(matchFile), findingCount: findings.length, findings }]);
}

const byRun = new Map();
for (const [key, runs] of headRuns) {
  const [pr, run] = key.split('|');
  const set = readJson(join(HERE, 'set', `${pr}.json`));
  if (runs.length < set.heads.length) {
    console.log(`#${pr} run ${run}: ${runs.length} of ${set.heads.length} heads matched, not scored yet.`);
    continue;
  }
  let result;
  let later = null;
  try {
    result = scorePullRequest(set, runs);
    if (!strictHeads) later = scoreWithLaterHeads(set, runs, git.unchanged);
  } catch (error) {
    console.log(`#${pr} run ${run}: a match file in runs/${tag} is invalid, not scored: ${error.message}`);
    continue;
  }
  const recall = (scored) => (scored.issues > 0 ? scored.recall.toFixed(2) : 'n/a');
  if (strictHeads) {
    console.log(`#${pr} run ${run}: recall ${recall(result)} rejected ${result.rejectedShare.toFixed(2)} `
      + `findings ${result.findings} issues ${result.issues} ${JSON.stringify(result.recallByClass)}`);
  } else {
    const noise = distinctUnmatched(pr, runs);
    console.log(`#${pr} run ${run}: recall raised ${recall(result)} later ${recall(later)} `
      + `rejected ${result.rejectedShare.toFixed(2)} findings ${result.findings} unmatched ${noise.unmatched} `
      + `distinct unmatched ${noise.distinct} issues ${result.issues} later ${JSON.stringify(later.recallByClass)}`);
    for (const { head, issueId, why } of later.notCredited) {
      console.log(`  ${issueId} on ${head.slice(0, 7)} not credited: its lines are ${why}`);
    }
    Object.assign(result, { later, noise });
  }
  byRun.set(run, [...(byRun.get(run) ?? []), result]);
}

const pooled = (results, pick) => {
  const issues = results.reduce((sum, r) => sum + r.issues, 0);
  return issues === 0 ? 'n/a' : (results.reduce((sum, r) => sum + pick(r).found, 0) / issues).toFixed(3);
};
const fixed = (value) => (value === null ? 'n/a' : value.toFixed(3));

for (const [run, results] of byRun) {
  const scored = results.filter((r) => r.issues > 0).length;
  const rejected = `mean rejected ${mean(results.map((r) => r.rejectedShare)).toFixed(3)} over ${results.length} PRs`;
  if (strictHeads) {
    console.log(`run ${run}: mean recall ${fixed(meanRecall(results))} over ${scored} PRs, pooled `
      + `${pooled(results, (r) => r)} (raised head only); ${rejected}`);
    continue;
  }
  const sum = (pick) => results.reduce((total, r) => total + pick(r), 0);
  console.log(`run ${run}: mean recall raised ${fixed(meanRecall(results))} later `
    + `${fixed(meanRecall(results.map((r) => r.later)))} over ${scored} PRs; pooled recall raised `
    + `${pooled(results, (r) => r)} later ${pooled(results, (r) => r.later)}; ${rejected}; findings `
    + `${sum((r) => r.findings)}, unmatched ${sum((r) => r.noise.unmatched)}, distinct unmatched `
    + `${sum((r) => r.noise.distinct)} (per PR, file and category)`);
}

if (git?.missing.size > 0) {
  console.log(`Not in the repository: ${[...git.missing].join(' ')}. Their later-head matches are not credited; `
    + 'fetch the commits or pass --repo.');
}
