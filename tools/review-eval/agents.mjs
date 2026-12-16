// The per-agent replay (review agents, increment 3): one harness run per built-in agent on every head, scored as the
// union of the agents' answers. Pure helpers for replay.mjs and score.mjs; the product's merge is not run here.

/** The built-in agents, in the product's order (AgentPrompts.BUILT_IN_ORDER). */
export const BUILT_IN_AGENTS = ['security', 'correctness', 'rules', 'tests'];

/** The agents a --agents value names: known built-ins only, each once, in the product's order. */
export function parseAgents(value) {
  const names = String(value ?? '').split(',').map((name) => name.trim()).filter(Boolean);
  const unknown = names.filter((name) => !BUILT_IN_AGENTS.includes(name));
  if (names.length === 0 || unknown.length > 0) {
    throw new Error(`--agents takes built-in agents (${BUILT_IN_AGENTS.join(', ')}), not ${unknown.join(', ') || 'nothing'}.`);
  }
  return BUILT_IN_AGENTS.filter((name) => names.includes(name));
}

/** One agent's answer file for a head: <pr>-<head7>-<run>@<agent>.json. */
export function agentOutputName(pr, head, run, agent) {
  return `${pr}-${head.slice(0, 7)}-${run}@${agent}.json`;
}

/**
 * Why a per-agent replay may not start: --max-runs missing, or more runs pending than the operator agreed to.
 * Null when it may. Every run spends seat or key usage, so the count is agreed before the first one.
 */
export function runCountRefusal(pendingRuns, maxRuns) {
  if (!Number.isInteger(maxRuns) || maxRuns < 1) {
    return 'A per-agent replay needs --max-runs <n>: the number of runs the operator agreed to.';
  }
  return pendingRuns > maxRuns
    ? `${pendingRuns} runs are pending, more than --max-runs ${maxRuns}; agree to the count, or replay fewer heads.`
    : null;
}

/**
 * A head's answer as the union of its agents' answers, each finding tagged with the agent whose run reported it (as
 * the product sets the tag in code). `answers` is [{ agent, answer }] in the product's order.
 */
export function unionOfAgents(answers) {
  return {
    summary: answers.map(({ agent, answer }) => `${agent}: ${answer.summary ?? ''}`).join('\n'),
    findings: answers.flatMap(({ agent, answer }) => answer.findings.map((finding) => ({ ...finding, agent }))),
  };
}

function range(finding) {
  const start = Number(finding.line);
  const end = Number(finding.endLine ?? finding.line);
  return [Math.min(start, end), Math.max(start, end)];
}

/**
 * FindingMerge.sameDefect, ported: the same path, overlapping line ranges, and the same category or the same rule
 * (neither null). A port can drift from the product; FindingMergeTest's cases are repeated in agents.test.mjs.
 */
export function sameDefect(a, b) {
  if (a.path !== b.path || !Number.isFinite(Number(a.line)) || !Number.isFinite(Number(b.line))) return false;
  const [aStart, aEnd] = range(a);
  const [bStart, bEnd] = range(b);
  if (aStart > bEnd || bStart > aEnd) return false;
  const category = (value) => (value == null ? null : String(value).toUpperCase());
  const sameCategory = category(a.category) !== null && category(a.category) === category(b.category);
  const sameRule = a.rule != null && a.rule === b.rule;
  return sameCategory || sameRule;
}

/** How many findings the product's merge would post: groups of findings connected by sameDefect. */
export function dedupedCount(findings) {
  const groups = [];
  for (const finding of findings) {
    const joined = [finding];
    for (let i = groups.length - 1; i >= 0; i -= 1) {
      if (groups[i].some((member) => sameDefect(member, finding))) joined.push(...groups.splice(i, 1)[0]);
    }
    groups.push(joined);
  }
  return groups.length;
}

/** The token count codex prints at the end of a run ("tokens used" and a number), or null when it is not there. */
export function tokensUsed(transcript) {
  const match = /tokens used\s*:?\s*([\d,]+)/i.exec(transcript ?? '');
  return match ? Number(match[1].replaceAll(',', '')) : null;
}
