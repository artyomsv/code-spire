// Scores the replays of one prompt tag against the labelled set.
// Usage: node tools/review-eval/score.mjs --tag baseline [--agents security,correctness,rules,tests]
// A head replay with no <pr>-<head>-<run>.matches.json yet gets its candidate matches printed for a person to confirm.
// A pull request is scored for a run once every one of its heads has a match file.
import { existsSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { dedupedCount, parseAgents, unionOfAgents } from './agents.mjs';
import { candidateMatches, meanRecall, scorePullRequest, validateAnswer } from './lib.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const MATCH_WINDOW_LINES = 10;
const REPLAY_FILE = /^(\d+)-([0-9a-f]+)-(\d+)\.json$/;
const AGENT_FILE = /^(\d+)-([0-9a-f]+)-(\d+)@([a-z]+)\.json$/;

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
const headRuns = new Map(); // "<pr>|<run>" -> [{ head, matches, findingCount }]

/**
 * Review agents, increment 3: with --agents, a head's answer is the union of its agents' answers. Once every agent's
 * file of a head exists, and none waits for a person, the union is written as the head's own answer (never over one
 * that exists), and scored below like any other. Prints each agent's finding count and tokens, and the union's raw and
 * de-duplicated counts (sameDefect, ported from the product's merge).
 */
function writeAgentUnions(agents) {
  const groups = new Map(); // "<pr>-<head7>-<run>" -> Map(agent -> file)
  for (const file of readdirSync(runsDir)) {
    const parsed = AGENT_FILE.exec(file);
    if (!parsed || !agents.includes(parsed[4])) continue;
    const key = `${parsed[1]}-${parsed[2]}-${parsed[3]}`;
    groups.set(key, (groups.get(key) ?? new Map()).set(parsed[4], file));
  }
  for (const [key, files] of groups) {
    const waiting = agents.filter((agent) => !files.has(agent)
      || existsSync(join(runsDir, files.get(agent).replace(/\.json$/, '.check'))));
    if (waiting.length > 0) {
      console.log(`${key}: agents ${waiting.join(', ')} not answered or not checked yet, not scored`);
      continue;
    }
    const answers = agents.map((agent) => ({ agent, answer: readJson(join(runsDir, files.get(agent))) }));
    const union = unionOfAgents(answers);
    console.log(`${key}: ${answers.map(({ agent, answer }) => `${agent} ${answer.findings.length} findings `
      + `${answer.usage?.tokens ?? '?'} tokens`).join('; ')}; union ${union.findings.length}, `
      + `${dedupedCount(union.findings)} after de-duplication`);
    const unionFile = join(runsDir, `${key}.json`);
    if (!existsSync(unionFile)) writeFileSync(unionFile, `${JSON.stringify(union, null, 2)}\n`);
  }
}

if (process.argv.includes('--agents')) {
  writeAgentUnions(parseAgents(argument('agents')));
}

for (const file of readdirSync(runsDir).filter((entry) => REPLAY_FILE.test(entry))) {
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
  headRuns.set(key, [...(headRuns.get(key) ?? []), { head, matches: readJson(matchFile), findingCount: findings.length }]);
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
  try {
    result = scorePullRequest(set, runs);
  } catch (error) {
    console.log(`#${pr} run ${run}: a match file in runs/${tag} is invalid, not scored: ${error.message}`);
    continue;
  }
  console.log(`#${pr} run ${run}: recall ${result.issues > 0 ? result.recall.toFixed(2) : 'n/a'} rejected ${result.rejectedShare.toFixed(2)} `
    + `findings ${result.findings} issues ${result.issues} ${JSON.stringify(result.recallByClass)}`);
  byRun.set(run, [...(byRun.get(run) ?? []), result]);
}

for (const [run, results] of byRun) {
  const recall = meanRecall(results);
  const scored = results.filter((r) => r.issues > 0).length;
  console.log(`run ${run}: mean recall ${recall === null ? 'n/a' : recall.toFixed(3)} over ${scored} PRs; `
    + `mean rejected ${mean(results.map((r) => r.rejectedShare)).toFixed(3)} over ${results.length} PRs`);
}
