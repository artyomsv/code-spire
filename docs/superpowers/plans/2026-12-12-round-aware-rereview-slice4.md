# Round-aware re-review, slice 4: the round limit and Re-run as full review — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** End every review loop with a hard round limit (the bot stops, a person decides) and give the operator a
one-click "Re-run as full review" that starts the round count again; a change of the target branch starts it again too.

**Architecture:** The round number stays "posted reviews + 1", now counted from a per-review base
(`review_status.round_base`) that a reset moves. `ReviewRound` gains the app-wide limit and a fourth mode, `LIMIT`. The
worker enforces `LIMIT` in `NewFindingScope` (only a BLOCKER is posted new) and reports how many Major-and-above findings
it held back; the orchestrator turns that into a Comment with reason `round_limit`, an attention row, and a land-gate
wait. A reset round is `FULL` again: no scope filter, whole change, a real model call.

**Tech Stack:** Java 25, Quarkus 3.38, PostgreSQL (Flyway), React + React Query (spire-ui), Vitest.

**Spec:** `docs/superpowers/specs/2026-12-10-round-aware-rereview-design.md` (§1 resets, §2 the `LIMIT` row and L, §6
`LIMIT`, §7 the `LIMIT` body line, Slices item 4) and its three "Corrections from building slice N" sections.

## Global Constraints

- L is one app setting `review.round-limit`, default **8**, not per repository. Values: **0 (never)** or **2 to 20**
  (the range is this plan's call; the spec names only the default). A stored value outside it, or a failed read,
  reads as 8 with a WARN (the safe direction is "a limit exists").
- `LIMIT` is rounds `>= L`. In `LIMIT` only Major and above block (`majorBlocks()` is true), as in `MAJOR_BLOCKS`.
- `LIMIT` posts no new finding except a BLOCKER (posted in every mode, anywhere). Prior findings are always verified.
- `LIMIT` verdict: when this round held back a new Major-or-above finding on a delta line and nothing tracked blocks,
  post a **Comment**, reason `round_limit`, and raise `REVIEW_ROUND_LIMIT` once per pull request. Nothing held back:
  the verdict is the usual one.
- **The hold lasts until a reset (plan review C1, a correction of spec §6).** Read literally, §6 holds one head only:
  the next push moves the delta past the held finding, a same-head Re-run has an empty delta, and either approves.
  That defeats the operator's "the bot stops, a person decides". So once `round_limit_raised_at` is set, every later
  round's approving assessment is also posted as a `round_limit` Comment, until Re-run as full review or a retarget.
  A person decides by merging, or by Re-run as full review.
- Body line in `LIMIT`: `**Round 8, round limit.** No new findings are opened on this pull request. The items below need a person.`
- Resets: `Re-run as full review` (`RequestReview` trigger `rerun_full`) and a change of the target branch (trigger
  `retarget`). A reset keeps the open findings and the declined findings. A force push never resets.
- Wire: a new record component gets a wither; `ContractSchemaSnapshotTest`'s `contract-schema.txt` changes on purpose.
  A command from an older orchestrator (no `roundLimit`, read as 0) behaves as today.
- Migrations: next free is **V138**, LF line endings. No local builds or tests: CI runs them.
- Java: max 3 parameters, no boolean flag parameters, explicit types (no `var` in new code), methods under 30 lines.
- Commits: no AI attribution; references as `artyomsv/code-spire#391`.

## Review Focus

1. **A reset run that then fails or is superseded.** The base was moved when the run was admitted; the next round must
   still be round 1, not round 0 or a negative number (`max(1, …)` covers it; test it in Task 3).
2. **A same-head Re-run as full review with nothing open.** It must make a real model call (slice 3's no-call path is
   for `DELTA` and later only), or the operator's "full review" button does nothing. Test in Task 4.
3. **A held-back BLOCKER in `LIMIT`.** It is posted, it blocks, and the verdict is Request changes, not the
   `round_limit` Comment. Test in Task 4 and Task 5.
4. **The attention row after Re-run as full review.** The reset clears it; a later limit raises it again once. Test in
   Task 6.
5. **A repository at "Block approval at: Blocker" in `LIMIT`.** The limit applies at every level (it is not a raised
   level): the round must be read even when the level is not Minor. Test in Task 5.

---

### Task 1: The PR 537 follow-up

**Files:**
- Modify: `spire-scm-github/src/test/java/dev/codespire/scm/github/GitHubLanderSupersededRunsTest.java:60`

- [ ] **Step 1:** Cut `addRun(ArrayNode rows, long id, String conclusion, long suite)` to 3 parameters: a small test
  record `Run(long id, String conclusion, long suite)` and `addRun(ArrayNode rows, Run run)`. Update every caller.
  No behaviour change; the class's tests are the check.
- [ ] **Step 2:** Commit `Cut the superseded-runs test helper to three parameters`.

### Task 2: The contract — the limit, `LIMIT`, the held-back count, the reset triggers

**Files:**
- Modify: `spire-contract/src/main/java/dev/codespire/contract/review/ReviewRound.java`
- Modify: `spire-contract/src/main/java/dev/codespire/contract/review/ReviewResult.java`
- Modify: `spire-contract/src/main/java/dev/codespire/contract/command/RecordCommand.java` (`RequestReview`)
- Modify: `spire-contract/src/test/resources/…/contract-schema.txt` (whatever path `ContractSchemaSnapshotTest` reads)
- Test: `spire-contract/src/test/java/dev/codespire/contract/review/ReviewRoundTest.java` (create or extend)

**Interfaces:**
- Produces: `record ReviewRound(int number, int majorBlocksFrom, int roundLimit)`; `ReviewRound.NO_LIMIT = 0`,
  `MIN_LIMIT = 2`, `MAX_LIMIT = 20`, `DEFAULT_LIMIT = 8`; `Mode.LIMIT`; `boolean atLimit()` (`@JsonIgnore`).
- Produces: `ReviewResult.limitHeld()` (`int`, Major-and-above new findings on delta lines not posted because of the
  limit) and `ReviewResult withLimitHeld(int)`.
- Produces: `RecordCommand.RequestReview.TRIGGER_RERUN_FULL = "rerun_full"`, `TRIGGER_RETARGET = "retarget"`,
  `static boolean resetsRounds(String trigger)`.

- [ ] **Step 1: Write the failing tests**

```java
@Test void theLimitRoundIsLimitAndOnlyMajorBlocks() {
    ReviewRound r = new ReviewRound(8, 3, 8);
    assertEquals(ReviewRound.Mode.LIMIT, r.mode());
    assertTrue(r.majorBlocks());
    assertTrue(r.atLimit());
}
@Test void theRoundBeforeTheLimitIsNotAtIt() {
    assertEquals(ReviewRound.Mode.MAJOR_BLOCKS, new ReviewRound(7, 3, 8).mode());
}
@Test void noLimitNeverReachesLimit() {
    assertEquals(ReviewRound.Mode.MAJOR_BLOCKS, new ReviewRound(40, 3, ReviewRound.NO_LIMIT).mode());
}
@Test void theLimitAppliesWhenTheThresholdIsNever() {
    assertEquals(ReviewRound.Mode.LIMIT, new ReviewRound(8, ReviewRound.NEVER, 8).mode());
}
@Test void roundOneIsFullEvenAtALimitOfTwo() {
    assertEquals(ReviewRound.Mode.FULL, new ReviewRound(1, 3, 2).mode());
}
@Test void aLimitOutsideTheRangeIsRefused() {
    assertThrows(IllegalArgumentException.class, () -> new ReviewRound(2, 3, 1));
    assertThrows(IllegalArgumentException.class, () -> new ReviewRound(2, 3, 21));
}
@Test void aRoundWithoutALimitReadsAsNoLimit() { // an older orchestrator's JSON
    ReviewRound r = mapper.readValue("{\"number\":4,\"majorBlocksFrom\":3}", ReviewRound.class);
    assertEquals(ReviewRound.NO_LIMIT, r.roundLimit());
}
@Test void onlyTheTwoResetTriggersResetRounds() {
    assertTrue(RecordCommand.RequestReview.resetsRounds("rerun_full"));
    assertTrue(RecordCommand.RequestReview.resetsRounds("retarget"));
    assertFalse(RecordCommand.RequestReview.resetsRounds("rerun"));
    assertFalse(RecordCommand.RequestReview.resetsRounds("UPDATED"));
}
```

Plus in the existing `ReviewResult` wither test: `withLimitHeld(2)` keeps every other component, and a result JSON
without `limitHeld` reads as 0.

- [ ] **Step 2:** No local test runs: tests and code go in one commit and CI runs them. Mutation-check the `LIMIT`
  branch (`number >= roundLimit` → `>`) before the last review round.
- [ ] **Step 3: Implement.** `mode()`: `FULL` for round 1; then `LIMIT` when `roundLimit != NO_LIMIT && number >= roundLimit`;
  then the existing rules. `majorBlocks()` is `MAJOR_BLOCKS || LIMIT`. Update the two construction sites
  (`ReviewRounds.read`, `OpenFindingCounts.lastPostedRound`) in Task 3, not here: this task may pass `NO_LIMIT` there so
  it compiles. Add `limitHeld` to `ReviewResult` with its wither and every existing wither carrying it (the gotcha:
  shorter constructors silently drop a new component). Update `contract-schema.txt`.
- [ ] **Step 4:** Commit `Add the round limit and LIMIT mode to the review round`.

### Task 3: The orchestrator — round base, the limit setting, the resets

**Files:**
- Create: `spire-orchestrator/src/main/resources/db/migration/V138__review_round_limit.sql`
- Create: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/settings/ReviewRoundLimit.java`
- Modify: `…/llm/ReviewRuns.java` (`postedReviews`), `…/pipeline/ReviewRounds.java`, `…/readmodel/OpenFindingCounts.java`
- Modify: `…/readmodel/ReviewProjection.java` (`resetRounds`, `destBranchOf`)
- Modify: `…/pipeline/ReviewRerunService.java` (`rerunFull`), `…/web/ReviewsResource.java` (`POST …/rerun-full`)
- Modify: `…/pipeline/IntegrationSaga.java` (`onPullRequestEvent`: the retarget trigger)
- Modify: the General settings resource that serves `review.diff-limit-tokens` / `ReviewMaxAgents` (read and save
  `review.round-limit`)
- Test: `ReviewRoundsTest`, `ReviewRoundLimitTest`, `ReviewRerunServiceTest` (or its IT), an `IntegrationSaga` test for
  retarget, `ReviewProjectionRoundBaseIT`.

**Migration V138:**

```sql
ALTER TABLE review_status ADD COLUMN round_base INT NOT NULL DEFAULT 0;
ALTER TABLE review_status ADD COLUMN round_target_branch TEXT;
ALTER TABLE review_status ADD COLUMN round_limit_head TEXT;
ALTER TABLE review_status ADD COLUMN round_limit_raised_at TIMESTAMPTZ;
```

`round_target_branch` is the target branch the round count belongs to. It is written only by the first admission
(when NULL) and by a reset, never by `refreshHeader`, so a retarget is still seen after a webhook that changed
`dest_branch` without a push (Bitbucket's `pullrequest:updated`; plan review I1).

`round_base` is the count of `ReviewCompleted` events of the review when the last reset run was admitted. The round of a
review being made is `max(1, completed - round_base + 1)`; of the last posted one `max(1, completed - round_base)`.
`round_limit_head` is the head the last `round_limit` Comment was posted on; `round_limit_raised_at` is when the attention
row was first raised (NULL: not raised since the last reset).

**Interfaces:**
- Consumes: `ReviewRound(number, majorBlocksFrom, roundLimit)`, `RequestReview.resetsRounds` (Task 2).
- Produces: `ReviewRoundLimit.current(): int` (0 or 2..20; failure or invalid → 8, WARN); `ReviewRoundLimit.KEY =
  "review.round-limit"`.
- Produces: `record RoundReset(String reviewId, int completed, String targetBranch)` and
  `ReviewProjection.resetRounds(RoundReset reset)` (sets `round_base = completed`, `round_target_branch =
  targetBranch`, clears `round_limit_head` and `round_limit_raised_at`);
  `ReviewProjection.roundTargetBranchOf(String reviewId): Optional<String>`;
  `ReviewProjection.recordRoundTargetBranch(String reviewId, String branch)` (writes only when NULL).
- Produces: `ReviewRerunService.rerunFull(String workspace, String slug, long pr): boolean`.
- Produces: `POST /api/reviews/{workspace}/{slug}/{pr}/rerun-full` (admin), same response shape as `/rerun`.

**Ruling for the round count:** the spec says "the `ReviewCompleted` events after the last full-review request, from the
stream". `event_log.payload` is BYTEA (encrypted), so SQL cannot read a trigger; a column holding the count at the reset
gives the same number with one read. Degraded and partial reviews keep counting (slice 1 left this to slice 4): they were
posted and seen by the author, and slice 2 already makes the round after one read the whole change.

- [ ] **Step 1: Write the failing tests**
  - `ReviewRoundsTest.aResetStartsTheCountAgain`: completed 5, base 5 → `of` is round 1, mode `FULL`.
  - `ReviewRoundsTest.theRoundAfterAResetIsTwo`: completed 6, base 5 → round 2.
  - `ReviewRoundsTest.aResetWhoseRunNeverPostedIsStillRoundOne`: completed 5, base 5, `lastPosted` → round 1 (never 0).
  - `ReviewRoundsTest.theRoundCarriesTheLimit`: setting 8 → `roundLimit()` 8.
  - `ReviewRoundLimitTest`: unset → 8; `"0"` → 0; `"12"` → 12; `"1"`, `"21"`, `"x"` → 8; a read failure → 8.
  - `OpenFindingCountsIT` (or the existing IT): the page's round subtracts `round_base` the same way.
  - `ReviewRerunService` test: `rerunFull` calls `resetRounds` **before** it admits `RequestReview(commit,
    "rerun_full", true)`, both inside the round lock (force is always admitted, so a crash after the reset still
    leaves round 1 for the next run; plan review I3); `rerun` does not reset.
  - `IntegrationSaga` test: a `PullRequestEventReceived` whose `targetBranch` differs from `round_target_branch` (both
    non-blank) uses trigger `retarget` and resets **whether or not the run is admitted** (a same-head Bitbucket update is
    declined, and its reset must still make the next push round 1); the same branch keeps `UPDATED`; a first event
    (NULL stored) records the branch and never resets.
  - `ReviewRoundsTest.theLastPostedRoundDuringAResetIsOne` — documents plan review I6, accepted: while a reset run is
    in flight, or after it failed, `lastPosted` is round 1, so the page and the land gate count at the repository's own
    level (stricter, never looser) until the reset round posts.
- [ ] **Step 2: Implement.** `ReviewRuns.postedReviews` stays the raw count; `ReviewRounds.read` subtracts the base it
  reads with the repository threshold (one more read, empty on failure as today) and passes `ReviewRoundLimit.current()`.
  `ReviewRounds` is built from collaborators by hand-written test fakes; add the limit reader as a constructor argument
  and override every new method in the saga test fakes (the gotcha in CLAUDE.md: an un-overridden method opens a real
  database). `OpenFindingCounts.lastPostedRound` reads `round_base` and the setting in the same connection.
  The retarget check reads `roundTargetBranchOf` before the `RequestReview` is built (`IntegrationSaga.java` ~720,
  before `reviewStart.admit`), and `resetRounds` runs after `admit` returns and before `reviewStart.begin` (~765).
  `admit` takes no round lock for an at-once repository; the reset is one UPDATE, so no lock is needed for it.
  Settings: the General settings GET returns `roundLimit` (int) and PUT accepts it with the 0 / 2..20 rule (400
  otherwise, message names the range).
- [ ] **Step 3:** Commit `Count rounds from the last reset and read the round limit`.

### Task 4: The worker — `LIMIT` and `FULL` after a reset

**Files:**
- Modify: `spire-review-worker/src/main/java/dev/codespire/worker/pipeline/NewFindingScope.java`
- Modify: `spire-review-worker/src/main/java/dev/codespire/worker/pipeline/NoChangeReview.java`
- Test: `NewFindingScopeTest`, `NoChangeReviewTest`, and one path test each in `ReviewWorker…Test`, `HarnessScope…Test`,
  `MergeWorker…Test` that a `LIMIT` command holds back a MINOR on a delta line.

**Interfaces:**
- Consumes: `ReviewRound.mode()`, `ReviewResult.withLimitHeld` (Task 2).
- Produces: `NewFindingScope.bound(result, diff, round)` (same signature) with the `FULL` and `LIMIT` rules below. All
  three callers (API path, harness finish, agent merge) already call it, so no caller changes.

Rules:
- `round != null && mode() == FULL` → the result unchanged (a reset round, even with a prior run). Round 1 without a
  prior is already `NotBounded`.
- `LIMIT` is checked **before** the `InterHeadDiff` switch, so it applies to every case, `NotBounded` included; and
  `HarnessScope.bound`'s no-prior-head branch (`HarnessScope.java` ~124-128) is routed through `NewFindingScope.bound`
  too (plan review I5).
- `LIMIT` → keep only BLOCKER new findings (anywhere). Every other new finding is listed, not posted, in the existing
  note format, with the reason `this pull request reached the round limit (round N)`. `limitHeld` = the listed findings
  that are Major or above **and** on a delta line (`DeltaLines.inScope`); off-delta ones would not have been posted in
  `MAJOR_BLOCKS` either. Unknown delta (`Unreachable`): every listed Major-or-above counts. `SameHead`: the delta is
  empty, so `limitHeld` is 0.
- `NoChangeReview.emitted` returns false when the command's round mode is `FULL`.

- [ ] **Step 1: Write the failing tests**
  - `NewFindingScopeTest.aFullRoundAfterAResetKeepsEveryFinding`: round `(1, 3, 8)`, `Changed` with no new lines, a MINOR
    off them → kept.
  - `…atTheLimitOnlyABlockerIsPosted`: round `(8, 3, 8)`, a BLOCKER off the delta, a MAJOR and a MINOR on it → findings
    = [BLOCKER]; `limitHeld` = 1; the note names the round limit.
  - `…aMajorOffTheDeltaAtTheLimitIsNotHeldBack`: a MAJOR off the delta → listed, `limitHeld` 0.
  - `…anUnknownDeltaAtTheLimitCountsEveryMajor`: `Unreachable`, a MAJOR → `limitHeld` 1, not posted.
  - `NoChangeReviewTest.aFullRerunAlwaysCallsTheModel`: same head, nothing open, round `(1, 3, 8)` → not emitted.
  - `…atTheLimitWithNoPriorHeadOnlyABlockerIsPosted`: `NotBounded`, round `(8, 3, 8)`, a MAJOR → not posted,
    `limitHeld` 1 (no delta known, so it counts).
  - `…theLimitNoteOnANeverRepositoryNamesNoRoundZero`: round `(8, NEVER, 8)` → the note never says "round 0".
- [ ] **Step 2: Implement** as the rules say; keep `bound` and its helpers under 30 lines each (split `limitOnly`).
- [ ] **Step 3:** Commit `Hold back new findings at the round limit and keep a reset round whole`.

### Task 5: The orchestrator — the `round_limit` verdict and the body line

**Files:**
- Modify: `…/pipeline/ReviewVerdictDecision.java` (`REASON_ROUND_LIMIT`, `holdForRoundLimit`)
- Modify: `…/pipeline/ReviewPostSettings.java` (read the round at every level when the limit is set; the `LIMIT` line)
- Modify: `…/pipeline/ResultSaga.java` (`postReview`: apply the hold and mark the PR; harness outcomes reach the same
  `postReview` through `acceptHarnessOutcome`, so `HarnessReviewResults` needs no change)
- Modify: `…/readmodel/ReviewProjection.java` (`markRoundLimit`, `roundLimitRaised`)
- Test: `ReviewVerdictDecisionTest`, `ReviewPostSettingsTest`, a `ResultSaga` test.

**Interfaces:**
- Consumes: `ReviewResult.limitHeld()`, `ReviewRound.atLimit()`, the round from `ReviewRounds.of` (Tasks 2, 3).
- Produces: `ReviewVerdictDecision.REASON_ROUND_LIMIT = "round_limit"`;
  `static Decision holdForRoundLimit(Decision decision)` — only an APPROVE assessment is turned into a Comment (a
  blocking one still requests changes), assessment kept, reason `… · round_limit`.
- Produces: `ReviewProjection.markRoundLimit(String reviewId, String head)` — sets `round_limit_head = head`, and
  `round_limit_raised_at = now()` only when it is NULL (once per pull request until a reset);
  `ReviewProjection.roundLimitRaised(String reviewId): boolean`.

The hold applies when `result.limitHeld() > 0 || projection.roundLimitRaised(reviewId)` (Global Constraints, C1). It
does not re-check `round.atLimit()`: the setting is re-read at post time and may have changed since the worker ran.

- [ ] **Step 1: Write the failing tests**
  - `ReviewVerdictDecisionTest.theLimitHoldTurnsAnApprovalIntoAComment` and `…keepsARequestForChanges`.
  - `ReviewPostSettingsTest.theLimitRoundLine`: round `(8, 3, 8)` → the round line is exactly
    `**Round 8, round limit.** No new findings are opened on this pull request. The items below need a person.`
  - `ReviewPostSettingsTest.aBlockerLevelRepositoryStillReadsTheRoundForTheLimit` (Review Focus 5).
  - `ReviewPostSettingsTest.theLimitLineIsWrittenWithoutADeltaOrARaisedLevel`: a `LIMIT` round that read the whole
    change at level Blocker still writes the `LIMIT` line.
  - `ReviewPostSettingsTest.aRoundLimitCommentGetsNoApprovedLabel` (plan review I4).
  - `ResultSaga` test: `LIMIT`, `limitHeld` 1, nothing open → posted verdict COMMENT, reason contains `round_limit`,
    `markRoundLimit` called with the head **before** `PostComments` is emitted; `limitHeld` 0 and not raised → APPROVE,
    no mark; `limitHeld` 0 but raised earlier → COMMENT `round_limit` (C1); an open BLOCKER → REQUEST_CHANGES
    (Review Focus 3).
- [ ] **Step 2: Implement.** In `ReviewPostSettings.decide` read the round when the level is Minor, a delta was read,
  **or** the limit setting is not 0. `roundLine` writes the `LIMIT` line unconditionally in `LIMIT` (today it returns
  null without a delta or level sentence); it replaces the `MAJOR_BLOCKS` sentence, and the delta sentence and the
  #527 note follow it. Add the limit hold to `verdictLabels`' `approvalHeld`. In `ResultSaga.postReview`, apply
  `holdForRoundLimit` where the partial and agent holds are applied, and write `markRoundLimit` there, beside
  `ReviewVerdictDecided` and before `PostComments` is emitted (plan review C2: `CommentsPosted` carries no reason, and
  the land gate may see `completed` before a later mark).
- [ ] **Step 3:** Commit `Post a Comment and hold for a person at the round limit`.

### Task 6: The attention row and the land gate

**Files:**
- Create: `…/attention/RoundLimitAttentionRows.java` (registered in `AttentionQueries` beside
  `ChecksUnreadableAttentionRows.collect`)
- Modify: `…/work/WorkReview.java` (wait `review_round_limit`)
- Test: `AttentionQueriesIT` (or the existing attention IT), a `WorkReview` test.

**Interfaces:**
- Produces: `RoundLimitAttentionRows.CODE = "REVIEW_ROUND_LIMIT"`, severity WARNING, one row per review with
  `round_limit_raised_at IS NOT NULL AND pr_state = 'OPEN' AND archived_at IS NULL`, text
  `<ws>/<slug>#<pr> reached the round limit: the bot opens no new findings. Read the held-back findings in its last review, then merge, fix, or Re-run as full review.`,
  link `/r/<ws>/<slug>/<pr>`, since `round_limit_raised_at`. Not dismissable; a reset or the pull request closing clears it.

- [ ] **Step 1: Write the failing tests**
  - attention IT: a row with `round_limit_raised_at` set and state OPEN is listed once; `resetRounds` clears it; a
    second `markRoundLimit` after the reset raises it again (Review Focus 4); a MERGED pull request lists nothing.
  - `WorkReview` test: the review's `round_limit_head` equals the delivered head → `waiting(item, "review_round_limit")`,
    no land; a different head → today's path.
- [ ] **Step 2: Implement.** The land wait reads `round_limit_head` through `ReviewProjection` (a small
  `roundLimitHead(reviewId): Optional<String>`), checked after `openBlocking` is 0.
- [ ] **Step 3:** Commit `Raise an attention row and hold the land at the round limit`.

### Task 7: The dashboard — Re-run as full review and the Round limit setting

**Files:**
- Modify: `spire-ui/src/api.ts` (`rerunFullReview(workspace, slug, pr)`; General settings `roundLimit`)
- Modify: `spire-ui/src/components/ReviewActions.tsx` (a second action beside Re-run)
- Modify: `spire-ui/src/components/generalSettingsForm.ts` and the General settings screen (a `Round limit` field
  beside the Review diff limit)
- Modify: `spire-ui/src/components/work-items/workReasons.ts` (the `review_round_limit` wait reason:
  `The review reached its round limit. A person decides: merge, or Re-run as full review.`)
- Test: `ReviewActions.rerunFull.test.tsx`, `SettingsGeneral.roundLimit.test.tsx`

Copy:
- Action label `Re-run as full review`; tooltip `Review the whole pull request again as round 1. Open and declined findings are kept.`
- Field label `Round limit`; help `From this round the bot opens no new findings (a Blocker excepted) and asks a person to decide. 0 means never. Default 8.`;
  values 0 or 2 to 20, other values refused with `Enter 0, or a round from 2 to 20.`

- [ ] **Step 1: Write the failing tests**: clicking `Re-run as full review` POSTs `/rerun-full` once and re-reads the
  review as `Re-run` does; the setting field saves `roundLimit: 12`, refuses `1` with the message above, and shows `8`
  when the server sends 8.
- [ ] **Step 2: Implement**, using the existing `IconButton` and lucide icon set (no emoji), and the settings read keys
  already declared in `api.ts`.
- [ ] **Step 3:** Commit `Add Re-run as full review and the round limit setting to the dashboard`.

### Task 8: Docs

**Files:** `docs/CONTRACT.md` (the `ReviewRound` and `ReviewResult` components, the two triggers), `docs/DATA-MODEL.md`
(V138 columns), `docs/DECISIONS.md` (amend ADR-047: the `round_limit` hold, the land wait; ADR-019: resets),
`docs/HISTORY.md` (slice 4 entry and the upgrade note: every deployment gets L = 8), `docs/UNVERIFIED.md` (slice 4 entry:
not live-proven; retarget seen only at the next push), the spec's new "Corrections from building slice 4" section,
the CLAUDE.md status bullet.

Spec corrections to record:
- The round base is a `review_status` column, not a stream read (the payload is encrypted).
- Degraded and partial reviews count as rounds.
- A target-branch change resets at the **next push**: the reviewer ingress ignores GitHub's `edited` action, so a
  retarget with no push changes nothing until then.
- L's range is 0 or 2 to 20.
- The `round_limit` hold lasts until a reset, not one head (plan review C1).
- While a reset run is in flight or after it failed, the page and the land gate count at the repository's own level.

UNVERIFIED additions: a late post from the old run on a same-head Re-run as full review completes the new round
(`RecordCommentsPosted` is guarded by commit only; this exists today), so the count can be base + 1.

- [ ] **Step 1:** Write the docs. **Step 2:** Commit `Document the round limit and Re-run as full review`.

---

**Done when:** CI is green on the PR, mole approves, and a live test on spire-test #119 shows (a) `Re-run as full
review` posts a round-1 review with a model call, (b) with the limit set to 2, round 2 posts a Comment with the
`LIMIT` line, raises `REVIEW_ROUND_LIMIT`, and the next Re-run as full review clears it.
