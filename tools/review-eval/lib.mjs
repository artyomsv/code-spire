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

const NEW_SIDE = /^@@ -\d+(?:,\d+)? \+(\d+)(?:,(\d+))? @@/;

/** True when a hunk adds or changes `line` on the new side: the line is part of the change, not context. */
export function hunkAddsLine(unifiedDiff, line) {
  let next = null;
  for (const text of unifiedDiff.split(/\r?\n/)) {
    const header = NEW_SIDE.exec(text);
    if (header) {
      next = Number(header[1]);
      continue;
    }
    if (next === null || text.startsWith('-') || text.startsWith('\\')) continue;
    if (text.startsWith('+') && next === line) return true;
    next += 1;
  }
  return false;
}

/**
 * Pairs each ground-truth issue's findings with replay findings on the same path within `lines` lines. A finding
 * raised on a later round is compared at its line remapped to the first-reviewed head.
 */
export function candidateMatches(issues, issueFindings, replayFindings, lines) {
  const byId = new Map(issueFindings.map((finding) => [finding.id, finding]));
  const pairs = [];
  for (const issue of issues) {
    const anchors = issue.findingIds.map((id) => byId.get(id)).filter(Boolean);
    replayFindings.forEach((candidate, findingIndex) => {
      const isNear = anchors.some(
        (anchor) => anchor.path === candidate.path && Math.abs((anchor.firstHeadLine ?? anchor.line) - candidate.line) <= lines,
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
 * The issues a first-head replay can find: those with a finding that is present at the first-reviewed head. A
 * defect raised on a later round, in code the first head does not hold, is not counted as a miss.
 */
export function issuesInScope(set) {
  const present = new Set(set.findings.filter((finding) => finding.presentAtFirstHead).map((finding) => finding.id));
  // A person who checked the code decides over the line-text heuristic.
  return set.issues.filter((issue) => issue.inScope ?? issue.findingIds.some((id) => present.has(id)));
}

/** Mean recall over pull requests that have an in-scope issue, or null when none has one. */
export function meanRecall(results) {
  const scored = results.filter((result) => result.inScope > 0);
  if (scored.length === 0) return null;
  return scored.reduce((sum, result) => sum + result.recall, 0) / scored.length;
}

/**
 * Scores one replay. recall: share of in-scope ground-truth issues matched. rejectedShare: share of the replay's
 * findings that match a finding people rejected.
 */
export function score(set, matches, findingCount) {
  const issues = issuesInScope(set);
  const matchedIssues = new Set(matches.matched.map((pair) => pair.issueId));
  const isMatched = (issue) => matchedIssues.has(issue.id);
  const recall = issues.length === 0 ? 0 : issues.filter(isMatched).length / issues.length;
  const recallByClass = {};
  for (const issueClass of new Set(issues.map((issue) => issue.class))) {
    const inClass = issues.filter((issue) => issue.class === issueClass);
    recallByClass[issueClass] = inClass.filter(isMatched).length / inClass.length;
  }
  const rejectedShare = findingCount === 0 ? 0 : matches.rejectedFindingIndexes.length / findingCount;
  return { recall, recallByClass, rejectedShare, findings: findingCount, inScope: issues.length };
}

/**
 * Whether the cited lines changed after the finding. A file gone at the merged head is null (unclear): git reports
 * its deletion as a hunk over every line, which would otherwise read as a fix.
 */
export function touchedAfter({ existsAtMergedHead, diff, line, slack }) {
  if (!existsAtMergedHead) return null;
  return hunkTouches(diff, line, slack);
}

const MIN_DISTINCT_CHARACTERS = 12;

/**
 * Where a cited line's text (trimmed) is in a file: the 1-based line of the copy nearest `nearLine`, or null. A line
 * shorter than MIN_DISTINCT_CHARACTERS, or with no letter or digit, matches almost anywhere and proves nothing, so it
 * is never located.
 */
export function locateLine(lineText, fileText, nearLine) {
  const wanted = (lineText ?? '').trim();
  if (wanted.length < MIN_DISTINCT_CHARACTERS || !/[A-Za-z0-9]/.test(wanted)) return null;
  let nearest = null;
  fileText.split(/\r?\n/).forEach((candidate, index) => {
    if (candidate.trim() !== wanted) return;
    const line = index + 1;
    if (nearest === null || Math.abs(line - nearLine) < Math.abs(nearest - nearLine)) nearest = line;
  });
  return nearest;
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
