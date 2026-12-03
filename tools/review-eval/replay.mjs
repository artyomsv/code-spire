// Replays the review prompt on every reviewed head of one pull request with the Codex CLI, read-only.
// Usage: node tools/review-eval/replay.mjs --pr 485 --run 1 --tag baseline --yes-spend
//          [--head <sha>] [--model gpt-6-astra] [--effort high]
// One replay per head in the set's "heads"; a head whose output already exists is skipped, so a stopped run resumes.
// It spends seat or key usage, so it refuses to start without --yes-spend.
//
// The agent runs isolated from the operator's own setup (isolatedEnvironment): its own Codex home holding only a
// copy of the sign-in with the refresh token removed (as Code Spire does for seats, so a renewal can never rotate
// the operator's own sign-in), an empty gh config and an empty git config. It never posts to a pull request.
import { execFileSync, spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { extractJson, fillPrompt, isolatedEnvironment } from './lib.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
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

/** An isolated Codex home, gh config and git config. The sign-in copy keeps no refresh token. */
function isolation(sandboxDir) {
  const codexHome = join(sandboxDir, 'codex-home');
  const ghConfig = join(sandboxDir, 'gh');
  const gitConfig = join(sandboxDir, 'gitconfig');
  mkdirSync(codexHome);
  mkdirSync(ghConfig);
  writeFileSync(gitConfig, '');
  const ownHome = process.env.CODEX_HOME ?? join(homedir(), '.codex');
  const auth = JSON.parse(readFileSync(join(ownHome, 'auth.json'), 'utf8'));
  if (auth.tokens) auth.tokens.refresh_token = '';
  writeFileSync(join(codexHome, 'auth.json'), JSON.stringify(auth), { mode: 0o600 });
  return { codexHome, ghConfig, gitConfig };
}

function replayHead({ clone, work, head, prompt, codexArgs, env }) {
  git(clone, ['checkout', '--quiet', '--detach', head]);
  const short = head.slice(0, SHORT_SHA);
  const lastMessage = join(work, `last-message-${short}.txt`);
  const args = ['exec', '--sandbox', 'read-only', '--skip-git-repo-check', '--output-last-message', lastMessage,
    ...codexArgs, '-'];
  // codex exec prints its progress (the commands it ran) on stderr and the final message on stdout; keep both.
  const result = spawnSync('codex', args, { cwd: clone, input: prompt, env, encoding: 'utf8',
    maxBuffer: 256 * 1024 * 1024 });
  if (result.status !== 0) throw new Error(`codex exited ${result.status} on head ${head}: ${result.stderr.slice(-300)}`);
  return { transcript: `${result.stderr}\n--- final message ---\n${result.stdout}`, lastMessage };
}

function answerOf(head, { lastMessage }) {
  const answer = extractJson(readFileSync(lastMessage, 'utf8'));
  if (!answer) throw new Error(`The replay of head ${head} gave no JSON object; see ${lastMessage}.`);
  return answer;
}

const pr = Number(argument('pr'));
const run = argument('run', '1');
const tag = argument('tag');
const model = argument('model', 'gpt-6-astra');
const effort = argument('effort', 'high');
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
const sandboxDir = mkdtempSync(join(tmpdir(), `review-eval-home-${pr}-`));
try {
  const env = isolatedEnvironment(process.env, isolation(sandboxDir));
  // The isolated home has no config.toml: name the read-only run's policy here. On Windows the read-only
  // sandbox runs unelevated: the elevated mode needs a one-time admin setup per Codex home, which an isolated home lacks.
  const codexArgs = ['--model', model, '-c', `model_reasoning_effort="${effort}"`, '-c', 'approval_policy="never"'];
  if (process.platform === 'win32') codexArgs.push('-c', 'windows.sandbox="unelevated"');
  const clone = prepareClone(set, `https://github.com/${owner}/${name}.git`, work);
  const inputsDir = writeInputs(work, pr);
  for (const head of pending) {
    const prompt = fillPrompt(template, { pr, workspace: owner, slug: name, head, target: set.baseRefName, inputsDir });
    const result = replayHead({ clone, work, head, prompt, codexArgs, env });
    mkdirSync(dirname(outputOf(head)), { recursive: true });
    // Kept for audit (what the agent ran and read), never committed: runs/**/*.log is ignored.
    writeFileSync(outputOf(head).replace(/\.json$/, '.log'), result.transcript);
    const answer = answerOf(head, result);
    writeFileSync(outputOf(head), `${JSON.stringify(answer, null, 2)}\n`);
    console.log(`#${pr} ${head.slice(0, SHORT_SHA)} run ${run}: ${answer.findings?.length ?? 0} findings`);
  }
  rmSync(work, { recursive: true, force: true });
} catch (error) {
  console.error(`REPLAY-FAILED #${pr} run ${run}: ${error.message.split('\n')[0]}. Work folder kept: ${work}`);
  process.exitCode = 1;
} finally {
  rmSync(sandboxDir, { recursive: true, force: true });
}
