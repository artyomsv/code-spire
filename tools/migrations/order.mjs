#!/usr/bin/env node
// Every new database migration has a number above the highest one of its service on the base branch
// (artyomsv/code-spire#732). Flyway refuses a lower one at the next start when the higher one was applied
// before, and no test sees it: a test starts with an empty database, where every order works.
//
//   order.mjs check --base <commit> --head <commit>   the CI step: exits 1 and names each file and its next number
//   order.mjs mark --repo <owner/repo>                after a push to master: puts a red commit status on the head of
//                                                     each open pull request to master that the check refuses now
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

/**
 * The name of the red status, and of the job of ci.yml that holds the check. The job is a required check, and GitHub
 * wants a status and a check of one required name to pass both, so the status stops the merge. A right number needs a
 * new commit, which has no such status.
 */
export const JOB = 'fast tests';
const DESCRIPTION_LIMIT = 140; // GitHub refuses a longer one
/** How a status of this tool begins. Another tool can use the same name, and its red status is not ours to turn green. */
const OURS = 'Migration order: ';

// Flyway reads the folders below db/migration too.
const FILE = /^(.+?\/src\/main\/resources\/db\/migration)\/(?:.+\/)?(V[^/]*)$/s;
const NAME = /^V(\d{1,9})__[^/]+\.sql$/;

function migration(path) {
  const found = FILE.exec(path);
  if (!found) return null;
  const name = NAME.exec(found[2]);
  return { path, service: found[1], number: name ? Number(name[1]) : null };
}

/** The highest number of each service. */
function highest(paths) {
  const max = new Map();
  for (const m of paths.map(migration)) {
    if (m?.number != null) max.set(m.service, Math.max(max.get(m.service) ?? 0, m.number));
  }
  return max;
}

/**
 * What is wrong with the migrations that `head` has and `base` has not; empty when all is well. The numbers go up from
 * the base's highest in the order of the files, so a later file moves too when an earlier one takes its number. A reason
 * holds no file name: it becomes the text of a status, which a repair of a failed check gives to an agent.
 */
export function problems(basePaths, headPaths) {
  const onBase = new Set(basePaths);
  const max = highest(basePaths);
  const next = new Map([...max].map(([service, number]) => [service, number + 1]));
  const added = headPaths.filter((path) => !onBase.has(path)).map(migration).filter(Boolean)
    .sort((a, b) => a.service.localeCompare(b.service) || (a.number ?? 0) - (b.number ?? 0));
  const found = [];
  for (const m of added) {
    if (m.number == null) {
      found.push({ path: m.path, reason: 'The name must be V<number>__<text>.sql, with at most 9 digits.' });
      continue;
    }
    const free = next.get(m.service) ?? 0;
    next.set(m.service, Math.max(free, m.number) + 1);
    if (m.number >= free) continue;
    const top = max.get(m.service) ?? 0;
    const why = m.number <= top ? `is not above V${top}, the highest on the base branch` : 'must move too, to keep the order';
    found.push({ path: m.path, reason: `V${m.number} ${why}. The next free number is V${free}.` });
  }
  return found;
}

const run = (program, args) => execFileSync(program, args, { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 });

const pathsOf = (commit) => run('git', ['ls-tree', '-r', '-z', '--name-only', commit]).split('\0').filter(Boolean);

/**
 * What a mark asks and tells GitHub; a test gives its own. The files come from git, because GitHub's
 * lists have a limit. The fetch cuts the history of the copy it runs in: use it in a throw-away checkout only.
 */
export function github(repo, runUrl) {
  return {
    openPullRequests: () => run('gh', ['api', '--paginate', `repos/${repo}/pulls?state=open&base=master&per_page=100`,
      '--jq', '.[].number']).split('\n').filter(Boolean).map(Number),
    head: (number) => {
      const ref = `refs/migration-order/${number}`;
      run('git', ['fetch', '--quiet', '--no-tags', '--depth=1', 'origin', `+refs/pull/${number}/head:${ref}`]);
      return { sha: run('git', ['rev-parse', ref]).trim(), paths: pathsOf(ref) };
    },
    statuses: (sha) => run('gh', ['api', '--paginate', `repos/${repo}/commits/${sha}/status?per_page=100`,
      '--jq', '.statuses[] | {context, state, description}']).split('\n').filter(Boolean).map((line) => JSON.parse(line)),
    mark: (sha, state, description) => run('gh', ['api', '--method', 'POST', `repos/${repo}/statuses/${sha}`, '-f', `state=${state}`,
      '-f', `context=${JOB}`, '-f', `description=${description}`, ...(runUrl ? ['-f', `target_url=${runUrl}`] : [])]),
  };
}

/** Whether the newest status of this name is red and from this tool. GitHub gives the newest one of each name. */
const isMarked = (api, sha) => api.statuses(sha).some((each) => each.context === JOB && each.state === 'failure'
  && (each.description ?? '').startsWith(OURS));

/** True when every pull request was looked at. One that fails does not keep the others from their answer. */
export function markAll(api, basePaths, log = console.log) {
  let complete = true;
  for (const number of api.openPullRequests()) {
    try {
      const head = api.head(number);
      const found = problems(basePaths, head.paths);
      if (found.length === 0) {
        // A master that took its migration back makes a marked head right again.
        if (isMarked(api, head.sha)) api.mark(head.sha, 'success', `${OURS}every new migration is above the highest one on master.`);
        continue;
      }
      log(`pull request ${number} at ${head.sha}:\n${listed(found)}`);
      if (!isMarked(api, head.sha)) api.mark(head.sha, 'failure', `${OURS}${found[0].reason}`.slice(0, DESCRIPTION_LIMIT));
    } catch (failure) {
      complete = false;
      log(`pull request ${number} was not checked: ${failure.message}`);
    }
  }
  return complete;
}

// Somebody else chose the path. As a JSON string it has no line break, and without "#[" it is no command of the runner.
const shown = (path) => JSON.stringify(path).replaceAll('#[', '# [');

const listed = (found) => found.map((each) => `  ${shown(each.path)}: ${each.reason}`).join('\n');

function option(args, name) {
  const at = args.indexOf(name);
  if (at < 0 || !args[at + 1] || args[at + 1].startsWith('--')) throw new Error(`${name} is missing`);
  return args[at + 1];
}

export function main([command, ...args]) {
  if (command === 'check') {
    const found = problems(pathsOf(option(args, '--base')), pathsOf(option(args, '--head')));
    if (found.length === 0) return 0;
    console.error('A new database migration must have a number above the highest one of its service on the base branch:\n'
      + `${listed(found)}\nMerge the base branch and rename the file. Flyway refuses a lower number.`);
    return 1;
  }
  if (command === 'mark') {
    return markAll(github(option(args, '--repo'), process.env.RUN_URL), pathsOf('HEAD')) ? 0 : 1;
  }
  console.error('usage: order.mjs check --base <commit> --head <commit> | mark --repo <owner/repo>');
  return 2;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) process.exitCode = main(process.argv.slice(2));
