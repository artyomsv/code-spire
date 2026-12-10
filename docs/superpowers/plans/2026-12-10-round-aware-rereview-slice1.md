# Round-aware re-review, slice 1: rounds, the blocking level and the off-delta filter

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** From a repository's round threshold (default 3) only Major and above block a pull request, and a new
finding off the lines changed since the last reviewed head is listed instead of posted unless it is a Blocker.

**Architecture:** The orchestrator counts a pull request's posted reviews from its event stream, turns the count
and the repository setting into a `ReviewRound`, and carries it on the review commands. The review worker's
existing post-parse filter (`NewFindingScope`) reads it; the orchestrator raises "Block approval at" to Major for
the verdict, the land gate and the review page. What the model reads does not change in this slice.

**Tech Stack:** Java 25, Quarkus 3.38, Gradle Kotlin DSL, Postgres (Flyway), Kafka commands as Jackson records,
React + TypeScript + vitest.

**Spec:** `docs/superpowers/specs/2026-12-10-round-aware-rereview-design.md` (sections 1, 2, 3, 6, 7, 8 and
"Slices", item 1). Read it first. Part of #391. Pull request #531, branch `docs/round-aware-rereview-spec`.

## Global Constraints

- **No builds, tests or linters on this host.** No `gradlew`, no `npm test`, no `tsc`. Every verification step is:
  commit, `git push`, `gh pr checks 531 --watch`, and on red `gh run view <run-id> --log-failed`. Report the
  check names and results you read. One push per task unless a step says otherwise.
- **CI jobs** (`.github/workflows/ci.yml`): `fast tests` runs `testFast` (spire-contract, spire-llm, the SCM
  adapters, spire-arch); `service tests (workers, gateway)` runs `testServicesRest` (spire-review-worker);
  `service tests (orchestrator 1/3..3/3)` runs spire-orchestrator; `dashboard` runs the UI tests, TypeScript and
  build. Each task names the job that proves it.
- **Commits:** imperative, 72 characters on the first line, body for non-trivial changes, `Part of #391`. No
  closing keyword before an issue number. No mention of AI authorship, no co-author trailer.
- After a push that addresses review findings or red CI:
  `node "$HOME/.claude/skills/pr-review/scripts/pr-review.mjs" request-review --pr 531`.
- **Files stay under about 300 lines.** `NewFindingScope.java` (297) and `NewFindingScopeTest.java` (305) are
  split in Task 2 before anything is added to them.
- **Wire records:** a new component gets a wither next to the record; every shorter constructor keeps working;
  `ContractSchemaSnapshotTest` is updated on purpose. A command without the new component behaves as today.
- **spire-contract stays framework-free** (JDK and `jackson-annotations` only).
- **Setting:** label "Only Major and above block from round"; column `repository.major_blocks_from_round`;
  JSON field `majorBlocksFromRound`; values `0` (Never) and `2` to `6`; default `3` for every repository,
  existing ones included.
- **Migration:** `V134` (highest on origin/master on 2026-12-10 is `V133__review_agent_fanout_closed.sql`).
  Run `git ls-tree -r --name-only origin/master | grep db/migration/V13` again before writing it; take the next
  free number if master moved.
- **Never fabricate data.** Test rows use `TEST-` ids and obviously synthetic values.
- A BLOCKER is posted in every round, anywhere. Open prior findings are always verified. Nothing in this slice
  changes what the model reads, except one severity sentence.
- A saga test fake must override every method a new path reaches (CLAUDE.md, Gotchas).

## Review Focus

1. **A pull request already past round 3 when this deploys.** Its next review must be `MAJOR_BLOCKS` at once:
   the count reads the `ReviewCompleted` events already in the stream. Test in Task 6.
2. **A command produced before the deploy, read after it** (no `reviewRound` in the JSON). It must behave as
   today, not fail to parse and not be bounded as round 1. Test in Task 1 and Task 5.
3. **The round cannot be read** (database fault, unknown repository). No round is sent and the level is not
   raised: today's behaviour, never a guess. Tests in Task 6 and Task 7.
4. **A repository that blocks at Blocker, in round 4.** The level stays Blocker; a Major on a changed line is
   posted and does not block; no round line is written. Test in Task 7.
5. **A finding on a file the compare shows but the pull request's own diff does not** (it came in by merging the
   target branch). It is off the delta in every round. Test in Task 3.

## File Structure

| File | Responsibility |
|---|---|
| `spire-contract/.../review/ReviewRound.java` (new) | The round number, the threshold, and the mode derived from them |
| `spire-contract/.../command/ActionCommand.java` | `reviewRound` on `GenerateReview`, `FinishHarnessReview`, `MergeFindings` |
| `spire-contract/.../port/DiffSource.java` | `isAncestor` |
| `spire-scm-github/.../GitHubDiffSource.java`, `spire-scm-gitlab/.../GitLabDiffSource.java` | `isAncestor` per forge |
| `spire-review-worker/.../pipeline/DroppedFindingsNote.java` (new) | The listed note: one line per finding not posted (moved out of `NewFindingScope`) |
| `spire-review-worker/.../pipeline/DeltaLines.java` (new) | Changed new-side lines of a diff (moved), and their intersection with the pull request's own |
| `spire-review-worker/.../pipeline/NewFindingScope.java` | Which new findings are posted, per mode |
| `spire-review-worker/.../pipeline/InterHeadDiff.java` | Ancestry: a prior head that is not an ancestor is `Unreachable` |
| `ReviewWorker.java`, `HarnessScope.java`, `MergeWorker.java` (worker) | Pass the round and the pull request's lines to the filter |
| `spire-orchestrator/.../db/migration/V134__major_blocks_from_round.sql` (new) | The column |
| `spire-orchestrator/.../repository/MajorBlocksFromRound.java` (new) | Parse and validate the setting |
| `RepositoryInput`, `RepositoryView`, `RepositoryRegistry` (orchestrator) | Store and read it |
| `spire-orchestrator/.../llm/ReviewRuns.java` | `reviewRound(reviewId)` from the stream |
| `spire-orchestrator/.../pipeline/ReviewRounds.java` (new) | Round + setting → `ReviewRound`, and the effective level |
| `ResultSaga`, `AgentResults`, `HarnessReviewResults` (orchestrator) | Put the round on the three commands |
| `ReviewPostSettings`, `ReviewVerdictDecision`, `WorkReview`, `OpenFindingCounts` | Use the effective level; the round line |
| `PromptCatalog`, `ReviewPromptBuilder`, `HarnessReviewPrompt` | The severity sentence |
| `spire-ui/src/components/repositories/RepositorySwitches.tsx`, `repositoriesApi.ts`, `RepositoryForm.tsx`, `RepositorySettings.tsx` | The select |

Paths under `...` are `src/main/java/dev/codespire/<module package>/`; tests mirror them under `src/test/java`.

---

### Task 1: `ReviewRound` and the commands that carry it

**Files:**
- Create: `spire-contract/src/main/java/dev/codespire/contract/review/ReviewRound.java`
- Modify: `spire-contract/src/main/java/dev/codespire/contract/command/ActionCommand.java` (`GenerateReview`,
  `FinishHarnessReview`, `MergeFindings`)
- Test: `spire-contract/src/test/java/dev/codespire/contract/review/ReviewRoundTest.java`,
  `spire-contract/src/test/java/dev/codespire/contract/command/ReviewRoundOnCommandsTest.java`, and the
  `ContractSchemaSnapshotTest` snapshot files.

**Interfaces:**
- Produces:
  ```java
  public record ReviewRound(int number, int majorBlocksFrom) {
      public enum Mode { FULL, DELTA, MAJOR_BLOCKS }
      public static final int NEVER = 0;
      public Mode mode();            // number <= 1 FULL; majorBlocksFrom == NEVER or number < majorBlocksFrom DELTA; else MAJOR_BLOCKS
      public boolean majorBlocks();  // mode() == MAJOR_BLOCKS
  }
  ```
  The compact constructor refuses `number < 1` and a `majorBlocksFrom` that is not 0 or 2 to 6
  (`IllegalArgumentException`). `mode` and `majorBlocks` are not serialised (`@JsonIgnore`).
- Produces: a nullable last component `ReviewRound reviewRound` on `GenerateReview`, `FinishHarnessReview` and
  `MergeFindings`, each with `withReviewRound(ReviewRound)`. Every existing constructor keeps its signature and
  passes `null`. `null` means "an orchestrator from before rounds".

- [ ] **Step 1: Write the tests**

`ReviewRoundTest`:
```java
@Test void roundOneIsFull()            { assertEquals(Mode.FULL, new ReviewRound(1, 3).mode()); }
@Test void roundTwoIsDeltaAtThree()    { assertEquals(Mode.DELTA, new ReviewRound(2, 3).mode()); }
@Test void theThresholdRoundBlocksAtMajor() { assertEquals(Mode.MAJOR_BLOCKS, new ReviewRound(3, 3).mode()); }
@Test void neverKeepsDelta()           { assertEquals(Mode.DELTA, new ReviewRound(40, ReviewRound.NEVER).mode()); }
@Test void thresholdTwoHasNoDeltaRound() { assertEquals(Mode.MAJOR_BLOCKS, new ReviewRound(2, 2).mode()); }
@Test void refusesRoundZeroAndThresholdsOneAndSeven() // three assertThrows(IllegalArgumentException.class, ...)
```
`ReviewRoundOnCommandsTest`, with the plain `ObjectMapper` the other contract wire tests use:
- each of the three commands, built by an existing shorter constructor, has `reviewRound() == null`;
- `withReviewRound(new ReviewRound(4, 3))` keeps every other component equal (compare with a second wither call
  that sets `null` back: the two records are `equals`);
- a round trip through JSON keeps `number` 4 and `majorBlocksFrom` 3, and the JSON has no `mode` key;
- JSON written without the component reads back with `reviewRound() == null`.

- [ ] **Step 2: Implement `ReviewRound` and the three components with their withers**

- [ ] **Step 3: Update the schema snapshots** that `ContractSchemaSnapshotTest` names for the three commands.

- [ ] **Step 4: Commit, push, read CI**

```bash
git add spire-contract && git commit -m "Add the review round to the review commands" -m "Part of #391" && git push
gh pr checks 531 --watch
```
Expected: `fast tests` green (ReviewRoundTest, ReviewRoundOnCommandsTest, ContractSchemaSnapshotTest). On red:
`gh run view <run-id> --log-failed`. If the snapshot test fails, its message prints the expected file content.

---

### Task 2: Split `NewFindingScope` (no behaviour change)

**Files:**
- Create: `spire-review-worker/src/main/java/dev/codespire/worker/pipeline/DroppedFindingsNote.java`,
  `.../pipeline/DeltaLines.java`
- Modify: `.../pipeline/NewFindingScope.java`, and the callers of the moved statics (`InterHeadDiff`)
- Test: move, do not rewrite: `DroppedFindingsNoteTest.java`, `DeltaLinesTest.java` take the matching cases out
  of `NewFindingScopeTest.java`.

**Interfaces:**
- Produces (package-private, moved unchanged):
  - `DroppedFindingsNote`: `LISTED`, `MESSAGE_CHARS`, `PATH_CHARS`, `INPUT_CHARS`, `static String listOf(List<Finding> all, List<Finding> kept)`, `oneLine`, `visible`, `codeSpan`.
  - `DeltaLines`: `WHOLE_FILE`, `static Map<String, Set<Integer>> changedNewLines(List<FilePatch> patches)`,
    `static boolean inScope(Finding finding, Map<String, Set<Integer>> changed)`.
  - `NewFindingScope` keeps `bound`, `BODY_BUDGET`, `atLeastMajor` and the two private note builders.

- [ ] **Step 1: Move the code and its tests.** Each test method moves with its body unchanged, only the class
  it calls is renamed. No assertion changes. All three source files and all three test files end under 300 lines.

- [ ] **Step 2: Commit, push, read CI**

```bash
git add spire-review-worker && git commit -m "Split the re-review scope bound into three files" -m "No behaviour change: the listed note and the changed-line reading move out of NewFindingScope. Part of #391" && git push
gh pr checks 531 --watch
```
Expected: `service tests (workers, gateway)` green with the same number of scope test cases as before the move
(count `@Test` in the three files against the old one before committing).

---

### Task 3: The delta is the compare intersected with the pull request's own lines

**Files:**
- Modify: `.../pipeline/DeltaLines.java`, `.../pipeline/InterHeadDiff.java`, `.../pipeline/ReviewWorker.java`,
  `.../pipeline/HarnessScope.java`, `.../pipeline/MergeWorker.java`
- Test: `DeltaLinesTest.java`, `ReviewWorkerScopeBoundTest.java`, `HarnessScopeTest.java`

**Interfaces:**
- Produces: `static Map<String, Set<Integer>> DeltaLines.intersect(Map<String, Set<Integer>> compare, Map<String, Set<Integer>> pullRequest)`.
  A path missing from `pullRequest` is dropped. `WHOLE_FILE` on one side yields the other side's set; on both,
  `WHOLE_FILE`. Otherwise the set intersection (an empty set stays in the map).
- Produces: `InterHeadDiff.Changed within(Map<String, Set<Integer>> pullRequestLines)` on `Changed` (same prior
  head, intersected lines), and `InterHeadDiff withinPullRequest(InterHeadDiff diff, List<FilePatch> pullRequestFiles)`
  as a static on the interface: returns `diff` unchanged for every other variant, and for a null
  `pullRequestFiles` (the pull request's diff could not be read: fail open).
- The three call sites wrap their `InterHeadDiff` with `withinPullRequest` before `NewFindingScope.bound`.
  `ReviewWorker` already holds the pull request's diff (`material.diff().files()`). `HarnessScope` and
  `MergeWorker` read it with `DiffSource.fetchDiff(repo, prId, commit)` inside a `try`; a `RuntimeException`
  logs at info and passes `null`.

- [ ] **Step 1: Write the tests**

`DeltaLinesTest`:
```java
@Test void aFileOnlyInTheCompareIsNotDelta()      // compare {a.md:[3], merged.md:[1]}, pr {a.md:[3,9]} -> {a.md:[3]}
@Test void linesMergedIntoAPullRequestFileAreNotDelta() // compare {a.md:[3,40]}, pr {a.md:[3]} -> {a.md:[3]}
@Test void wholeFileOnOneSideTakesTheOther()      // compare {a.bin:WHOLE_FILE}, pr {a.bin:[5]} -> {a.bin:[5]}; and the reverse
@Test void wholeFileOnBothSidesStaysWhole()       // assertSame(DeltaLines.WHOLE_FILE, result.get("a.bin"))
```
`ReviewWorkerScopeBoundTest`, one case: the compare adds line 40 of `a.md`, the pull request's diff does not
contain line 40, the model reports a MINOR on `a.md:40`; the posted result has no finding and the summary lists
`a.md:40`.
`HarnessScopeTest`, one case: `fetchDiff` throws; the MINOR on a compare line is still posted (fail open).

- [ ] **Step 2: Implement `intersect`, `within`, `withinPullRequest` and the three call sites.**

- [ ] **Step 3: Commit, push, read CI**

```bash
git add spire-review-worker && git commit -m "Bound new findings to the pull request's own changed lines" -m "A merge from the target branch no longer widens the re-review scope. Part of #391" && git push
gh pr checks 531 --watch
```
Expected: `service tests (workers, gateway)` green.

---

### Task 4: A prior head that is not an ancestor is unreachable

**Files:**
- Modify: `spire-contract/src/main/java/dev/codespire/contract/port/DiffSource.java`,
  `spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubDiffSource.java`,
  `spire-scm-gitlab/src/main/java/dev/codespire/scm/gitlab/GitLabDiffSource.java`,
  `spire-review-worker/src/main/java/dev/codespire/worker/adapters/RetryingDiffSource.java`,
  `.../pipeline/InterHeadDiff.java`
- Test: the WireMock test class beside each forge's existing compare test; `InterHeadDiffTest.java` (create it
  in the worker's pipeline test package if no test of `InterHeadDiff.fetch` exists).

**Interfaces:**
- Produces: `default Optional<Boolean> isAncestor(RepoRef repo, String ancestor, String head) { return Optional.empty(); }`
  on `DiffSource`. Empty means "this forge cannot say"; it never throws for "not found" (that is `Optional.of(false)`).
  - GitHub: `GET /repos/{full}/compare/{ancestor}...{head}` as JSON; true when `merge_base_commit.sha` equals
    `ancestor` (full SHA compare, case-insensitive); a 404 is false.
  - GitLab: `GET /projects/{id}/repository/merge_base?refs[]={ancestor}&refs[]={head}`; true when `id` equals
    `ancestor`; a 404 or 400 is false.
  - Bitbucket keeps the default.
  - `RetryingDiffSource` delegates with its `withRetry`.
- `InterHeadDiff.fetch`: after the same-head check and before the compare, `Optional.of(false)` returns
  `Unreachable(priorHead)`. `Optional.empty()`, `true`, and a `RuntimeException` from `isAncestor` continue to the
  compare as today.

- [ ] **Step 1: Write the tests**

`InterHeadDiffTest`, with a hand-written `DiffSource` fake:
```java
@Test void aRewrittenHistoryIsUnreachable()   // isAncestor -> Optional.of(false); compare would return a diff; assertInstanceOf(Unreachable.class, ...); the fake's compare was never called
@Test void anUnknownAncestryStillCompares()   // Optional.empty() -> Changed
@Test void aFailedAncestryReadStillCompares() // isAncestor throws -> Changed
```
Per forge, two WireMock cases: the merge base is the prior head → `Optional.of(true)`; it is another commit →
`Optional.of(false)`. GitHub adds: 404 → `Optional.of(false)`.

- [ ] **Step 2: Implement.**

- [ ] **Step 3: Commit, push, read CI**

```bash
git add spire-contract spire-scm-github spire-scm-gitlab spire-review-worker && git commit -m "Treat a prior head that is not an ancestor as unreachable" -m "A compare of a rewritten history reads as a delta and is not one. Part of #391" && git push
gh pr checks 531 --watch
```
Expected: `fast tests` green (the two forge tests), `service tests (workers, gateway)` green (InterHeadDiffTest).

---

### Task 5: The filter per mode (RED push, then GREEN)

**Files:**
- Modify: `.../pipeline/NewFindingScope.java`, `ReviewWorker.java`, `HarnessScope.java`, `MergeWorker.java`,
  `HarnessReviewWorker.java` (it calls `HarnessScope` with the finish command)
- Test: create `spire-review-worker/src/test/java/dev/codespire/worker/pipeline/NewFindingScopeRoundTest.java`;
  one case each in `ReviewWorkerScopeBoundTest.java` and `HarnessScopeTest.java`.

**Interfaces:**
- Consumes: `ReviewRound` (Task 1), `command.reviewRound()` on the three commands, `DeltaLines` (Task 2, 3).
- Produces: `static ReviewResult NewFindingScope.bound(ReviewResult result, InterHeadDiff diff, ReviewRound round)`.
  The two-argument `bound` stays and calls it with `null`. Rule:

  | `round` | `Changed` | `SameHead` | `Unreachable` | `NotBounded` |
  |---|---|---|---|---|
  | `null`, `FULL` or `DELTA` | today's rule | today's rule | today's rule | unchanged |
  | `MAJOR_BLOCKS` | keep a finding when it is a BLOCKER or `DeltaLines.inScope` | keep BLOCKER only | keep all; write the "could not be compared" note when any finding is not a BLOCKER | unchanged |

- Exact note text in `MAJOR_BLOCKS`, replacing "below Major" and the reason (the list after it is unchanged):
  `"\n\n> **Note:** " + n + " new finding(s) " + was/were + " not posted: " + why + ". From round " + round.majorBlocksFrom() + " a new finding off the changed lines is posted only when it is a Blocker."`
  with the existing singular and plural forms and the existing `why` strings. The listed sentence that follows
  ("It does not block, and it is listed here…") stays.

- [ ] **Step 1: Write the failing tests**

`NewFindingScopeRoundTest`, using the finding and diff helpers `NewFindingScopeTest` already has (move shared
helpers to a package-private `ScopeFixtures` if both files need them):
```java
ReviewRound LATE = new ReviewRound(4, 3);
ReviewRound EARLY = new ReviewRound(2, 3);
@Test void aMajorOffTheDeltaIsListedInALateRound()   // Changed{a.java:[10]}, MAJOR at a.java:50 -> findings empty; summary contains "`a.java:50` (Major)" and "From round 3"
@Test void aMajorOffTheDeltaIsPostedInAnEarlyRound() // same input, EARLY -> the finding is kept, summary unchanged
@Test void aBlockerOffTheDeltaIsAlwaysPosted()       // LATE, BLOCKER at a.java:50 -> kept
@Test void aMinorOnTheDeltaIsPostedInALateRound()    // LATE, MINOR at a.java:10 -> kept, no note
@Test void aMajorOnTheDeltaIsPostedInALateRound()    // LATE, MAJOR at a.java:10 -> kept
@Test void theSameHeadKeepsOnlyABlockerInALateRound()// SameHead, LATE, [MAJOR, BLOCKER] -> only the BLOCKER
@Test void anUnreachableHeadDropsNothingInALateRound()// Unreachable, LATE, [MAJOR off, MINOR off] -> both kept; summary contains "could not be compared"
@Test void noRoundIsTodaysRule()                     // round null, MAJOR off the delta -> kept (the command predates rounds)
@Test void aFirstRoundWithAPriorHeadIsTodaysRule()   // new ReviewRound(1, 3), Changed, MINOR off -> dropped and listed with "below Major"
```
`ReviewWorkerScopeBoundTest`: a `GenerateReview` with `withReviewRound(new ReviewRound(4, 3))`, the model reports
a MAJOR on an unchanged line → `ReviewGenerated.result().findings()` is empty and the summary lists it.
`HarnessScopeTest`: the same through `FinishHarnessReview.withReviewRound`.

- [ ] **Step 2: Commit the tests with a `bound(result, diff, round)` that ignores `round`, push, read CI (RED)**

```bash
git add spire-review-worker && git commit -m "Test the re-review filter per round" -m "Red on purpose: the filter does not read the round yet. Part of #391" && git push
gh pr checks 531 --watch
```
Expected: `service tests (workers, gateway)` red, and `gh run view <run-id> --log-failed` names exactly
`aMajorOffTheDeltaIsListedInALateRound`, `theSameHeadKeepsOnlyABlockerInALateRound`,
`anUnreachableHeadDropsNothingInALateRound` (its note) and the two worker cases. Any other failure is a defect
in the tests: fix it before Step 3.

- [ ] **Step 3: Implement the rule and pass `command.reviewRound()` at the three call sites.**

- [ ] **Step 4: Commit, push, read CI (GREEN)**

```bash
git add spire-review-worker && git commit -m "List a late-round finding off the changed lines" -m "From the repository's round threshold a new finding off the lines changed since the last reviewed head is listed, not posted, unless it is a Blocker. Part of #391" && git push
gh pr checks 531 --watch
```
Expected: `service tests (workers, gateway)` green.

---

### Task 6: The setting, the round count and the round on the commands

**Files:**
- Create: `spire-orchestrator/src/main/resources/db/migration/V134__major_blocks_from_round.sql`,
  `spire-orchestrator/src/main/java/dev/codespire/orchestrator/repository/MajorBlocksFromRound.java`,
  `spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ReviewRounds.java`
- Modify: `repository/RepositoryInput.java`, `RepositoryView.java`, `RepositoryRegistry.java`,
  `llm/ReviewRuns.java`, `pipeline/ResultSaga.java` (the `GenerateReview` emit, near line 322),
  `pipeline/AgentResults.java` (the `MergeFindings` emit, near line 274),
  `review/run/HarnessReviewResults.java` (the `FinishHarnessReview` emit, near line 222)
- Test: `repository/MajorBlocksFromRoundTest.java`, `repository/RepositoryResourceTest.java`,
  `llm/ReviewRunsRoundTest.java` (new, beside `ReviewRunsFailureTest`), `pipeline/ReviewRoundsTest.java` (new),
  one case in the existing saga test of each emit, and the saga fakes (`SagaRepositoryFakes`,
  `HarnessSagaProjection`) for every new method.

**Interfaces:**
- Migration, exactly:
  ```sql
  ALTER TABLE repository ADD COLUMN major_blocks_from_round INT NOT NULL DEFAULT 3
      CHECK (major_blocks_from_round = 0 OR major_blocks_from_round BETWEEN 2 AND 6);
  ```
- Produces: `MajorBlocksFromRound`: `int DEFAULT = 3`, `int NEVER = 0`,
  `static int parse(Integer value)` (null → `DEFAULT`; 0 or 2 to 6 → the value; anything else
  `IllegalArgumentException("Only Major and above block from round: choose 0 (never) or 2 to 6, not " + value)`).
- Produces: a nullable `Integer majorBlocksFromRound` as the last component of `RepositoryInput`, an
  `int majorBlocksFromRound` as the last component of `RepositoryView`; older constructors keep working (null and
  `DEFAULT`). An update with null keeps the stored value (the `COALESCE` pattern the row already uses); an insert
  with null stores 3. `RepositoryRegistry.majorBlocksFromRound(UUID repositoryId)` returns `OptionalInt`, empty
  for an unknown repository.
- Produces: `OptionalInt ReviewRuns.reviewRound(String reviewId)`: 1 + the count of `ReviewCompleted` events in
  the review's stream, read like `currentRun` reads `REQUEST_EVENT` (declare `COMPLETED_EVENT` the same way). Empty
  on `SQLException`, logged at error. **Slice 1 counts every `ReviewCompleted`**, a degraded or partial review
  included (see "Spec gaps", 1).
- Produces: `ReviewRounds` (`@ApplicationScoped`, constructor takes `ReviewRuns`, `ReviewProjection`,
  `RepositoryRegistry`): `Optional<ReviewRound> of(String reviewId)`. Empty when the round cannot be read or the
  review has no known repository; else `new ReviewRound(round, setting)`.
- The three emits call `.withReviewRound(reviewRounds.of(reviewId).orElse(null))`.

- [ ] **Step 1: Write the tests**

`MajorBlocksFromRoundTest`: null → 3; 0, 2, 6 → themselves; 1, 7, -1 → `IllegalArgumentException` whose message
ends with the value.
`RepositoryResourceTest`: a create without the field reads back 3; an update to 0 reads back 0; an update to 7
answers 400 with the message; an update without the field keeps 0.
`ReviewRunsRoundTest` (test database, `TEST-` review id): no `ReviewCompleted` → 1; four `ReviewCompleted` → 5
(Review Focus 1: rows that existed before the feature count); `ReviewRequested` rows do not count; a closed data
source → `OptionalInt.empty()` (Review Focus 3).
`ReviewRoundsTest` (fakes): round 4, setting 3 → `ReviewRound(4, 3)`; unreadable round → empty; unknown
repository → empty; setting 0 → `ReviewRound(4, 0)` whose mode is `DELTA`.
Saga cases: each emitted command carries `ReviewRound(2, 3)` when the stream holds one `ReviewCompleted`, and a
null round when `ReviewRounds` answers empty.

- [ ] **Step 2: Implement.** Override every new projection or registry method in the saga fakes, each with a
  comment saying which path reaches it.

- [ ] **Step 3: Commit, push, read CI**

```bash
git add spire-orchestrator && git commit -m "Count review rounds and store the round threshold" -m "V134 adds repository.major_blocks_from_round (default 3). The orchestrator counts a pull request's posted reviews and sends the round on the review commands. Part of #391" && git push
gh pr checks 531 --watch
```
Expected: all three `service tests (orchestrator n/3)` green. A Flyway failure shows in every shard's first test.

---

### Task 7: Only Major and above block from the threshold (RED push, then GREEN)

**Files:**
- Modify: `repository/BlockApprovalAt.java`, `pipeline/ReviewRounds.java`, `pipeline/ReviewPostSettings.java`,
  `pipeline/ReviewVerdictDecision.java`, `work/WorkReview.java`, `readmodel/OpenFindingCounts.java`,
  `readmodel/ReviewProjection.java` (the caller of `levelOf`)
- Test: `repository/BlockApprovalAtTest.java`, `pipeline/ReviewVerdictDecisionTest.java`,
  `pipeline/ResultSagaBlockApprovalAtTest.java`, `readmodel/ReviewProjectionBlockingTest.java`,
  `work/WorkReviewIT.java`

**Interfaces:**
- Consumes: `ReviewRound`, `ReviewRounds.of`, `ReviewRuns.reviewRound` (Task 6).
- Produces: `BlockApprovalAt raisedToMajor()` on the enum: `MINOR` → `MAJOR`, the others unchanged.
- Produces on `ReviewRounds`:
  - `BlockApprovalAt effectiveLevel(BlockApprovalAt repositoryLevel, Optional<ReviewRound> round)`:
    `raisedToMajor()` when the round is present and `majorBlocks()`, else `repositoryLevel`.
  - `Optional<ReviewRound> lastPosted(String reviewId)`: the round of the last posted review (the count of
    `ReviewCompleted`, at least 1), for readers that run after a review was posted.
- `ReviewPostSettings.decide` uses `effectiveLevel(level, reviewRounds.of(reviewId))` for both
  `openBlocking(reviewId, …)` and `VerdictFacts.blockAt`. `ReviewPostSettings.Sources` gains `ReviewRounds`.
- `VerdictFacts` gains a nullable `String raisedFrom` (the repository level's lower-case name when the level was
  raised, else null) with a wither; `openReason` appends `" · round " + number + ", repository level " + raisedFrom`
  when it is set. Example: `no_open_at_or_above_major · round 4, repository level minor`.
- `WorkReview.openBlocking` and `OpenFindingCounts.levelOf` use `effectiveLevel(level, lastPosted(reviewId))`, so
  the land gate and the review page's `openBlocking` and `blockApprovalAt` agree with the posted verdict.
- **The round line** (spec §7, adapted, see "Spec gaps", 2): `ReviewPostSettings.posted` prepends it to the
  summary only when the level was raised. Exact text, `n` = open findings that count at the repository level and
  not at the effective one (`openBlocking(reviewId, repositoryLevel) - openBlocking(reviewId, effective)`):
  - `n == 0`: `"**Round 4.** From round 3 only findings at Major and above block this pull request.\n\n"`
  - `n == 1`: `"**Round 4.** From round 3 only findings at Major and above block this pull request; 1 open finding below Major does not.\n\n"`
  - `n > 1`: `"… block this pull request; " + n + " open findings below Major do not.\n\n"`
  A CI notice, when present, stays first.

- [ ] **Step 1: Write the failing tests**

`BlockApprovalAtTest`: `MINOR.raisedToMajor() == MAJOR`; `MAJOR` and `BLOCKER` return themselves.
`ReviewVerdictDecisionTest`: facts with `openBlocking` 0, level `MAJOR`, `raisedFrom` `"minor"`, round 4 →
`APPROVE` and the reason ends with `round 4, repository level minor`.
`ResultSagaBlockApprovalAtTest` (the repository blocks at `MINOR`, setting 3):
```java
@Test void aMinorHoldsThePullRequestInRoundTwo()      // one ReviewCompleted in the stream, one open MINOR -> REQUEST_CHANGES, summary has no "**Round"
@Test void aMinorNoLongerHoldsItInRoundThree()        // two ReviewCompleted, one open MINOR -> APPROVE; summary starts with "**Round 3.** From round 3 only findings at Major and above block this pull request; 1 open finding below Major does not."
@Test void aMajorStillHoldsItInRoundThree()           // two ReviewCompleted, one open MAJOR -> REQUEST_CHANGES
@Test void neverKeepsTheRepositoryLevel()             // setting 0, five ReviewCompleted, one open MINOR -> REQUEST_CHANGES
@Test void aRepositoryAtBlockerIsUntouchedInRoundFour() // level BLOCKER, three ReviewCompleted, one open MAJOR -> APPROVE, reason "no_open_blockers", no round line (Review Focus 4)
@Test void anUnreadableRoundKeepsTheRepositoryLevel() // ReviewRounds answers empty, one open MINOR -> REQUEST_CHANGES (Review Focus 3)
```
`ReviewProjectionBlockingTest`: a review with two `ReviewCompleted`, setting 3, level `MINOR`, one open MINOR →
`detail.openBlocking() == 0` and `detail.blockApprovalAt()` is `"MAJOR"`.
`WorkReviewIT`: the same state → the land gate does not wait on the MINOR; with one `ReviewCompleted` it does.

- [ ] **Step 2: Commit the tests with stubs that return the repository level, push, read CI (RED)**

```bash
git add spire-orchestrator && git commit -m "Test the blocking level per review round" -m "Red on purpose: the level is not raised yet. Part of #391" && git push
gh pr checks 531 --watch
```
Expected: the orchestrator shards red on exactly `aMinorNoLongerHoldsItInRoundThree`, the decision reason case,
the projection case, the first `WorkReviewIT` assertion and `raisedToMajor`.

- [ ] **Step 3: Implement.**

- [ ] **Step 4: Commit, push, read CI (GREEN)**

```bash
git add spire-orchestrator && git commit -m "Block only at Major and above from the round threshold" -m "From the repository's threshold round the verdict, the land gate and the review page count open findings at Major and above. A repository blocking at Blocker is unchanged. Part of #391" && git push
gh pr checks 531 --watch
```
Expected: all three `service tests (orchestrator n/3)` green.

---

### Task 8: The severity sentence

**Files:**
- Modify: `spire-contract/src/main/java/dev/codespire/contract/llm/PromptCatalog.java`,
  `spire-llm/src/main/java/dev/codespire/llm/ReviewPromptBuilder.java`,
  `spire-review-worker/.../pipeline/ReviewWorker.java` (the `buildWithAdditions` call),
  `spire-orchestrator/.../review/run/HarnessReviewPrompt.java` and its caller that composes the run's prompt
- Test: `ReviewPromptBuilder`'s existing test class, `HarnessReviewPromptTest`

**Interfaces:**
- Produces: `public static final String PromptCatalog.LATE_ROUND_SEVERITY =
  "Severity in this round: MAJOR is a bug or risk a user meets in ordinary use; a failure that needs an unlikely input is MINOR.";`
- `ReviewPromptBuilder.ReviewInput` gains a last component `boolean lateRound` (older constructor: false). When
  true the sentence is appended to the system text after the lens bases and additions, before the locked suffix.
  `ReviewWorker` passes `command.reviewRound() != null && command.reviewRound().majorBlocks()`.
- `HarnessReviewPrompt.ReviewTarget` gains a last component `boolean lateRound` (older constructors: false). When
  true `compose` and `composeReReview` put the sentence on its own line directly before `SELF_CHECK`. The caller
  sets it from `reviewRounds.of(reviewId)`.
- No other late-round instruction is added (spec §4: new code is always reviewed fully).

- [ ] **Step 1: Write the tests**

- API: `lateRound` true → the built system text contains the sentence exactly once; false → it does not, and
  the built prompt equals the prompt built by the older constructor (so no prompt baseline moves).
- Harness: the same two assertions for `compose` and for `composeReReview`; with `lateRound` true the sentence's
  index is before the index of `SELF_CHECK`.

- [ ] **Step 2: Implement.**

- [ ] **Step 3: Commit, push, read CI**

```bash
git add spire-contract spire-llm spire-review-worker spire-orchestrator && git commit -m "Say what Major means once only Major blocks" -m "One severity sentence in the review prompt from the threshold round, on both paths. Part of #391" && git push
gh pr checks 531 --watch
```
Expected: `fast tests`, `service tests (workers, gateway)` and the orchestrator shards green. A prompt baseline
test that fails means the sentence leaked into the default prompt: fix the condition, do not update the baseline.

---

### Task 9: The setting on the repository screen

**Files:**
- Modify: `spire-ui/src/components/repositories/repositoriesApi.ts`, `RepositorySwitches.tsx`,
  `RepositoryForm.tsx`, `RepositorySettings.tsx`, `factory/factoryFixtures.ts` and any fixture the type checker
  names
- Test: create `spire-ui/src/components/repositories/RepositoryMajorBlocksFromRound.test.tsx` (model it on
  `RepositoryVerdictLabels.test.tsx`)

**Interfaces:**
- Consumes: the JSON field `majorBlocksFromRound` (Task 6).
- Produces: `majorBlocksFromRound: number` on the repository view and input interfaces in `repositoriesApi.ts`
  (`interface`, not `type`); the form's initial value 3; settings read `repository.majorBlocksFromRound ?? 3`.
- In `RepositorySwitches.tsx`, directly under "Block approval at": a `<select aria-label="Only Major and above block from round">`
  with options, in order: value `0` "Never", then `2` "Round 2" … `6` "Round 6". Hint text under it:
  "From this round a finding below Major is still posted but does not hold the pull request."
  `onChange` sends `{ majorBlocksFromRound: Number(e.target.value) }`.

- [ ] **Step 1: Write the test:** the select shows "Round 3" for a repository with 3; choosing "Never" and saving
  sends `majorBlocksFromRound: 0` in the request body; a repository answer without the field shows "Round 3".

- [ ] **Step 2: Implement.**

- [ ] **Step 3: Commit, push, read CI**

```bash
git add spire-ui && git commit -m "Add the round threshold to the repository settings" -m "Part of #391" && git push
gh pr checks 531 --watch
```
Expected: `dashboard` green (tests, TypeScript, build).

---

### Task 10: Mutation-check the guards

No file is left changed by this task. Record `CLEAN=$(git rev-parse HEAD)` first.

| # | Guard (file) | Mutation | The one test that must fail |
|---|---|---|---|
| 1 | `ReviewRound.mode` threshold | `number < majorBlocksFrom` → `number <= majorBlocksFrom` | `theThresholdRoundBlocksAtMajor` |
| 2 | `ReviewRound.mode` Never | drop the `== NEVER` test | `neverKeepsDelta` |
| 3 | `NewFindingScope` late rule | keep `atLeastMajor` instead of BLOCKER only | `aMajorOffTheDeltaIsListedInALateRound` |
| 4 | `NewFindingScope` BLOCKER valve | drop the BLOCKER exception | `aBlockerOffTheDeltaIsAlwaysPosted` |
| 5 | `NewFindingScope` null round | treat null as `MAJOR_BLOCKS` | `noRoundIsTodaysRule` |
| 6 | `DeltaLines.intersect` | return `compare` unchanged | `aFileOnlyInTheCompareIsNotDelta` |
| 7 | `InterHeadDiff.fetch` ancestry | ignore `Optional.of(false)` | `aRewrittenHistoryIsUnreachable` |
| 8 | `BlockApprovalAt.raisedToMajor` | return `this` | `BlockApprovalAtTest` raised case |
| 9 | `ReviewRounds.effectiveLevel` | raise without testing `majorBlocks()` | `aMinorHoldsThePullRequestInRoundTwo` |
| 10 | `ReviewRuns.reviewRound` failure | return `OptionalInt.of(1)` on `SQLException` | the closed-data-source case |
| 11 | `MajorBlocksFromRound.parse` | accept 1 | the refusal case for 1 |
| 12 | `WorkReview.openBlocking` | use the repository level | the `WorkReviewIT` round-three case |
| 13 | Severity sentence condition | append always | the `lateRound` false case (API) |

If a mutation fails more than its one test, the table in the pull request says which and why (a second guard, or
a test that covers two rules); if it fails none, write the discriminating test before continuing.

- [ ] **Step 1: Commit mutations 1 to 7 and 13 as one commit named `MUTATION: contract and worker guards`;
  push; read CI.** Each is caught by a different test, so one run shows all. Read
  `gh run view <run-id> --log-failed` for `fast tests` and `service tests (workers, gateway)` and note every
  failing test name. If Gradle stopped after the first failing module in `fast tests`, split that module's
  mutation into its own commit and push again.

- [ ] **Step 2: Commit mutations 8 to 12 as `MUTATION: orchestrator guards`; push; read the three shards.**

- [ ] **Step 3: Revert and prove the tree is clean**

```bash
git revert --no-edit <mutation-2-sha> <mutation-1-sha>
git diff --stat "$CLEAN" HEAD     # must print nothing
git push && gh pr checks 531 --watch
```
Expected: every check green again. A non-compiling mutant is INVALID, not caught: redo it.

- [ ] **Step 4: Add the table to the pull request body** with a column "Failed in CI" (the test names read from
  the log and the run id), using `gh pr edit 531 --body-file <file>` after reading the current body with
  `gh pr view 531 --json body`.

---

### Task 11: Documents

**Files:** `docs/HISTORY.md`, `docs/UNVERIFIED.md`, `docs/DECISIONS.md`, `docs/CONTRACT.md`,
`docs/DATA-MODEL.md`, `CLAUDE.md`, `docs/superpowers/specs/2026-12-10-round-aware-rereview-design.md`

- [ ] **Step 1: `docs/HISTORY.md`,** a new entry after the #528 one: "Round-aware re-review, slice 1 (date, PR
  #531, Part of #391)". What shipped (the round count, the setting and its default on upgrade, the raised level in
  the verdict, the land gate and the review page, the late-round filter and the Blocker valve, the delta
  intersection, the ancestry check on GitHub and GitLab, the severity sentence). **Upgrading:** V134; every
  repository gets round 3, so a pull request that blocks at Minor and is already past round 2 is approved at its
  next review when no Major is open; set "Never" to keep the old blocking; no roll order is required (state what
  Task 1's JSON test proved about a missing component).

- [ ] **Step 2: `docs/UNVERIFIED.md`,** a new row "Round-aware re-review, slice 1", built and proven in CI, not
  live-proven: the level raise and the filter on any forge; the round count on a pull request that existed before
  the deploy; a degraded or partial review counted as a round; the ancestry call on GitHub and GitLab against the
  real API (WireMock only), none on Bitbucket; the extra pull request diff read on the harness and merge paths
  failing open. Amend the existing "The re-review scope bound" row: the target-branch merge no longer widens the
  bound (Task 3, proven by tests only).

- [ ] **Step 3: `docs/DECISIONS.md`.** Amend ADR-019 ("Amended <date>": rounds are counted; from the threshold a
  new finding off the changed lines is listed unless it is a Blocker; the delta is the compare within the pull
  request's own lines; the model input is unchanged until slice 2). Amend ADR-047 ("Amended <date>": from the
  threshold round the blocking level is the repository's, raised to Major; it applies to every open finding; the
  land gate and the review page use it). ADR-050 is amended in slice 2, when the harness diff command changes.

- [ ] **Step 4: `docs/CONTRACT.md` and `docs/DATA-MODEL.md`:** the `reviewRound` component on the three command
  rows; `DiffSource.isAncestor` in the SPI section; the `repository.major_blocks_from_round` column.

- [ ] **Step 5: `CLAUDE.md`,** Status: one new bullet "Round-aware re-review, slice 1 (PR #531, V134; built and
  proven in CI, not live-proven)" in three or four lines, pointing at the spec and the UNVERIFIED row.

- [ ] **Step 6: The spec.** Correct it where this plan found it wrong (see "Spec gaps"): the upgrade order, the
  `DELTA` body line wording until slice 2, `PrepareHarnessReview` moved to slice 2, and the round count's
  treatment of degraded reviews moved to slice 4 with the reset.

- [ ] **Step 7: Commit, push, read CI**

```bash
git add docs CLAUDE.md && git commit -m "Record round-aware re-review slice 1" -m "Part of #391" && git push
gh pr checks 531 --watch
node "$HOME/.claude/skills/pr-review/scripts/pr-review.mjs" request-review --pr 531
```
Expected: every check green. Then the live test on the dev stack from this branch, before merge, on the
operator's word (a `spire-test` pull request taken to round 3 with one open Minor at "Block approval at: Minor").

---

## Spec gaps found while planning

1. **A degraded or partial review counts as a round.** The decide table appends `ReviewCompleted` for any posted
   review, so the stream cannot tell a complete review from a degraded one. Slice 1 counts them all. It is no
   worse than today (the scope bound already applies after any posted run), but slice 2 must not treat a
   degraded round 1 as the full review. A marker is needed before slice 2; this plan moves it to slice 4, beside
   the reset, which needs a stream marker too. **Decide before slice 2 starts.**
2. **The `DELTA` and `MAJOR_BLOCKS` body lines say "Reviewed the changes since".** In slice 1 the model still
   reads the whole change, so the sentence would be false. Slice 1 writes the round line only when the level was
   raised, without that sentence.
3. **Two writers of the summary.** The not-posted note is the worker's; the open-finding count in the round line
   is only known to the orchestrator. The plan puts the round line in `ReviewPostSettings.posted`.
4. **Upgrade order.** The spec says the worker first. A command without the round behaves as today, so either
   order is safe, as long as an older worker ignores an unknown JSON property; Task 1's test proves the new
   reader, and the HISTORY entry must state what was proven for the old one.
5. **`PrepareHarnessReview` needs no round in slice 1** (the harness prompt is composed in the orchestrator and
   the filter runs at finish). The spec lists it; it moves to slice 2.
6. **Ancestry costs one more forge call per re-review, and the intersection one more diff read on the harness
   and merge paths.** Bitbucket has no ancestry answer and keeps today's behaviour.
7. **`ReviewDetail.blockApprovalAt` now reports the effective level.** The review page reads "blocking at Major"
   for a repository set to Minor from round 3. The spec does not say whether the page should show both.
