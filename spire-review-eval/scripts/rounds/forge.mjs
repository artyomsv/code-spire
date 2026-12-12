// The forge reads shared by collect.mjs and delta.mjs: one `gh` call, the REST pager and the review-thread pager, so a
// fix to the paging reaches both (review of PR artyomsv/code-spire#540).
import { execFileSync } from 'node:child_process';

export const gh = (args) => JSON.parse(execFileSync('gh', args, { encoding: 'utf8', maxBuffer: 256 << 20 }));

/** Every item of a paged REST list. */
export const pages = (path) => gh(['api', '--paginate', '--slurp', `${path}${path.includes('?') ? '&' : '?'}per_page=100`]).flat();

/** Every review thread of a pull request; `nodeFields` is the GraphQL selection of one thread. */
export function reviewThreads(owner, repo, n, nodeFields) {
  const out = [];
  let after = null;
  for (;;) {
    const q = `query($o:String!,$r:String!,$n:Int!,$a:String){repository(owner:$o,name:$r){pullRequest(number:$n){
      reviewThreads(first:50,after:$a){pageInfo{hasNextPage endCursor} nodes{${nodeFields}}}}}}`;
    const args = ['api', 'graphql', '-f', `query=${q}`, '-F', `o=${owner}`, '-F', `r=${repo}`, '-F', `n=${n}`];
    if (after) args.push('-F', `a=${after}`);
    const t = gh(args).data.repository.pullRequest.reviewThreads;
    out.push(...t.nodes);
    if (!t.pageInfo.hasNextPage) return out;
    after = t.pageInfo.endCursor;
  }
}
