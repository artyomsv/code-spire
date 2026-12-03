# Review quality, increment 3 (re-review scope bound), Implementation Plan

> REQUIRED SUB-SKILL: superpowers:executing-plans (native, as for 2a and 2b).

**Spec:** docs/superpowers/specs/2026-12-03-review-quality-design.md section 3. Global constraints as in docs/superpowers/plans/2026-12-03-review-quality-2b.md (no local builds, .codespire size rules, mutation-check every guard, TEST- data).

The body below was mapped from the code by a read-only workflow (wf_a960cd74-843) on 2026-12-03; line numbers are as of master 23167b40 plus #489.

**Plan: limit new findings on re-reviews to lines changed since the last reviewed head (design §3)**

Assumption: "the last completed review" means the last *posted* one, `review_status.last_posted_commit`, which is what `priorRunFor` returns. A review that was refused, skipped or failed does not move the head.

### 1. Changes, file by file

**New file: `spire-review-worker/src/main/java/dev/codespire/worker/pipeline/InterHeadDiff.java`**
- `sealed interface InterHeadDiff` with four cases:
  - `NotBounded()`: no prior head, so this is the first review.
  - `SameHead()`
  - `Unreachable(String priorHead)`
  - `Changed(String priorHead, Map<String, Set<Integer>> newLines)`
- `static InterHeadDiff fetch(DiffSource source, ReconcileSteps.ReviewAt at, String priorHead)`. It never throws:
  - a null `priorHead` gives `NotBounded`;
  - a prior head equal to `at.commit()` gives `SameHead` without a fetch (Bitbucket's `head..head` is unknown);
  - a `RuntimeException` gives `Unreachable`, logged with its cause;
  - a `null` return (the provider cannot compare) gives `Unreachable`;
  - a blank result gives `SameHead`;
  - content gives `Changed(prior, changedNewLines(UnifiedDiffParser.parse(text)))`.
- `ReconcileSteps.compareOrNull` stays as it is. It still merges a blank compare with a failed one, which is why the bound needs its own fetch.

**New file: `.../pipeline/NewFindingScope.java`** (pure, about 120 lines)
- `static ReviewResult bound(ReviewResult result, InterHeadDiff diff)`. This is the one function both paths call. It does nothing for `NotBounded`, for a `degraded()` result and for an empty findings list.
- `static Map<String, Set<Integer>> changedNewLines(List<FilePatch> patches)`. It is keyed by `newPath()` and holds:
  - every `ADDED` line's `newLine()`;
  - for a run of `REMOVED` lines, the `newLine()` of the context line that follows it (the one before it at end of file);
  - for a `tooLarge` or binary patch, a marker meaning the whole file is in scope (open per file).
- `static boolean inScope(Finding f, Map<String, Set<Integer>> lines)`. It is true when any line in `f.range().startLine()..endLine()` is in the set for `f.path()`.
- `private static boolean exempt(Severity s)` returns `s.ordinal() <= Severity.MAJOR.ordinal()`.
- The summary is appended through `result.withSummary(...)`:
  - **Changed, with drops:** "N new findings below Major were not posted: they are on lines not changed since `<short prior>`."
  - **SameHead, with drops:** "This head was reviewed before; N new findings below Major were not posted."
  - **Unreachable:** "> **Note:** the previously reviewed head `<short>` could not be compared, so new findings were not limited to lines changed since it." This note is always added, even when nothing was dropped.
  - Everything is then escaped once by `renderSummary`, as today.

**`ReviewWorker.java`** (API path; the file is already 648 lines, so the net growth must be zero)
- `ReviewMaterial` (105) gets a 5th component, `InterHeadDiff interHead`.
- `generateReview` (109): build it next to `fetchDiff`, before the paid call:
  `InterHeadDiff.fetch(diffSource, new ReconcileSteps.ReviewAt(command.repo(), command.prId(), command.commit()), command.priorRun() == null ? null : command.priorRun().headCommit())`
- `runReviewCall` (179-181): fold the collision ternary and the bound into one line:
  `ReviewResult result = NewFindingScope.bound(reconcile == null ? parsed : ReconcileSteps.dropAnchorCollisions(parsed, reconcile.verdicts()), material.interHead());`
- `markPosted` (186) then persists the bounded result, so `reEmitPersistedResult` stays consistent with no change.

**`HarnessReviewStart.java:142`** (orchestrator)
- Keep the prior run for a REVIEW as well:
  ```java
  PriorRun prior = projection.priorRunFor(event.reviewId()).orElse(null);
  ReviewRunBinding.Kind kind = prior == null || prior.findings().isEmpty() ? REVIEW : RECONCILE;
  ```
- `PrepareHarnessReview` already accepts a REVIEW with an empty-findings `PriorRun` (ActionCommand.java:418-422).

**New file: `.../pipeline/HarnessScope.java`** (keeps `HarnessReviewWorker`, now 269 lines, under 300)
- `void remember(PrepareHarnessReview command)`: claims `harness:scope#<round>` and runs `markPosted` with the prior head when `priorRun != null`. A claim that comes back `AlreadyPosted` is a no-op. It stores only a SHA, never a diff (ADR-011).
- `ReviewResult bound(FinishHarnessReview command, ReviewResult parsed)`: reads the key through `postedFor`, calls `InterHeadDiff.fetch(scm.forCommand(command).diff(), at, head)`, then `NewFindingScope.bound`. With no key (a round prepared by an older worker) it returns `parsed` unchanged and logs this.

**`HarnessReviewWorker.java`**
- `prepareOnce` (118): one line, `scope.remember(command)`, before the emit.
- `generated` (191): apply `scope.bound(command, …)` to both the REVIEW return (197) and the RECONCILE return (200), after `dropAnchorCollisions`. The over-cap degraded branch (193) is left alone.

### 2. Where the bound lives
There is one pure function, `NewFindingScope.bound(ReviewResult, InterHeadDiff)`, with 2 parameters. All I/O stays in `InterHeadDiff.fetch` (3 parameters). The diff is computed separately from reconcile on both paths. The harness computes it at finish, so no diff is persisted.

### 3. Wire changes
- **None to contract records.** The `ReviewResult` shape, `contract-schema.txt` and every event and command stay unchanged.
- **Meaning change:** a REVIEW `PrepareHarnessReview` may now carry a `PriorRun` with empty findings.
  - An old worker ignores it, so there is no change in behaviour.
  - A new worker with an old orchestrator gets a null prior, so that round is not bounded.
  - Either service can roll out first.
- **New idempotency key**, `harness:scope#<round>`. If it is absent, finish does not apply the bound.

### 4. Open questions, each with a recommended answer
1. **Pure deletions and context lines.** Recommend: added lines plus the line where a deletion happened. Do not count context lines, because counting them would let unchanged neighbouring code back in.
2. **Unknown severity labels** are parsed as INFO, so they are always droppable. Recommend accepting this and documenting it.
3. **The prompt.** The design says the rule is also stated in the prompt, but a plain REVIEW prompt does not contain the inter-head diff. Recommend this PR enforces in code only. A follow-up would add one prompt line listing the changed paths and ranges when the result is `Changed`.
4. **A merge from the target branch.** GitHub's three-dot compare includes the merged lines, which widens the scope. Recommend accepting this (it fails open) and recording it in UNVERIFIED.md.
5. **A transient 5xx on the compare** (after `RetryingDiffSource`) is treated as Unreachable and fails open, with the note. Recommend accepting this; do not fail the paid review over it.
6. **GitHub compare truncation on huge diffs** would drop findings in files missing from the diff. Recommend: when the compare holds more than about 250 files, treat it as Unreachable. The threshold is unmeasured, so it goes in UNVERIFIED.md.
7. **Dropped findings and approval.** Dropped findings never reach the orchestrator, so they cannot block approval. That matches the intent; no change.

### 5. Tests
**`NewFindingScopeTest`** (pure):
- `firstReviewIsUntouched`: `NotBounded` returns the same result and summary.
- `sameHeadKeepsOnlyMajorAndAbove`: BLOCKER and MAJOR are kept, MINOR, INFO and NIT are dropped, and the count is in the summary.
- `unchangedLineOfChangedFileIsDropped`: a MINOR on a context line of a file with added lines is dropped.
- `addedLineIsKept`, and `rangeOverlappingAddedLineIsKept`.
- `majorOnUnchangedLineIsKept`.
- `renamedFileMatchesNewPath`:
  - with an edit, a MINOR on an added line under the new path is kept;
  - a pure rename keeps only MAJOR and above.
- `deletionPointIsInScope`.
- `tooLargePatchKeepsFile`.
- `unreachableKeepsAllAndSaysSo`: every finding is kept and the note appears even with zero drops.
- `degradedResultUntouched`.
- `noDropsAddsNoSentence`.

**`InterHeadDiffTest`**:
- `nullHeadIsNotBounded`
- `equalHeadSkipsFetch`: a fake that throws on any call proves no fetch is made.
- `blankCompareIsSameHead`
- `nullCompareIsUnreachable`
- `throwingCompareIsUnreachable`: a 404 `ScmApiException`.
- `contentIsChanged`

**`ReviewWorkerTest` additions**:
- `reReviewWithNoOpenFindingsDropsOutOfScopeMinor`: a prior with an empty findings list and a plain REVIEW; the persisted and emitted result lack the finding and the summary counts it.
- `forcePushedPriorHeadPostsAllWithNote`
- `replayReEmitsBoundedResult`: an `AlreadyPosted` claim re-emits without fetching again.

**`HarnessReviewWorkerPrepareTest`**:
- `reviewWithPriorRemembersHead`
- `firstReviewWritesNoScopeKey`
- `redeliveredPrepareKeepsFirstHead`

**`HarnessReviewWorkerFinishTest`**:
- `reviewKindIsBounded`
- `reconcileKindIsBoundedAfterCollisions`
- `missingScopeKeyLeavesResult`

**`HarnessReviewStartTest`**:
- `priorWithNoOpenFindingsSendsReviewWithPrior`: kind is REVIEW and `priorRun.headCommit()` is set.

Each guard must be mutation-checked: break the one line and exactly one test fails. These are the exempt comparison, the blank→SameHead branch, the throw→Unreachable branch and the filter at `HarnessReviewStart:142`.

Nothing was built or run; all of this comes from reading the code. The files involved are under `E:\Projects\Stukans\code-spire-worktrees\feat-review-quality-2a\`:
- `spire-review-worker\src\main\java\dev\codespire\worker\pipeline\ReviewWorker.java`
- `spire-review-worker\src\main\java\dev\codespire\worker\pipeline\HarnessReviewWorker.java`
- `spire-orchestrator\src\main\java\dev\codespire\orchestrator\review\run\HarnessReviewStart.java`
