// The later-head rule: an issue raised on head H also counts as found on a later head H' of the same pull request when
// a person matched a finding of H' to it (a match file's "laterMatched") and the issue's cited lines are unchanged
// from H to H'. Each head is a fresh first review, so a defect left in place is still there to be found.
import { execFileSync } from 'node:child_process';
import { hunkTouches, issuesAtHead, recallOf, scorePullRequest, shiftedLine } from './lib.mjs';

/** The lines around a cited line that must be unchanged, the same slack the set's fixed label uses. */
export const UNCHANGED_SLACK_LINES = 3;

/** The position of each head in review order. */
function headOrder(set) {
  return new Map(set.heads.map((head, index) => [head, index]));
}

/**
 * The anchors (set findings) of an issue raised on a head before `head`, so the issue may be credited at `head`.
 * An issue raised on `head` itself is the strict rule's, never this one's.
 */
export function earlierAnchors(set, issue, head) {
  const order = headOrder(set);
  const at = order.get(head);
  if (at === undefined) return [];
  const byId = new Map(set.findings.map((finding) => [finding.id, finding]));
  const anchors = issue.findingIds.map((id) => byId.get(id)).filter(Boolean);
  if (anchors.some((anchor) => anchor.commit === head)) return [];
  return anchors.filter((anchor) => order.has(anchor.commit) && order.get(anchor.commit) < at);
}

/** The issues `head` may be credited with under the later-head rule: raised only on earlier heads. */
export function laterIssues(set, head) {
  return set.issues.filter((issue) => earlierAnchors(set, issue, head).length > 0);
}

/**
 * Pairs a later head's replay findings with issues raised on earlier heads, by the README's file rule: the same path,
 * within `lines` lines of an earlier anchor. A candidate only: a person confirms it, and the lines must be unchanged.
 * `lineAt(from, to, path, line)` moves an anchor's line into the later head's coordinates, so code added or removed
 * above an unchanged defect does not push its finding out of the window; null (the line changed or git cannot say)
 * keeps the anchor's own line, and the unchanged check then decides.
 */
export function laterCandidates(set, head, replayFindings, lines, lineAt = (from, to, path, line) => line) {
  const pairs = [];
  for (const issue of laterIssues(set, head)) {
    const anchors = earlierAnchors(set, issue, head)
      .map((anchor) => ({ anchor, line: lineAt(anchor.commit, head, anchor.path, anchor.line) ?? anchor.line }));
    replayFindings.forEach((candidate, findingIndex) => {
      const near = anchors
        .filter(({ anchor, line }) => anchor.path === candidate.path && Math.abs(line - candidate.line) <= lines)
        .map(({ anchor }) => anchor);
      if (near.length > 0) pairs.push({ issueId: issue.id, findingIndex, anchors: near });
    });
  }
  return pairs;
}

/** Why a match file's "laterMatched" does not fit its head, or [] when it fits or is absent. */
export function validateLaterMatches(set, head, matches, findingCount) {
  if (matches?.laterMatched === undefined) return [];
  if (!Array.isArray(matches.laterMatched)) return ['"laterMatched" is not an array'];
  const eligible = new Set(laterIssues(set, head).map((issue) => issue.id));
  const errors = [];
  for (const pair of matches.laterMatched) {
    if (!eligible.has(pair.issueId)) errors.push(`later match ${pair.issueId}: not an issue raised only on an earlier head`);
    if (!Number.isInteger(pair.findingIndex) || pair.findingIndex < 0 || pair.findingIndex >= findingCount) {
      errors.push(`later match ${pair.issueId}: findingIndex ${pair.findingIndex} is not a finding of this replay `
        + `(${findingCount} findings)`);
    }
  }
  return errors;
}

/**
 * Scores one run under the later-head rule. The strict rule's found issues stand; a "laterMatched" pair adds its issue
 * when `unchanged(anchor.commit, head, anchor.path, anchor.line)` is true for any earlier anchor. A pair whose lines
 * changed, or could not be read (null), adds nothing and is listed in `notCredited`.
 */
export function scoreWithLaterHeads(set, headRuns, unchanged) {
  const strict = scorePullRequest(set, headRuns);
  const found = new Set(headRuns.flatMap(({ head, matches }) => {
    const eligible = new Set(issuesAtHead(set, head).map((issue) => issue.id));
    return matches.matched.filter((pair) => eligible.has(pair.issueId)).map((pair) => pair.issueId);
  }));
  const notCredited = [];
  for (const { head, matches, findingCount } of headRuns) {
    const errors = validateLaterMatches(set, head, matches, findingCount);
    if (errors.length > 0) throw new Error(`#${set.pr ?? '?'} head ${head}: ${errors.join('; ')}`);
    for (const pair of matches.laterMatched ?? []) {
      const issue = set.issues.find((candidate) => candidate.id === pair.issueId);
      const results = earlierAnchors(set, issue, head)
        .map((anchor) => ({ anchor, same: unchanged(anchor.commit, head, anchor.path, anchor.line) }));
      if (results.some((result) => result.same === true)) found.add(pair.issueId);
      else notCredited.push({ head, issueId: pair.issueId, why: results.some((r) => r.same === null) ? 'unreadable' : 'changed' });    }
  }
  return { ...strict, ...recallOf(set.issues, found), notCredited };
}

/**
 * The git check of the later-head rule, on a repository holding the set's heads (the tool's own checkout by default):
 * true when `git diff --unified=0 <from> <to> -- <path>` has no hunk whose old side reaches within
 * UNCHANGED_SLACK_LINES of `line`. A deleted or renamed file is one hunk over every line, so it is changed. null when
 * git cannot answer (a commit missing from the repository); `missing` collects those commits for the caller to name.
 */
export function gitLinesUnchanged(repo, run = execFileSync) {
  const cache = new Map();
  const missing = new Set();
  const diffOf = (from, to, path) => {
    const key = `${from}|${to}|${path}`;
    if (!cache.has(key)) {
      try {
        cache.set(key, run('git', ['-C', repo, 'diff', '--no-ext-diff', '--no-color', '--unified=0', from, to, '--', path],
          { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }));
      } catch {
        cache.set(key, null);
        for (const commit of [from, to]) {
          try {
            run('git', ['-C', repo, 'cat-file', '-e', `${commit}^{commit}`], { stdio: 'ignore' });
          } catch {
            missing.add(commit);
          }
        }
      }
    }
    return cache.get(key);
  };
  const unchanged = (from, to, path, line) => {
    const diff = diffOf(from, to, path);
    return diff === null ? null : !hunkTouches(diff, line, UNCHANGED_SLACK_LINES);
  };
  /** The line's place at `to`, or null when it changed or git cannot answer. */
  const lineAt = (from, to, path, line) => {
    const diff = diffOf(from, to, path);
    return diff === null ? null : shiftedLine(diff, line, UNCHANGED_SLACK_LINES);
  };
  return { unchanged, lineAt, missing };
}
