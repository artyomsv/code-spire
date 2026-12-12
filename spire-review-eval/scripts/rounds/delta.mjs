// For each mole thread opened in round 2 or later: is its line among the lines added between the previous round's
// head and its own round's head (GitHub's compare)? The measure behind spec section 1, "the Major-anywhere exception
// is the loop". Reads the forge, writes nothing. Usage: node delta.mjs owner/repo#123 ...
import { gh, pages, reviewThreads } from './forge.mjs';
import { MOLE, addedLines, isMajorOrAbove, isRound, parseRef, severities } from './lib.mjs';

for (const ref of process.argv.slice(2)) {
  const { owner, repo, n } = parseRef(ref);
  const heads = pages(`repos/${owner}/${repo}/pulls/${n}/reviews`)
    .filter((r) => r.user?.login === MOLE && isRound(r))
    .sort((a, b) => a.submitted_at.localeCompare(b.submitted_at))
    .map((r) => r.commit_id);
  const ts = reviewThreads(owner, repo, n, 'path originalLine comments(first:1){nodes{author{login} body originalCommit{oid}}}')
    .filter((t) => t.comments.nodes[0]?.author?.login === MOLE);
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
    const sev = severities(c.body).some(isMajorOrAbove) ? 'MAJOR+' : 'below';
    const band = round <= 3 ? 'r2-3' : 'r4+';
    const key = `${heads[round - 2]}...${heads[round - 1]}`;
    if (!cmp.has(key)) {
      try {
        const r = gh(['api', `repos/${owner}/${repo}/compare/${key}`]);
        cmp.set(key, r.status === 'ahead' && r.files.length < 300
          ? new Map(r.files.map((f) => [f.filename, addedLines(f.patch)])) : null);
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
