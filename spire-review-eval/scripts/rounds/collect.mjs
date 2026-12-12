// Collects mole's rounds on pull requests into one JSON per pull request: every Code Spire review (any state), its
// whole body, and mole's threads with their replies. The files quote private code: data/ is git-ignored.
// Usage: node collect.mjs owner/repo#123 [owner/repo#456 ...]  -> data/<owner>_<repo>_<n>.json
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gh, pages, reviewThreads } from './forge.mjs';
import { MOLE, isRound, parseRef, severities } from './lib.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const THREAD = `isResolved isOutdated path line originalLine
  comments(first:50){nodes{author{login} createdAt body pullRequestReview{databaseId}}}`;

for (const ref of process.argv.slice(2)) {
  const { owner, repo, n } = parseRef(ref);
  const pr = gh(['pr', 'view', String(n), '-R', `${owner}/${repo}`, '--json',
    'title,state,author,additions,deletions,changedFiles,createdAt,mergedAt,headRefOid']);
  // The state each dismissed review had: the review list says only DISMISSED.
  const dismissedAs = new Map(pages(`repos/${owner}/${repo}/issues/${n}/timeline`)
    .filter((e) => e.event === 'review_dismissed' && e.dismissed_review?.review_id != null)
    .map((e) => [e.dismissed_review.review_id, String(e.dismissed_review.state ?? '').toUpperCase() || null]));
  const rounds = pages(`repos/${owner}/${repo}/pulls/${n}/reviews`)
    .filter((r) => r.user?.login === MOLE && isRound(r))
    .map((r) => ({
      id: r.id, at: r.submitted_at, state: r.state, dismissedAs: dismissedAs.get(r.id) ?? null, head: r.commit_id,
      body: r.body,
    }));
  const ts = reviewThreads(owner, repo, n, THREAD).filter((t) => t.comments.nodes[0]?.author?.login === MOLE).map((t) => {
    const [root, ...rest] = t.comments.nodes;
    return {
      path: t.path, line: t.line, originalLine: t.originalLine, resolved: t.isResolved, outdated: t.isOutdated,
      at: root.createdAt, reviewId: root.pullRequestReview?.databaseId ?? null,
      severities: severities(root.body), text: root.body,
      replies: rest.map((c) => ({ by: c.author?.login, at: c.createdAt, text: c.body })),
    };
  });
  const data = { ref, pr: { ...pr, author: pr.author?.login }, rounds, threads: ts };
  mkdirSync(join(HERE, 'data'), { recursive: true });
  writeFileSync(join(HERE, 'data', `${owner}_${repo}_${n}.json`), JSON.stringify(data, null, 1));
  console.log(`${ref}\trounds=${rounds.length}\tthreads=${ts.length}\tstate=${pr.state}`);
}
