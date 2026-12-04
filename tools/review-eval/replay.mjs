// Replays the review prompt on every reviewed head of one pull request with the Codex CLI, inside a container.
// Usage: node tools/review-eval/replay.mjs --pr 485 --run 1 --tag baseline --yes-spend
//          [--head <sha>] [--model gpt-6-astra] [--effort high] [--image ghcr.io/artyomsv/spire-agent-codex:0.1.4]
// One replay per head in the set's "heads"; a head whose output already exists is skipped, so a stopped run resumes.
// It spends seat or key usage, so it refuses to start without --yes-spend.
//
// What the agent can see: each head runs in its own repository holding only that head and its base (checkout.mjs),
// mounted into a container of the product's own Codex agent image together with the inputs and a Codex home holding
// only a copy of the sign-in with the refresh token removed (as Code Spire does for seats, so a renewal can never
// rotate the operator's own sign-in). The container is the filesystem boundary: no host folder, no forge token.
// Its transcript is audited (auditTranscript) and its answer checked (validateAnswer, shape only); a failing head
// records nothing and stays retryable. It never posts to a pull request.
import { execFileSync, spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { restrictedCheckout } from './checkout.mjs';
import {
  auditTranscript, containerArguments, egressProxyConfig, extractJson, fillPrompt, modelHosts, recordAnswer, ruleFileName,
  ruleInput, validateAnswer,
} from './lib.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const SHORT_SHA = 7;
const CONTAINER_ROOTS = ['/workspace', '/inputs'];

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
const image = argument('image', 'ghcr.io/artyomsv/spire-agent-codex:0.1.4');
const egressImage = argument('egress-image', 'ghcr.io/artyomsv/spire-egress-proxy:0.1.4');
// Docker Desktop on Windows maps bind-mount ownership itself; elsewhere the container runs as the host user.
const hostUser = process.platform !== 'win32' && process.getuid ? `${process.getuid()}:${process.getgid()}` : null;

function docker(args) {
  return execFileSync('docker', args, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
}

/**
 * An internal network whose only member with a way out is an egress proxy that allows the model's hosts. A step that
 * fails removes what the earlier steps made, then rethrows.
 */
function startEgress(id, hosts) {
  const egress = { network: `review-eval-net-${id}`, proxy: `review-eval-egress-${id}` };
  try {
    docker(['network', 'create', '--internal', egress.network]);
    const { conf, filter } = egressProxyConfig(hosts);
    docker(['run', '-d', '--name', egress.proxy, '--read-only', '--tmpfs', '/tmp', '-e', `SPIRE_EGRESS_CONF=${conf}`,
      '-e', `SPIRE_EGRESS_FILTER=${filter}`, egressImage]);
    docker(['network', 'connect', egress.network, egress.proxy]);
    return egress;
  } catch (error) {
    stopEgress(egress);
    throw error;
  }
}

/** Removes the proxy and the network; a part that does not exist is fine, one that cannot be removed is named. */
function stopEgress({ network, proxy }) {
  for (const args of [['rm', '-f', proxy], ['network', 'rm', network]]) {
    try {
      docker(args);
    } catch (error) {
      if (!/No such|not found/i.test(String(error.stderr ?? ''))) {
        console.error(`Could not run docker ${args.join(' ')}; remove it by hand.`);
      }
    }
  }
}
const onlyHead = argument('head');
const [owner, name] = argument('repo', 'artyomsv/code-spire').split('/');

function writeInputs(work, source, base) {
  const inputs = join(work, 'inputs');
  mkdirSync(inputs);
  const pull = JSON.parse(execFileSync('gh', ['pr', 'view', String(pr), '--repo', `${owner}/${name}`, '--json',
    'title,body'], { encoding: 'utf8' }));
  // Title and body only, the same for every prompt version: linked issues and documents are not gathered here.
  writeFileSync(join(inputs, 'context.md'),
    `BEGIN_UNTRUSTED_DATA\nTitle: ${pull.title}\n\n${pull.body ?? ''}\nEND_UNTRUSTED_DATA\n`);
  writeRuleInputs(inputs, source, base);
  return inputs;
}

/**
 * The rule files as of the pull request's base commit, written as the product writes them (/inputs/rules-*.md).
 * Every .codespire.d/ file is written, with no path selection, so the inputs stay the same for every head and every
 * prompt version.
 */
function writeRuleInputs(inputs, source, base) {
  const git = (args) => execFileSync('git', ['-C', source, ...args], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] });
  const names = [];
  try {
    git(['cat-file', '-e', `${base}:.codespire`]);
    names.push('.codespire');
  } catch {
    // no .codespire at the base: nothing to write for it
  }
  try {
    names.push(...git(['ls-tree', '--name-only', base, '.codespire.d/']).split('\n')
      .filter((file) => file.toLowerCase().endsWith('.md')).sort());
  } catch {
    // no .codespire.d/ at the base
  }
  const taken = new Set();
  for (const file of names) {
    writeFileSync(join(inputs, ruleFileName(file, taken)), ruleInput(file, git(['show', `${base}:${file}`])));
  }
}

/**
 * A Codex home for the container holding only a sign-in copy with no refresh token, and the model hosts that kind
 * of sign-in reaches (a seat: chatgpt.com; a key: api.openai.com).
 */
function codexHomeIn(sandboxDir) {
  const codexHome = join(sandboxDir, 'codex-home');
  mkdirSync(codexHome);
  const ownHome = process.env.CODEX_HOME ?? join(homedir(), '.codex');
  const auth = JSON.parse(readFileSync(join(ownHome, 'auth.json'), 'utf8'));
  const hosts = modelHosts(auth);
  if (auth.tokens) auth.tokens.refresh_token = '';
  writeFileSync(join(codexHome, 'auth.json'), JSON.stringify(auth), { mode: 0o600 });
  return { codexHome, hosts };
}

/** Runs one head; returns the answer, or the reason it does not count. The transcript is kept either way. */
function replayHead({ checkout, inputs, codexHome, egress, prompt, transcriptFile }) {
  const outDir = `${checkout}-out`;
  mkdirSync(outDir);
  const args = containerArguments({ image, checkout, inputs, codexHome, outDir, model, effort, ...egress,
    user: hostUser });
  // codex exec prints its progress (the commands it ran) on stderr and the final message on stdout; keep both.
  const result = spawnSync('docker', args, { input: prompt, encoding: 'utf8', maxBuffer: 256 * 1024 * 1024 });
  writeFileSync(transcriptFile, `${result.stderr}\n--- final message ---\n${result.stdout}`);
  const lastMessage = join(outDir, 'last-message.txt');
  try {
    if (result.status !== 0) return { problems: [`the container exited ${result.status}`] };
    const audit = auditTranscript(result.stderr, CONTAINER_ROOTS, []);
    if (audit.length > 0) return { problems: audit };
    const answer = existsSync(lastMessage) ? extractJson(readFileSync(lastMessage, 'utf8')) : null;
    const invalid = validateAnswer(answer);
    return invalid.length > 0 ? { problems: invalid } : { answer };
  } finally {
    rmSync(outDir, { recursive: true, force: true });
  }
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
let egress = null;
try {
  const { codexHome, hosts } = codexHomeIn(sandboxDir);
  egress = startEgress(`${pr}-${process.pid}`, hosts);
  const source = join(sourceDir, 'repo.git');
  execFileSync('git', ['clone', '--quiet', '--bare', `https://github.com/${owner}/${name}.git`, source]);
  execFileSync('git', ['-C', source, 'fetch', '--quiet', 'origin', ...set.heads, set.base]);
  const inputs = writeInputs(work, source, set.base);
  for (const head of pending) {
    const short = head.slice(0, SHORT_SHA);
    const checkout = join(work, `head-${short}`);
    restrictedCheckout({ source, head, base: set.base, baseName: set.baseRefName, dir: checkout });
    // The container mounts the inputs at /inputs, as the product's review unit does.
    const prompt = fillPrompt(template, { pr, workspace: owner, slug: name, head, target: set.baseRefName,
      inputsDir: '/inputs' });
    mkdirSync(dirname(outputOf(head)), { recursive: true });
    // Kept for audit (what the agent ran and read), never committed: runs/**/*.log is ignored.
    const transcriptFile = outputOf(head).replace(/\.json$/, '.log');
    const { answer, problems } = replayHead({ checkout, inputs, codexHome, egress, prompt, transcriptFile });
    rmSync(checkout, { recursive: true, force: true });
    if (problems) {
      failed += 1;
      console.error(`REPLAY-FAILED #${pr} ${short} run ${run}: ${problems.slice(0, 3).join('; ')} (transcript ${transcriptFile})`);
      continue;
    }
    const checkFile = recordAnswer({ outputFile: outputOf(head), answer, write: writeFileSync });
    console.log(`#${pr} ${short} run ${run}: ${answer.findings.length} findings`);
    if (checkFile) {
      console.error(`REPLAY-CHECK #${pr} ${short} run ${run}: empty answer whose summary may be a refusal; read it, then `
        + `delete ${checkFile} to keep it, or both files to replay the head.`);
    }
  }
  rmSync(work, { recursive: true, force: true });
} catch (error) {
  failed += 1;
  console.error(`REPLAY-FAILED #${pr} run ${run}: ${error.message.split('\n')[0]}. Work folder kept: ${work}`);
} finally {
  if (egress) stopEgress(egress);
  rmSync(sandboxDir, { recursive: true, force: true });
  rmSync(sourceDir, { recursive: true, force: true });
  process.exitCode = failed > 0 ? 1 : 0;
}
