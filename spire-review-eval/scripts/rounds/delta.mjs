// For each mole thread opened in round 2 or later: is its line among the lines added between the previous round's
// head and its own round's head (GitHub's compare)? The measure behind spec section 1, "the Major-anywhere exception
// is the loop". Reads the forge, writes nothing. Usage: node delta.mjs owner/repo#123 ...
import { execFileSync } from 'node:child_process';
import { MOLE, isRound } from './lib.mjs';

const gh = (args) => JSON.parse(execFileSync('gh', args, { encoding: 'utf8', maxBuffer: 256 << 20 }));

function threads(owner, repo, n) {
  const out = [];
  let after = null;
  for (;;) {
    const q = `query($o:String!,$r:String!,$n:Int!,$a:String){repository(owner:$o,name:$r){pullRequest(number:$n){
      reviewThreads(first:100,after:$a){pageInfo{hasNextPage endCursor} nodes{path originalLine
        comments(first:1){nodes{author{login} body originalCommit{oid}}}}}}}}`;
    const args = ['api', 'graphql', '-f', `query=${q}`, '-F', `o=${owner}`, '-F', `r=${repo}`, '-F', `n=${n}`];
    if (after) args.push('-F', `a=${after}`);
    const t = gh(args).data.repository.pullRequest.reviewThreads;
    out.push(...t.nodes);
    if (!t.pageInfo.hasNextPage) return out;
    after = t.pageInfo.endCursor;
  }
}

/** The new-side line numbers a unified patch adds. */
function added(patch) {
  if (!patch) return null;
  const lines = new Set();
  let n = 0;
  for (const l of patch.split(/\r?\n/)) {
    const m = l.match(/^@@ -\d+(?:,\d+)? \+(\d+)/);
    if (m) { n = Number(m[1]); continue; }
    const first = l.charAt(0);
    if (first === '+') { lines.add(n); n++; } else if (first !== '-' && first !== '\\') n++;
  }
  return lines;
}

for (const ref of process.argv.slice(2)) {
  const [, owner, repo, n] = ref.match(/^([^/]+)\/([^#]+)#(\d+)$/);
  const reviews = gh(['api', '--paginate', '--slurp', `repos/${owner}/${repo}/pulls/${n}/reviews?per_page=100`]).flat()
    .filter((r) => r.user?.login === MOLE && isRound(r))
    .sort((a, b) => a.submitted_at.localeCompare(b.submitted_at));
  const heads = reviews.map((r) => r.commit_id);
  const ts = threads(owner, repo, Number(n)).filter((t) => t.comments.nodes[0]?.author?.login === MOLE);
  const cmp = new Map();
  const tally = {};
  const bump = (band, sev, key) => {
    const k = `${band} ${sev}`;
    tally[k] ||= { in: 0, out: 0, unknown: 0 };
    tally[k][key]++;
  };
  for (const t of ts) {
    const c = t.comments.nodes[0];
    const round = heads.indexOf(c.originalCommit?.oid) + 1;
    if (round < 2) continue;
    const sev = /\*\*(BLOCKER|MAJOR)\*\*/.test(c.body) ? 'MAJOR+' : 'below';
    const band = round <= 3 ? 'r2-3' : 'r4+';
    const key = `${heads[round - 2]}...${heads[round - 1]}`;
    if (!cmp.has(key)) {
      try {
        const r = gh(['api', `repos/${owner}/${repo}/compare/${key}`]);
        cmp.set(key, r.status === 'ahead' && r.files.length < 300
          ? new Map(r.files.map((f) => [f.filename, added(f.patch)])) : null);
      } catch {
        cmp.set(key, null);
      }
    }
    const files = cmp.get(key);
    if (!files) { bump(band, sev, 'unknown'); continue; }
    const lines = files.get(t.path);
    if (lines === undefined) { bump(band, sev, 'out'); continue; }
    if (lines === null) { bump(band, sev, 'unknown'); continue; }
    bump(band, sev, lines.has(t.originalLine) ? 'in' : 'out');
  }
  console.log(ref, 'rounds', heads.length, JSON.stringify(tally));
}
