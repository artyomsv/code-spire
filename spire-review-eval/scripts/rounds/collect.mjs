// Collects mole's rounds on pull requests into one JSON per pull request: every Code Spire review (any state), its
// whole body, and mole's threads with their replies. The files quote private code: data/ is git-ignored.
// Usage: node collect.mjs owner/repo#123 [owner/repo#456 ...]  -> data/<owner>_<repo>_<n>.json
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { MOLE, isRound, severities } from './lib.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const gh = (args) => JSON.parse(execFileSync('gh', args, { encoding: 'utf8', maxBuffer: 256 << 20 }));
const pages = (path) => gh(['api', '--paginate', '--slurp', `${path}${path.includes('?') ? '&' : '?'}per_page=100`]).flat();

function threads(owner, repo, n) {
  const out = [];
  let after = null;
  for (;;) {
    const q = `query($o:String!,$r:String!,$n:Int!,$a:String){repository(owner:$o,name:$r){pullRequest(number:$n){
      reviewThreads(first:50,after:$a){pageInfo{hasNextPage endCursor} nodes{isResolved isOutdated path line originalLine
        comments(first:50){nodes{author{login} createdAt body pullRequestReview{databaseId}}}}}}}}`;
    const args = ['api', 'graphql', '-f', `query=${q}`, '-F', `o=${owner}`, '-F', `r=${repo}`, '-F', `n=${n}`];
    if (after) args.push('-F', `a=${after}`);
    const t = gh(args).data.repository.pullRequest.reviewThreads;
    out.push(...t.nodes);
    if (!t.pageInfo.hasNextPage) return out;
    after = t.pageInfo.endCursor;
  }
}

for (const ref of process.argv.slice(2)) {
  const m = ref.match(/^([^/]+)\/([^#]+)#(\d+)$/);
  if (!m) throw new Error(`not owner/repo#N: ${ref}`);
  const [, owner, repo, n] = m;
  const pr = gh(['pr', 'view', n, '-R', `${owner}/${repo}`, '--json',
    'title,state,author,additions,deletions,changedFiles,createdAt,mergedAt,headRefOid']);
  const rounds = pages(`repos/${owner}/${repo}/pulls/${n}/reviews`)
    .filter((r) => r.user?.login === MOLE && isRound(r))
    .map((r) => ({ id: r.id, at: r.submitted_at, state: r.state, head: r.commit_id, body: r.body }));
  const ts = threads(owner, repo, Number(n)).filter((t) => t.comments.nodes[0]?.author?.login === MOLE).map((t) => {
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
