// Lists candidate (finding, issue) pairs for a person to confirm. It writes nothing: a match file is hand judgment.
// Usage: node tools/review-eval/candidates.mjs --tag <tag> [--window 10] [--repo <git checkout holding the heads>]
// A head with no match file gets its raised-head candidates ("matched") and its later-head ones ("laterMatched"); a
// head with one gets only the later-head candidates its file does not hold yet. A later-head candidate whose lines
// changed from its issue's head cannot be credited, so it is counted, not listed.
import { execFileSync } from 'node:child_process';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { candidateMatches, validateAnswer } from './lib.mjs';
import { gitLinesUnchanged, laterCandidates } from './laterheads.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const REPLAY_FILE = /^(\d+)-([0-9a-f]+)-(\d+)\.json$/;

/**
 * One head's candidates. `matches` is its match file, or null. `raised` pairs go in "matched", `later` pairs in
 * "laterMatched", each later pair with an anchor it was found near and whether that anchor's lines are unchanged (true)
 * or unreadable (null); an unchanged anchor wins. `changed` counts the later pairs left out because the lines of every
 * anchor near them changed.
 */
export function headCandidates({ set, head, findings, matches, unchanged, lineAt, lines }) {
  const raised = matches ? [] : candidateMatches(set, head, findings, lines);
  const recorded = new Set((matches?.laterMatched ?? []).map((pair) => `${pair.issueId}|${pair.findingIndex}`));
  const later = [];
  let changed = 0;
  for (const pair of laterCandidates(set, head, findings, lines, lineAt)) {
    if (recorded.has(`${pair.issueId}|${pair.findingIndex}`)) continue;
    const checked = pair.anchors.map((anchor) => ({ anchor, same: unchanged(anchor.commit, head, anchor.path, anchor.line) }));
    const best = checked.find((c) => c.same === true) ?? checked.find((c) => c.same === null);
    if (!best) changed += 1;
    else later.push({ issueId: pair.issueId, findingIndex: pair.findingIndex, anchor: best.anchor, unchanged: best.same });
  }
  return { raised, later, changed };
}

function argument(name) {
  const index = process.argv.indexOf(`--${name}`);
  return index > 0 ? process.argv[index + 1] : undefined;
}

function readJson(path) {
  return JSON.parse(readFileSync(path, 'utf8'));
}

function describe(finding) {
  return `${finding.path}:${finding.line} ${finding.message?.slice(0, 100)}`;
}

function main() {
  const tag = argument('tag');
  if (!tag) throw new Error('Pass --tag <prompt tag>.');
  const lines = Number(argument('window') ?? 10);
  const repo = argument('repo')
    ?? execFileSync('git', ['-C', HERE, 'rev-parse', '--show-toplevel'], { encoding: 'utf8' }).trim();
  const git = gitLinesUnchanged(repo);
  const runsDir = join(HERE, 'runs', tag);
  for (const file of readdirSync(runsDir).filter((entry) => REPLAY_FILE.test(entry)).sort()) {
    const [, pr, shortHead, run] = REPLAY_FILE.exec(file);
    if (existsSync(join(runsDir, file.replace(/\.json$/, '.check')))) continue;
    const answer = readJson(join(runsDir, file));
    if (validateAnswer(answer).length > 0) continue;
    const set = readJson(join(HERE, 'set', `${pr}.json`));
    const head = set.heads.find((candidate) => candidate.startsWith(shortHead));
    const matchFile = join(runsDir, file.replace('.json', '.matches.json'));
    const matches = existsSync(matchFile) ? readJson(matchFile) : null;
    const { raised, later, changed } = headCandidates({ set, head, findings: answer.findings, matches,
      unchanged: git.unchanged, lineAt: git.lineAt, lines });
    if (raised.length + later.length === 0 && matches) continue;
    console.log(`#${pr} ${shortHead} run ${run}: ${matches ? 'has a match file' : 'no match file yet'}`);
    for (const pair of raised) {
      console.log(`  matched      ${pair.issueId} <- [${pair.findingIndex}] ${describe(answer.findings[pair.findingIndex])}`);
    }
    for (const pair of later) {
      const state = pair.unchanged ? `unchanged since ${pair.anchor.commit.slice(0, 7)}` : 'lines unreadable, not creditable';
      console.log(`  laterMatched ${pair.issueId} <- [${pair.findingIndex}] ${describe(answer.findings[pair.findingIndex])} `
        + `(${state})`);
    }
    if (changed > 0) console.log(`  ${changed} later-head candidates left out: their lines changed`);
  }
  if (git.missing.size > 0) {
    console.log(`Not in ${repo}: ${[...git.missing].join(' ')}. Fetch them, or pass --repo, to check their lines.`);
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) main();
