// Collects mole's and beaver's inline findings on one merged pull request and labels each from its history.
// Usage: node tools/review-eval/collect.mjs --pr 485 [--repo artyomsv/code-spire]
// Reads only (gh and git). Writes tools/review-eval/set/<pr>.json with "issues": [] for a person to fill.
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { headline, hunkAddsLine, labelFinding, locateLine, touchedAfter } from './lib.mjs';

const BOTS = new Set(['code-spire-mole', 'code-spire-beaver']);
const LINE_SLACK = 3;
const HERE = dirname(fileURLToPath(import.meta.url));

function argument(name, fallback) {
  const index = process.argv.indexOf(`--${name}`);
  return index > 0 ? process.argv[index + 1] : fallback;
}

function gh(args) {
  return execFileSync('gh', args, { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 });
}

const QUERY = `query($owner:String!,$name:String!,$pr:Int!,$after:String){repository(owner:$owner,name:$name){
  pullRequest(number:$pr){ baseRefName baseRefOid headRefOid mergeCommit{oid}
    reviews(first:100){nodes{author{login} commit{oid} submittedAt}}
    reviewThreads(first:100,after:$after){pageInfo{hasNextPage endCursor}
      nodes{isResolved path originalLine url:comments(first:1){nodes{url}}
        comments(first:50){nodes{author{login} body originalCommit{oid}}}}}}}}`;

function readPullRequest(owner, name, pr) {
  let after = null;
  let pull = null;
  const threads = [];
  do {
    const args = ['api', 'graphql', '-f', `query=${QUERY}`, '-F', `owner=${owner}`, '-F', `name=${name}`, '-F', `pr=${pr}`];
    if (after) args.push('-F', `after=${after}`);
    pull = JSON.parse(gh(args)).data.repository.pullRequest;
    threads.push(...pull.reviewThreads.nodes);
    after = pull.reviewThreads.pageInfo.hasNextPage ? pull.reviewThreads.pageInfo.endCursor : null;
  } while (after);
  return { pull, threads };
}

function git(args) {
  return execFileSync('git', args, { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024, stdio: ['ignore', 'pipe', 'ignore'] });
}

function fileAt(commit, path) {
  try {
    return git(['show', `${commit}:${path}`]);
  } catch {
    return null;
  }
}

function touchedSince(commit, mergedHead, path, line) {
  try {
    const diff = git(['diff', '--unified=0', commit, mergedHead, '--', path]);
    return touchedAfter({ existsAtMergedHead: fileAt(mergedHead, path) !== null, diff, line, slack: LINE_SLACK });
  } catch {
    return null;
  }
}

/**
 * The finding's line at the first-reviewed head, or null when a first-head replay could not make it. Raised on that
 * head, it keeps its line; raised later, its cited line's distinctive text must be in that file there, on a line the
 * first head's change adds. A heuristic still: a person may set `inScope` on an issue to decide.
 */
function lineAtFirstHead(heads, commit, path, line) {
  if (line == null) return null;
  if (commit === heads.first) return line;
  const atFirstHead = fileAt(heads.first, path);
  const atFinding = fileAt(commit, path);
  if (atFirstHead === null || atFinding === null) return null;
  const located = locateLine(atFinding.split(/\r?\n/)[line - 1], atFirstHead, line);
  if (located === null) return null;
  const change = git(['diff', '--unified=0', heads.mergeBase, heads.first, '--', path]);
  return hunkAddsLine(change, located) ? located : null;
}

function firstBotReviewCommit(reviews) {
  const botReviews = reviews.filter((review) => BOTS.has(review.author?.login) && review.commit?.oid);
  botReviews.sort((a, b) => a.submittedAt.localeCompare(b.submittedAt));
  return botReviews[0]?.commit.oid ?? null;
}

function toFinding(thread, index, heads) {
  const [first, ...later] = thread.comments.nodes;
  const bot = first.author.login.replace('code-spire-', '');
  const { severity, title } = headline(first.body);
  const touched = thread.originalLine == null
    ? null
    : touchedSince(first.originalCommit.oid, heads.merged, thread.path, thread.originalLine);
  const firstHeadLine = lineAtFirstHead(heads, first.originalCommit.oid, thread.path, thread.originalLine);
  const replied = later.some((comment) => comment.author?.login !== first.author.login);
  return {
    id: `F${index + 1}`, bot, path: thread.path, line: thread.originalLine, commit: first.originalCommit.oid,
    firstHeadLine, presentAtFirstHead: firstHeadLine !== null, severity, title,
    label: labelFinding({ resolved: thread.isResolved, replied, touched }),
    threadUrl: thread.url.nodes[0]?.url ?? null,
  };
}

const pr = Number(argument('pr'));
const [owner, name] = argument('repo', 'artyomsv/code-spire').split('/');
if (!pr) throw new Error('Pass --pr <number> of a merged pull request.');

const { pull, threads } = readPullRequest(owner, name, pr);
const mergedHead = pull.headRefOid;
git(['fetch', '--quiet', 'origin', mergedHead, pull.baseRefOid]);
const botThreads = threads.filter((thread) => BOTS.has(thread.comments.nodes[0]?.author?.login));
const firstReviewedHead = firstBotReviewCommit(pull.reviews.nodes);
const heads = {
  first: firstReviewedHead, merged: mergedHead,
  mergeBase: git(['merge-base', pull.baseRefOid, firstReviewedHead]).trim(),
};
const out = join(HERE, 'set', `${pr}.json`);
// Re-collecting keeps the hand-made grouping: finding ids follow thread order, which does not change.
const previousIssues = existsSync(out) ? JSON.parse(readFileSync(out, 'utf8')).issues : [];
const set = {
  pr, baseRefName: pull.baseRefName, base: pull.baseRefOid, firstReviewedHead, mergedHead,
  findings: botThreads.map((thread, index) => toFinding(thread, index, heads)),
  issues: previousIssues,
};
mkdirSync(dirname(out), { recursive: true });
writeFileSync(out, `${JSON.stringify(set, null, 2)}\n`);
const counts = set.findings.reduce((acc, finding) => ({ ...acc, [finding.label]: (acc[finding.label] ?? 0) + 1 }), {});
console.log(`#${pr}: ${set.findings.length} findings ${JSON.stringify(counts)} -> ${out}`);
