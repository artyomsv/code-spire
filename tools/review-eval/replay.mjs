// Replays the review prompt on every reviewed head of one pull request with the Codex CLI, read-only.
// Usage: node tools/review-eval/replay.mjs --pr 485 --run 1 --tag baseline --yes-spend
//          [--head <sha>] [--model gpt-6-astra] [--effort high]
// One replay per head in the set's "heads"; a head whose output already exists is skipped, so a stopped run resumes.
// It spends seat or key usage, so it refuses to start without --yes-spend.
//
// Each head is replayed in its own repository holding only that head and its base (checkout.mjs): no later fix and
// no evaluation set to read. The agent runs isolated from the operator's own setup (isolatedEnvironment): its own
// Codex home holding only a copy of the sign-in with the refresh token removed (as Code Spire does for seats, so a
// renewal can never rotate the operator's own sign-in), an empty gh config and an empty git config. Its transcript
// is audited (auditTranscript) and its answer checked (validateAnswer, shape only); a failing head records nothing and stays
// retryable. It never posts to a pull request.
import { execFileSync, spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { restrictedCheckout } from './checkout.mjs';
import { auditTranscript, extractJson, fillPrompt, isolatedEnvironment, needsOperatorCheck, validateAnswer } from './lib.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const SHORT_SHA = 7;

function argument(name, fallback) {
  const index = process.argv.indexOf(`--${name}`);
  return index > 0 ? process.argv[index + 1] : fallback;
}

const pr = Number(argument('pr'));
const run = argument('run', '1');
const tag = argument('tag');
if (!pr || !tag) throw new Error('Pass --pr <number> --tag <prompt tag> [--run <n>].');
if (!process.argv.includes('--yes-spend')) {
  throw new Error('A replay spends seat or key usage. Add --yes-spend once the operator has agreed.');
}
const model = argument('model', 'gpt-6-astra');
const effort = argument('effort', 'high');
const onlyHead = argument('head');
const [owner, name] = argument('repo', 'artyomsv/code-spire').split('/');

function writeInputs(work) {
  const inputs = join(work, 'inputs');
  mkdirSync(inputs);
  const pull = JSON.parse(execFileSync('gh', ['pr', 'view', String(pr), '--repo', `${owner}/${name}`, '--json', 'title,body'], { encoding: 'utf8' }));
  // Title and body only, the same for every prompt version: linked issues and documents are not gathered here.
  writeFileSync(join(inputs, 'context.md'),
    `BEGIN_UNTRUSTED_DATA\nTitle: ${pull.title}\n\n${pull.body ?? ''}\nEND_UNTRUSTED_DATA\n`);
  return inputs;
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

function codexArguments(lastMessage) {
  // The isolated home has no config.toml: name the read-only run's policy here. On Windows the read-only sandbox
  // runs unelevated: the elevated mode needs a one-time admin setup per Codex home, which an isolated home lacks.
  const args = ['exec', '--sandbox', 'read-only', '--skip-git-repo-check', '--output-last-message', lastMessage,
    '--model', model, '-c', `model_reasoning_effort="${effort}"`, '-c', 'approval_policy="never"'];
  if (process.platform === 'win32') args.push('-c', 'windows.sandbox="unelevated"');
  return [...args, '-'];
}

/** Runs one head; returns the answer, or the reason it does not count. The transcript is kept either way. */
function replayHead({ checkout, inputs, source, head, prompt, env, transcriptFile }) {
  const lastMessage = join(dirname(checkout), `last-message-${head.slice(0, SHORT_SHA)}.txt`);
  // codex exec prints its progress (the commands it ran) on stderr and the final message on stdout; keep both.
  const result = spawnSync('codex', codexArguments(lastMessage), { cwd: checkout, input: prompt, env, encoding: 'utf8',
    maxBuffer: 256 * 1024 * 1024 });
  writeFileSync(transcriptFile, `${result.stderr}\n--- final message ---\n${result.stdout}`);
  if (result.status !== 0) return { problems: [`codex exited ${result.status}`] };
  const audit = auditTranscript(result.stderr, [checkout, inputs], [source]);
  if (audit.length > 0) return { problems: audit };
  const answer = existsSync(lastMessage) ? extractJson(readFileSync(lastMessage, 'utf8')) : null;
  const invalid = validateAnswer(answer);
  return invalid.length > 0 ? { problems: invalid } : { answer };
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
const sourceDir = mkdtempSync(join(tmpdir(), `review-eval-src-${pr}-`));
const sandboxDir = mkdtempSync(join(tmpdir(), `review-eval-home-${pr}-`));
let failed = 0;
try {
  const env = isolatedEnvironment(process.env, isolation(sandboxDir));
  const source = join(sourceDir, 'repo.git');
  execFileSync('git', ['clone', '--quiet', '--bare', `https://github.com/${owner}/${name}.git`, source]);
  execFileSync('git', ['-C', source, 'fetch', '--quiet', 'origin', ...set.heads, set.base]);
  const inputs = writeInputs(work);
  for (const head of pending) {
    const short = head.slice(0, SHORT_SHA);
    const checkout = join(work, `head-${short}`);
    restrictedCheckout({ source, head, base: set.base, baseName: set.baseRefName, dir: checkout });
    const prompt = fillPrompt(template, { pr, workspace: owner, slug: name, head, target: set.baseRefName,
      inputsDir: inputs.replaceAll('\\', '/') });
    mkdirSync(dirname(outputOf(head)), { recursive: true });
    // Kept for audit (what the agent ran and read), never committed: runs/**/*.log is ignored.
    const transcriptFile = outputOf(head).replace(/\.json$/, '.log');
    const { answer, problems } = replayHead({ checkout, inputs, source, head, prompt, env, transcriptFile });
    rmSync(checkout, { recursive: true, force: true });
    if (problems) {
      failed += 1;
      console.error(`REPLAY-FAILED #${pr} ${short} run ${run}: ${problems.slice(0, 3).join('; ')} (transcript ${transcriptFile})`);
      continue;
    }
    writeFileSync(outputOf(head), `${JSON.stringify(answer, null, 2)}\n`);
    console.log(`#${pr} ${short} run ${run}: ${answer.findings.length} findings`);
    if (needsOperatorCheck(answer)) {
      // Kept, never discarded for its wording; score.mjs waits until a person removes this file (or both, to retry).
      writeFileSync(outputOf(head).replace(/\.json$/, '.check'), `${answer.summary}\n`);
      console.error(`REPLAY-CHECK #${pr} ${short} run ${run}: empty answer whose summary may be a refusal; read it, then `
        + `delete ${outputOf(head).replace(/\.json$/, '.check')} to keep it, or both files to replay the head.`);
    }
  }
  rmSync(work, { recursive: true, force: true });
} catch (error) {
  failed += 1;
  console.error(`REPLAY-FAILED #${pr} run ${run}: ${error.message.split('\n')[0]}. Work folder kept: ${work}`);
} finally {
  rmSync(sandboxDir, { recursive: true, force: true });
  rmSync(sourceDir, { recursive: true, force: true });
  process.exitCode = failed > 0 ? 1 : 0;
}
