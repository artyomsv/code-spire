#!/usr/bin/env node
// Every new database migration has a number above the highest one of its service on the base branch
// (artyomsv/code-spire#732). Flyway refuses a lower one at the next start when the higher one was applied
// before, and no test sees it: a test starts with an empty database, where every order works.
//
//   order.mjs check --base <commit> --head <commit>   the CI step: exits 1 and names each file and its next number
//   order.mjs recheck --repo <owner/repo>             after a migration reached master: runs the check again on each
//                                                     open pull request that it would refuse now
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

/** The job of ci.yml that holds the check. A required one, so a refusal stops the merge. */
export const JOB = 'fast tests';
const WORKFLOW = 'ci.yml';
const RUNNING_WAIT_MS = 60_000;
const RUNNING_TRIES = 40;

const FOLDER = /^(.+\/src\/main\/resources\/db\/migration)\/(V[^/]*)$/;
const NAME = /^V(\d+)__[^/]+\.sql$/;

function migration(path) {
  const found = FOLDER.exec(path);
  if (!found) return null;
  const name = NAME.exec(found[2]);
  return { path, folder: found[1], name: found[2], number: name ? Number(name[1]) : null };
}

/** The highest number of each service's folder. */
export function highest(paths) {
  const max = new Map();
  for (const m of paths.map(migration)) {
    if (m?.number != null) max.set(m.folder, Math.max(max.get(m.folder) ?? 0, m.number));
  }
  return max;
}

/** What is wrong with the migrations that `head` has and `base` has not; one sentence each, empty when all is well. */
export function problems(basePaths, headPaths) {
  const onBase = new Set(basePaths);
  const max = highest(basePaths);
  const added = headPaths.filter((path) => !onBase.has(path)).map(migration).filter(Boolean)
    .sort((a, b) => a.folder.localeCompare(b.folder) || (a.number ?? 0) - (b.number ?? 0));
  // The next free number is above the new files that are right as well, or a rename could meet one of them.
  const next = highest([...basePaths, ...headPaths]);
  const found = [];
  for (const m of added) {
    if (m.number == null) {
      found.push(`${m.path}: the name must be V<number>__<text>.sql`);
    } else if (m.number <= (max.get(m.folder) ?? 0)) {
      const free = next.get(m.folder) + 1;
      next.set(m.folder, free);
      found.push(`${m.path}: V${m.number} is not above V${max.get(m.folder)}, the highest on the base branch. `
        + `The next free number is V${free}.`);
    }
  }
  return found;
}

const run = (program, args) => execFileSync(program, args, { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 });

const pathsOf = (commit) => run('git', ['ls-tree', '-r', '-z', '--name-only', commit]).split('\0').filter(Boolean);

/** The calls to GitHub that a recheck makes; a test gives its own. */
export function github(repo) {
  const lines = (args) => run('gh', ['api', ...args]).split('\n').filter(Boolean).map((line) => JSON.parse(line));
  return {
    openPullRequests: () => lines(['--paginate', `repos/${repo}/pulls?state=open&base=master&per_page=100`,
      '--jq', '.[] | {number, head: .head.sha}']),
    newFiles: (number) => lines(['--paginate', `repos/${repo}/pulls/${number}/files?per_page=100`,
      '--jq', '.[] | select(.status == "added" or .status == "renamed") | {filename}']).map((file) => file.filename),
    lastRun: (head) => lines([`repos/${repo}/actions/workflows/${WORKFLOW}/runs?event=pull_request&head_sha=${head}&per_page=1`,
      '--jq', '.workflow_runs[] | {id, status}'])[0],
    jobs: (id) => lines(['--paginate', `repos/${repo}/actions/runs/${id}/jobs?per_page=100`, '--jq', '.jobs[] | {id, name}']),
    rerunJob: (id) => run('gh', ['api', '--method', 'POST', `repos/${repo}/actions/jobs/${id}/rerun`]),
  };
}

const sleep = (ms) => new Promise((done) => { setTimeout(done, ms); });

/** Runs the check again where it would fail now. A run in progress cannot be run again, so it is waited for. */
export async function recheck(api, basePaths, { wait = sleep, log = console.log } = {}) {
  let waiting = api.openPullRequests().filter((pr) => problems(basePaths, api.newFiles(pr.number)).length > 0);
  for (let tries = 1; waiting.length > 0; tries++) {
    waiting = waiting.filter((pr) => !rerun(api, pr, log));
    if (waiting.length === 0) break;
    if (tries >= RUNNING_TRIES) {
      log(`still running, not checked again: ${waiting.map((pr) => pr.number).join(', ')}`);
      return false;
    }
    await wait(RUNNING_WAIT_MS);
  }
  return true;
}

/** True when nothing is left to do for this pull request. */
function rerun(api, pr, log) {
  const last = api.lastRun(pr.head);
  if (!last) {
    log(`pull request ${pr.number}: no CI run on its head; the next one checks it`);
    return true;
  }
  if (last.status !== 'completed') return false;
  const job = api.jobs(last.id).find((each) => each.name === JOB);
  if (!job) throw new Error(`run ${last.id} has no job "${JOB}": change JOB in tools/migrations/order.mjs with ci.yml`);
  api.rerunJob(job.id);
  log(`pull request ${pr.number}: "${JOB}" runs again, because master has a higher migration now`);
  return true;
}

function option(args, name) {
  const at = args.indexOf(name);
  if (at < 0 || !args[at + 1]) throw new Error(`${name} is missing`);
  return args[at + 1];
}

export async function main([command, ...args]) {
  if (command === 'check') {
    const found = problems(pathsOf(option(args, '--base')), pathsOf(option(args, '--head')));
    if (found.length === 0) return 0;
    console.error(`A new database migration must have a number above the highest one of its service on the base branch:\n`
      + `${found.map((each) => `  ${each}`).join('\n')}\nMerge the base branch and rename the file. Flyway refuses a lower number.`);
    return 1;
  }
  if (command === 'recheck') return (await recheck(github(option(args, '--repo')), pathsOf('HEAD'))) ? 0 : 1;
  console.error('usage: order.mjs check --base <commit> --head <commit> | recheck --repo <owner/repo>');
  return 2;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) process.exitCode = await main(process.argv.slice(2));
