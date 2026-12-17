// Replays the severity ladder over collected pull requests: what each round would have posted and kept back, and the
// first round that would have approved. It cannot know what the author would have pushed instead.
// Usage: node ladder.mjs data/<owner>_<repo>_<n>.json ... [--major 2] [--blockers 4] [--documents-block]
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { MOLE, assignRounds, isMajorOrAbove, isRound, listedItems, reviewFacts } from './lib.mjs';

/** MajorBlocksFromRound.DEFAULT, BlockersFromRound.DEFAULT and "Documents can block approval" off. */
export const DEFAULT_LADDER = { majorFrom: 2, blockersFrom: 4, documentsBlock: false };

/** DocumentPaths.isDocument. */
export function isDocument(path) {
  const rooted = `/${String(path ?? '').toLowerCase()}`;
  const name = rooted.slice(rooted.lastIndexOf('/') + 1);
  return /\.(md|mdx|adoc|rst|txt)$/.test(name)
    && !['claude.md', 'agents.md', 'gemini.md', 'skill.md', 'copilot-instructions.md', 'cmakelists.txt', 'robots.txt']
      .includes(name)
    && !rooted.includes('/.')
    && !/^(requirements|constraints)[^/]*\.txt$/.test(name)
    && !['/prompts/', '/src/main/resources/', '/src/test/resources/', '/fixtures/', '/__fixtures__/', '/testdata/'].some(
      (folder) => rooted.includes(folder));
}

const reached = (from, round) => from > 0 && round >= from;

/** NewFindingScope.posted, for a finding that history posted: a Major is taken to be on a changed line. */
function isPosted(finding, round, ladder) {
  if (round === 1 || finding.severities.includes('BLOCKER')) return true;
  if (isDocument(finding.path) && !ladder.documentsBlock) return false;
  if (reached(ladder.blockersFrom, round)) return false;
  return !reached(ladder.majorFrom, round) || finding.severities.some(isMajorOrAbove);
}

/** BlockingRule.blocks, for a repository at "Block approval at: Minor". */
function isBlocking(finding, round, ladder) {
  if (finding.severities.includes('BLOCKER')) return true;
  if (isDocument(finding.path) && !ladder.documentsBlock) return false;
  if (finding.severities.some(isMajorOrAbove)) return true;
  return finding.severities.includes('MINOR') && !reached(ladder.majorFrom, round)
    && !reached(ladder.blockersFrom, round);
}

/**
 * The round in which a thread closed, the first of: mole's "Fixed in" reply, a body that lists it as declined, and a later
 * body whose reconciliation says 0 still open. The last one covers a finding withdrawn by a reply and not named: the
 * declined list names 10. Infinity when never.
 */
function closedIn(thread, { opened, rounds, facts }) {
  const fixed = thread.replies.filter((r) => r.by === MOLE && String(r.text).startsWith('**Fixed in'));
  const fixedRounds = assignRounds(rounds, fixed);
  const declined = facts.findIndex((f) => (f.declined?.entries ?? [])
    .some((e) => e.path === thread.path && (e.line === thread.originalLine || e.line === thread.line)));
  const settled = facts.findIndex((f, i) => i + 1 > opened && f.reconciledOpen === 0);
  return Math.min(...fixedRounds.filter((r) => r != null), ...[declined, settled].map((i) => (i < 0 ? Infinity : i + 1)));
}

/** One row per round: the findings the ladder posts and keeps back, and how many open ones block. */
export function replay(pr, ladder = DEFAULT_LADDER) {
  const rounds = [...pr.rounds].filter(isRound).sort((a, b) => a.at.localeCompare(b.at));
  const facts = rounds.map((r) => reviewFacts(r.body));
  const opened = assignRounds(rounds, pr.threads);
  const threads = pr.threads.map((thread, i) => ({
    ...thread, opened: opened[i], closed: closedIn(thread, { opened: opened[i], rounds, facts }),
  }));
  return rounds.map((body, i) => {
    const round = i + 1;
    const fresh = threads.filter((t) => t.opened === round);
    const posted = threads.filter((t) => t.opened != null && t.opened <= round && isPosted(t, t.opened, ladder));
    const listed = listedItems(body.body).items.filter((item) => item.source !== 'declinedMatch').length;
    const kept = fresh.filter((t) => !isPosted(t, round, ladder)).length;
    return {
      round,
      posted: fresh.length - kept,
      deferred: kept + listed,
      openBlocking: posted.filter((t) => t.closed > round && isBlocking(t, round, ladder)).length,
    };
  });
}

/** The first round that would have approved, 1-based; null when none. */
export function firstApproval(rows) {
  return rows.find((row) => row.openBlocking === 0)?.round ?? null;
}

function option(name, fallback) {
  const i = process.argv.indexOf(name);
  return i < 0 ? fallback : Number(process.argv[i + 1]);
}

function main() {
  const ladder = {
    majorFrom: option('--major', DEFAULT_LADDER.majorFrom),
    blockersFrom: option('--blockers', DEFAULT_LADDER.blockersFrom),
    documentsBlock: process.argv.includes('--documents-block'),
  };
  for (const file of process.argv.slice(2).filter((a) => a.endsWith('.json'))) {
    const pr = JSON.parse(readFileSync(file, 'utf8'));
    const rows = replay(pr, ladder);
    console.log(`\n${pr.ref}: ${rows.length} rounds, first approval in round ${firstApproval(rows) ?? '-'}`);
    console.table(rows);
  }
  console.log('This replays the findings as they were posted. Fewer posted findings would have led to other pushes, and '
    + 'it cannot know those.');
}

if (process.argv[1] === fileURLToPath(import.meta.url)) main();
