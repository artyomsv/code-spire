# Round-aware re-review, slice 5 (part 1): the measurement tools

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Put the round measurement scripts in the repository, teach them the body lines slices 1 to 4 write, and
print section 9's table, so the acceptance record can be written once the slices have been live long enough.

**Architecture:** Plain Node scripts with no dependencies, like `tools/review-eval`. Pure parsing and counting in
`lib.mjs` (tested with `node --test` in CI); `collect.mjs` and `delta.mjs` are the only files that call `gh`.
The collected JSON quotes private code and is never committed.

**Tech Stack:** Node 22 (`node:test`, `node:assert`), `gh` CLI.

**Spec:** `docs/superpowers/specs/2026-12-10-round-aware-rereview-design.md`, section 9 and the Slices list (item 5).

## Why only part 1 now

Section 9 measures each slice "after it is live (two weeks, or 20 pull requests with a second round, whichever is
later)". Slices 1 and 2 shipped in v0.2.10 (2026-12-11), slice 3 in v0.2.11, and slice 4 is on master only. No slice
has the data yet. The earliest acceptance run for slices 1 and 2 is 2026-12-25. Part 2 (a later PR) runs these tools
and writes `docs/factory/ROUND-AWARE-ACCEPTANCE.md`. The "before a slice merges" replays are moot: all four merged.

## Global Constraints

- Scripts only under `spire-review-eval/scripts/rounds/` (spec §9). Collected data under
  `spire-review-eval/scripts/rounds/data/`, git-ignored.
- No dependencies; Node's own test runner. No fabricated data: test inputs are body strings copied from the
  production literals (`ReviewPostSettings`, `NewFindingScope`, `RoundLimitScope`, `DeclinedSection`,
  `NativeReviewPost`), never invented review results.
- Bot login `code-spire-mole`. Full `owner/repo#N` references in every doc line.

## Review Focus

1. A round-limit hold is a GitHub **Comment** review (state `COMMENTED`). The old collector dropped every
   `COMMENTED` review, so held rounds would vanish and rounds-to-approval would read too low. A mole review counts as
   a round when its state is APPROVED or CHANGES_REQUESTED, or its body has a `**Verdict:**` line.
2. A review body with none of the new lines (before v0.2.10, or a round 1) parses to nulls, never to 0 and never a
   crash.
3. "Not posted" has three sources with different wording: off the delta (`NewFindingScope`, two variants), at the
   round limit (`RoundLimitScope`), and matched a declined one (`DeclinedSection.matched`). Each is counted apart.
4. The listed items (`> - \`path:line\` (Major): message`) feed the hand audit; a list cut to "and N more" still
   counts N in the total.
5. A thread is assigned to the first round submitted at or after its root comment (2 min slack), as before.

## Rulings after the plan review (2026-12-12)

These replace the Task 2 definitions they contradict.

1. **A round** is a mole review whose body starts with `### Code Spire review (` (`ReviewWorker.renderSummary`), in
   any state, dismissed included. The `**Verdict:**` line is written only on a Comment (`NativeReviewPost.body`).
2. **Each round's outcome:** `approve` (state APPROVED, or a Comment with `Verdict: approve` and no hold), `changes`
   (CHANGES_REQUESTED, or `Verdict: changes requested`), `hold`, `degraded` (a Comment with no Verdict line: the
   assessment was COMMENT), `unknown` (dismissed, no Verdict line), `ambiguous` (see below). A `Verdict: approve`
   Comment is a `hold` when the pull request has any native APPROVED or CHANGES_REQUESTED mole review (the
   repository may approve, so a Comment is a hold), or when the body has a hold marker: a CI notice
   (`ReviewPostSettings`), `> **Partial review:**`, `> **Not every agent finished:**`. At the limit on a repository
   that never approves natively, it is a `hold` when the limit note lists a Major or Blocker, else `ambiguous`;
   `ambiguous` is not an approval and is counted. The dismissed review's original state is not read (the timeline
   field was not confirmed); dismissed rounds are counted.
3. **Round 9:** report the pull requests that reached round 9 and, of those, the ones with a limit hold (a `hold`
   round with the limit line). The attention row itself needs the database; the README says so.
4. **Round numbers:** position in the pull request is the measure; the body's `**Round N` is reported beside it with
   the count of rounds where they differ (a Re-run as full review restarts the body's count).
5. **Approved with an open finding below Major:** the bot's own count on the approving round (`; N open findings
   below Major do not`, the level sentence); without that sentence, unresolved below-Major threads opened before the
   approval, labelled `threads` in the output.
6. **Still open after a withdrawal:** a thread whose path and `originalLine` (or `line`) match a `Declined` entry with
   `how: reply`, counting mole replies starting `**Still open after` created at or after the first round that lists
   the entry. Reported as threads and as pull requests (the baseline is "2 of 13" pull requests).
7. **Parsers** also take: `how` = `declined` (no actor) and `by a person`; the declined tail `, and N more.`;
   severity `Unknown`; a longer code-span fence; a count with no list (reported as unlisted); `&lt;` unescaped in
   messages; the round line anchored at a line start; the `could not be compared` note; the mode per round
   (`limit`, `raised`, `delta`, `full`); and `n` per pull request from `From round N`, `--n` only as the default.
8. **Thread to round:** the root comment's `pullRequestReview { databaseId }`; the time rule only when it is missing.
9. Degraded and unknown rounds and pull requests never approved are printed beside the median.
10. Task 1 stays in this PR (one PR at a time), named in its body.

---

### Task 1: The fix mole asked for on PR artyomsv/code-spire#539

**Files:** Modify `docs/UNVERIFIED.md` (the slice 4 row).

- [ ] Delete "Not proven live: a round limit on any forge, Re-run as full review, a retarget on GitHub, GitLab or
  Bitbucket (a retarget with no push … not read)." and add its still-true part, "a retarget with no push is seen
  only at the pull request's next webhook (GitHub's `edited` is not read)", to the first "Not proven live" list.
- [ ] Replace the late-post sentence with: "A late post of an earlier run on the same head completes no round when
  it carries a run token (`EarlierRunPosts`); a post from an older worker with no token still completes it."
- [ ] Commit `Correct the slice 4 row of the unverified register`.

### Task 2: `lib.mjs`, the pure part

**Files:** Create `spire-review-eval/scripts/rounds/lib.mjs`, `lib.test.mjs`.

**Produces:**
- `isRound(review) -> boolean` — `review = {state, body}`; Review Focus 1.
- `reviewFacts(body) -> {round, atLimit, deltaFrom, notPostedOffDelta, notPostedAtLimit, matchedDeclined, declined,
  findings, reconciledClosed, reconciledOpen}` — each `null` when its line is absent.
  - `round`: `**Round N.**` or `**Round N, round limit.**`; `atLimit` true only for the second.
  - `deltaFrom`: the short sha in `Reviewed the changes since \`abc1234\``.
  - `notPostedOffDelta`: `N new finding(s) (below Major )?(was|were) not posted:` — not followed by
    `this pull request reached the round limit`.
  - `notPostedAtLimit`: `N new finding(s) (was|were) not posted: this pull request reached the round limit`.
  - `matchedDeclined`: `N finding(s) matched a declined finding`.
  - `declined`: list of `{path, line, how}` from `**Declined (N):**` (`how` is `reply`, `resolved`, `reconcile`
    from "withdrawn after a reply", "thread resolved", "declined in the thread").
- `listedItems(body) -> [{path, line, severity, message, source}]` — the `> - \`path:line\` (Sev): message` lines,
  `source` = the note they sit under (`offDelta`, `atLimit`, `declinedMatch`).
- `severities(text) -> string[]` — as the old collector.
- `assignRounds(rounds, threads) -> number[]` — round index (1-based) per thread; Review Focus 5.
- `measure(prs, {n}) -> {medianRoundsToApproval, reachedNine: {count, withLimitLine}, perRoundFromN: {blocking,
  nonBlocking, rounds}, approvedWithOpenBelowMajor: {prs, findings}, stillOpenAfterWithdrawal,
  threadsWithTwoStillOpen}` — section 9's rows. `n` is the "block from round" value (flag, default 3).
  "Approved with an open finding below Major": a PR whose last mole round approved, counting its unresolved
  below-Major threads opened before that approval. "Still open after a withdrawal": a thread whose path and line
  appear in a `declined` entry with `how: reply`, and that has a later mole reply containing `Still open`.

**Tests (`lib.test.mjs`, one per behaviour):** each regex on the production literal it mirrors (copied into the test
with the source file named in a comment); an old body gives all nulls; a `COMMENTED` review with `**Verdict:**`
counts as a round and one without does not; "and 3 more" counts; a held round followed by an approval gives
rounds-to-approval = the approval's index; `median` of an even count.

- [ ] Write the tests, then `lib.mjs`. CI runs them (Task 4); no local run.
- [ ] Commit `Add the round measurement helpers`.

### Task 3: `collect.mjs`, `delta.mjs`, `measure.mjs`, `audit.mjs`

**Files:** Create the four in `spire-review-eval/scripts/rounds/`.

- `collect.mjs owner/repo#N …` — the earlier scratch collector, with `isRound` and `reviewFacts` from `lib.mjs`,
  thread `line`/`originalLine` kept, and body kept whole (the audit needs its list). Writes `data/<owner>_<repo>_<n>.json`.
- `delta.mjs owner/repo#N …` — the earlier scratch script unchanged but for using `isRound`.
- `measure.mjs [--n 3] [--since YYYY-MM-DD]` — reads `data/`, prints the section 9 table (`measure` from `lib.mjs`),
  per PR and in total. `--since` keeps PRs whose first mole round is on or after the date (the release under test).
- `audit.mjs [--count 30]` — every listed, not-posted item across `data/`, Major first, the first `count` written to
  `data/audit.md` as a checklist (`real bug? fixed anyway?`) for the hand audit.
- [ ] Commit `Add the round collector, delta, measure and audit scripts`.

### Task 4: CI, ignore, README

- `.github/workflows/ci.yml`: the review evaluation step runs `node --test tools/review-eval/ spire-review-eval/scripts/rounds/`.
- `.gitignore`: `spire-review-eval/scripts/rounds/data/`.
- `spire-review-eval/scripts/rounds/README.md`: what each script does, the order (collect → measure → audit), the
  wait rule from section 9, and that `data/` is private.
- Spec: under Slices item 5, one line: tools in `spire-review-eval/scripts/rounds/` (this PR); the acceptance record
  follows once a slice has two weeks or 20 second-round PRs live.
- [ ] Commit `Run the round helpers in CI and document them`.

Then open the PR (`Part of artyomsv/code-spire#391`), watch CI, request mole.
