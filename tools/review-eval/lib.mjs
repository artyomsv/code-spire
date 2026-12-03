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

/** Pairs each ground-truth issue's findings with replay findings on the same path within `lines` lines. */
export function candidateMatches(issues, issueFindings, replayFindings, lines) {
  const byId = new Map(issueFindings.map((finding) => [finding.id, finding]));
  const pairs = [];
  for (const issue of issues) {
    const anchors = issue.findingIds.map((id) => byId.get(id)).filter(Boolean);
    replayFindings.forEach((candidate, findingIndex) => {
      const isNear = anchors.some(
        (anchor) => anchor.path === candidate.path && Math.abs(anchor.line - candidate.line) <= lines,
      );
      if (isNear) pairs.push({ issueId: issue.id, findingIndex });
    });
  }
  return pairs;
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

/**
 * Scores one replay. recall: share of ground-truth issues matched. rejectedShare: share of the replay's
 * findings that match a finding people rejected.
 */
export function score(set, matches, findingCount) {
  const matchedIssues = new Set(matches.matched.map((pair) => pair.issueId));
  const recall = set.issues.length === 0 ? 0 : matchedIssues.size / set.issues.length;
  const recallByClass = {};
  for (const issueClass of new Set(set.issues.map((issue) => issue.class))) {
    const inClass = set.issues.filter((issue) => issue.class === issueClass);
    recallByClass[issueClass] = inClass.filter((issue) => matchedIssues.has(issue.id)).length / inClass.length;
  }
  const rejectedShare = findingCount === 0 ? 0 : matches.rejectedFindingIndexes.length / findingCount;
  return { recall, recallByClass, rejectedShare, findings: findingCount };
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
