# Severity ladder, slices 1 and 2: the ladder, documents, and the findings that are kept — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A pull request reaches Approve in a few rounds: what is posted and blocks gets stricter by round, documents do
not block, and every finding that is not posted is kept and shown on the review page.

**Architecture:** `ReviewRound` (carried on the command) gains `blockersFrom` in place of the app-wide round limit, and
`documentsBlock`. The worker decides in one place (`NewFindingScope`) what is posted and returns the rest as
`ReviewResult.deferred`. The orchestrator counts open findings with one `BlockingRule` (level plus documents) for the
verdict, the land gate and the review page, and stores the deferred findings encrypted in their own table.

**Tech Stack:** Java 25, Quarkus 3.38, PostgreSQL (Flyway), React + React Query, Vitest, Node scripts.

**Spec:** `docs/superpowers/specs/2026-12-17-severity-ladder-and-follow-up-issue-design.md` (sections 1, 2, 3, 5; the
storage half of 4). Slice 3, the follow-up issue, gets its own plan.

## Global Constraints

- Defaults: Major threshold **2**, Blocker threshold **4**, documents can block **off**. Blocker threshold values: 0
  (never) or 2 to 20. Major threshold values stay 0 or 2 to 6.
- Migration **V146** (check the next free number first), LF line endings.
- `posted` rule, in this order: a Blocker is posted; a document finding is not posted after round 1 (unless documents can
  block); from the Blocker threshold nothing else is; from the Major threshold a Major on a changed line is; below it
  today's rule. An unknown delta counts every line as changed; a same-head Re-run counts none.
- A document finding blocks only as a Blocker, and only category `SECURITY` keeps a Blocker in a document: the worker
  lowers any other to Major. So the orchestrator needs no category.
- The raised level stays **Major** from the Blocker threshold: an old open Major still blocks.
- The review body gives counts, never a list. It must not name a follow-up issue yet.
- Finding text is Tink-encrypted at rest with the review id as AAD, and never logged.
- Wire: a new record component gets a wither and a conscious change of `contract-schema.txt`. **Roll the worker first.**
- Java: at most 3 method parameters, no boolean flag parameters, explicit types, methods under 30 lines.
- Commits: no AI attribution; issues as `owner/repo#N`, no closing keyword.

**Verification in every task.** Do not run builds or tests on this host. Write the test and the code, commit, push, and
read CI: `gh pr checks <n> --watch`, then on red `gh run view <run-id> --log-failed`. One normal (not draft) pull request
carries all tasks; open it with Task 1. Reason about each new test against the old code, and say why it fails there.

## Review Focus

1. **An old open Major in round 4.** It must hold the pull request, although no new Major is posted. Task 4.
2. **Secrets in documents.** A `SECURITY` Blocker in a `README.md` blocks in round 1 and round 5. Tasks 3 and 4.
3. **Agent files that look like documents.** `CLAUDE.md`, `.claude/rules/x.md` and a prompt under `src/main/resources/`
   follow the code rules. Task 1.
4. **A redelivered `ReviewGenerated`.** Deferred findings are not stored twice. Task 6.
5. **An old command or result in flight during the rollout.** A command with `roundLimit` and a stored result without
   `deferred` still read. Tasks 1 and 6.

---

### Task 1: The contract: thresholds and the document rule

**Files:**
- Modify: `spire-contract/src/main/java/dev/codespire/contract/review/ReviewRound.java`
- Create: `spire-contract/src/main/java/dev/codespire/contract/review/DocumentPaths.java`
- Modify: `spire-contract/src/test/resources/contract-schema.txt`
- Test: `ReviewRoundTest`, `ReviewRoundOnCommandsTest`, new `DocumentPathsTest` (same packages)

**Interfaces, produces:**
- `record ReviewRound(int number, int majorBlocksFrom, @JsonAlias("roundLimit") int blockersFrom, boolean documentsBlock)`;
  convenience `(number, majorBlocksFrom)` and `(number, majorBlocksFrom, blockersFrom)` give `documentsBlock` false.
- `Mode { FULL, DELTA, MAJOR_BLOCKS, BLOCKERS_ONLY }`; `boolean blockersOnly()` replaces `atLimit()`; `majorBlocks()` is true in
  the last two modes. Constants `DEFAULT_BLOCKERS_FROM = 4`, `MIN_BLOCKERS_FROM = 2`, `MAX_BLOCKERS_FROM = 20`;
  `static boolean isBlockersFrom(int)` replaces `isLimit`.
- `final class DocumentPaths { static boolean isDocument(String path) }`: case-insensitive, `/` separators, null is false.
  Extensions and exceptions exactly as in spec section 2.

- [ ] **Step 1: Write the tests**

```java
@Test void fromTheBlockerThresholdOnlyBlockersArePostedAndMajorStillCounts() {
    ReviewRound round = new ReviewRound(4, 2, 4);
    assertEquals(ReviewRound.Mode.BLOCKERS_ONLY, round.mode());
    assertTrue(round.majorBlocks());
}
@Test void theDefaultLadder() {
    assertEquals(List.of(FULL, MAJOR_BLOCKS, MAJOR_BLOCKS, BLOCKERS_ONLY),
            IntStream.rangeClosed(1, 4).mapToObj(n -> new ReviewRound(n, 2, 4).mode()).toList());
}
@Test void aCommandFromAnOlderOrchestratorReadsItsRoundLimit() throws Exception {
    ReviewRound round = mapper.readValue("{\"number\":8,\"majorBlocksFrom\":3,\"roundLimit\":8}", ReviewRound.class);
    assertEquals(8, round.blockersFrom());
    assertFalse(round.documentsBlock());
}
@ParameterizedTest
@ValueSource(strings = {"README.md", "docs/a/b.MD", "x.adoc", "x.rst", "x.mdx", "notes.txt"})
void documents(String path) { assertTrue(DocumentPaths.isDocument(path)); }
@ParameterizedTest
@ValueSource(strings = {"CLAUDE.md", "svc/CLAUDE.md", "AGENTS.md", "skills/x/SKILL.md", ".claude/rules/x.md",
        ".agents/x.md", ".codespire", ".codespire.d/sql.md", "a/src/main/resources/prompts/p.md", "requirements-dev.txt",
        "constraints.txt", "CMakeLists.txt", "src/A.java", "docs.md/A.java"})
void notDocuments(String path) { assertFalse(DocumentPaths.isDocument(path)); }
```

- [ ] **Step 2: Implement both classes and update the schema snapshot.** Rename the callers of `atLimit`, `isLimit`,
  `DEFAULT_LIMIT` and `NO_LIMIT` so that everything compiles; behaviour changes come in Tasks 2 and 3.
- [ ] **Step 3: Commit** `Add the Blocker threshold and the document rule to the contract`, push, open the pull request,
  read CI: all green.

### Task 2: The repository settings, in place of the round limit

**Files:**
- Create: `spire-orchestrator/src/main/resources/db/migration/V146__severity_ladder.sql`
- Create: `.../orchestrator/repository/BlockersFromRound.java` (like `MajorBlocksFromRound`)
- Modify: `MajorBlocksFromRound` (`DEFAULT` 2), `RepositoryInput`, `RepositoryRegistry`, `RepositoryView`, `ReviewRounds`,
  `ResultSaga`, `HarnessReviewLaunch`, `WorkReview`, `ReviewPostSettings`, `OpenFindingCounts.levelOf`
- Delete: `settings/ReviewRoundLimit.java`, `ReviewRoundLimitResource.java`, `spire-ui/src/reviewRoundLimitApi.ts`,
  `spire-ui/src/components/ReviewRoundLimitField.tsx`, their tests, and the test fake `FixedRoundLimit`
- Modify: `RepositorySwitches.tsx`, `RepositoryForm.tsx`, `RepositorySettings.tsx`, `repositoriesApi.ts`,
  `SettingsGeneral.tsx`, `generalSettingsForm.ts` and the `SettingsGeneral.*.test.tsx` files
- Test: `RepositoryMajorBlocksFromRoundTest`, new `RepositorySeverityLadderTest`, `ReviewRoundsTest`, new
  `RepositorySeverityLadder.test.tsx`

**Interfaces:**
- Consumes: the `ReviewRound` components of Task 1.
- Produces: `RepositoryInput` / `RepositoryView` components `Integer blockersFromRound`, `Boolean documentsMayBlock` (null on
  create is the default, null on update keeps the stored value); `RepositoryRegistry.ladderOf(UUID) : Optional<Ladder>` with
  `record Ladder(int majorBlocksFrom, int blockersFrom, boolean documentsBlock)`, which replaces
  `majorBlocksFromRound(UUID)`. `ReviewRounds` loses `limitedBy` and builds the round from `ladderOf`.

- [ ] **Step 1: Write the migration**

```sql
ALTER TABLE repository ADD COLUMN blockers_from_round INT NOT NULL DEFAULT 4
    CONSTRAINT repository_blockers_from_round_known
        CHECK (blockers_from_round = 0 OR blockers_from_round BETWEEN 2 AND 20);
ALTER TABLE repository ADD COLUMN documents_may_block BOOLEAN NOT NULL DEFAULT FALSE;
-- "Never" for the whole deployment stays never; any other stored limit becomes the new default.
UPDATE repository SET blockers_from_round = 0
 WHERE EXISTS (SELECT 1 FROM app_setting WHERE key = 'review.round-limit' AND btrim(value) = '0');
DELETE FROM app_setting WHERE key = 'review.round-limit';
-- A stored 3 cannot be told from the old default, so it moves too (release note).
UPDATE repository SET major_blocks_from_round = 2 WHERE major_blocks_from_round = 3;
ALTER TABLE repository ALTER COLUMN major_blocks_from_round SET DEFAULT 2;
```

- [ ] **Step 2: Write the tests.** Server: a new repository reads 2, 4, false; an update with nulls keeps 5, 6, true; 1 and 21
  are refused with "The Blocker threshold is 0 (never) or a round from 2 to 20."; the round built for a review with three
  posted reviews is `new ReviewRound(4, 2, 4, false)`. Migration: a stored limit `0` gives 0, `8` gives 4, a Major
  threshold of 5 stays 5. UI: the two fields show 4 and off, and a save sends `blockersFromRound: 0` for Never.
- [ ] **Step 3: Implement.** UI copy: label `Only Blockers block from round`, hint `From this round only a new Blocker is
  posted. An open Major from an earlier round still blocks.`; checkbox `Documents can block approval`, text `Off: findings
  in documents never hold a pull request, except a security Blocker. Files that steer agents, such as CLAUDE.md, are not
  documents.` Change the Major hint to `From this round a new Minor finding is not posted and an open one no longer
  blocks.`
- [ ] **Step 4: Commit** `Replace the round limit with a Blocker threshold for each repository`, push, read CI.

### Task 3: What the worker posts

**Files:**
- Create: `spire-review-worker/src/main/java/dev/codespire/worker/pipeline/DocumentSeverity.java`
- Modify: `.../pipeline/NewFindingScope.java`; Delete: `RoundLimitScope.java`
- Test: `NewFindingScopeRoundTest`, `HarnessScopeTest`, `MergeWorkerTest`; replace `RoundLimitScopeTest` with
  `SeverityLadderScopeTest`; new `DocumentSeverityTest`

**Interfaces:**
- Consumes: `ReviewRound.mode()`, `documentsBlock()`, `DocumentPaths.isDocument`.
- Produces: `DocumentSeverity.capped(ReviewResult, ReviewRound) : ReviewResult`, called first in `NewFindingScope.bound`, so
  the API path, the harness finish and the agent merge all get it. A null round changes nothing.

- [ ] **Step 1: Write the tests** (helpers as in `RoundLimitScopeTest`; `LADDER(n)` is `new ReviewRound(n, 2, 4)`; line 10 of
  `a.java` is on the delta, 50 is not)

| Test | Round | Findings | Posted |
|---|---|---|---|
| `roundOnePostsEverything` | 1 | Minor, Major, Blocker, a `docs/a.md` Minor | all |
| `fromTheMajorThreshold` | 2 | Major on 10, Major on 50, Minor on 10, Blocker on 50 | Major on 10, Blocker |
| `fromTheBlockerThreshold` | 4 | Major on 10, Blocker on 50 | Blocker |
| `anUnknownDeltaKeepsTheSeverityRule` | 2, `Unreachable` | Major on 50, Minor on 50 | Major |
| `aSameHeadRerunPostsOnlyABlocker` | 2, `SameHead` | Major on 10, Blocker on 10 | Blocker |
| `aDocumentMajorIsNotPostedAfterRoundOne` | 2 | Major in `docs/a.md` on the delta | none |
| `aDocumentIsCodeWhenTheRepositorySaysSo` | 2, documents block | the same | it |
| `neverThresholdsKeepTodaysRule` | 9 of `(9, 0, 0)` | Major on 50, Minor on 10, Minor on 50 | the first two |

  `DocumentSeverityTest`: a `CORRECTNESS` Blocker in `docs/a.md` becomes Major; a `SECURITY` one stays; one in `CLAUDE.md`
  stays; with `documentsBlock` nothing changes. Every case: `listed` is empty.

  The note, one exact text for every mode:

  > **Note:** 5 new findings were not posted. They do not block and need no change in this pull request.

  Singular: `1 new finding was not posted. It does not block and needs no change in this pull request.`

- [ ] **Step 2: Implement** with one private `posted(Finding, InterHeadDiff, ReviewRound)` in the order of the Global
  Constraints. Keep `DroppedFindingsNote.summaryAndList` and `drawn`: stored results from before still carry `listed`.
- [ ] **Step 3: Commit** `Post only what blocks from each round's threshold`, push, read CI.

### Task 4: One count for the verdict, the land gate and the page

**Files:**
- Create: `.../orchestrator/repository/BlockingRule.java`
- Modify: `OpenFindingCounts`, `ReviewProjection` (`openBlocking`, `openCounts`, the detail), `ReviewPostSettings.decide`,
  `WorkReview.openBlocking`, the fakes `HarnessSagaProjection` and `ResultSagaVerdictFixture`
- Test: new `OpenFindingCountsDocumentsTest`, `ReviewProjectionPriorRunIT`, `ResultSagaRoundLevelTest`, `WorkReviewIT`;
  rename `ResultSagaRoundLimitTest` to `ResultSagaBlockerThresholdTest`

**Interfaces, produces:**
- `record BlockingRule(BlockApprovalAt level, boolean documentsBlock)` with `boolean blocks(String path, Severity severity)` (a
  document blocks only as a Blocker unless `documentsBlock`) and `static BlockingRule of(BlockApprovalAt repositoryLevel,
  Optional<ReviewRound> round)`, which uses `BlockApprovalAt.in`. With no round `documentsBlock` is true: the rule before
  this change.
- `ReviewProjection.openBlocking(String reviewId, BlockingRule rule)` replaces the `BlockApprovalAt` version.
- `OpenFindingCounts.openFindings : List<OpenFinding>` with `record OpenFinding(String path, Severity severity)` replaces
  `openSeverities`; the path is the stored `loc` without a trailing `:<digits>`. `atOrAbove(BlockingRule)`.
- `OpenFindingCounts.ruleOf(Connection, String)` replaces `levelOf`. **It, the verdict and the land gate must now read the round
  at every level**, not only at Minor: a document Major must not block a repository at Major.

- [ ] **Step 1: Write the tests**
  - Round 4, level Minor, one open Major from round 3: Request changes. The same with one open Minor: Approve.
  - Round 1, level Minor, one open Major in `docs/runbook.md`: Approve; a Blocker there: Request changes.
  - Round 4, level Blocker, one open Major: Approve.
  - A path that contains a colon, and a finding with no line: the path is read whole.
  - `WorkReviewIT`: a factory item with only an open document Major goes on; with an open code Major it waits.
  - One fixture (a code Major, a document Major, a Minor) gives **1** from the verdict, the land gate and the detail in round 2.
- [ ] **Step 2: Implement. Step 3: Commit** `Count open findings with one blocking rule`, push, read CI.

### Task 5: The words: the round line, the approval and the prompts

**Files:**
- Modify: `ReviewPostSettings` (`roundLine`, `limitLine` becomes `blockersOnlyLine`), `NativeReviewPost.withVerdictLine`,
  `RoundPrompts`, `PromptCatalog` (REVIEW persona), `HarnessReviewPrompt`, `HarnessReviewLaunch`, `HarnessReplyLaunch`,
  `AgentCallPrompt`, `ReviewDelta`
- Test: the existing tests of these classes

**Interfaces, produces:** `RoundPrompts.severity(ReviewRound round) : String` (empty for null, `FULL` and `DELTA`);
`RoundPrompts.text(String deltaFrom, ReviewRound round)` replaces the boolean version; `ReviewTarget` carries
`ReviewRound round` in place of `boolean majorBlocks`.

- [ ] **Step 1: Write tests for these exact texts**
  - Round 2 and 3: `**Round 2.** From round 2 only findings at Major and above are posted and block this pull request.` with
    today's count of open findings below Major.
  - Blocker threshold, repository at Major or Minor: `**Round 4.** From this round only a new Blocker is posted. An open Major
    from an earlier round still blocks.` A repository at Blocker gets the first two sentences only.
  - Any round with an open document finding that does not block: `1 open finding in a document does not block.` / `2 open
    findings in documents do not block.`
  - Verdict line: `**Verdict:** approve. No further push is needed.` Changes requested is unchanged.
  - Persona, after the BLOCKER definition: `Permanent loss or exposure of user data on a path that ordinary operation reaches
    is a BLOCKER; when it needs an unlikely combination of failures it is a MAJOR.`
  - `severity` at the Blocker threshold: `From this round only a new BLOCKER is posted. Grade each finding by the severity
    definitions above, as strictly as before: never raise a finding to BLOCKER only so that it is posted, and never lower one
    below its definition.` `MAJOR_BLOCKS` keeps today's text.
- [ ] **Step 2: Implement.** A change of the built-in persona does not reach a repository with its own REVIEW override; say so in
  the release note.
- [ ] **Step 3: Commit** `Say what each round posts and grade data loss as a Blocker`, push, read CI.

### Task 6: Keep the findings that are not posted

**Files:**
- Modify: `ReviewResult` (component `List<Finding> deferred`, null reads as empty, `withDeferred`; **every existing wither
  carries it**), `contract-schema.txt`, `NewFindingScope`, `PreferenceFilter`, `ResultSaga.onReviewGenerated`, the review purge
- Create: `V147__review_deferred_finding.sql`, `.../orchestrator/readmodel/DeferredFindings.java`
- Test: `ReviewResultWireTest`, `SeverityLadderScopeTest`, the `PreferenceFilter` tests, new `DeferredFindingsIT`, the
  purge test

**Interfaces, produces:** `DeferredFindings.replaceRound(Round round, List<Finding> findings)` with `record Round(String reviewId,
int round, String commit)`, and `DeferredFindings.of(String reviewId) : List<DeferredFinding>` with `record
DeferredFinding(int round, String commit, String path, int line, Severity severity, String message)`, newest round first.

- [ ] **Step 1: Write the migration**

```sql
CREATE TABLE review_deferred_finding (
    id          BIGSERIAL    PRIMARY KEY,
    review_id   VARCHAR(512) NOT NULL,
    round       INT          NOT NULL,      -- the run number, as in review_finding
    commit_sha  VARCHAR(64)  NOT NULL DEFAULT '',
    path        TEXT         NOT NULL,
    start_line  INT          NOT NULL,
    end_line    INT          NOT NULL,
    severity    VARCHAR(16)  NOT NULL,
    category    VARCHAR(32),
    message     TEXT,                       -- Tink-encrypted, AAD = review_id
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX review_deferred_finding_review ON review_deferred_finding (review_id, round);
```

- [ ] **Step 2: Write the tests**
  - Scope: round 4 with a Major, a Minor, a Nit and an Info: `deferred` is the Major and the Minor; the note counts 4. At most 50
    are kept, the most severe first.
  - Wire: a stored result without `deferred` reads as empty. Reflection test: every `with…` method keeps `deferred`.
  - A learned preference that covers a deferred finding removes it.
  - Storage: the same round written twice holds one copy; the stored `message` is not the plain text; a purge removes the rows.
  - A deferred finding is not in `openBlocking`, not in `PriorRun.findings` and not in `review_finding`.
- [ ] **Step 3: Implement.** A failed write is logged as an error with the review id only, and never stops the post.
- [ ] **Step 4: Commit** `Store the findings a review did not post`, push, read CI.

### Task 7: Show them on the review page

**Files:**
- Modify: `ReviewDetail.java` (component `List<DeferredFindingView> deferred`), `ReviewProjection.loadDetail`, `spire-ui/src/api.ts`,
  `ReviewDetail.tsx`
- Create: `spire-ui/src/components/DeferredFindingsCard.tsx`
- Test: `DeferredFindingsCard.test.tsx`, the detail test in the orchestrator

**Interfaces, produces:** TS `interface DeferredFinding { round: number; commit: string; path: string; line: number; severity:
string; message: string }`, with the severity slugs of `FindingView.sev`.

- [ ] **Step 1: Write the tests.** The card title is `Not posted (3)`, with the line `These findings do not block. A later commit may
  have fixed them.`; each row shows severity, `path:line`, the short commit and the message as text, not HTML; with none
  there is no card; a detail without the field (an older server) shows no card.
- [ ] **Step 2: Implement**, after reading `spire-ui/docs/WIDGETS.md`; lucide icons only, no emoji.
- [ ] **Step 3: Commit** `Show the findings a review did not post`, push, read CI.

### Task 8: Replay, documents and the changelog

**Files:**
- Modify: `spire-review-eval/scripts/rounds/lib.mjs`, `lib.test.mjs`, `measure.mjs`, `README.md` there
- Create: `spire-review-eval/scripts/rounds/ladder.mjs`, `changelog.d/changed-severity-ladder.md`
- Modify: `docs/DECISIONS.md` (ADR-047), `CONTRACT.md`, `DATA-MODEL.md`, `UNVERIFIED.md`, `HISTORY.md`, `CLAUDE.md` (Status), an
  "Amended 2026-12-17" line in the 2026-12-10 and 2026-12-16 designs

- [ ] **Step 1:** `lib.mjs` reads the new note and round lines beside the old ones, with a test for each text of Tasks 3 and 5.
- [ ] **Step 2:** `ladder.mjs <collected.json>` prints, per round, what the ladder would post and defer, and the first round with
  nothing open that blocks. Export `firstApproval(rounds, ladder)` and test it on a fixture with `TEST` texts. State in the
  output that it cannot know what the author would have pushed instead.
- [ ] **Step 3:** Run it on stukans/monorepo#2056 and stukans/monorepo#2034 (collected data stays git-ignored) and write both
  results in `UNVERIFIED.md`. The spec expects round 4 for #2056. **If the result differs, stop and report it.**
- [ ] **Step 4:** Documents. `HISTORY.md`, Upgrading: roll the worker before the orchestrator; a Major threshold of 3 becomes 2; the
  round limit setting is gone; a repository with its own REVIEW prompt does not get the data loss sentence.
- [ ] **Step 5: Commit** `Replay the severity ladder and document it`, push, read CI.

## After the tasks

1. Break each new guard once (the document rule, the `SECURITY` exception, the old Major, the delete before insert, the wither)
   and confirm in CI that a test fails. Do it before the last review round, since a push dismisses an approval.
2. Ask the operator to start `.github/workflows/review-eval-api.yml`: it is paid, and it measures the data loss sentence.
3. Live test on the local stack with a `spire-test` pull request: four rounds, a document Major, an old Major. Never on
   `spired.dev`.
4. The operator merges, then changes the author's rule in stukans/monorepo (spec section 6).
