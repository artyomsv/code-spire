# Review agents, increment 3: separate runs on a harness — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

> **This increment ships as two pull requests, in order. 3b starts only after 3a is merged (one PR at a time).**
>
> - **3a: worker, prompts and replay; nothing the orchestrator sends yet** (branch `feat/review-agents-3`, from
>   master `6cdb0f77`): the wire components (a harness agent entry on the four harness review messages, `harness` on
>   `AgentsPlanned` and `MergeFindings`, verdicts on `AgentReviewGenerated`), the depth table on the harness
>   (`AgentPlan.forHarness`), the per-agent harness prompts and input files, the worker's per-entry prepare and finish
>   (tag set in code, cap, no 7a), the merge reading harness answers, and the replay tool's per-agent mode with its
>   pinned prompt files. It ships alone because no orchestrator sets `separateRuns` on a `PrepareHarnessReview` yet:
>   every new worker path is unreachable in production and unit-tested. The per-agent replay can be measured from
>   3a's pinned prompts, before 3b is built.
> - **3b: separate harness runs live** (branch `feat/review-agents-3b`, from master after 3a): V134, the
>   orchestrator's harness lane on the 2b fan-out (dispatch one entry at a time, launch, run results, refusals,
>   deadline, cancel), the merged result posted without 7c, the stuck-review exemption, the Settings line, docs.
>
> Boundary rule: 3a adds no migration and changes no orchestrator behaviour; 3b adds no prompt, plan, input-file or
> merge logic beyond the fixes its review asks for.

**Goal:** On a harness, a repository's review depth works as on the API (spec §2): each agent the plan runs
separately is one read-only review run (kind `REVIEW`, its agent in the call slot), plus one lead run for the combined
group and, on a re-review, the one reconcile. The runs go through the review lane one after another; their answers are
tagged in code, capped strictly, merged and de-duplicated once in the review worker, then 7a and the scope bound run
once, and the review is posted as one review. Each run is its own charge. Economy with no `run: separate` file is
today's single run, byte for byte.

**Architecture:** The worker plans, the orchestrator holds, as in 2b. The first `PrepareHarnessReview` (no entry, with
`ReviewAgents` and `separateRuns`) loads the capped context and computes `AgentPlan.forHarness`. No fan-out: today's
prepare, unchanged. Fan-out: it emits `AgentsPlanned(harness = true)` and makes no inputs. The orchestrator opens the
2b fan-out row with `lane = 'HARNESS'` and sends one `PrepareHarnessReview` per entry, at most
`spire.review.harness-agent-parallel` (default 1) in flight per review, the lead entry first. Each prepared entry is
launched as a review run under the slot `<commit>[#runN]@<agent>` (bare for the lead). The run's artifact goes to
`FinishHarnessReview` with the entry; the worker stores the capped answer encrypted under `harness:agent:<name>#<round>`
(or `harness:lead#<round>`) and emits `AgentReviewGenerated` with no usage (the run plane already charged it). A run
failure, a refused dispatch or a failed prepare settles its entry in the orchestrator. When every entry settled, the
2b `MergeFindings` (with `harness = true`) runs in `MergeWorker`, and `FindingsMerged` is posted through the harness
outcome path, never through 7c.

**Tech Stack:** Java 25, Quarkus 3.38.3, SmallRye Reactive Messaging (Kafka), Postgres/Flyway, React + React Query,
JUnit 5, AssertJ, Vitest, Node 22 (`tools/review-eval`). No new dependency.

**Spec:** `docs/superpowers/specs/2026-12-05-review-agents-design.md` (§2 depth table, §3 "Separate runs", "Identity:
the agent goes in the slot", §4, §5, §6, §7, Increments item 3). Increment 2:
`docs/superpowers/plans/2026-12-05-review-agents-2-api-separate.md` and its rulings
(`2026-12-05-review-agents-2a-rulings.md`, `2026-12-05-review-agents-2b-rulings.md`). Harness path: ADR-050,
`docs/factory/RUN-TOPOLOGY.md` §6B.

---

## Decisions (each with the reason and the cost if wrong)

1. **Separate or combined on a harness, and the gate for a mixed rollout.**
   - `AgentPlan.forHarness(ReviewDepth depth, List<ContextItem> cappedContext, boolean separateRuns)`. With
     `separateRuns` true it is **exactly the API table** (2b Decision 2): it delegates to `forApi`. With it false it is
     today's `forHarness` (every agent combined), with the old note reworded: `This review's orchestrator cannot hold
     separate runs yet; every agent ran in this one run.` The two-argument `forHarness` is deleted (no production
     caller today; tests move to the three-argument form).
   - The gate is the existing `ReviewAgents.separateRuns`, carried on `PrepareHarnessReview` for the first time as a
     new component `ReviewAgents agents` (null → no fan-out). `maxRepoAgents` stays on the command for a pre-3a worker;
     `maxRepoAgentsOrDefault()` reads `agents.maxRepoAgents()` first when present.
   - The four rollout orders are all safe, so no deploy order is needed: a pre-3b orchestrator sends no `agents`, so a
     3a worker prepares today's single run; a 3b orchestrator's `agents` is an unknown property to a pre-3a worker,
     which then prepares today's single run with no `entry` on its answer, and the orchestrator launches it as today
     because no fan-out row was opened. A prepared answer with no entry that arrives while a harness fan-out of that
     round is open (only a worker downgraded mid-review) is dropped with a timeline line; its entry fails at the
     deadline. *Cost if wrong:* a review on a downgraded worker waits for its deadline, then posts what finished.
2. **One entry per run, the agent in the slot (spec §3 "Identity").**
   - Contract record `HarnessAgentEntry(String agent, int attempt, List<String> paths)` in
     `dev.codespire.contract.review`. `agent` null = the **lead entry** (the combined group, the reconcile, or both);
     a name = a separate agent. `attempt` from 1 (0 is "unknown", for a finish). `paths` = the separate repository
     agent's `paths` globs, filled by the prepare only. A null `HarnessAgentEntry` on a message = today's single run.
   - The slot is `AgentCallSlots.of(commit, round, agent)` (2b, unchanged): bare for the lead, `@<agent>` otherwise.
     `ReviewRunIds` (hash of `kind|slot`), `CallRefs.of`, `ReviewRunCharges`, `RunSpendReader.CHARGES_OF_RUN` and the
     projection's slot column derive from it, so each run gets its own id and its own charge with no change to them.
   - **No component on `ReviewRunBinding`.** It rides the run plane (run worker, publisher) and comes back on the
     artifact; the entry is read back from the slot (`AgentCallSlots.agentOf(String slot)`: the text after the last
     `@`, null when there is none) plus an open `HARNESS` fan-out row for (review, commit, round). *Why:* a binding
     component means a run-worker roll and a wire record whose rebuild sites are on the run plane. *Cost if wrong:* one
     extra row read per review run result.
   - Run kinds: a separate entry is always `REVIEW`; the lead is `RECONCILE` on a re-review (`prior.findings()` not
     empty, as `HarnessReviewStart.prepare` decides today) and `REVIEW` otherwise.
3. **Inputs per entry come from a prepare per entry.** The orchestrator holds no input text, so it cannot cut the
   lead's files per agent, and storing them would put issue text and rule text in another table. Each entry is
   prepared when it is about to be dispatched; the worker rebuilds that entry's files from the context blob:
   - every entry: `context.md` and every rule file, as today (all rules, not only the slice's: see the refinement at
     the end of this list);
   - the lead: the combined group's repository agents (`agents-<name>.md`), and on a re-review `prior-findings.md`;
   - a separate built-in agent: no agent file;
   - a separate repository agent: only its own `agents-<name>.md`;
   - a separate entry on a re-review: a new file, `reported-findings.md` (`HarnessReviewInputs.REPORTED_FINDINGS`):
     the prior open findings as a plain list ("already reported; never report one again"), no numbers and no verdict
     request, so only the lead judges them (spec §7).
   - The plan is recomputed at each entry's prepare from (depth, capped context) and an entry not in it fails
     (`not in this review's plan`), as 2b's agent command does. The prior numbering is computed once per round under
     `harness:prepare#<round>` (first writer wins, as today), so the lead's verdict ids hold whichever entry was
     prepared first.
   - *Refines spec §4:* the spec gives a separate agent "the rule files that apply to that slice". On a harness every
     entry gets every rule file: the orchestrator cannot read a rule's header, a rule whose paths miss the slice has no
     hunk to apply to, and 2a's ruling already keeps every rule for an agent without `paths`. *Cost if wrong:* a
     sliced agent's run reads rule files it does not need (at most 96 KiB together).
4. **The diff slice is a pathspec in the prompt.** The worker returns the agent's globs on
   `HarnessReviewPrepared.entry().paths()`; the prompt's diff command becomes
   `git diff $(git merge-base refs/spire-base/<target> HEAD) HEAD -- ':(glob)<g1>' ':(glob)<g2>'`, with the line
   "Report findings only on files this command lists; read any other file you need." `AgentPathspec.of(List<String>)`
   (spire-contract, pure) returns the pathspec text only when every glob matches `[A-Za-z0-9._/*?-]+` (globs already
   refuse braces and brackets, `RuleFileHeader.glob`); otherwise empty, and the entry reviews the whole diff with the
   note ``Agent `<name>` reviewed the whole change: its paths cannot be passed to git as they are.`` *Why:* the prompt
   is the only channel to the agent's shell, and a quote in a glob would break the command. *Cost if wrong:* an
   unusual glob widens one agent to the whole diff, said in the summary.
5. **The review lane, one at a time (spec §3 "queued, never all at once").** Entries are dispatched in `agent` order
   (`''`, the lead, sorts first), at most `spire.review.harness-agent-parallel` (`SPIRE_REVIEW_HARNESS_AGENT_PARALLEL`,
   default **1**, minimum 1) per review in flight (dispatched, not settled). The next is sent when one settles. With 1
   the reconcile runs before the agents, as spec §7 says; a larger value runs the lead alongside them (correct either
   way: the merge waits for every entry). Each run is funded at its own dispatch, so a seat that rests mid-review
   refuses the entries after it, and `SPIRE_RUN_REVIEW_CONCURRENCY` still bounds the lane as a whole. *Why default 1:*
   with `N` runs dispatched at once a Thorough review fills a lane of 2 for `N/2` run lengths ahead of every other
   review's run. *Cost if wrong:* a Thorough review takes about five run lengths of wall time (question 1 below).
6. **Reuse the 2b fan-out row; what differs on a harness.**
   - Reused unchanged: `review_agent_fanout`/`review_agent_call`, `open`, `held`, `claimMerge` and its lease,
     `close`, the pinned failure policy, `tryMerge` (nothing finished or `FAIL_REVIEW` fails the review), the round
     lock, `current()`, the merge command and worker, `failedAgents` and the `agent_failed` hold.
   - V134 adds `lane TEXT NOT NULL DEFAULT 'API' CHECK (lane IN ('API', 'HARNESS'))` to `review_agent_fanout`;
     `Held` gains `lane`. Every sweep and answer step branches on it.
   - **Not used on a harness:** the silent re-send, the replay-only command and `AgentRecovery`, the API retry of a
     failed call, the spend gate per dispatch and `notAfter`. A run has its own durable row, execute and cancel claims,
     wall clock and orphan watchdog; its answer arrives on `cs.run-results`, and the finish is on the ordered
     `cs.commands` consumer, acked after it emits, so an answer is never stored and lost. The run plane's funding
     (`RunFunding`: caps, seats, keys) is the gate, at each dispatch.
   - **Retry:** only a failed **prepare** whose `HarnessReviewFailed` is retryable is sent again, once (attempt 2,
     after 30 s), through the 2b `answer` rule. A run failure, a refused dispatch or a failed finish settles the entry
     at once (`AgentCallStore.settle(key, agent, failure)`, which ignores the attempt: a finish cannot know it, and an
     entry's run is launched at most once because its slot, and so its run id, is fixed).
   - **Deadline:** `HarnessAgentDeadline.of(now, entries, parallel, wallClockSeconds, queueSeconds)` = `now +
     ceil(entries / parallel) × (wallClock + queueSeconds)`, with `wallClock` from `ReviewRunWallClock.forHead` and
     `queueSeconds` = `spire.review.harness-agent-queue-seconds` (`SPIRE_REVIEW_HARNESS_AGENT_QUEUE_SECONDS`, default
     1800). At the deadline the sweep fails every outstanding entry (`no answer before the deadline`) and sends
     `CancelRun` for each of their live runs (found by slot), so a queued run never starts. A later answer is charged
     (the run plane) and never applied (its entry is settled).
   - **Cancellation:** unchanged. A supersede cancels every live run of the round it ended, a close cancels all
     (`ReviewRunCancellation` reads runs by review and round), and admission refuses a run of an ended round, so an
     entry prepared after a supersede is `Dropped`. The fan-out of an ended round is closed by the sweep's `current()`.
7. **Failure reasons on a harness (spec §6), fixed public texts** (added to `AgentFailureReasons.KNOWN`):
   `refused: no seat or key could pay for it` (any `ReviewRunDispatch.Refused` other than a cancel),
   `refused: its seat reached a usage limit` (`SeatLimitRefusals.reasonFor` present),
   `refused: a fork review needs the credential proxy` (`isUnproxiedFork`), `the run failed`, `the run was cancelled`,
   `its answer was over the size cap` (`answerText` null: charged, never posted as a degraded review),
   `the preparation failed`, `the answer could not be finished`. The detail stays in the timeline and the log, as
   2b's ruling requires. **All refused:** when nothing finished and every entry's reason starts with `refused:`, the
   review is **refused** with the first refusal's own detail and its attention row, as a single harness run is today
   (`acceptHarnessRefusal` shape, `REVIEW_HARNESS_REFUSED`); any other "nothing finished" fails it (2b rule).
   *Why:* a resting seat today is a refusal with the reset time; failing it instead would lose that attention row.
8. **Merge in the worker; cap first; no 7c (spec §5).**
   - Entry finish (`HarnessReviewWorker.finish` with an entry): parse with `FindingsParser`, count `verifyDropped`
     (7b ran inside the run); a separate entry sets `withAgent(name)` on every finding **in code**; then
     `RuleSeverityCap` (the round's blocking names) and `AgentSeverityCap` with `{name: blocking}` for a separate
     repository agent, `{}` for a separate built-in (a built-in tag is never capped), and the combined group's agents
     (fail-closed, as today) for the lead. **No 7a and no scope bound** in the entry finish. A judge-only lead (no
     combined group, re-review) keeps no findings (it was asked for none). The answer is stored encrypted (AAD
     `reviewId|commit|key`, the 2b cipher, `AgentReviewWorker.write/read`) under `harness:agent:<name>#<round>` or
     `harness:lead#<round>`, then `AgentReviewGenerated(run = round, agent, attempt 0, findings, usage null, failure,
     retryable false, verdicts)` is emitted; the lead's verdicts ride it. A redelivered finish re-emits from the claim,
     as today.
   - `MergeWorker`: `MergeFindings.harness` picks the key (`HarnessAgentClaims.keyOf(entry, run)` vs
     `AgentReviewWorker.keyOf`); then `FindingMerge.merge`, `UnprovenFindings.dropped` (7a), `dropAnchorCollisions`
     with the lead's verdicts, `NewFindingScope.bound` — the code that runs for 2b, once, on the merged list. The
     reconcile clipping read is API-only (`LLM:reconcile` does not exist on a harness: null, no note).
   - Orchestrator: `FindingsMerged` of a `HARNESS` row goes to `ResultSaga.onReviewGenerated` (the path
     `acceptHarnessOutcome` takes today), never `verifyThenPost`: no 7c on a harness, as spec §5 and 7b say.
   - Claims: the new keys start with `harness:`, so `InlineRecovery` already skips them and a Re-run already deletes
     them (`ReviewProjection.deleteWorkerClaims`); both pinned by a test.
9. **Charges (spec §3, §6).** One per run under its slot, by `ReviewRunCharges`, unchanged: a key-paid run is priced,
   a seat run is an asserted zero with its list cost (V124). `AgentReviewGenerated` from a harness finish carries no
   usage, so `AgentResults.answered` charges nothing (pinned by a test). The cost card already labels a `REVIEW`
   slot's agent (2b); a harness lead on a re-review is `RECONCILE` under the bare slot and reads "Reconcile".
10. **Re-reviews (spec §7).** One reconcile: the lead entry is `RECONCILE` (combined group + judging, today's
    `composeReReview`), or, when every agent runs separately, a **judge-only** `RECONCILE` run
    (`HarnessReviewPrompt.composeJudgeOnly`: RECONCILE system, preamble, rules 6 and 7, "report no new findings:
    leave findings empty", the verdicts addendum). Separate entries are `REVIEW` runs with `reported-findings.md` and
    rule 7 only. Verdicts reach the fan-out row from the lead's `AgentReviewGenerated` (`AgentFanOutStore
    .recordVerdicts`, encrypted as at `open`), and `MergeFindings` carries them. Every planned agent runs on a
    re-review (selection by changed files is increment 5).
11. **Helper mode (increment 4) is out.** No "Agents run as" setting, no sub-agent prompt; the Settings line only
    changes from "a harness runs every agent in one run for now" to the queued-runs sentence.
12. **Mutation targets** are listed per PR; each needs exactly one failing test.

## Global Constraints

- No local builds or tests (user rule `no-local-builds.md`): every "Run" step means push the branch and read the named
  CI check (`gh pr checks <n>`, `gh run view <id> --log-failed`). A task is complete only when CI showed its tests
  green. The replay (Task 9) spends seat usage and runs only with the product owner's explicit OK for that run.
- A harness repository with no agent file, at Economy, reviews byte-identically to today: one `PrepareHarnessReview`,
  one run under the bare slot, today's prompt (`tools/review-eval/prompt.txt` stays pinned and unchanged), today's
  claim keys, no fan-out row. A `PrepareHarnessReview` without `agents` is today's prepare.
- Untrusted data never enters the prompt text: the agent's own instructions are an input file under the locked lead;
  globs enter the prompt only through `AgentPathspec`'s character check.
- Every wire record that gains a component gets a wither enumerating every component once, and every existing wither
  carries the new one; a component absent on a record read from the bus is the old behaviour (null → today).
  `ContractSchemaSnapshotTest` does not recurse into nested types, so `HarnessAgentEntry` gets its own snapshot line
  and test.
- Stored answers quote source: encrypted with Tink, AAD `reviewId|commit|claimKey`; fan-out verdicts with AAD `reviewId`.
- Charges stay where they are (`ReviewRunCharges`, before the round check); answers are applied only for the current
  round, under `ReviewRoundLock`, which is a Postgres advisory lock on its own connection and **must never be taken
  again inside itself** (a nested `holding` waits for ever): methods called from inside the lock say so and take none.
- No AI attribution in commits; commit bodies end with `Part of #391`; no closing keywords; imperative subject ≤ 72.
- Saga and worker test fakes override every method a new path reaches, with a comment saying why.

---

# PR 3a — worker, prompts and replay

## Review Focus (3a)

1. **Economy on a harness is untouched**: a `PrepareHarnessReview` with `agents` at Economy and no `run: separate`
   file prepares exactly today's inputs and event (Task 3 `economyPreparesTodaysSingleRun`); one without `agents`
   never plans (`anOlderOrchestratorNeverFansOut`).
2. **The tag is set in code before the cap**: a separate repository agent's BLOCKER the model tagged `security` is
   MINOR (Task 4 `aSeparateRepositoryAgentIsCappedStrictly`).
3. **No 7a and no bound in an entry finish**, and both once in the merge: a finding without a scenario is stored by the
   entry and dropped by the merge, counted once (Task 4 `anEntryKeepsUnprovenFindingsForTheMerge`, Task 5
   `sevenAAppliesOnceAfterTheHarnessMerge`).
4. **Only the lead judges**: a separate entry's inputs never hold `prior-findings.md` and its prompt never the verdicts
   addendum (Task 2 `aSeparateEntryGetsReportedFindingsOnly`, Task 1 `anAgentPromptAsksForNoVerdicts`).
5. **Pathspec injection**: a glob with a quote or a space never reaches the prompt (Task 1
   `anUnsafeGlobFallsBackToTheWholeDiff`).
6. **A redelivered finish re-emits, never re-parses** (Task 4 `aRedeliveredEntryFinishReEmitsTheStoredEvent`).

### Task 1: Contract: the entry, wire components, pathspec (spire-contract)

**Files:**
- Create: `spire-contract/src/main/java/dev/codespire/contract/review/HarnessAgentEntry.java`,
  `.../contract/llm/AgentPathspec.java`
- Modify: `.../command/ActionCommand.java` (`PrepareHarnessReview`, `FinishHarnessReview`, `MergeFindings`),
  `.../event/IntegrationEvent.java` (`HarnessReviewPrepared`, `HarnessReviewFailed`, `AgentsPlanned`,
  `AgentReviewGenerated`), `.../review/HarnessReviewInputs.java` (`REPORTED_FINDINGS = "reported-findings.md"`)
- Modify: `spire-contract/src/test/resources/contract-schema.txt`
- Test: `HarnessAgentEntryTest`, `AgentPathspecTest`, `ActionCommandAgentsTest` (extend),
  `HarnessReviewMessagesTest` (create)

**Interfaces (produces):**
- `record HarnessAgentEntry(String agent, int attempt, List<String> paths)`: `paths` null → empty; `attempt < 0` →
  `IllegalArgumentException`; `static HarnessAgentEntry lead(int attempt)`, `static HarnessAgentEntry of(String agent,
  int attempt)`, `boolean isLead()`, `HarnessAgentEntry withPaths(List<String>)`, `String label()` (`agent` or
  `FailedAgent.COMBINED`).
- `PrepareHarnessReview` gains `ReviewAgents agents` (null = today) and `HarnessAgentEntry entry` (null = the
  planning prepare or today's single run); `withAgents`, `withEntry`; `withMaxRepoAgents` carries both;
  `maxRepoAgentsOrDefault()` reads `agents` first.
- `FinishHarnessReview` gains `HarnessAgentEntry entry` (null = today); `withEntry`.
- `HarnessReviewPrepared` gains `HarnessAgentEntry entry` (null = today); `withEntry`.
- `HarnessReviewFailed` gains `HarnessAgentEntry entry` (null = today); `withEntry`; `toReviewFailed()` unchanged.
- `AgentsPlanned` gains `boolean harness` (absent → false; for a harness `combined` = the lead entry exists:
  combined group or reconcile); `withHarness()`.
- `AgentReviewGenerated` gains `List<FindingVerdict> verdicts` (null → empty); `withVerdicts`.
- `MergeFindings` gains `boolean harness` (absent → false); `withHarness()`.
- `AgentPathspec.of(List<String> globs)` → `Optional<String>`: empty list → `Optional.of("")`; every glob safe →
  `" -- ':(glob)a' ':(glob)b'"`; any unsafe → empty.

- [ ] **Step 1: Write the failing tests**
  - `HarnessAgentEntryTest.nullPathsAreEmpty`, `leadHasNoAgent` (`label()` is `(combined call)`),
    `refusesANegativeAttempt`.
  - `AgentPathspecTest.joinsSafeGlobs` (`["db/migration/**", "*.sql"]`), `anUnsafeGlobFallsBackToTheWholeDiff`
    (`"a b/**"`, `"x'/**"` → empty), `noGlobsIsNoPathspec`.
  - `HarnessReviewMessagesTest.anAbsentEntryIsTodaysSingleRun`: JSON of each of the four harness messages without
    `entry` reads back with `entry()` null; `everyWitherKeepsTheEntry` (each existing wither of the four records
    carries it); `anAbsentHarnessFlagIsTheApi` (`AgentsPlanned`, `MergeFindings`); `anAbsentVerdictsListIsEmpty`.
  - `ActionCommandAgentsTest.aPrepareWithoutAgentsHasNoFanOut` (`agents()` null), `theCapReadsAgentsFirst`
    (`agents` max 2, `maxRepoAgents` 4 → `maxRepoAgentsOrDefault()` 2).
- [ ] **Step 2: Implement; update `contract-schema.txt` (and a line for `HarnessAgentEntry`).**
- [ ] **Step 3: Commit** `Add a harness agent entry to the harness review messages`.

### Task 2: Plan and inputs per entry (spire-llm)

**Files:**
- Modify: `spire-llm/src/main/java/dev/codespire/llm/AgentPlan.java` (`forHarness(depth, context, separateRuns)`),
  `.../HarnessReviewInputFiles.java` (`forEntry`), `.../HarnessRuleInputs.java` (`rules(context, Set<String> agents)`)
- Create: `spire-llm/src/main/java/dev/codespire/llm/HarnessEntryInputs.java`
- Test: `AgentPlanTest`, `HarnessReviewInputFilesTest`, `HarnessRuleInputsTest`, `HarnessEntryInputsTest`

**Interfaces (produces):**
- `AgentPlan.forHarness(ReviewDepth depth, List<ContextItem> cappedContext, boolean separateRuns)`: true →
  `forApi(depth, cappedContext)`; false → today's all-combined plan with the reworded note (Decision 1).
- `boolean AgentPlan.hasLead(boolean reReview)` = `hasCombined() || reReview`; `List<String> entries(boolean
  reReview)` = `""` first when there is a lead, then `separate`.
- `HarnessRuleInputs.rules(List<ContextItem> context, Set<String> keptAgents)`: as `rules(context)`, writing only the
  `AGENT` items whose name is in `keptAgents`; `rules(context)` = all agents (today).
- `record HarnessEntryInputs.Built(HarnessReviewInputs inputs, HarnessAgentEntry entry, Map<String, Boolean> capAgents,
  boolean judgeOnly)`; `static Built HarnessEntryInputs.of(PullRequest pr, List<ContextItem> cappedContext, AgentPlan
  plan, HarnessAgentEntry entry, HarnessReviewInputFiles.Prior priorOrNull)` — Decision 3's table; for a separate
  repository agent, `entry.withPaths(agent.paths())`; `capAgents` = the AgentSeverityCap map of Decision 8;
  `judgeOnly` = lead with no combined group. Throws `IllegalArgumentException("not in this review's plan")` for an
  unplanned entry.
- `HarnessReviewInputFiles.reportedFindingsFile(List<PriorFinding>)`: header "These findings were already reported on
  this pull request. Never report one of them again, even moved or in a renamed file.", body fenced, cap 96 KiB.

- [ ] **Step 1: Write the failing tests**
  - `AgentPlanTest.aHarnessWithSeparateRunsFollowsTheApiTable` (Thorough → four built-ins separate),
    `aHarnessWithoutSeparateRunsKeepsOneRun` (Thorough, false → `separate` empty, the reworded note),
    `theLeadExistsForAReReviewEvenWhenEveryAgentIsSeparate` (`hasLead(true)` with `hasCombined()` false),
    `entriesPutTheLeadFirst`.
  - `HarnessEntryInputsTest.aSeparateBuiltInGetsNoAgentFile`, `aSeparateRepositoryAgentGetsOnlyItsOwnFile` (two agents
    `migrations`, `api`; entry `migrations` → only `agents-migrations.md`, paths filled),
    `theLeadGetsTheCombinedAgentsOnly` (Standard: `run: combined` agent `docs` stays, separate `migrations` absent),
    `aSeparateEntryGetsReportedFindingsOnly` (re-review: `reported-findings.md`, no `prior-findings.md`),
    `theLeadOfAReReviewGetsPriorFindings`, `everyEntryGetsEveryRuleFile`, `anUnplannedEntryIsRefused`,
    `capAgentsAreTheEntrysOwn` (separate built-in → `{}`; separate `migrations` blocking → `{migrations: true}`; lead →
    the combined repository agents), `aJudgeOnlyLeadIsMarked`.
  - `HarnessRuleInputsTest.keptAgentsLimitTheAgentFiles`, `allAgentsIsToday` (byte-equal files to `rules(context)`).
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** `Build each harness agent entry's input files`.

### Task 3: The worker prepares per entry (spire-review-worker)

**Files:**
- Modify: `spire-review-worker/src/main/java/dev/codespire/worker/pipeline/HarnessReviewWorker.java` (prepare),
  `.../pipeline/HarnessRules.java` (per-entry agent and judge-only keys)
- Create: `.../pipeline/HarnessAgentClaims.java`
- Test: `HarnessReviewWorkerPrepareTest` (extend), `HarnessReviewWorkerAgentsPrepareTest` (create, beside the fixture)

**Behaviour:**
- `prepare` with `entry == null`: today's code, except that after the head check and the context load, when
  `agents != null && agents.separateRuns()`, `AgentPlan.forHarness(agents.depth(), context, true)`; `fansOut()` →
  emit `AgentsPlanned(reviewId, prId, commit, round, plan.separate(), plan.hasLead(kind == RECONCILE), List.of(), null,
  contextRef, agents).withHarness()` and return: no inputs, no `HarnessScope`/`HarnessRules` writes, no claim. Not
  fanning out → today's prepare, byte for byte.
- `prepare` with an entry: head check, context load, recompute the plan; `HarnessEntryInputs.of(...)` (an unplanned
  entry → `HarnessReviewFailed(..., PREPARE_PHASE, "not in this review's plan", retryable false, false).withEntry`);
  `HarnessScope.remember` and `HarnessRules.remember` as today (first writer wins per round), plus
  `HarnessRules.rememberEntry(command, entry, capAgents, judgeOnly)` under `harness:agents#<round>@<label>` and
  `harness:judge-only#<round>` (only when true); emit `HarnessReviewPrepared(...).withEntry(built.entry())`, kind as
  the command's. A failure → `HarnessReviewFailed(...).withEntry(command.entry())`.
- `HarnessAgentClaims`: `static String keyOf(String agentOrNull, int round)` = `harness:agent:<name>#<round>` or
  `harness:lead#<round>`; `static String agentsKey(int round, HarnessAgentEntry entry)`.

- [ ] **Step 1: Write the failing tests**
  - `economyPreparesTodaysSingleRun` (agents Economy, separateRuns, no agent files → one `HarnessReviewPrepared` equal
    to today's, entry null, no `AgentsPlanned`).
  - `anOlderOrchestratorNeverFansOut` (Thorough in `agents` but separateRuns false → today's prepare).
  - `thoroughPlansAndPreparesNothing` (→ one `AgentsPlanned` with `harness` true, `separate` = the four built-ins,
    `combined` false on a first review; zero claims written).
  - `aReReviewPlansALeadEvenWhenEveryAgentIsSeparate` (`combined` true).
  - `anEntryPrepareEchoesItsEntryWithPaths`, `anUnplannedEntryFailsWithItsEntry`,
    `aTransientEntryFailureIsRetryable` (a 503 from the forge → retryable true, entry echoed).
  - `twoEntriesShareOneNumbering` (lead and `security` prepared in either order → the same `harness:prepare#2`).
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** `Prepare a harness review per agent entry`.

### Task 4: The worker finishes per entry (spire-review-worker)

**Files:** Modify `.../pipeline/HarnessReviewWorker.java` (finish), `.../pipeline/HarnessRules.java` (`capped`: rule
and agent caps without 7a), `.../pipeline/AgentReviewWorker.java` (`write`/`read` package-visible for the cipher);
Test `HarnessReviewWorkerAgentsFinishTest` (create), `InlineRecoveryTest` (extend).

**Behaviour:** `finish` with an entry: claim `HarnessAgentClaims.keyOf(entry.agent(), round)`; `AlreadyPosted` →
re-emit the stored `AgentReviewGenerated` (stored beside the encrypted answer as `{event, answer}`, both encrypted with
the same AAD); unreadable → emit the failure `the answer could not be finished`. `Post`: `answerText` null → emit
failure `its answer was over the size cap`, store nothing; else parse, `withVerifyDropped`, tag in code for a separate
entry, `HarnessRules.capped(command, result, capAgents)`, judge-only → findings emptied, rule and input notes as
today; a lead on `RECONCILE` → verdicts by `verdicts(command)` (today's code); `markPosted(key, encrypt(...))`; emit
`AgentReviewGenerated(reviewId, prId, commit, round, entry.agent(), 0, findings, null, null, false).withVerdicts(v)`. A
permanent fault → `AgentReviewGenerated` with failure `the answer could not be finished`; a transient one throws for a
replay (today's rule). `finish` without an entry: today, unchanged.

- [ ] **Step 1: Write the failing tests**
  - `aSeparateAgentsFindingsAreTaggedInCode` (model tags `correctness`; entry `tests` stores `tests`).
  - `aSeparateRepositoryAgentIsCappedStrictly` (non-blocking `migrations`, model says `security` BLOCKER → MINOR).
  - `aSeparateBuiltInIsNotCapped` (`security` BLOCKER stays).
  - `theLeadKeepsTheFailClosedCap` (lead with combined `docs`; an untagged MAJOR → MINOR).
  - `anEntryKeepsUnprovenFindingsForTheMerge` (a MAJOR with no scenario is stored, not dropped).
  - `theLeadsVerdictsRideTheEvent` (RECONCILE lead → `verdicts()` from the persisted numbering).
  - `aJudgeOnlyLeadKeepsNoFindings`.
  - `anOverCapAnswerFailsTheEntry` (no claim posted, failure text exact).
  - `aRedeliveredEntryFinishReEmitsTheStoredEvent` (second finish: no parse, equal event).
  - `theStoredAnswerIsEncryptedAndBound` (not JSON; another key's AAD cannot read it).
  - `aHarnessAnswerCarriesNoUsage` (`usage()` null).
  - `InlineRecoveryTest.harnessAgentClaimsAreNotInlineComments` (`harness:agent:x#1`, `harness:lead#1`).
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** `Finish each harness agent run with its tag set in code`.

### Task 5: The merge reads harness answers (spire-review-worker)

**Files:** Modify `.../pipeline/MergeWorker.java` (key by `command.harness()`; reconcile clipping only on the API);
Test `MergeWorkerTest` (extend).

- [ ] **Step 1: Write the failing tests**
  - `aHarnessMergeReadsTheHarnessKeys` (answers under `harness:agent:security#1` and `harness:lead#1` → merged, both
    names in the note; an answer under `LLM:agent:security#1` is not read when `harness` is true).
  - `duplicatesAcrossHarnessAgentsPostOnce`.
  - `sevenAAppliesOnceAfterTheHarnessMerge` (one stored MAJOR without a scenario → dropped, `unprovenDropped` 1).
  - `theLeadsVerdictsDropAnchorCollisions`.
  - `aHarnessMergeHasNoReconcileClipping` (an `LLM:reconcile` row present → no reconcile note).
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** `Merge a harness review's agent answers`.

### Task 6: The per-agent harness prompts (spire-orchestrator, spire-contract)

**Files:**
- Modify: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/run/HarnessReviewPrompt.java`
- Modify (if the lens subset is not yet public there): `spire-contract/.../llm/AgentPrompts.java`
  (`reviewLenses(LensAdditions, Collection<String>)` already exists per the 2a ruling; reuse it)
- Test: `HarnessReviewPromptTest` (extend), `HarnessAgentPromptTest` (create)

**Interfaces (produces):**
- `record HarnessReviewPrompt.AgentRun(String agent, boolean builtIn, String pathspec, boolean reReview)` (agent never
  null here).
- `static String composeAgent(TemplateWithAdditions review, ReviewTarget target, AgentRun run)`: the REVIEW system
  text; for a built-in only its lens (`AgentPrompts.reviewLenses(additions, Set.of(agent))`), for a repository agent no
  lens section; the preamble with the diff command `+ pathspec` and, when a pathspec is set, the "Report findings only
  on files this command lists" line; for a repository agent rule `1a` naming its one file ("It is your only lens");
  the line `You are the <agent> reviewer. Set "agent": "<agent>" on every finding.`; on a re-review rule 7 pointed at
  `/inputs/reported-findings.md`; `SELF_CHECK`, `ANSWER_SHAPE`, `AgentPrompts.reviewSuffix()`,
  `SELF_CHECK_ADDENDUM`, `CONTRACT_MAPPING`, `LAST_LINE`. Never `VERDICTS_ADDENDUM`.
- `static String composeLead(TemplateWithAdditions review, PromptTemplate reconcileOrNull, ReviewTarget target,
  Set<String> combinedBuiltIns)`: today's `compose`/`composeReReview` with the lenses limited to `combinedBuiltIns`
  (all four → byte-identical to today).
- `static String composeJudgeOnly(PromptTemplate review, PromptTemplate reconcile, ReviewTarget target)`: RECONCILE
  system text, preamble without rule 3's lens line, rules 6 and 7, "Report no new findings: leave findings empty. The
  review's agents report them.", `ANSWER_SHAPE`, the locked suffix, `VERDICTS_ADDENDUM`, `CONTRACT_MAPPING`,
  `LAST_LINE`.

- [ ] **Step 1: Write the failing tests**
  - `HarnessAgentPromptTest.aBuiltInSeesOnlyItsLens` (`tests` → the tests lens text present, the security lens absent).
  - `aRepositoryAgentHasNoBuiltInLens`, `aRepositoryAgentNamesItsOneFile`.
  - `aPathspecNarrowsTheDiffCommand` (`-- ':(glob)db/**'` in the command; the "only on files" line present),
    `noPathspecIsTheWholeDiff`.
  - `anAgentPromptAsksForNoVerdicts` (re-review agent: no `"verdicts"`, `reported-findings.md` named).
  - `anAgentPromptUsesTheAgentSuffix` (contains `"agent"` in the findings contract).
  - `HarnessReviewPromptTest.aLeadWithEveryBuiltInIsTodaysPrompt` (byte-equal to `compose` and `composeReReview`),
    `aJudgeOnlyPromptAsksForVerdictsAndNoFindings`.
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** `Compose a harness run's prompt for one agent`.

### Task 7: Replay prompt files, pinned (spire-orchestrator test, tools/review-eval)

**Files:**
- Create: `tools/review-eval/prompts/agents/security.txt`, `correctness.txt`, `rules.txt`, `tests.txt` (first review,
  no pathspec, the placeholders `prompt.txt` uses)
- Create: `spire-orchestrator/src/test/java/dev/codespire/orchestrator/review/run/ReviewEvalAgentPromptFilesTest.java`
  (as `ReviewEvalPromptFileTest`: each file equals `composeAgent` on the placeholder target; on a mismatch the message
  prints the expected text to paste)

- [ ] **Step 1: Write the failing test** (the files do not exist yet).
- [ ] **Step 2: Write the four files from the test's expected text.** `prompt.txt` is not touched.
- [ ] **Step 3: Commit** `Pin the per-agent harness prompts for the replay`.

### Task 8: The replay runs one agent per run (tools/review-eval)

**Files:** Modify `tools/review-eval/replay.mjs`, `lib.mjs`, `score.mjs`, `README.md`; Test `lib.test.mjs`,
`replay.cli.test.mjs`.

**Behaviour:**
- `replay.mjs --agents security,correctness,rules,tests` (absent: today's single prompt): for each pending head, one
  container run per agent with `prompts/agents/<agent>.txt` (same `fillPrompt`, same inputs, same egress and audit),
  written as `runs/<tag>/<pr>-<head7>-<run>@<agent>.json`; a head is pending while any agent's file is missing, and
  only the missing agents run. The answer's findings get `agent` set to the run's agent **in the tool** (as the product
  sets it in code). The `codex exec` token line, when the transcript has one, is recorded as `usage` beside the answer
  (null when absent).
- `--max-runs <n>` (required with `--agents`): the tool refuses to start when `pending heads × agents` exceeds it,
  printing the count, so the owner agrees to a number of runs, not an open-ended job. `--yes-spend` stays required.
- `score.mjs --agents`: a head's findings are the union of its agents' files; recall as today. It prints the raw
  finding count and the count after `sameDefect` (`lib.mjs`, a port of `FindingMerge.sameDefect`: same path,
  overlapping ranges, same category or same non-null rule), and the per-agent finding count and tokens.

- [ ] **Step 1: Write the failing tests**
  - `lib.test.mjs`: `sameDefect` on the same cases `FindingMergeTest` uses (overlap + category → one; different
    categories on one line → two; adjacent → two); `agentOutputName`; `unionOfAgents` tags each finding.
  - `replay.cli.test.mjs`: `--agents` without `--max-runs` refuses; a count above `--max-runs` refuses and names the
    count; `--yes-spend` still required.
- [ ] **Step 2: Implement; README: the per-agent mode, the run count, the consent rule.**
- [ ] **Step 3: Commit** `Replay the evaluation set with one harness run per agent`.

### Task 9: Docs, mutation, PR (3a)

- [ ] Docs: `docs/CONTRACT.md` (the new components and `reported-findings.md`, marked "sent by the orchestrator from
  increment 3b"), `docs/REPO-RULES.md` (the harness row of the depth table, "takes effect with 3b"),
  `docs/UNVERIFIED.md` (pathspec semantics for a rename across the slice; the `sameDefect` port can drift from
  `FindingMerge`, pinned only by shared cases).
- [ ] Mutation (one MUTATION commit each, on the PR before the final review round; revert; tree equals the clean head;
  table in the PR body):
  (a) `forHarness` ignores `separateRuns` (`anOlderOrchestratorNeverFansOut`);
  (b) the code tag removed (`aSeparateRepositoryAgentIsCappedStrictly`);
  (c) 7a applied in the entry finish (`anEntryKeepsUnprovenFindingsForTheMerge`);
  (d) `MergeWorker` reads API keys for a harness merge (`aHarnessMergeReadsTheHarnessKeys`);
  (e) `AgentPathspec` drops the character check (`anUnsafeGlobFallsBackToTheWholeDiff`);
  (f) a separate entry given `prior-findings.md` (`aSeparateEntryGetsReportedFindingsOnly`);
  (g) the planning prepare writes inputs (`thoroughPlansAndPreparesNothing`).
- [ ] Push `feat/review-agents-3`, open "Review agents 3a: harness agent entries, prompts and replay" (what changed,
  `Part of #391`, the mutation table), run the request-review label script, read every check, fix on the branch.

---

# PR 3b — separate harness runs live

## Review Focus (3b)

1. **Economy on a harness is untouched**: a harness repository with no agent files at Economy sends one
   `PrepareHarnessReview`, opens no fan-out row and posts through today's path (Task 2
   `economyOnAHarnessIsTodaysPath`).
2. **No nested round lock**: every method `HarnessReviewResults.accept`, `HarnessReviewLaunch.launch` and the sweep
   call inside the lock is lock-free; a test drives each through `ReviewRoundLock` with a real advisory lock
   (`ReviewRoundLockTest` style) and completes (Task 3 `aRunResultSettlesItsEntryUnderOneLock`).
3. **One at a time**: with parallel 1 a second entry is never prepared before the first settles, a redelivered
   `AgentsPlanned` sends nothing twice, and the lead goes first (Task 2 `onlyOneEntryIsInFlight`,
   `theLeadIsPreparedFirst`).
4. **No 7c on a harness**: the merged harness result is posted without a `VerifyFindings` (Task 4
   `aHarnessMergeIsNeverVerified`).
5. **Charged once**: each run's charge is its own ref; the finish's event adds none (Task 3
   `eachAgentRunIsChargedUnderItsOwnRef`, `aHarnessAnswerIsNotChargedAgain`).
6. **A resting seat stays a refusal**: every entry refused → the review is refused with the attention row, not failed
   (Task 4 `allRefusedRefusesTheReview`).
7. **The deadline cancels**: an entry past its deadline is failed and its queued run is sent `CancelRun` (Task 5
   `aSilentEntryFailsAndItsRunIsCancelled`).

### Task 1: V134, the lane, settings for the harness lane

**Files:**
- Create: `spire-orchestrator/src/main/resources/db/migration/V134__review_agent_fanout_lane.sql`
- Modify: `.../pipeline/AgentFanOut.java` (`Held.lane`, `enum Lane { API, HARNESS }`), `AgentFanOutRows.java`
  (insert `lane` from `planned.harness()`), `AgentFanOutStore.java` (`held` reads it; `recordVerdicts(key,
  List<FindingVerdict>)`), `AgentCallStore.java` (`settle`, `inFlight`, `failOutstandingPastDeadline`)
- Create: `.../pipeline/HarnessAgentDeadline.java`
- Modify: `spire-orchestrator/src/main/resources/application.yml` (`spire.review.harness-agent-parallel`,
  `spire.review.harness-agent-queue-seconds`), `.env.example`
- Test: `AgentFanOutStoreIT` (extend), `HarnessAgentDeadlineTest`

**Migration:**
```sql
-- Review agents 3: separate runs on a harness reuse the API fan-out (V130). lane says which: API entries are paid calls
-- on cs.agent-reviews with the silence and replay rules; HARNESS entries are review runs on cs.review-runs, prepared
-- one at a time, settled by their run's result. Existing rows are API. NOT NULL with a constant default: safe on a live
-- database.
ALTER TABLE review_agent_fanout ADD COLUMN lane TEXT NOT NULL DEFAULT 'API'
    CONSTRAINT review_agent_fanout_lane_known CHECK (lane IN ('API', 'HARNESS'));
```

**Interfaces (produces):**
- `AgentCallStore.settle(FanOutKey, String agent, String failureOrNull)` → `Recorded` (ANSWERED or FAILED where
  OUTSTANDING, any attempt; IGNORED otherwise).
- `int AgentCallStore.inFlight(FanOutKey)` (OUTSTANDING with `dispatched_at` set).
- `List<String> AgentCallStore.failOutstandingPastDeadline(FanOutKey, Instant now, String reason)` → the agents failed.
- `void AgentFanOutStore.recordVerdicts(FanOutKey, List<FindingVerdict>)` (encrypted, AAD `reviewId`; only on an open
  row).
- `static Instant HarnessAgentDeadline.of(Instant now, int entries, int parallel, long wallClockSeconds, long
  queueSeconds)`.

- [ ] **Step 1: Write the failing tests** — `AgentFanOutStoreIT.aHarnessPlanOpensAHarnessRow`,
  `existingRowsReadAsApi`, `settleIgnoresTheAttempt`, `settleNeverReopensASettledEntry`, `inFlightCountsSentEntries`,
  `verdictsAreRecordedEncrypted`, `failOutstandingPastDeadlineNamesTheAgents`;
  `HarnessAgentDeadlineTest.fiveEntriesOneAtATime` (5 × (600 + 1800) s), `parallelTwoHalvesTheWaves`,
  `refusesParallelBelowOne`.
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** `Mark a fan-out's lane and settle harness entries`.

### Task 2: Plan and dispatch on the harness lane (spire-orchestrator)

**Files:**
- Create: `.../pipeline/HarnessAgentLane.java` (public; every method says whether the caller holds the round lock)
- Modify: `.../review/run/HarnessReviewStart.java` (`prepare`: `.withAgents(new ReviewAgents(round, depth, max)
  .withSeparateRuns())`; `static Kind kindOf(PriorRun)` extracted), `.../pipeline/AgentResults.java` (`planned`,
  `answered`, `sweep`, `tryMerge` branch on `held.lane()`); `HarnessReviewStart` injects `ReviewAgentSettings`
- Test: `HarnessReviewStartTest` (extend), `HarnessAgentLaneTest` (create), `AgentResultsTest` (extend)

**Behaviour:**
- `HarnessReviewStart.prepare` sends the planning `PrepareHarnessReview` with `agents` (the repository's depth from
  `ReviewAgentSettings`, the max from `ReviewMaxAgents`, `separateRuns`), entry null. Its decision stays `Preparing`.
- `AgentResults.planned(e)` with `e.harness()`: no reconcile charge (there is none), open the row with the pinned
  policy and `HarnessAgentDeadline.of(now, entries, parallel, wallClock.forHead(...), queueSeconds)`, then
  `HarnessAgentLane.dispatchDue(key, now)` (lock held).
- `HarnessAgentLane.dispatchDue(key, now)` (lock held): `room = parallel - calls.inFlight(key)`; for the first `room`
  entries of `calls.undispatched(key, now)`: send `PrepareHarnessReview(reviewId, repo, prId, commit, contextRef,
  credential, prior, round, kind).withAgents(held.agents()).withEntry(entry)` on `CommandsEmitter`, kind =
  `kindOf(prior)` for the lead and `REVIEW` for an agent; then `markDispatched`. No reviewer credential → `fail(key,
  agent, "refused: the repository's account is unavailable")`.
- `AgentResults.answered(e)` on a `HARNESS` row: no charge (usage is null by contract; a non-null usage is logged and
  ignored), `recordVerdicts` when `e.verdicts()` is not empty, `settle(key, agent, publicReason(failure))`,
  `dispatchDue`, `tryMerge`.

- [ ] **Step 1: Write the failing tests**
  - `HarnessReviewStartTest.prepareCarriesTheDepthAndTheGate` (THOROUGH, max 2 → `agents()` `(round, THOROUGH, 2,
    true)`), `economyOnAHarnessIsTodaysPath` (Economy, a worker answering today's prepared event → one run, no row).
  - `HarnessAgentLaneTest.onlyOneEntryIsInFlight` (Thorough on a re-review: plan → one `PrepareHarnessReview` with the
    lead entry; its settle → the next), `theLeadIsPreparedFirst`, `aRedeliveredPlanSendsNothingTwice`,
    `parallelTwoSendsTwo`, `aSeparateEntryIsAReview` (kind `REVIEW` with a prior run), `theLeadOfAReReviewReconciles`.
  - `AgentResultsTest.aHarnessAnswerIsNotChargedAgain` (usage null → no `recordCharges`; a stray usage → none either),
    `theLeadsVerdictsAreRecorded`, `aHarnessPlanChargesNoReconcile`.
- [ ] **Step 2: Implement.** Override every new method in the saga fakes, with a comment.
- [ ] **Step 3: Commit** `Prepare a harness review's agents one at a time`.

### Task 3: Launch, run results and refusals per entry (spire-orchestrator)

**Files:**
- Modify: `.../review/run/HarnessReviewLaunch.java` (entry branch: binding slot, kind, prompt), `.../review/run/
  HarnessReviewResults.java` (route an entry's result; `acceptFailed` with an entry), `.../pipeline/ResultSaga.java`
  (`HarnessReviewPrepared` with an entry → `harnessLaunch.launch(e, d -> harnessAgents.launched(key, entry, d))`),
  `.../pipeline/AgentFailureReasons.java` (Decision 7's texts), `.../llm/AgentCallSlots.java` (`agentOf`)
- Test: `HarnessReviewLaunchTest` (extend), `HarnessReviewResultsTest` (extend), `HarnessAgentLaneTest` (extend),
  `AgentCallSlotsTest` (extend), `ReviewRunChargesTest` (extend)

**Behaviour:**
- Launch with an entry: the round and harness checks as today; binding `new ReviewRunBinding(reviewId, kind, prId,
  commit, AgentCallSlots.of(commit, round, entry.agent()), round)`; the prompt:
  - the lead: its built-in lenses follow the plan's rule for built-ins, read from the fan-out row's depth (Thorough →
    none, else all four); Thorough on `RECONCILE` with no `agents-*.md` in the prepared inputs (no combined group) →
    `composeJudgeOnly`; otherwise `composeLead(review, reconcileOrNull, target, lenses)`. The worker marks the same
    case judge-only (Task 2 of 3a), from the same facts;
  - an agent: `composeAgent` (`builtIn` = `RepoAgent.BUILT_IN.contains(agent)`, pathspec from
    `AgentPathspec.of(entry.paths())`; empty → the whole diff, and the worker's note says so). A prepared answer with no entry while a `HARNESS` row
  of the round is open → `Dropped("prepared by a worker without separate runs")`.
- `HarnessAgentLane.launched(key, entry, decision)` (lock held): `Started` → timeline `harness-agent:<label>:<runId>`
  and the review note `Reviewing on <harness>: <label>, run <runId>`; `Refused` → `fail(key, agent, REFUSED_FUNDING)`
  with the detail on the timeline, then `dispatchDue`, `tryMerge`; `Dropped` → timeline only.
- `HarnessReviewResults.accept(result, binding)`: inside today's lock and round check, when a `HARNESS` row is open for
  (review, commit, round) → `HarnessAgentLane.runResult(key, agentOf(slot), result, binding)` (lock held): artifact →
  `FinishHarnessReview(...).withEntry(HarnessAgentEntry.of(agent, 0))` (credential missing → settle `the answer could
  not be finished`); `RunFailed` → settle with `REFUSED_FORK` / `REFUSED_SEAT_LIMIT` / `RUN_CANCELLED` (cause
  `CANCELLED`) / `RUN_FAILED`, then `dispatchDue`, `tryMerge`. No row → today's code.
- `HarnessReviewResults.acceptFailed(failed)` with an entry → `HarnessAgentLane.prepareFailed(failed)` (takes the lock
  itself; never called from inside it): `calls.answer(key, Answer(agent, attempt, "the preparation failed",
  retryable), now + 30 s)` for the `harness-prepare` phase, `settle` with `the answer could not be finished` for
  `harness-finish`; then `dispatchDue`, `tryMerge`.
- `tryMerge` on a `HARNESS` row: as 2b, plus Decision 7's "all refused" → `saga.acceptHarnessRefusal`-shaped refusal
  (lock-free variant `refuseHarness`) with the first refusal's timeline detail; `MergeFindings(...).withHarness()`.

- [ ] **Step 1: Write the failing tests**
  - `AgentCallSlotsTest.agentOfReadsAfterTheLastAt`, `aBareSlotHasNoAgent`.
  - `HarnessReviewLaunchTest.anAgentRunGetsItsOwnSlotAndId` (`abc#run2@security`, a run id different from the lead's),
    `aRefusedAgentDispatchFailsThatEntryOnly`, `aCancelledAdmissionIsDropped`, `aPreparedWithoutEntryWhileFannedOutIsDropped`,
    `aThoroughReReviewLeadIsJudgeOnly`.
  - `HarnessReviewResultsTest.anAgentsArtifactIsFinishedWithItsEntry`, `aSeatLimitSettlesAsARefusal`,
    `anUnproxiedForkSettlesAsARefusal`, `aRunFailureSettlesAndTheNextIsPrepared`, `aRunOfAnEndedRoundIsDropped`,
    `aRunResultSettlesItsEntryUnderOneLock` (real `ReviewRoundLock`; completes within 5 s).
  - `HarnessAgentLaneTest.aTransientPrepareFailureIsSentAgainOnce`, `aFinishFailureSettlesAtOnce`.
  - `ReviewRunChargesTest.eachAgentRunIsChargedUnderItsOwnRef` (bindings `@security`, `@tests`, bare RECONCILE → three
    distinct call refs; a seat run → `UNMETERED` with its list cost).
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** `Run each harness agent and settle it from its run`.

### Task 4: Merge, post without 7c, failure policy (spire-orchestrator)

**Files:** Modify `.../pipeline/AgentResults.java` (`merged`: a `HARNESS` row → `saga.onReviewGenerated(e
.asGenerated())`), `.../pipeline/ResultSaga.java` (`onReviewGenerated` package-visible if it is not); Test
`ResultSagaFindingsMergedTest` (extend), `HarnessAgentLaneTest` (extend).

- [ ] **Step 1: Write the failing tests**
  - `ResultSagaFindingsMergedTest.aHarnessMergeIsNeverVerified` (no `VerifyFindings`, the post sent, row closed),
    `aHarnessMergeKeepsTheLeadsVerdicts` (the posted `ReviewGenerated` carries them),
    `postWhatFinishedOnAHarnessHolds` (one entry failed → posted with `failedAgents`, decision COMMENT `agent_failed`).
  - `HarnessAgentLaneTest.allRefusedRefusesTheReview` (every entry `refused:` → review `refused`, the attention reason
    named, nothing posted), `aMixOfRefusedAndFailedFailsTheReview`, `failTheReviewOnAHarnessPostsNothing`.
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** `Post a harness review's merged agents without a second check`.

### Task 5: Sweep, deadline cancel, stuck exemption (spire-orchestrator)

**Files:** Modify `.../pipeline/AgentResults.java` (`sweep` lane branch), `.../review/run/ReviewRunCancellation.java`
(`cancelRun(String reviewId, String runId, String reason)`, under the admission lock),
`.../attention/AttentionQueries.java` (REVIEW_STUCK: `AND NOT EXISTS (SELECT 1 FROM review_agent_fanout f WHERE
f.review_id = review_status.review_id AND f.closed_at IS NULL AND f.deadline_at > now())`); Test
`AgentFanOutSweeperTest` (extend), `ReviewRunStuckLifecycleTest` (extend), `ReviewRunCancellationTest` (extend).

**Behaviour:** `sweep` on a `HARNESS` row (lock held): not current → `close`; else `failOutstandingPastDeadline` and,
for each failed agent, `runRows.reviewRunWithSlot(reviewId, AgentCallSlots.of(...))` → `cancelRun`; then
`dispatchDue`, `tryMerge` (which also re-sends a lapsed `MergeFindings`). Never `replayStored`, `resendSilent` or the
API `failPastDeadline`.

- [ ] **Step 1: Write the failing tests** — `AgentFanOutSweeperTest.aSilentEntryFailsAndItsRunIsCancelled`,
  `aHarnessRowIsNeverReplayed` (no `GenerateAgentReview` sent), `aLapsedHarnessMergeIsSentAgain`,
  `anEndedRoundsHarnessRowIsClosed`; `ReviewRunStuckLifecycleTest.anOpenFanOutBeforeItsDeadlineIsNotStuck`,
  `aFanOutPastItsDeadlineIsStuck`; `ReviewRunCancellationTest.cancelRunSendsOneCancel`.
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** `Fail and cancel harness agents past their deadline`.

### Task 6: The Settings line (spire-ui)

**Files:** Modify `spire-ui/src/components/repositories/RepositoryReviewAgents.tsx` (`HARNESS_AGENTS_LINE` = `On a
harness each separate agent is its own review run, run one after another.`), `RepositoryReviewAgents.test.tsx`.

- [ ] **Step 1: Write the failing test** — `showsTheHarnessLine` expects the new text.
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** `Say how a harness runs separate agents`.

### Task 7: Docs, mutation, PR, CI and the measured check (3b)

- [ ] Docs: `docs/DECISIONS.md` ADR-050 amended (review agents on a harness: entries, slot, one at a time, no 7c,
  all-refused is a refusal), `docs/factory/RUN-TOPOLOGY.md` §6B (a review's runs per agent, the in-flight cap, the
  deadline cancel), `docs/CONTRACT.md` (the harness flow, `harness:agent:` and `harness:lead#` keys),
  `docs/EVENT-MODEL.md` (the harness fan-out slice), `docs/DATA-MODEL.md` (V134), `docs/REPO-RULES.md` (depth live on
  a harness), `docs/UNVERIFIED.md` (no live harness fan-out before the check below; seat usage across several runs of
  one review; a rename across a pathspec; the judge-only prompt proven against fakes only; a deadline cancel while a
  unit starts), `.env.example`, after merge `docs/HISTORY.md` and the CLAUDE.md status.
- [ ] Mutation (as in 3a):
  (a) `dispatchDue` ignores the in-flight count (`onlyOneEntryIsInFlight`);
  (b) a harness merge goes through `verifyThenPost` (`aHarnessMergeIsNeverVerified`);
  (c) `answered` charges a harness answer (`aHarnessAnswerIsNotChargedAgain`);
  (d) the all-refused branch removed (`allRefusedRefusesTheReview`);
  (e) the deadline sweep sends no cancel (`aSilentEntryFailsAndItsRunIsCancelled`);
  (f) the sweep replays a harness row (`aHarnessRowIsNeverReplayed`);
  (g) the launch binds the bare slot for an agent (`anAgentRunGetsItsOwnSlotAndId`);
  (h) the stuck exemption ignores the deadline (`aFanOutPastItsDeadlineIsStuck`).
- [ ] Push `feat/review-agents-3b`, open "Review agents 3b: separate runs on a harness" (`Part of #391`, the mutation
  table), set `review: requested`, read every check.
- [ ] Live check on the dev stack (the operator's word, `test-pr-live-before-merge`): a Thorough review on
  `spire-test` on a Codex seat shows four runs, one per built-in, one after another (no lead on a first review with no
  combined group), four charges at cost 0 with list costs, and one posted review whose "Agents" note names each agent;
  a push to the same PR then shows one judge-only `RECONCILE` run first, then the four agents.

---

## Worked if (spec increment 3: "as 2, on the harness")

- **Recall per class at Thorough rises over the `7c` harness replay**, and **cost per review at Standard stays within
  2× Economy**, both on the 12-PR set (59 heads, 124 issues).
- **How:** after 3a merges, `replay.mjs --agents security,correctness,rules,tests --tag agents-thorough --max-runs 236
  --yes-spend` per PR, then `score.mjs --tag agents-thorough --agents` beside `score.mjs --tag 7c`. 3a's prompt files
  are the product's composed text (pinned by `ReviewEvalAgentPromptFilesTest`), so the measure needs no 3b code. Two
  limits, stated in the result: the replay does not run the product's merge (the union is scored; the de-duplicated
  count comes from the `sameDefect` port), and the set's target branch has no agent files, so **Standard equals
  Economy on this set** and the 2× check is met trivially; it is measured with a repository agent only on the live
  check above.
- **Cost:** a seat run is billed at 0 and carries list cost; the replay records each run's tokens when codex prints
  them, priced from the catalog by `score.mjs`, and Thorough is compared with `7c` per head.
- **Spend consent:** Thorough is 4 runs per head, **236 seat runs** against 59 for `7c`. The tool refuses without
  `--yes-spend` and above `--max-runs`; the owner names the PRs, the run count and the seat before any run, per run.

## Questions for the product owner

1. **One run at a time per review, or more?** Default 1 keeps the reconcile first and leaves the lane to other
   reviews, but a Thorough review then takes about four or five run lengths (20–50 minutes on today's runs). Raise the
   default to 2, or keep 1 and let an operator raise `SPIRE_REVIEW_HARNESS_AGENT_PARALLEL`?
2. **The replay's spend:** may the 236-run Thorough replay run on the Codex seat (cost 0, but it can rest the seat for
   hours), on which PRs first, and should it run before 3b is built (it only needs 3a), so 3b is built only if recall
   rises?
3. **When every agent run is refused** (a resting seat, a spent cap), should the review be **refused** with its
   attention row and reset time, as a single harness run is today (this plan's choice), or **failed** naming each
   agent, as spec §6 reads for the API?

## Product owner's answers (2026-12-07)

1. **Runs in flight per review: 1** (`SPIRE_REVIEW_HARNESS_AGENT_PARALLEL` default 1), as this plan proposes.
2. **Measure after 3a, before 3b.** Merge 3a, then replay a few PRs with `replay.mjs --agents` (the owner picks which and approves the seat spend before it starts); build 3b only if recall rises.
3. **Every agent run refused → the review is refused**, with its attention row and reset time, as a single harness run is today.
4. Step 2's API replay uses one repository secret, `REVIEW_EVAL_API_KEY` (no code change).
