// Noise per distinct defect. Every head is a fresh first review, so a defect left in place is reported again on each
// later head; counted per head, one unmatched defect on a 19-head pull request weighs 19. A distinct unmatched group is
// one (pull request, file, category) across the heads of one run.

/** The group a replay finding falls in: its file and its category (UNCATEGORISED when the answer gives none). */
export function noiseKey(pr, finding) {
  return `${pr}|${finding.path}|${finding.category ?? 'UNCATEGORISED'}`;
}

/** The indexes of a head's findings a person matched to an issue, under either rule. */
function matchedIndexes(matches) {
  return new Set([...(matches.matched ?? []), ...(matches.laterMatched ?? [])].map((pair) => pair.findingIndex));
}

/**
 * A run's unmatched findings over the heads of one pull request: `unmatched` per head summed, and `distinct`, the
 * number of (pull request, file, category) groups they fall in. `groups` maps each key to its count, for a listing.
 */
export function distinctUnmatched(pr, headRuns) {
  const groups = new Map();
  let unmatched = 0;
  for (const { findings, matches } of headRuns) {
    const matched = matchedIndexes(matches);
    findings.forEach((finding, index) => {
      if (matched.has(index)) return;
      unmatched += 1;
      const key = noiseKey(pr, finding);
      groups.set(key, (groups.get(key) ?? 0) + 1);
    });
  }
  return { unmatched, distinct: groups.size, groups };
}
