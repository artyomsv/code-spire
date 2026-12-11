# Round-aware re-review, slice 3: declined findings — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A finding a person declines stays closed and is never raised again: by a reconcile `acknowledged`, by a
reply the bot withdraws, or by a person resolving the thread. Each decline is stored as a domain event, a BLOCKER is
never declined, the body lists the declines, and a Re-run on an unchanged head with nothing open makes no model call.

**Architecture:** The worker detects a decline (a reconcile `acknowledged` backed by a trusted person's reply, the
reply's machine-read `DECISION` line, a forge thread resolved by a person with push access) and carries it on the
wire (`FindingVerdict.decline`, `FollowUpGenerated.decision`). The orchestrator's sagas look up the finding's
severity and send `RecordFindingDeclined`; the aggregate appends `FindingDeclined` (never for a BLOCKER, once per
thread), and only when it did does the saga change the open set. Later verdicts on a declined thread are dropped.
The worker drops a new finding that matches a carried declined one and names it in the body.

**Tech Stack:** Java 25, Quarkus 3.38.3, Flyway, Kafka, GitHub GraphQL. CI only: no local builds or tests.

**Spec:** `docs/superpowers/specs/2026-12-10-round-aware-rereview-design.md` — section 5, section 6 ("A decline in a
reply…", the no-call Re-run), section 7 (the Declined and matched lines), section 8, Rollout, slice 3 line.

## Already done

- PR #533: `RECONCILE_PERSONA` reason rule; `PriorRun.decided` (`DecidedFinding`) built by `DeclinedFindings.of` from
  the ACKNOWLEDGED entries of `reconciliation_json`; listed in the API prompt and `/inputs/decided-findings.md`.
- Task 1 of this plan (the four #536 follow-ups) is committed as `869654d4`.

## Global Constraints

- No local builds, tests or linters. Push and read CI (`gh pr checks <n> --watch`, `gh run view <id> --log-failed`).
- Next migration: `V137`. Every new wire component gets a wither, and every existing wither carries it
  (`ContractSchemaSnapshotTest` does not recurse into nested types; see CLAUDE.md Gotchas).
- `contract-schema.txt` is edited by hand to match; CI checks it.
- Domain events and `review_finding` hold coordinates and ids only: no message, no reason text, no email.
  `review_finding.declined_by` is the stable id. The observed handle is kept only in `reconciliation_json` (`by`),
  for the body.
- A BLOCKER is never declined, on any path (spec §5).
- Who may decline: a person with push access who is not the bot (`ReplyTrust`'s rule); the PR author counts. With no
  known bot id, nobody may decline (`mayDecide` false).
- `THREAD_RESOLVED` is GitHub only in this slice; GitLab and Bitbucket return no resolutions; UNVERIFIED says so.
- An `ACKNOWLEDGED` verdict with no trusted human reply in its thread becomes `STILL_OPEN` (both paths).
- Files edited by scripts keep their line endings: write edit scripts to files, never inline `node -e`.
- No AI attribution in commits or the PR. Write `Part of artyomsv/code-spire#391`, never a closing keyword.
- Line limits: `ReviewWorker.java` ≤ 687, `HarnessReviewWorker.java` ≤ 299, `AgentReviewWorker.java` ≤ 300. New
  logic goes in new classes.
- The match thresholds (3 lines, 60 %) must be tuned on the collected data before merge (spec §5, §9). If that data
  is not on this host, the PR says so and asks the operator before merge.

## Review Focus

1. A thread the **bot** resolved is read back as resolved: it must not become a decline.
2. A thread resolved by a person **without push access** stays open and is judged as today.
3. A **BLOCKER** stays open whatever happens: a model `acknowledged`, a `DECISION: withdrawn`, a resolved thread.
4. A reply with **no or a malformed `DECISION` line** posts its text unchanged and records nothing; the `DECISION`
   line itself never reaches the forge.
5. A **redelivered** `ReviewGenerated` or `FollowUpGenerated` appends `FindingDeclined` once per thread.
6. A **review in flight** when a reply withdrew a finding does not reopen it ("Still open" after a withdrawal is the
   #525 flip the slice exists to end).
7. A new **BLOCKER** that matches a declined finding is posted, never dropped.

---

### Task 2: Wire types for a decline

**Files:**
- Create: `spire-contract/src/main/java/dev/codespire/contract/review/Decline.java`,
  `spire-contract/src/main/java/dev/codespire/contract/scm/ThreadResolvedBy.java`
- Modify: `FindingVerdict.java`, `DecidedFinding.java`, `ReviewResult.java`, `IntegrationEvent.java`
  (`FollowUpGenerated`), `ActionCommand.java` (`PostComments`), `port/ThreadSource.java`, `contract-schema.txt`,
  `docs/CONTRACT.md`
- Test: `spire-contract/src/test/java/dev/codespire/contract/review/DeclineWireTest.java`, `ReviewResultTest.java`

**Interfaces (Produces):**
- `record Decline(Source source, String actorId, String actorHandle)`, `enum Source { RECONCILE, REPLY, THREAD_RESOLVED }`.
- `FindingVerdict(threadRef, path, line, status, note, Decline decline)`; 5-arg constructor delegates with `null`;
  `withDecline(Decline)`.
- `DecidedFinding(String threadRef, String path, int line, Severity severity, String message, Status status, String
  note, Decline decline)`; the old 6-arg constructor delegates with `threadRef = null, decline = null`.
- `ReviewResult` 14th component `List<DroppedMatch> declinedMatched` (never null; `record DroppedMatch(String path,
  int line, Severity severity, String message)` in the same package); 13-arg constructor delegates with `List.of()`;
  `withDeclinedMatched(List<DroppedMatch>)`; all 11 existing withers carry it.
- `FollowUpGenerated(..., String triggeringCommentId, Decline decision)`: non-null only for a withdrawal from a
  trusted person (`source = REPLY`). Old constructor delegates with `null`.
- `PostComments(..., Boolean verdictLabels, List<DecidedFinding> declined)`: the PR's declined findings for the body;
  never null; old constructor delegates with `List.of()`; `withDeclined(List<DecidedFinding>)`.
- `record ThreadResolvedBy(String actorId, String handle)`;
  `ThreadSource.default Map<String, ThreadResolvedBy> resolvedThreads(RepoRef repo, long prId)` → `Map.of()`. Key =
  `ThreadRef.value()` (the root comment id).

- [ ] **Step 1:** `DeclineWireTest`: each new component round-trips through the project's `ObjectMapper`, and JSON
  without it reads as `null` / empty (`aVerdictWithoutDeclineReadsAsNone`, `aFollowUpWithoutDecisionReadsAsNone`,
  `aDecidedFindingWithoutThreadReadsAsNone`, `aPostWithoutDeclinedReadsAsEmpty`).
- [ ] **Step 2:** `ReviewResultTest.everyWitherKeepsDeclinedMatched` (all 11 withers) and `declinedMatchedRoundTrips`.
- [ ] **Step 3:** Add the types; grep every `new FindingVerdict(`, `new ReviewResult(`, `new FollowUpGenerated(`,
  `new DecidedFinding(`, `new PostComments(` in main code and keep each site's values.
- [ ] **Step 4:** `contract-schema.txt` by hand for every changed root; CONTRACT.md rows. Commit
  `Carry a decline on the verdict, the reply and the result`.

### Task 3: The aggregate records a decline

**Files:**
- Modify: `RecordCommand.java`, `DomainEvent.java`, `ReviewLifecycle.java`, `ReviewState.java` (and its 15 outside
  `new ReviewState(` sites), `EventTypes.java`, `DomainEventSink.java`, `FindingProjection.java`
- Create: `spire-orchestrator/src/main/resources/db/migration/V137__review_finding_declined.sql`
- Docs: `contract-schema.txt`, CONTRACT.md §4/§5/§6, DATA-MODEL.md
- Test: `ReviewLifecycleTest.java`, `FindingProjectionDeclinedIT.java` (new)

**Interfaces (Produces):**
- `RecordFindingDeclined(String reviewId, String threadRef, String path, int line, Severity severity, Decline.Source
  source, String actorId, int reviewRound)`; accepted in any state with a `reviewId` (as `RecordFollowUp`).
- `FindingDeclined(String threadRef, String path, int line, Severity severity, Decline.Source source, String actorId,
  int reviewRound)`.
- `ReviewState.declinedThreads` (`Set<String>`, last component, never null); every legacy constructor and wither
  carries it.
- `FindingProjection.recordDeclined(String reviewId, FindingDeclined event)` and
  `FindingProjection.severityOf(String reviewId, String threadRef)` → `Optional<Severity>` (newest row of the thread).
- V137: `ALTER TABLE review_finding ADD COLUMN declined_source TEXT, ADD COLUMN declined_by TEXT;`

- [ ] **Step 1:** `ReviewLifecycleTest`: `aDeclineIsRecordedOnce`, `aBlockerIsNeverDeclined`,
  `aDeclineWithoutThreadIsRefused`, `aDeclineAppendsTheCoordinatesOnly`.
- [ ] **Step 2:** Command, event, decide and evolve branches; `ReviewState` component and carriers.
- [ ] **Step 3:** `FindingProjectionDeclinedIT`: `aDeclineMarksTheFindingRow` (verdict `ACKNOWLEDGED`,
  `declined_source`, `declined_by = 'TEST-actor-1'`, `verdict_round`; another thread untouched) and
  `severityOfReadsTheNewestRow`.
- [ ] **Step 4:** V137, `recordDeclined`, `severityOf`, `EventTypes`, the `DomainEventSink.project` case, and
  `describe`: `"%s:%d %s declined (%s) by %s"` (path, line, severity slug, source lower case, actorId).
- [ ] **Step 5:** Snapshot, CONTRACT.md, DATA-MODEL.md. Commit `Record a declined finding on the review stream`.

### Task 4: GitHub reads who resolved a thread

**Files:** `spire-scm-github/.../GitHubThreadResolver.java`, `GitHubCommentSink.java`;
test `spire-scm-github/src/test/java/dev/codespire/scm/github/GitHubResolvedThreadsTest.java`

**Interfaces (Produces):** GitHub `resolvedThreads` → root comment `databaseId` (string) →
`ThreadResolvedBy(String.valueOf(resolvedBy.databaseId), resolvedBy.login)`, resolved threads with a resolver only.

- [ ] **Step 1:** Test against the module's existing GraphQL fake: `aResolvedThreadNamesWhoResolvedIt`,
  `anOpenThreadIsLeftOut`, `aResolvedThreadWithoutResolverIsLeftOut`, `pagesAreFollowed`.
- [ ] **Step 2:** Add `resolvedBy{login databaseId}` to the reviewThreads query, reuse its paging, implement and
  override in `GitHubCommentSink`. Commit `Read who resolved a review thread on GitHub`.

### Task 5: The worker decides a decline

**Files:**
- Create: `spire-review-worker/src/main/java/dev/codespire/worker/pipeline/Declines.java`
- Modify: `ReplyTrust.java` (`mayDecide`), `ReconcileSteps.java` (`transcripts` takes a `ReplyTrust` built by the
  caller), `ReconcileCall.java`, the harness prepare (`PreparedPrior` keeps each thread's last trusted human replier)
  and finish (`HarnessScope` or a new helper; `HarnessReviewWorker` stays ≤ 299)
- Test: `DeclinesTest.java`, `ReconcileStepsTest.java`, `HarnessReviewWorkerFinishTest.java`, `ReviewWorkerTest.java`

**Interfaces (Produces):**
- `ReplyTrust.mayDecide(String actorId)`: true only for a non-blank, non-bot id with push access; false when the bot
  id is unknown. Shares the permission cache and `MAX_AUTHORS` with `filtered`.
- `Declines.resolved(List<PriorFinding> prior, Map<String, ThreadResolvedBy> resolved, ReplyTrust trust)` →
  `List<FindingVerdict>`: `ACKNOWLEDGED`, note `"Thread resolved by a person with push access."`,
  `Decline(THREAD_RESOLVED, actorId, handle)`, for each prior finding whose thread a trusted person resolved and whose
  severity is not BLOCKER.
- `Declines.backed(List<FindingVerdict> verdicts, List<PriorFinding> prior, Map<String, ThreadMessage> lastTrustedReply)`
  → verdicts where each `ACKNOWLEDGED`: on a BLOCKER becomes `STILL_OPEN` (note kept); with no trusted human reply in
  its thread becomes `STILL_OPEN`; otherwise gets `Decline(RECONCILE, reply.authorId(), reply.author())`. A verdict that
  already has a decline is kept.

- [ ] **Step 1:** `DeclinesTest`: `aThreadAPersonResolvedIsDeclined`, `aThreadTheBotResolvedIsNot`,
  `aResolverWithoutPushAccessIsNot`, `aBlockerIsNeverResolvedAway`, `anAcknowledgedBlockerStaysOpen`,
  `anAcknowledgedWithoutAPersonStaysOpen`, `anAcknowledgedMajorNamesWhoDeclinedIt`.
- [ ] **Step 2:** `ReplyTrustTest.mayDecideIsFalseWithoutABotId` and `mayDecideIsFalseForTheBot`.
- [ ] **Step 3:** API path (`ReconcileCall`): build one `ReplyTrust`, read `resolvedThreads` once (a failure logs and
  declines nothing), take the resolved ones out before `judge` (all resolved → no model call), then `backed` on the
  model's verdicts and merge. `ReconcileStepsTest.aResolvedThreadIsNotSentToTheModel`.
- [ ] **Step 4:** Harness: prepare stores the last trusted human reply per thread (author id and handle) in
  `PreparedPrior`; finish reads `resolvedThreads`, applies `resolved` over the harness verdicts (a resolved thread's
  decline replaces the model's verdict) and `backed`. `HarnessReviewWorkerFinishTest.aThreadAPersonResolvedOverridesTheHarnessVerdict`
  and `anAcknowledgedWithoutAPersonStaysOpenOnAHarness`.
- [ ] **Step 5:** Test only (already true by `ALREADY_RESOLVED`): `ReviewWorkerTest.aResolvedThreadGetsNoReply`.
- [ ] **Step 6:** Commit `Decide a decline in the worker`.

### Task 6: A reply can withdraw a finding

**Files:** `PromptCatalog.java` (`FOLLOWUP_CONTRACT`), `spire-llm/.../FollowUpAnswer.java`, create
`spire-review-worker/.../ReplyDecisions.java`, `FollowUpWorker.java`, `HarnessReplyWorker.java` (prepare stores the
reply author with the `mentionKey` data; post reads it), `FollowUpResult` (carries the decision)
- Test: `FollowUpAnswerTest.java`, `ReplyDecisionsTest.java`, `FollowUpWorkerTest.java`, `HarnessReplyWorkerPostTest.java`

**Interfaces (Produces):**
- `FollowUpAnswer(String text, Decision decision)`, `enum Decision { NONE, STANDS, WITHDRAWN }`; `of(raw)` takes the
  last non-blank line when it matches `(?i)^\s*DECISION:\s*(withdrawn|stands)\s*$`, sets the decision and removes that
  line; anything else is `NONE` with the text unchanged (trimmed).
- `ReplyDecisions.of(FollowUpAnswer answer, Author author, ReplyTrust trust)` → `Decline` or null: non-null only for
  `WITHDRAWN` and `trust.mayDecide(author.providerUserId())`: `Decline(REPLY, author.providerUserId(), author.username())`.
- Text appended to `FOLLOWUP_CONTRACT`:
  "When the person's message says the finding is wrong, intentional or out of scope, end your reply with one more
  line: exactly `DECISION: withdrawn` if you agree and withdraw the finding, or `DECISION: stands` if it stands.
  Never withdraw a Blocker. Write no DECISION line when the message does not ask about the finding."

- [ ] **Step 1:** `FollowUpAnswerTest`: `aWithdrawnLineIsReadAndRemoved`, `aStandsLineIsReadAndRemoved`,
  `aDecisionLineNotLastIsText`, `aMalformedLineIsText`, `noLineIsNone`.
- [ ] **Step 2:** `ReplyDecisionsTest`: `aTrustedWithdrawalIsADecline`, `anUntrustedWithdrawalIsNone`,
  `aBotAuthorIsNone`, `standsIsNone`, `noAuthorIsNone`.
- [ ] **Step 3:** API path: post `answer.text()`, emit `FollowUpGenerated` with the decision
  (`FollowUpWorkerTest.aWithdrawalIsEmittedAndNotPosted`). Harness path: the same from the stored author
  (`HarnessReplyWorkerPostTest.aWithdrawalIsEmittedAndNotPosted`).
- [ ] **Step 4:** Commit `Let a reply withdraw a finding`.

### Task 7: Never raise a declined finding again; the body says what it rests on

**Files:** create `DeclinedMatch.java`, `DeclinedSection.java` (worker pipeline); modify the three
`NewFindingScope.bound` sites (`ReviewWorker:206`, `MergeWorker:62`, `HarnessScope:126`), `ReviewWorker.renderSummary`
(one call, net 0 lines), `PartialReviewNote.java`, `DeclinedFindings.java` (`MAX_FINDINGS` 50, fill `threadRef`)
- Test: `DeclinedMatchTest.java`, `DeclinedSectionTest.java`, `ReviewWorkerDecidedTest.java`

**Interfaces (Produces):**
- `DeclinedMatch.drop(ReviewResult result, List<DecidedFinding> decided, List<FilePatch> patches)` → result without
  the matching new findings, `declinedMatched` = the dropped ones. Only decided entries with a decline count. Same
  file (a `FilePatch.oldPath` → new path rename is followed) and either
  - place: the finding's range is within `PLACE_LINES = 3` of the declined line **and** the word sets share at least
    `PLACE_SHARE = 0.3` (the stored line can be stale after pushes, so place alone never drops), or
  - text: share at least `TEXT_SHARE = 0.6`.
  Share = `|A∩B| / max(|A|,|B|)` after lower case, removing backtick code spans, punctuation to spaces. A BLOCKER is
  never dropped.
- `DeclinedSection.lines(List<DecidedFinding> declined)` → body text or "". `**Declined (N):** ` then entries joined
  by `; `, ending `.`; entry `` `path:line` (Major), withdrawn after a reply by @handle `` (REPLY),
  `thread resolved by @handle` (THREAD_RESOLVED), `declined in the thread by @handle` (RECONCILE); no handle →
  `by a person`; no decline → `declined`. First 10, then `, and N more`.
- `PartialReviewNote`: `1 finding matched a declined finding and was not posted:` /
  `N findings matched a declined finding and were not posted:` then the list as the existing not-posted note
  (`DroppedFindingsNote`: place, severity, 200 characters, 10 then "and N more").

- [ ] **Step 1:** `DeclinedMatchTest`: `aFindingNearADeclinedLineWithSharedWordsIsDropped`,
  `aFindingNearADeclinedLineAboutSomethingElseIsKept`, `fourLinesAwayIsKept`, `aSimilarMessageIsDropped`,
  `aDifferentFileIsKept`, `aRenamedFileIsFollowed`, `aBlockerIsNeverDropped`, `anEntryWithoutDeclineMatchesNothing`.
- [ ] **Step 2:** `DeclinedSectionTest`: one per source wording, `elevenEntriesListTenAndOneMore`,
  `nothingDeclinedWritesNothing`.
- [ ] **Step 3:** Call `DeclinedMatch.drop` right after each `NewFindingScope.bound`; render `DeclinedSection` from
  `PostComments.declined` after the reconciliation section. `ReviewWorkerDecidedTest.aMatchingFindingIsDroppedAndNamed`.
- [ ] **Step 4:** Check line limits. Commit `Drop a new finding that matches a declined one`.

### Task 8: The orchestrator records every decline and closes it

**Files:** create `spire-orchestrator/.../pipeline/DeclineRecorder.java`; modify `ResultSaga.java`
(`onReviewGenerated`, the `FollowUpGenerated` case), `ReviewProjection.java` (`ReconciliationEntry` gains `src`, `by`;
`recordDeclined`; `declinedThreads`; `openCounts` and the review card skip declined threads)
- Test: `DeclineRecorderTest.java`, `ResultSagaDeclineTest.java`, `ReviewProjectionDeclinedIT.java`

**Interfaces (Produces):**
- `DeclineRecorder.record(String reviewId, String threadRef, Decline decline, int round)`: severity from
  `FindingProjection.severityOf`, path and line from the same row; unknown thread → nothing. Sends
  `RecordFindingDeclined`; **only if the aggregate returned `FindingDeclined`** it calls
  `ReviewProjection.recordDeclined(reviewId, FindingDeclined event, String handle)`.
- `ReviewProjection.recordDeclined(...)`: one transaction: adds or replaces the thread's `reconciliation_json` entry
  as ACKNOWLEDGED with `src` and `by` (note `"Withdrawn after a reply."` for REPLY; the verdict's note otherwise) and
  removes the thread from `open_findings_json` and `posted_findings_json`.
- `ReviewProjection.declinedThreads(String reviewId)` → threads with an ACKNOWLEDGED entry that has `src`.
- `openCounts` and the review card skip `findings_json` entries whose thread is declined.
- `onReviewGenerated`: first drop every verdict on an already declined thread (before `recordReconciliation`,
  `recordOpenFindings` and `PostComments`); after `recordReconciliation`, record each verdict with a decline through
  `DeclineRecorder`; fill `PostComments.declined` from `priorRunFor(reviewId).decided()`.
- `FollowUpGenerated` case: a non-null `decision` → `DeclineRecorder.record` with source REPLY; no verdict is posted.
- `chargeGeneratedCalls`: a result with null usage and no findings (Task 9's no-call) is not "a defect upstream".

- [ ] **Step 1:** `DeclineRecorderTest`: `aDeclineIsRecordedAndClosed`, `aBlockerWithdrawalChangesNothing`,
  `anUnknownThreadChangesNothing`, `aRedeliveredDeclineClosesOnce`.
- [ ] **Step 2:** `ReviewProjectionDeclinedIT`: `aWithdrawnNewFindingStopsBlocking` (a finding of the latest review),
  `aWithdrawnCarriedFindingStopsBlocking`, `theWithdrawnFindingIsCarriedAsDecided` (`priorRunFor` → `decided` with
  `threadRef` and decline).
- [ ] **Step 3:** `ResultSagaDeclineTest`: `aReconcileDeclineIsRecorded`, `aReplyWithdrawalPostsNoVerdict`,
  `aReviewInFlightDoesNotReopenAWithdrawnFinding` (a STILL_OPEN verdict on a declined thread is dropped, not posted),
  `thePostCarriesTheDeclinedList`. Override every fake method the new path reaches (CLAUDE.md Gotchas).
- [ ] **Step 4:** Implement. Commit `Record and close a declined finding in the orchestrator`.

### Task 9: Re-run on an unchanged head with nothing open makes no model call

**Files:** create `spire-review-worker/.../NoChangeReview.java`; modify `ReviewWorker.generateReview` (before
`LeadPlan.of` and `reconcileFirst`, net 0 lines)
- Test: `NoChangeReviewTest.java`, `ReviewWorkerTest.java`, `ResultSagaDeclineTest.java`

**Interfaces (Produces):** `NoChangeReview.of(GenerateReview command)` → `Optional<ReviewResult>`: present only when
`priorRun != null && priorRun.complete() && Commits.matches(command.commit(), priorRun.headCommit()) &&
priorRun.findings().isEmpty()`; no findings, usage null, summary
`"Nothing changed since the last review and no finding is open, so the model was not called."` API path only
(a harness Re-run still runs; UNVERIFIED and HISTORY say so, and that until slice 4 a same-head Re-run cannot force
a re-read after a model, rule or prompt change).

- [ ] **Step 1:** `NoChangeReviewTest`: `anUnchangedHeadWithNothingOpenMakesNoCall`, `anOpenFindingCalls`,
  `aNewHeadCalls`, `anIncompletePriorRunCalls`, `noPriorRunCalls`, `aShortShaOfTheSameHeadMakesNoCall`.
- [ ] **Step 2:** `ReviewWorkerTest.aNoChangeReRunEmitsWithoutAModelCall` (also with separate agents configured) and
  `ResultSagaDeclineTest.aNoCallResultIsPostedWithoutAWarning`.
- [ ] **Step 3:** Implement. Commit `Post the verdict without a model call when nothing changed`.

### Task 10: Docs, measurement, live test

**Files:** HISTORY.md, UNVERIFIED.md, SECURITY.md, DECISIONS.md (ADR-019, ADR-047), RUN-TOPOLOGY.md §6B, the spec
("Corrections from building slice 3": place needs a 30 % word share; the body names matched findings; the decline
recorded only after the aggregate accepts it; `PostComments.declined`; THREAD_RESOLVED GitHub only; API-only no-call),
CLAUDE.md status (one round-aware bullet).

- [ ] **Step 1:** Measurement (spec §9): find the collected round JSON on this host; if found, replay how many later
  threads match an earlier closed thread at the thresholds and hand-check 20 matches, and put the numbers in the PR.
  If not found, the PR says so and asks the operator before merge.
- [ ] **Step 2:** Docs. Upgrading: V137 is additive; roll the review worker before the orchestrator; an older
  orchestrator drops a reply's decision silently.
- [ ] **Step 3:** Open the PR, watch CI, fix, `request-review`.
- [ ] **Step 4:** Live test on the dev stack with spire-test: a resolved thread, a reply withdrawal, a Re-run with
  nothing open; record results in UNVERIFIED before asking to merge.
