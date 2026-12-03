// Pure helpers for the review evaluation tool. No I/O here, so node --test covers them in CI.

const LABELS = Object.freeze({ fixed: 'fixed', rejected: 'rejected', unclear: 'unclear' });

/**
 * Labels one bot finding from its thread and the code after it.
 * fixed: resolved and the cited lines changed later. rejected: resolved or answered, and the lines did not
 * change. unclear: anything else, including a file that is gone or unreadable (touched === null).
 */
export function labelFinding({ resolved, replied, touched }) {
  if (touched === null || touched === undefined) return LABELS.unclear;
  if (resolved && touched) return LABELS.fixed;
  if ((resolved || replied) && !touched) return LABELS.rejected;
  return LABELS.unclear;
}

const HUNK_HEADER = /^@@ -(\d+)(?:,(\d+))? \+\d+(?:,\d+)? @@/;

/** True when a hunk's old-side range overlaps [line - slack, line + slack]. */
export function hunkTouches(unifiedDiff, line, slack) {
  const low = line - slack;
  const high = line + slack;
  for (const text of unifiedDiff.split(/\r?\n/)) {
    const match = HUNK_HEADER.exec(text);
    if (!match) continue;
    const start = Number(match[1]);
    const count = match[2] === undefined ? 1 : Number(match[2]);
    const end = count === 0 ? start : start + count - 1;
    if (start <= high && end >= low) return true;
  }
  return false;
}

/**
 * Whether the cited lines changed after the finding. A file gone at the merged head is null (unclear): git reports
 * its deletion as a hunk over every line, which would otherwise read as a fix.
 */
export function touchedAfter({ existsAtMergedHead, diff, line, slack }) {
  if (!existsAtMergedHead) return null;
  return hunkTouches(diff, line, slack);
}

/**
 * The heads a replay runs on: every commit a finding was raised on, in the order the bots reviewed them. Each issue
 * is scored at the head its finding was raised on, where the defect is known to exist at that finding's own line.
 */
export function reviewedHeads(findings, reviewOrder) {
  const commits = new Set(findings.map((finding) => finding.commit));
  const ordered = reviewOrder.filter((commit, index) => commits.has(commit) && reviewOrder.indexOf(commit) === index);
  return [...ordered, ...[...commits].filter((commit) => !ordered.includes(commit))];
}

/** The issues a replay of `head` is scored on: those with a finding raised on that head. */
export function issuesAtHead(set, head) {
  const raisedHere = new Set(set.findings.filter((finding) => finding.commit === head).map((finding) => finding.id));
  return set.issues.filter((issue) => issue.findingIds.some((id) => raisedHere.has(id)));
}

/** Pairs a head's issues with replay findings on the same path within `lines` lines of a finding raised there. */
export function candidateMatches(set, head, replayFindings, lines) {
  const anchorsById = new Map(set.findings.filter((finding) => finding.commit === head).map((f) => [f.id, f]));
  const pairs = [];
  for (const issue of issuesAtHead(set, head)) {
    const anchors = issue.findingIds.map((id) => anchorsById.get(id)).filter(Boolean);
    replayFindings.forEach((candidate, findingIndex) => {
      const isNear = anchors.some(
        (anchor) => anchor.path === candidate.path && Math.abs(anchor.line - candidate.line) <= lines,
      );
      if (isNear) pairs.push({ issueId: issue.id, findingIndex });
    });
  }
  return pairs;
}

/**
 * Scores one run over every head of a pull request. An issue counts as found only when it is matched in the replay
 * of a head it was raised on. rejectedShare: the share of all replay findings that match a rejected finding.
 */
export function scorePullRequest(set, headRuns) {
  const found = new Set();
  for (const { head, matches } of headRuns) {
    const eligible = new Set(issuesAtHead(set, head).map((issue) => issue.id));
    matches.matched.filter((pair) => eligible.has(pair.issueId)).forEach((pair) => found.add(pair.issueId));
  }
  const isFound = (issue) => found.has(issue.id);
  const recall = set.issues.length === 0 ? 0 : set.issues.filter(isFound).length / set.issues.length;
  const recallByClass = {};
  for (const issueClass of new Set(set.issues.map((issue) => issue.class))) {
    const inClass = set.issues.filter((issue) => issue.class === issueClass);
    recallByClass[issueClass] = inClass.filter(isFound).length / inClass.length;
  }
  const findings = headRuns.reduce((sum, run) => sum + run.findingCount, 0);
  const rejected = headRuns.reduce((sum, run) => sum + run.matches.rejectedFindingIndexes.length, 0);
  return { recall, recallByClass, rejectedShare: findings === 0 ? 0 : rejected / findings, findings,
    issues: set.issues.length };
}

/** Mean recall over pull requests that have an issue, or null when none has one. */
export function meanRecall(results) {
  const scored = results.filter((result) => result.issues > 0);
  if (scored.length === 0) return null;
  return scored.reduce((sum, result) => sum + result.recall, 0) / scored.length;
}

const ARTIFACT_SENTENCE = 'Write your answer as the whole content of the file named by $SPIRE_ARTIFACT:';
const ARTIFACT_MAPPING = "'respond' means the file named by $SPIRE_ARTIFACT";

/**
 * Fills prompt.txt for a local replay. The run has no /inputs mount and no artifact file, so both are mapped:
 * the inputs folder to a local path, the artifact to the agent's final message. Held constant across prompt
 * versions, so it does not bias a comparison.
 */
export function fillPrompt(template, target) {
  return template
    .replaceAll('{{PR}}', String(target.pr))
    .replaceAll('{{WORKSPACE}}', target.workspace)
    .replaceAll('{{SLUG}}', target.slug)
    .replaceAll('{{HEAD}}', target.head)
    .replaceAll('{{TARGET}}', target.target)
    .replaceAll('/inputs/', `${target.inputsDir}/`)
    .replace(ARTIFACT_SENTENCE, 'Write your answer as your final message:')
    .replace(ARTIFACT_MAPPING, "'respond' means your final message");
}

const FORGE_TOKENS = ['GH_TOKEN', 'GITHUB_TOKEN', 'GH_ENTERPRISE_TOKEN', 'GITHUB_ENTERPRISE_TOKEN'];

/**
 * The environment a replay agent runs in. The operator's own Codex home (global instructions and skills), gh
 * sign-in and git credentials are replaced by empty ones, so the replay reviews like the product does and cannot
 * reach a forge. A copy, the caller's environment is not changed.
 */
export function isolatedEnvironment(baseEnv, { codexHome, ghConfig, gitConfig }) {
  const env = { ...baseEnv };
  for (const key of FORGE_TOKENS) delete env[key];
  env.CODEX_HOME = codexHome;
  env.GH_CONFIG_DIR = ghConfig;
  env.GIT_CONFIG_GLOBAL = gitConfig;
  env.GIT_CONFIG_NOSYSTEM = '1';
  return env;
}

/** Reads severity and title from a bot comment's first line, for either bot's format. */
export function headline(body) {
  const first = (body ?? '').split(/\r?\n/, 1)[0];
  const severity = /\b(BLOCKER|MAJOR|MINOR|INFO|NIT|HIGH|MEDIUM|LOW)\b/.exec(first)?.[1] ?? null;
  const title = first.includes('—') ? first.slice(first.indexOf('—') + 1).trim() : first.replace(/\*+/g, '').trim();
  return { severity, title };
}

/** The first JSON object in a model's final message, or null. */
export function extractJson(text) {
  const start = text.indexOf('{');
  const end = text.lastIndexOf('}');
  if (start < 0 || end <= start) return null;
  try {
    return JSON.parse(text.slice(start, end + 1));
  } catch {
    return null;
  }
}
