# Round-aware re-review, slice 2: the delta as model input — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** From round 2 the review model reads only what changed since the last reviewed head (API call, separate API
agents, harness lead runs), from round N it gets one severity sentence, and reconcile judges each finding as written.

**Architecture:** The worker already computes the delta for the slice 1 filter (`InterHeadDiff`). Slice 2 keeps the
compare's file patches on `InterHeadDiff.Changed` (only once they are cut to the pull request's files) and feeds them to
the prompt builder instead of the whole diff. The round text rides `TemplateWithAdditions`, so the system message, the
separate agents' shared system message and the diff budget all include it. A delta is used only when the last posted
review read the whole change (`PriorRun.complete`, V136). On a harness the worker's prepare reports the prior head when
the forge confirms it is an ancestor (`HarnessReviewPrepared.deltaFrom`); the orchestrator, which knows the round at
launch, writes the delta preamble. The slice 1 filter stays the enforcement.

**Tech Stack:** Java 25, Quarkus 3.38.3, JUnit 5, AssertJ, Flyway. CI only (no local builds).

**Spec:** `docs/superpowers/specs/2026-12-10-round-aware-rereview-design.md` — §2, §3, §4, "Slices" item 2,
"Corrections from building slice 1".

**Plan review:** reviewed 2026-12-11 by a fresh reviewer; this version folds in its 2 blockers and 8 important
findings (cut or degraded prior round, harness round lookup, harness agent preamble, ancestry on the harness, unusable
pull request diff, locked reconcile text, agent command constructor, diff budget, empty agent slice, shell-safe head).

## Global Constraints

- New code is always reviewed fully: no text tells the model to report less on new lines (spec §4).
- The severity sentence only from round N (`ReviewRound.majorBlocks()`), on both paths.
- Unknown delta, or a last posted review that did not read the whole change: the whole change, as today.
- A command without `reviewRound`, or a `PriorRun` from an older orchestrator (no `complete`): reviewed as today.
- A wire component: a wither or short constructor next to the record, every existing wither carries it, the schema
  snapshot is updated (CLAUDE.md gotcha). Old readers ignore unknown fields.
- Diffs are never persisted (ADR-011): only commit ids and a boolean cross the wire or the database.
- A prior head reaches a prompt or a shell command only when it matches `[0-9a-fA-F]{7,64}`; any other value is
  treated as no delta.
- No local builds or tests. Each "CI" step is read from the pull request's checks.
- Commits: imperative, no AI attribution, "Part of #391", no closing keyword. Java: 4 spaces, explicit types.

## Review Focus

1. **Round 1 was cut (diff too big) or degraded** → round 2 reads the whole change.
   `ReviewDeltaTest.anIncompletePriorReviewReadsTheWholeChange`.
2. **Rebase or force push in round 3+** → the whole change, no delta paragraph, the severity sentence kept.
   `ReviewDeltaTest.unreachablePriorHeadReadsTheWholeChangeAndKeepsTheSeveritySentence`.
3. **Same-head Re-run, or a push that only merged the target branch** → the whole change.
   `ReviewDeltaTest.sameHeadReadsTheWholeChange`, `aDeltaOutsideThePullRequestsFilesReadsTheWholeChange`.
4. **Pull request diff unusable (truncated, other head)** → the whole change.
   `ReviewDeltaTest.anUnusablePullRequestDiffReadsTheWholeChange`.
5. **Old orchestrator or no round** → today's prompt byte for byte: baselines `api-review-no-agents.txt` and
   `harness-rereview-no-agents.txt` (the latter changes only by the reconcile sentence, Task 1).

---

### Task 1: The round texts, the reconcile sentence, the wire components

**Files:**
- Create: `spire-contract/src/main/java/dev/codespire/contract/llm/RoundPrompts.java`
- Modify: `spire-contract/.../llm/PromptCatalog.java` (`lockedSystemSuffix(RECONCILE)`)
- Modify: `spire-contract/.../llm/TemplateWithAdditions.java`
- Modify: `spire-contract/.../review/PriorRun.java`
- Modify: `spire-contract/.../event/IntegrationEvent.java` (`HarnessReviewPrepared`)
- Modify: `spire-contract/.../command/ActionCommand.java` (`GenerateAgentReview`)
- Modify: the schema snapshot `ContractSchemaSnapshotTest` reads
- Modify: `spire-orchestrator/src/test/resources/prompt-baselines/harness-rereview-no-agents.txt` (Task 6 adds the
  harness copy of the sentence; this task only the API one)
- Test: `RoundPromptsTest`, `TemplateWithAdditionsRoundTextTest`, `PriorRunCompleteTest`,
  `HarnessReviewPreparedDeltaTest`, `ReviewRoundOnCommandsTest` (extend), `ReconcilePromptTest` (extend)

**Interfaces (produced):**
- `RoundPrompts.isCommitId(String) -> boolean` (`[0-9a-fA-F]{7,64}`).
- `RoundPrompts.text(String deltaFrom, boolean majorBlocks) -> String`: `""` when neither applies (a `deltaFrom` that
  is not a commit id counts as absent); else the parts, delta first, joined by `"\n\n"`.
- `RoundPrompts.SEVERITY`, `RoundPrompts.AS_WRITTEN` (exact texts below).
- `TemplateWithAdditions` gains `String roundText` (null = `""`), `withRoundText(String)`; `withAgents` and
  `withLenses` carry it; `system()` and `agentSystem()` end with `"\n\n" + roundText` when it is non-empty. The
  existing constructors default it to `""`.
- `PriorRun` gains `boolean complete` (the last posted review read the whole change); the 3- and 4-arg constructors
  default it to `false`; `withComplete(boolean)`; `withDecided` carries it. A JSON without the field reads `false`.
- `HarnessReviewPrepared` gains `String deltaFrom` (null = whole change); `withDeltaFrom(String)`; the 6-arg
  constructor and the 7-arg one default it to null; `withEntry` carries it.
- `GenerateAgentReview` gains `ReviewRound reviewRound` as its last component; a 17-arg constructor with today's
  components defaults it to null; `toReplay` carries it; `withReviewRound(ReviewRound)`.
- `lockedSystemSuffix(RECONCILE)` = `AS_WRITTEN + "\n\n" + RECONCILE_CONTRACT`.

```java
static final String DELTA = "This pull request was reviewed before, at commit %s. The diff below holds only the "
        + "parts of the pull request that changed since then. Report new findings only on lines this diff adds or "
        + "changes. Read the rest of each file, and the callers, to judge them.";
public static final String SEVERITY = "From this round a Minor finding no longer blocks approval. Grade each "
        + "finding by the severity definitions above, as strictly as before: never raise a finding to MAJOR only so "
        + "that it blocks, and never lower one below its definition.";
public static final String AS_WRITTEN = "Judge each prior finding as it was written. When the failure scenario it "
        + "states no longer happens, it is resolved, even if other code nearby could still fail; a different failure "
        + "scenario is a new finding, never a reason for \"still-open\".";
```

- [ ] **Step 1: Write the failing tests** — `text(null,false)` empty; `text(sha,false)` starts with the delta sentence
  naming the sha and has no severity; `text(null,true)` equals `SEVERITY`; delta precedes severity; `text("main\nX",
  true)` equals `SEVERITY` alone; `TemplateWithAdditions.withRoundText("R").system()` ends with `"\n\nR"`, so does
  `agentSystem()`, and `withAgents(...)`/`withLenses(...)` keep it; empty round text leaves `system()` byte-identical;
  `PriorRun` JSON without `complete` reads false and `withDecided` keeps `complete`; `HarnessReviewPrepared` with
  `deltaFrom` survives `withEntry` and Jackson, and JSON without it reads null; `GenerateAgentReview` round survives
  `toReplay` and Jackson; the RECONCILE locked suffix contains `AS_WRITTEN` before the JSON contract.
- [ ] **Step 2: Push; CI `testFast` fails** on the missing members.
- [ ] **Step 3: Implement.** Refresh the schema snapshot from the test's printed expectation after reading the diff.
- [ ] **Step 4: CI green.** If an API reconcile baseline exists, update it by the one sentence only.
- [ ] **Step 5: Commit** `Add the round texts and the slice 2 wire components`.

### Task 2: The orchestrator knows whether the last posted review was complete

**Files:**
- Create: `spire-orchestrator/src/main/resources/db/migration/V136__review_status_posted_complete.sql`
- Modify: `spire-orchestrator/.../readmodel/ReviewProjection.java` (`recordOutcome`, `recordPosted`, `priorRunFor`)
- Test: `spire-orchestrator/src/test/java/.../readmodel/ReviewProjectionPriorRunIT.java` (extend)

**Interfaces:**
- Migration: `ALTER TABLE review_status ADD COLUMN outcome_complete BOOLEAN NOT NULL DEFAULT FALSE, ADD COLUMN
  posted_complete BOOLEAN NOT NULL DEFAULT FALSE;` (FALSE: a row from before reads as "not known complete", so the next
  round reads the whole change once).
- `recordOutcome` writes `outcome_complete = !result.degraded() && result.omittedFiles().isEmpty() &&
  !result.clippedInputs().contains("diff")`.
- `recordPosted` copies `posted_complete = outcome_complete` in the same UPDATE.
- `priorRunFor` selects `posted_complete` and returns `.withComplete(rs.getBoolean("posted_complete"))`.

- [ ] **Step 1: Write the failing IT cases** — `aCompletePostedReviewIsComplete`; `aDegradedPostedReviewIsNotComplete`;
  `aReviewWithAnOmittedFileIsNotComplete`; `aLaterOutcomeBeforeItsPostDoesNotChangeThePostedFlag` (outcome A complete
  and posted, outcome B cut but not posted → prior run still complete).
- [ ] **Step 2: CI `testServices` (orchestrator) fails.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: CI green.** Mutation-check: drop each of the three terms of `outcome_complete`; one case fails each.
- [ ] **Step 5: Commit** `Record whether the posted review read the whole change`.

### Task 3: The API review call reads the delta

**Files:**
- Create: `spire-review-worker/.../pipeline/ReviewDelta.java`
- Modify: `spire-review-worker/.../pipeline/InterHeadDiff.java` (`Changed`, `within`)
- Modify: `spire-review-worker/.../pipeline/ReviewWorker.java` (`runReviewCall`)
- Test: `ReviewDeltaTest`, `InterHeadDiffTest` (extend), `ReviewWorkerDeltaTest`

**Interfaces:**
- `Changed(String priorHead, Map<String, Set<Integer>> newLines, List<FilePatch> patches)` with a 2-arg constructor
  (`patches = List.of()`). `fetch` keeps `patches` empty; only `within(pullRequestLines, pullRequestFiles)` fills it,
  with the compare's patches whose new path (old path for a deletion) is a pull request file. So an unusable pull
  request diff (no `within`) leaves `patches` empty. `fetch` keeps the parsed compare in a package-private field or a
  second record component used only by `within`; pick one and keep `equals` meaningful for tests.
- `record ReviewDelta(List<FilePatch> patches, String roundText)`;
  `static ReviewDelta of(InterHeadDiff diff, ReviewRound round, PriorRun prior, List<FilePatch> whole)`:
  - `round == null` or `round.mode() == FULL` → `(whole, "")`.
  - `prior != null && prior.complete()`, `diff` is `Changed` with non-empty `patches`, and
    `RoundPrompts.isCommitId(priorHead)` → `(changed.patches(), RoundPrompts.text(priorHead, round.majorBlocks()))`.
  - otherwise → `(whole, RoundPrompts.text(null, round.majorBlocks()))`.
- `runReviewCall` builds `ReviewInput` with `delta.patches()` and renders with
  `review(...).withRoundText(delta.roundText())`. The reconcile call, the scope bound and the `LLM@<priorHead>` claim
  key are unchanged.

- [ ] **Step 1: Write the failing tests** — `ReviewDeltaTest`: `noRoundReadsTheWholeChange`,
  `roundOneReadsTheWholeChange`, `roundTwoReadsTheDeltaWithoutSeverity`, `roundThreeReadsTheDeltaWithSeverity`,
  `sameHeadReadsTheWholeChange`, `unreachablePriorHeadReadsTheWholeChangeAndKeepsTheSeveritySentence`,
  `aDeltaOutsideThePullRequestsFilesReadsTheWholeChange`, `anUnusablePullRequestDiffReadsTheWholeChange` (a `Changed`
  straight from `fetch`), `anIncompletePriorReviewReadsTheWholeChange`, `aPriorHeadThatIsNotACommitIdReadsTheWholeChange`.
  `InterHeadDiffTest`: `fetchCarriesNoPatchesUntilCut`, `withinKeepsOnlyThePullRequestsFiles`.
  `ReviewWorkerDeltaTest` (fakes as in `ReviewWorkerScopeBoundTest`): round 2, complete prior, compare touching `A.java`
  of a PR with `A.java` and `B.java` → the captured user message holds `A.java`'s hunk and not `B.java`'s, the system
  message names the prior head; the same with `reviewRound` null → both files, no "reviewed before".
- [ ] **Step 2: CI fails.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: CI green.** Mutation-check each `ReviewDelta.of` condition and the `within` file filter.
- [ ] **Step 5: Commit** `Review only the changes since the last head from round 2`.

### Task 4: Separate API agents read their slice of the delta

**Files:**
- Modify: `spire-review-worker/.../pipeline/AgentReviewWorker.java` (`answer`, `call`)
- Modify: `spire-review-worker/.../pipeline/AgentCallPrompt.java` (`of` takes the round text)
- Modify: `spire-orchestrator/.../pipeline/AgentResults.java` (the `GenerateAgentReview` it builds, line ~244)
- Test: `AgentReviewWorkerDeltaTest`, `AgentResultsTest` (extend)

**Interfaces:**
- `answer` computes `InterHeadDiff.forReviewWithin`-equivalent for the agent command (prior head from
  `command.priorRun()`, `NotBounded` when none) and `ReviewDelta.of(diff, command.reviewRound(), command.priorRun(),
  pullRequestDiff.files())`; its `ReviewInput` takes `delta.patches()`; `AgentCallPrompt.of` applies
  `withRoundText(delta.roundText())` to the setup's template before building (combined and separate).
- A separate agent whose slice of the delta is empty (`AgentDiffSlice.of(delta.patches(), …)` empty) reads its whole
  slice of the pull request, as before slice 2, and makes its paid call (ruling while building: an empty answer would
  drop a path-limited agent's view of the change). The cost: that call is paid, and before the round threshold the merge
  keeps a Major it raises anywhere in its slice (`NewFindingScope`). Changed after the review of PR #535: the delta's
  patches are the pull request's own hunks that changed since the prior head, never the compare's, and the delta is
  read only while the target branch did not move back (`ReviewBase`).
- `AgentResults` sets `.withReviewRound(saga.reviewRoundOf(reviewId))`. `AgentRecovery` (replay, no prompt) is unchanged.
- Each agent fetches its own compare: a transient fault gives that agent the whole change (a cache miss only; the merge
  filter still bounds). Stated in UNVERIFIED (Task 7).

- [ ] **Step 1: Write the failing tests** — round 3, complete prior, compare touching only `A.java`: the separate
  agent's prompt holds only `A.java` and its system message ends with `RoundPrompts.SEVERITY`; the combined call
  (`agent == null`) the same; two agents of one slice given the same compare send equal system and first user
  messages; a path-scoped agent with no delta file reads its whole slice and makes its paid call (`aPathLimitedAgentWithNoChangedFileReadsItsWholeSlice`); `reviewRound` null → both
  files. Orchestrator: the sent `GenerateAgentReview` carries `ReviewRound(2, 3)`; override every saga-fake method the
  new path reaches (CLAUDE.md gotcha).
- [ ] **Step 2: CI fails.** - [ ] **Step 3: Implement.** - [ ] **Step 4: CI green.**
- [ ] **Step 5: Commit** `Give separate review agents the delta from round 2`.

### Task 5: The harness prepare reports the delta

**Files:**
- Modify: `spire-review-worker/.../pipeline/HarnessScope.java` (new `deltaFrom`)
- Modify: `spire-review-worker/.../pipeline/HarnessReviewWorker.java` (`prepareOnce`)
- Test: `HarnessPrepareDeltaTest`

**Interfaces:**
- `static String deltaFrom(DiffSource source, PrepareHarnessReview command, ReconcileSteps.ReviewAt at)`: null unless
  `priorRun` is present, `priorRun.complete()`, its head is a commit id, `source.isAncestor(repo, head, commit)`
  returns `Optional.of(true)` (unknown is null: Bitbucket, a failed read), and `withinPullRequest(fetch(...),
  PullRequestLines.files(...))` is `Changed` with non-empty `patches`. Never throws (a fault is null, logged INFO).
- `prepareOnce` emits `.withDeltaFrom(deltaFrom(...))` on the single-run prepare only. Harness agent-entry runs
  (`HarnessAgentPrepare`) are unchanged: their prompts (`HarnessAgentPrompt`) have no caller in `src/main` since 3b
  stopped, and stay on the merge-base command (UNVERIFIED, Task 7).
- Not persisted: a redelivered prepare may compute another value; the first dispatch wins (`AlreadyQueued`).
- `prior-findings.md`'s "what changed since then" text is unchanged; it already has its own fallback.

- [ ] **Step 1: Write the failing tests** — ancestor confirmed and a PR file changed → the head; `isAncestor` false →
  null; `isAncestor` empty → null; compare only outside the PR → null; prior not complete → null; no prior run → null;
  compare throws → null and the prepare still emits.
- [ ] **Step 2: CI fails.** - [ ] **Step 3: Implement.** - [ ] **Step 4: CI green.**
- [ ] **Step 5: Commit** `Report the reviewed-before head from the harness prepare`.

### Task 6: The harness lead prompt runs the delta command

**Files:**
- Modify: `spire-orchestrator/.../review/run/HarnessReviewPrompt.java`
- Modify: `spire-orchestrator/.../review/run/HarnessReviewLaunch.java` (`prompt`)
- Modify: `spire-orchestrator/src/test/resources/prompt-baselines/harness-rereview-no-agents.txt`
- Test: `HarnessReviewPromptDeltaTest`, `HarnessReviewLaunchDeltaTest`

**Interfaces:**
- `PREAMBLE` stays byte-identical (`HarnessAgentPrompt` splices into it). A new `DELTA_PREAMBLE` (arguments as
  `PREAMBLE` plus `%6$s` = prior head) replaces it when the target has a delta:

```
Review pull request #%1$d in %2$s/%3$s. Your working directory is a checkout of its head commit %4$s.
The pull request's target branch is kept as refs/spire-base/%5$s. The pull request was reviewed before, at %6$s.
The change under review in this round is what changed since then:
  git diff %6$s HEAD
Only the files the pull request changes are part of it: git diff --name-only $(git merge-base refs/spire-base/%5$s HEAD) HEAD
lists them, and changes to other files came from the target branch. Report new findings only on lines this diff adds
or changes; read the rest of each file and its callers to judge them. If %6$s is not in your checkout, review the
whole change instead: git diff $(git merge-base refs/spire-base/%5$s HEAD) HEAD
```
  followed by the unchanged lines of `PREAMBLE` from "Read /inputs/context.md first" (build both from shared
  constants so the rules are not copied).
- `ReviewTarget` gains `String deltaFrom` and `boolean majorBlocks` (existing constructors default `null, false`); its
  compact constructor sets `deltaFrom` to null when `!RoundPrompts.isCommitId(deltaFrom)`.
- With `majorBlocks`, `RoundPrompts.SEVERITY + "\n\n"` follows the lens section on `compose` and `composeReReview`.
- `RE_REVIEW_RULES` rule 6 gains `RoundPrompts.AS_WRITTEN` as its last sentence (the harness has no RECONCILE locked
  suffix). Update `harness-rereview-no-agents.txt` by that sentence only.
- `HarnessReviewLaunch.prompt` reads the round as `ResultSaga.reviewRoundOf` does
  (`new ReviewRounds(runs, projection, repositories).of(reviewId)`, injecting the three beans; the `rounds` field is
  the `ReviewRoundLock`, keep it). `deltaFrom` = `prepared.deltaFrom()` only when the round is present and
  `mode() != FULL`; `majorBlocks` = `round.majorBlocks()`.

- [ ] **Step 1: Write the failing tests** — prompt: `noDeltaIsTodaysPrompt` (equals the old constructor's prompt),
  `aDeltaReplacesTheMergeBaseCommand` (contains `"  git diff abcdef1 HEAD\n"` and the fallback line),
  `aHeadThatIsNotACommitIdIsIgnored`, `severityFollowsTheLenses`, `reReviewCarriesTheDeltaAndTheAsWrittenRule`.
  Launch (fakes overriding `postedReviews` and `majorBlocksFromRound`, so a missing override cannot read as "no
  round"): `roundTwoUsesTheReportedDelta`, `roundOneIgnoresAReportedDelta`, `noRoundIgnoresAReportedDelta`,
  `roundThreeAddsTheSeveritySentence`.
- [ ] **Step 2: CI fails.** - [ ] **Step 3: Implement.**
- [ ] **Step 4: CI green.** Mutation-check `mode() != FULL`, the null-delta branch and the commit-id check.
- [ ] **Step 5: Commit** `Have the harness diff from the last reviewed head from round 2`.

### Task 7: Docs

- `docs/DECISIONS.md`: amend ADR-019 (the review call and API agents read the delta after round 1, only after a
  complete posted review) and ADR-050 (the harness delta preamble, the severity sentence, agent-entry runs unchanged).
- `docs/factory/RUN-TOPOLOGY.md` §6B: the preamble per round.
- `docs/CONTRACT.md`: `PriorRun.complete`, `HarnessReviewPrepared.deltaFrom`, `GenerateAgentReview.reviewRound`.
- `docs/DATA-MODEL.md`: `review_status.outcome_complete`, `posted_complete` (V136).
- `docs/UNVERIFIED.md`: new entry "Round-aware re-review, slice 2" (the delta prompt live on a key and on a seat;
  fewer off-delta findings is unmeasured; the reconcile "as written" effect; per-agent compare faults; harness agent
  runs stay on merge-base; Bitbucket never gets a harness delta, no ancestry read); amend slice 1's line saying the
  model still reads the whole change.
- `docs/HISTORY.md` slice 2 entry; upgrade note: V136, no roll order (old readers ignore the new fields; an old
  orchestrator's `PriorRun` reads `complete = false`, so the whole change).
- The spec's "Corrections" section: `PrepareHarnessReview` carries no round (the orchestrator reads it at launch); an
  empty delta reads the whole change; a delta needs a complete posted review; the harness command is not cut to the
  pull request's files (the preamble names them, the finish filter enforces); harness agent-entry runs keep merge-base.
- `tools/review-eval/` prompt files unchanged: the eval replays first reviews; `ReviewEvalPromptFileTest` and
  `ReviewEvalAgentPromptFilesTest` staying green proves it.
- `docs/architecture/sheets/13-review-flow.mjs` and `.html` if a row names what the model reads.

- [ ] **Step 1: Write the docs.** - [ ] **Step 2: Commit** `Document the delta as model input`.

### Task 8: Pull request, review, live test

- [ ] Open the PR (normal): `Round-aware re-review, slice 2: the delta as model input`, "Part of #391", mutation
  results, test plan (CI jobs; live: round 2 and round 3 on `spire-test` on an API key and on a Codex seat, reading the
  captured prompt).
- [ ] `node "E:/Projects/Stukans/dotai/shared/skills/pr-review/scripts/pr-review.mjs" request-review --pr <n>`.
- [ ] Fix findings, reply and resolve each thread, request review again. Merge only on the user's word or mole's
  approval.
