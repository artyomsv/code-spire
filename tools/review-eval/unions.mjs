// Review agents, increment 3: a head's answer as the union of its agents' answers, written for score.mjs --agents.
// A union and its hand-written match file belong to the inputs it was built from: the selected agents and each agent's
// answer. Both are stored in the union, and a union is reused only for the same inputs.
import { createHash } from 'node:crypto';
import { existsSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { dedupedCount, unionOfAgents } from './agents.mjs';

const AGENT_FILE = /^(\d+)-([0-9a-f]+)-(\d+)@([a-z]+)\.json$/;

function readJson(path) {
  return JSON.parse(readFileSync(path, 'utf8'));
}

/** What a union is built from: the agents in order and a hash of each agent's parsed answer (line endings aside). */
export function unionSources(answers) {
  const hash = (answer) => createHash('sha256').update(JSON.stringify(answer)).digest('hex');
  return {
    agents: answers.map(({ agent }) => agent),
    answers: Object.fromEntries(answers.map(({ agent, answer }) => [agent, hash(answer)])),
  };
}

/** True when a stored union's sources are these: the same agents, in order, with the same answers. */
export function sameSources(stored, sources) {
  return JSON.stringify(stored ?? null) === JSON.stringify(sources);
}

/** "<pr>-<head7>-<run>" -> Map(agent -> file), for the selected agents' answer files only. */
function agentFiles(runsDir, agents) {
  const groups = new Map();
  for (const file of readdirSync(runsDir)) {
    const parsed = AGENT_FILE.exec(file);
    if (!parsed || !agents.includes(parsed[4])) continue;
    const key = `${parsed[1]}-${parsed[2]}-${parsed[3]}`;
    groups.set(key, (groups.get(key) ?? new Map()).set(parsed[4], file));
  }
  return groups;
}

/** Writes a new union, or keeps one built from the same sources; otherwise why it may not be scored. */
function writeOrKeep(runsDir, key, union) {
  const unionName = `${key}.json`;
  const matchName = `${key}.matches.json`;
  const regenerate = `Delete ${unionName} and ${matchName}, run score.mjs again to regenerate the union, `
    + 'then match it again.';
  if (!existsSync(join(runsDir, unionName))) {
    if (existsSync(join(runsDir, matchName))) {
      return `${key}: ${matchName} has no union beside it, so it matched another one. ${regenerate}`;
    }
    writeFileSync(join(runsDir, unionName), `${JSON.stringify(union, null, 2)}\n`);
    return null;
  }
  if (sameSources(readJson(join(runsDir, unionName)).sources, union.sources)) return null;
  return `${key}: ${unionName} was built from other agents or other answers than `
    + `--agents ${union.sources.agents.join(',')}. ${regenerate}`;
}

/**
 * The union files of this selection that may be scored, after writing each new one. A head is waiting, and left out,
 * while any selected agent's file is missing or waits for a person (a .check file), whatever union it has from before.
 * Throws, naming each head, when an existing union or match file belongs to other inputs. Prints each agent's finding
 * count and tokens, and the union's raw and de-duplicated counts (sameDefect, ported from the product's merge).
 */
export function prepareAgentUnions(runsDir, agents, log = console.log) {
  const files = [];
  const refusals = [];
  for (const [key, byAgent] of agentFiles(runsDir, agents)) {
    const waiting = agents.filter((agent) => !byAgent.has(agent)
      || existsSync(join(runsDir, byAgent.get(agent).replace(/\.json$/, '.check'))));
    if (waiting.length > 0) {
      log(`${key}: agents ${waiting.join(', ')} not answered or not checked yet, not scored`);
      continue;
    }
    const answers = agents.map((agent) => ({ agent, answer: readJson(join(runsDir, byAgent.get(agent))) }));
    const union = { sources: unionSources(answers), ...unionOfAgents(answers) };
    log(`${key}: ${answers.map(({ agent, answer }) => `${agent} ${answer.findings.length} findings `
      + `${answer.usage?.tokens ?? '?'} tokens`).join('; ')}; union ${union.findings.length}, `
      + `${dedupedCount(union.findings)} after de-duplication`);
    const refusal = writeOrKeep(runsDir, key, union);
    if (refusal) refusals.push(refusal);
    else files.push(`${key}.json`);
  }
  if (refusals.length > 0) throw new Error(refusals.join('\n'));
  return files;
}
