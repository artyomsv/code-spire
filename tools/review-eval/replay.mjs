// Replays the review prompt on every reviewed head of one pull request with the Codex CLI, read-only.
// Usage: node tools/review-eval/replay.mjs --pr 485 --run 1 --tag baseline --yes-spend [--head <sha>] [--model <name>]
// One replay per head in the set's "heads"; a head whose output already exists is skipped, so a stopped run resumes.
// It spends seat or key usage, so it refuses to start without --yes-spend. It never posts to a pull request:
// the child process gets no forge token.
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { extractJson, fillPrompt } from './lib.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const FORGE_TOKENS = ['GH_TOKEN', 'GITHUB_TOKEN', 'GH_ENTERPRISE_TOKEN', 'GITHUB_ENTERPRISE_TOKEN'];
const SHORT_SHA = 7;

function argument(name, fallback) {
  const index = process.argv.indexOf(`--${name}`);
  return index > 0 ? process.argv[index + 1] : fallback;
}

function git(cwd, args) {
  return execFileSync('git', args, { cwd, encoding: 'utf8' });
}

function prepareClone(set, repoUrl, work) {
  const clone = join(work, 'repo');
  execFileSync('git', ['clone', '--quiet', '--no-checkout', repoUrl, clone]);
  git(clone, ['fetch', '--quiet', 'origin', ...set.heads, set.base]);
  git(clone, ['update-ref', `refs/spire-base/${set.baseRefName}`, set.base]);
  return clone;
}

function writeInputs(work, pr) {
  const inputs = join(work, 'inputs');
  mkdirSync(inputs);
  const pull = JSON.parse(execFileSync('gh', ['pr', 'view', String(pr), '--json', 'title,body'], { encoding: 'utf8' }));
  // Title and body only, the same for every prompt version: linked issues and documents are not gathered here.
  writeFileSync(join(inputs, 'context.md'),
    `BEGIN_UNTRUSTED_DATA\nTitle: ${pull.title}\n\n${pull.body ?? ''}\nEND_UNTRUSTED_DATA\n`);
  return inputs.replaceAll('\\', '/');
}

function childEnvironment() {
  const env = { ...process.env };
  for (const key of FORGE_TOKENS) delete env[key];
  return env;
}

function replayHead({ clone, work, head, prompt, model }) {
  git(clone, ['checkout', '--quiet', '--detach', head]);
  const lastMessage = join(work, `last-message-${head.slice(0, SHORT_SHA)}.txt`);
  const args = ['exec', '--sandbox', 'read-only', '--skip-git-repo-check', '--output-last-message', lastMessage];
  if (model) args.push('--model', model);
  args.push('-');
  execFileSync('codex', args, { cwd: clone, input: prompt, env: childEnvironment(), stdio: ['pipe', 'inherit', 'inherit'] });
  const answer = extractJson(readFileSync(lastMessage, 'utf8'));
  if (!answer) throw new Error(`The replay of head ${head} gave no JSON object; see ${lastMessage}.`);
  return answer;
}

const pr = Number(argument('pr'));
const run = argument('run', '1');
const tag = argument('tag');
const model = argument('model');
const onlyHead = argument('head');
const [owner, name] = argument('repo', 'artyomsv/code-spire').split('/');
if (!pr || !tag) throw new Error('Pass --pr <number> --tag <prompt tag> [--run <n>].');
if (!process.argv.includes('--yes-spend')) {
  throw new Error('A replay spends seat or key usage. Add --yes-spend once the operator has agreed.');
}

const set = JSON.parse(readFileSync(join(HERE, 'set', `${pr}.json`), 'utf8'));
const template = readFileSync(join(HERE, 'prompt.txt'), 'utf8').replaceAll('\r\n', '\n');
const outputOf = (head) => join(HERE, 'runs', tag, `${pr}-${head.slice(0, SHORT_SHA)}-${run}.json`);
const pending = set.heads.filter((head) => (!onlyHead || head.startsWith(onlyHead)) && !existsSync(outputOf(head)));
if (pending.length === 0) {
  console.log(`#${pr} run ${run}: nothing to replay.`);
  process.exit(0);
}

const work = mkdtempSync(join(tmpdir(), `review-eval-${pr}-`));
try {
  const clone = prepareClone(set, `https://github.com/${owner}/${name}.git`, work);
  const inputsDir = writeInputs(work, pr);
  for (const head of pending) {
    const prompt = fillPrompt(template, { pr, workspace: owner, slug: name, head, target: set.baseRefName, inputsDir });
    const answer = replayHead({ clone, work, head, prompt, model });
    mkdirSync(dirname(outputOf(head)), { recursive: true });
    writeFileSync(outputOf(head), `${JSON.stringify(answer, null, 2)}\n`);
    console.log(`#${pr} ${head.slice(0, SHORT_SHA)} run ${run}: ${answer.findings?.length ?? 0} findings`);
  }
  rmSync(work, { recursive: true, force: true });
} catch (error) {
  console.error(`Kept the work folder for inspection: ${work}`);
  throw error;
}
