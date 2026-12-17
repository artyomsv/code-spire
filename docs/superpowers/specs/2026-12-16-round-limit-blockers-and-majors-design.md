# The round limit posts Blockers and Majors, and holds nothing

Status: design, 2026-12-16. Amends section 2 (the `LIMIT` row), section 6 (the `LIMIT` paragraph) and section 7 (the
`LIMIT` line) of [the round-aware re-review design](2026-12-10-round-aware-rereview-design.md), and its slice 4
corrections.

> **Amended 2026-12-17:** the round limit is replaced by a repository's "Only Blockers block from round", and the Major
> threshold's default is 2. See [the severity ladder design](2026-12-17-severity-ladder-and-follow-up-issue-design.md).

## Intent

From the round limit, the reviewer keeps reviewing every push. A new Blocker is posted wherever it is, a new Major is posted
when it is on a line changed since the last reviewed head, and nothing else is posted or listed. Posted findings block
at the repository's level, as in any round from N. The `round_limit` hold, its Comment, its attention row and its land
wait are removed.

## Why (evidence: stukans/monorepo#2034, 2026-12-15)

81 files, +5,114/-387, concurrency code. 15 rounds from 07:29 to 22:59; merged by hand. Rounds 8 to 15 were at the
limit (8).

- **The limit did not end the loop.** Each round at the limit still ran a full review of the delta and listed every
  non-Blocker in the body: 6, 5, 7, 3, 4, 2, 2 and 4 findings, 33 in all (20 Major, 13 Minor).
- **The list became a to-do list.** The author's agent answered "Round 8 (approve at 8c33064358): the 6 listed points
  are fixed" and pushed again. Each push started a new round at the limit.
- **The body contradicted itself.** `NativeReviewPost.withVerdictLine` (`:242`) wrote "**Verdict:** approve" over a list
  of Majors, while the posted review was a Comment (`ReviewVerdictDecision.holdForRoundLimit`, `:155`).
- **The hold sent no signal.** `ReviewPostSettings.verdictLabels` sends no label for a held approval, so the pull
  request stayed on `review: requested` through rounds 8 to 15. "A person decides" reached no person.
- **Below the limit the picture was the same:** rounds 3, 6 and 7 listed 2, 5 and 4 findings, and the author fixed those
  too (`2c751de0` fixes the round 7 and 8 item at `StatusWrites.java:100`).

The operator's decision (2026-12-16): **the limit does not stop reviews. It posts Blockers and Majors only.**

## What changes

### 1. What is posted at the limit (`RoundLimitScope`, review worker)

| New finding | On a delta line | Off the delta |
|---|---|---|
| Blocker | posted | posted |
| Major | posted | not posted, counted |
| Minor, Nit, Info | not posted, counted | not posted, counted |

- "On a delta line" uses `DeltaLines.inScope` as today. An `Unreachable` or `NotBounded` diff counts every line as
  changed, so after a force-push every new Major is posted (today's fail-open rule; making the delta survive a rebase
  is a separate design).
- Off-delta Majors follow the rule that already applies from round N (`mayBeNewAnywhere` with `late`). At the
  limit the only differences from `MAJOR_BLOCKS` are that findings below Major are not posted on delta lines either,
  and that nothing is listed. The limit keeps its own note: `keepOnly`'s note names `majorBlocksFrom`, which is 0 on a
  Never repository.
- A same-head Re-run at the limit (`SameHead`): no line changed, so only a new Blocker is posted. `NoChangeReview` still
  skips the model call when nothing is open.
- Prior findings are verified as in every round. Nothing changes there.
- Declined matches are still dropped first (`ReviewWorker:209`, `HarnessScope.bound`).

### 2. Not posted means counted, not listed (my call)

The body gets one count and no list:

> **Note:** 4 new findings were not posted: from the round limit only a new Blocker, or a new Major on a line changed
> since `abc1234`, is posted. They do not block.

- The worker sends `listed` empty at the limit. `DroppedFindingsNote.summaryAndList` draws every finding in `listed`
  at post time, and no screen reads `listed`, so keeping them there would print the list. **The findings not posted are
  then visible nowhere but in the count.** Showing them on the review page is a separate change.
- Why not list them: on #2034 every listed line was treated as required work. A count tells the author nothing is owed.
- Alternative considered: list them under a "not required" heading. Rejected: the author's agent fixed items that were
  already marked "They do not block".

### 3. The verdict (orchestrator)

- At the limit the level is the `MAJOR_BLOCKS` level (section 6 of the earlier design): "Block approval at", raised to
  Major when it is set to Minor (`BlockApprovalAt.in`). No change to `ReviewRounds.effectiveLevel`.
- **The repository's level decides, as in every earlier round (my call).** At Major or Minor, an open posted Major
  requests changes. At Blocker (the default), a posted Major is shown inline and the review approves, and a factory item
  lands with it open, as it would in round 2. Today's hold stopped that case at every level; it existed only because
  the Major was not posted. A repository that wants Majors to block sets "Block approval at: Major".
- Alternative considered: the limit counts at Major for every repository. Rejected: a Blocker repository would then
  block on Majors only at the limit, the round where the operator wants fewer stops, not more.
- With none open at the level: **Approve**. The Verdict labels follow the posted verdict as in any round, so the pull
  request always shows who acts next.
- Open Minors from earlier rounds stop blocking from round N, as today; the verdict, the land gate (`WorkReview`) and
  `OpenFindingCounts.levelOf` count at the same level.
- The "**Verdict:**" line then always matches the posted review, because nothing is held.

### 4. The hold is removed

There is nothing left for a person to decide that the inline threads do not already show. Remove:

- **Worker:** `RoundLimitScope` writes `limitHeld` 0 and `listed` empty. The `limitHeld` component stays on the wire
  record, documented as unused from this change.
- **Orchestrator:** `RoundLimitHold`; `ReviewPostSettings.RoundLimitSources`, `recordRoundLimit` and the
  `limitHold.held()` branch of `verdictLabels`; the `ResultSaga` calls into them; `ReviewRoundState`'s
  `markRoundLimit`, `clearRoundLimit`, `roundLimitRaised` and `roundLimitHead`, and the two columns in
  `resetRounds` (or Re-run as full review breaks when they are dropped); `RoundLimitAttentionRows`, the
  `REVIEW_ROUND_LIMIT` kind and its `AttentionQueries` entry; the land wait `review_round_limit` (`WorkReview:81`).
  `ReviewRounds.limitedBy` stays: the land gate's level reads the round. `PreferenceFilter`'s adjustment of
  `limitHeld` stays for the one release below, since an older worker's result still carries it.
- **Kept for one release:** `ReviewVerdictDecision.holdForRoundLimit`, applied only when a result carries
  `limitHeld > 0`. An old worker's result can still arrive after the orchestrator rolls (in flight, or re-emitted from its
  stored claim, `ReviewWorker:219`), with Majors listed and not posted; it must not approve. Its head is marked in
  `round_limit_head` before the post and a factory land waits on that head (`round_limit_head`, `review_round_limit`) until a later post or a reset clears it: the Comment alone would not stop a land (found by the PR's review).
  The next release removes both.
- **Contract javadoc:** `ReviewRound.Mode.LIMIT`, `atLimit()`, `ReviewResult` (`limitHeld`, `listed`).
- **UI:** the `REVIEW_ROUND_LIMIT` attention kind; the `review_round_limit` reason (`workReasons.ts`) stays, so an
  item's history from before still reads; the hint in
  `ReviewRoundLimitField.tsx` ("asks a person to decide") and `RerunFullReviewButton.tsx` ("the round limit's hold is
  lifted").
- **Measurement:** `spire-review-eval/scripts/rounds/lib.mjs` and `measure.mjs` read the old limit note, `limitHeld` and
  the attention row; they learn the new note, or §Measurement counts wrongly.
- **Migration:** set `round_limit_head` and `round_limit_raised_at` to NULL. The attention row is derived from
  `round_limit_raised_at`, so it disappears with it; there is no row to resolve. The columns are dropped in a later
  release, after no running orchestrator reads them.
- **Tests that change:** `RoundLimitScopeTest`, `HarnessScopeTest`, `ReviewWorkerDecidedTest`, `ReviewResultWireTest`,
  `PreferenceFilterListedTest`, `ReviewVerdictDecisionTest`, `ResultSagaRoundLimitTest`, `AttentionRoundLimitTest`,
  `RecordingRoundState`, `WorkReviewIT`.
- **Docs:** `DATA-MODEL.md` (the two columns), `DECISIONS.md` (ADR-047's round-limit paragraphs), `CONTRACT.md`,
  `UNVERIFIED.md`. The harness path goes through `NewFindingScope.bound` (`HarnessScope.bound`) and needs no change of
  its own.

Kept: the setting `review.round-limit` (default 8, 0 or 2 to 20), `round_base`, `round_target_branch`, Re-run as full
review, and the round reset on a retarget.

### 5. The `LIMIT` line (`ReviewPostSettings.limitLine`)

"**Round 9, round limit.** From this round only a new Blocker, or a new Major on a changed line, is posted." Then, as
today, "Reviewed the changes since `abc1234`." when the delta is known.

### 6. No new prompt text (my call)

The model already reads `RoundPrompts.SEVERITY` in late rounds. No limit-specific text is added: telling the model
"report only Major and above" invites it to raise a Minor to Major to have it posted. The scope is applied after
parsing, as today. The cost: the model still spends output on findings that are dropped.

## What this does to #2034 (estimate, not a replay)

- Rounds 8 to 15 would have posted no Minor and listed nothing: 13 Minors and the 33-line to-do list go.
- Of the 20 Majors, those on delta lines would be posted inline and would request changes. The review bodies do not
  say how many were on the delta (`limitHeld` was not printed), so the effect on the round count is unknown until the
  replay below.
- **The loop can still run** while each push brings a real Major on its own new lines. That is the operator's choice:
  a real Major on new code is worth a round. The limit now stops noise, not reviews.

## Rollout

- **Roll the review worker before the orchestrator.** Old orchestrator with a new worker: Majors arrive posted; a
  persisted hold may turn an approval into a Comment (stricter), and the body still says "Only a new Blocker is opened"
  above posted Majors until the orchestrator rolls. It cannot mark a new hold: `limitHeld` is 0. New orchestrator with
  an old worker's result: the one-release guard in §4 keeps it from approving.
- Docs at build time: amend the earlier design (sections 2, 6, 7), ADR-047's round-limit paragraph, `docs/UNVERIFIED.md`
  (round-aware slice 4 entry), `docs/HISTORY.md` (Upgrading: the order above), the CLAUDE.md Status bullet.

## Tests

Each guard mutation-checked (break the line, one test fails):

- At the limit with a `Changed` diff: a Major on a delta line is posted, a Major off it is counted, a Minor on a delta
  line is counted, a Blocker off it is posted.
- At the limit with `Unreachable` and `NotBounded`: every Major is posted. With `SameHead`: only a Blocker.
- The body counts and lists nothing: `listed` is empty and the posted body has no "listed here" line.
- The verdict at Major level: a posted Major at the limit requests changes. At Blocker level: it approves. With only
  counted findings: it approves and the label is `review: approved`.
- A result with `limitHeld > 0` (an old worker) does not approve.
- No `round_limit` reason, attention row or land wait is written at the limit; Re-run as full review still resets.
- The migration clears both columns.

## Measurement

Replay #2034 rounds 8 to 15 with `spire-review-eval/scripts/rounds/` (collect, measure): count, per round, the Majors on
the delta and the round the pull request would have been approved. Then watch live pull requests that reach round 8 for
two weeks, as the earlier slices do.

## Out of scope (separate designs)

- Remembering listed findings across rounds below the limit, so a repeat is not "new" (rounds 3 to 7).
- Keeping the delta after a force-push or rebase (`InterHeadDiff.Unreachable`).
- "Fixed in …" replies recorded as declines (`PromptCatalog:73`, `ReplyDecisions`).
- The false "Reviewed the changes since" line and the git ownership error in round 5.

## Calls made in this design (not the operator's words)

1. Off-delta Majors at the limit are not posted (as from round N).
2. Not-posted findings are counted, not listed, and are visible nowhere else.
3. The hold, its attention row and its land wait are removed rather than kept unused.
4. No new prompt text for the limit.
5. A posted Major blocks at the repository's level; at Blocker it does not.

Reviewed 2026-12-16 against the code; the corrections above (the list was still drawn, the default level, the
removal list, the measurement scripts, the old-worker window, the same-head Re-run) came from that review.
