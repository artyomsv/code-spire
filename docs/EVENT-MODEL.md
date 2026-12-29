# Event Model

> The concrete slices for Code Spire v1, in [Event Modeling](https://eventmodeling.org/) form.
> Companion to [ARCHITECTURE.md](ARCHITECTURE.md). Method references:
> [eventmodeling.org](https://eventmodeling.org/), [Fraktalio modeler](https://modeler.fraktalio.com/),
> [Event Modeling by Example](https://jeasthamdev.medium.com/event-modeling-by-example-c6a4ccb4ddf6).
>
> **Visual board:** open [diagrams/event-model.html](diagrams/event-model.html) in a browser — the
> swimlane timeline (actors + wireframes up top, the time axis, and command/event/view nodes with
> automation gears) rendering the slices below.

## Swimlanes

```
 UI / WebSocket      │ dashboard timeline, PR comments (rendered by SCM)
 ────────────────────┼──────────────────────────────────────────────────────────
 Read Models (green) │ ReviewStatusView · ReviewThreadView · RulesView · MetricsView(later)
 ────────────────────┼──────────────────────────────────────────────────────────
 Events (orange)     │ ───────────────── the append-only log ─────────────────────►
 ────────────────────┼──────────────────────────────────────────────────────────
 Commands (blue)     │ RequestReview · CancelReview · FetchDiff · GatherContext · GenerateReview · PostComments · AnswerFollowUp
 ────────────────────┼──────────────────────────────────────────────────────────
 External (grey)     │ Bitbucket webhooks · Jira · Confluence · LLM provider
```

## The four Event Modeling patterns, as used here

1. **Translation** (external → event): a webhook or external API result becomes a domain event.
2. **State Change** (command → event): a Decider validates a command and appends events.
3. **State View** (event → read model): a View folds events into a queryable projection.
4. **Automation** (event/read-model → command): a Saga reacts and issues the next command.

## Vocabulary

> **The authoritative catalog is CONTRACT §4/§5** — this list is a narrative summary and defers to it.

**Commands** (intent): `RequestReview{force}`, `CancelReview`, `FetchDiff`, `GatherContext`,
`GenerateReview`, `PostComments`, `AnswerFollowUp` (+ the Record commands, CONTRACT §5).

**Integration events**: `PullRequestEventReceived`, `PullRequestClosed`, `ManualCommandReceived`,
`AuthorReplied`, `DiffFetched`, `ContextRequested`, `ContextContributed`, `ContextAssembled`,
`ReviewGenerated`, `ReviewFailed`, `CommentsPosted`, `FollowUpGenerated`, `FollowUpPosted`.

**Domain events** (aggregate-sourced): `ReviewRequested`, `ReviewSuperseded`, `ReviewOutcomeRecorded`,
`ReviewCompleted`, `ReviewFailedTerminally`, `ReviewPostingResumed`, `ReviewCancelled`, `ThreadOpened`, `FollowUpRecorded`.

**Aggregate (Decider):** `ReviewLifecycle` (stream id = `review::{workspace}/{repoSlug}#{prId}`, per CONTRACT §2).

## Slices

### S1 — Translation: webhook → event
- **Trigger:** Bitbucket `pullrequest:created` / `:updated` (external).
- **Adapter:** `ScmIngress` verifies the signature, **drops bot-authored events** (ADR-013), and
  **emits the integration event directly** — no command, no decider (translation pattern, ADR-010):
  `PullRequestEventReceived {repo, prId, action, author, diffRefs, title, description}`.
- **Note:** the HTTP handler returns `202` here and does nothing else.

### S2 — Automation: start a review
- **Saga:** on `PullRequestEventReceived` → `RequestReview {repo, prId, commit}`.
- **Decider `ReviewLifecycle`:** if this commit not already reviewed → `ReviewRequested`.
  (Idempotency: re-delivered webhook for the same commit is a no-op.)

### S3 — Automation + State Change: fetch the diff
- **Saga:** on `ReviewRequested` → `FetchDiff`.
- **Plugin (`DiffSource`):** calls SCM API, parses into canonical `FilePatch[]` (`spire-diff`).
- **Event:** `DiffFetched {prId, commit, changedFiles, languages, truncated}` — **metadata only, no
  diff content** (ADR-011; content is re-fetched by commit at generate time).

### S4 — Fan-out: gather context (the pluggable heart)
- **Saga:** on `DiffFetched` → `GatherContext`; the **context-worker** computes `expectedSources` and
  emits `ContextRequested {prId, hints, expectedSources}` (CONTRACT §8 — the decider knows nothing
  about context providers).
- **Plugins (`ContextProvider`, each independent, parallel):**
  - Jira: parse ticket key from branch/description → fetch issue → `ContextContributed{source=JIRA}`.
  - Confluence: resolve links in description → fetch pages → `ContextContributed{source=CONFLUENCE}`.
  - GitHub Issues: parse issue/PR reference from title/branch/description → fetch via the GitHub API
    → `ContextContributed{source=GITHUB_ISSUES}`.
  - GitLab Issues: parse issue/MR/epic reference → fetch via the GitLab API →
    `ContextContributed{source=GITLAB_ISSUES}`.
  - Rules: load `.codespire` repo rules → `ContextContributed{source=RULES}`.
  - Code (P3, ADR-026): resolve the symbols a diff touches → `ContextContributed{source=CODE}`.
    No vector store and no background index — the repository's own import graph is the lookup.
- **Aggregator (View + completeness policy):** collects `ContextContributed` for `prId` until the
  registered-provider set responds **or** a timeout elapses → emits `ContextAssembled {prId, context}`.
  (This is the "information completeness" rule of Event Modeling, made async.)

### S5 — Automation + State Change: generate the review
- **Saga:** on `ContextAssembled` → `GenerateReview`.
- **Plugin (`LlmProvider`, config-selected, no default):** renders Qute prompt (`PromptCatalog` templates)
  from diff + context, calls the model → `ReviewGenerated {prId, findings, summary}`.
- **Fallback:** a saga on `ReviewFailed{retryable}` → `GenerateReview{provider=next}` walks the
  configured fallback chain.

### S6 — Automation + State Change: post the comments
- **Saga:** on `ReviewGenerated` → `PostComments`. On the API path a review with a MINOR or higher finding goes
  through one verify call first: `ReviewGenerated` → `VerifyFindings` → `FindingsVerified` → `PostComments`
  (review quality 7c); a verify that may not be paid for posts the review unverified, with a note.
- **Separate agents (API, review agents increment 2b):** when the plan runs an agent alone, the lead `GenerateReview`
  reconciles and emits `AgentsPlanned` instead of a review call. The saga opens a fan-out row and sends one
  `GenerateAgentReview` per entry on `cs.agent-reviews`; each `AgentReviewGenerated` is charged and marks its entry.
  When every entry answered or failed (the sweep fails one past its deadline), `MergeFindings` → `FindingsMerged`
  enters the verify step above as one `ReviewGenerated`. Nothing finished, or one failed under "Fail the review",
  ends the review `ReviewFailed` (phase `agents`).
- **Plugin (`CommentSink`):** posts inline findings + a summary comment as the **one bot account**.
- **Delivery:** GitHub receives up to 50 inline anchor groups per submission, in stable order
  by highest severity. Unanchored findings and overflow lists respect the 65,000 UTF-8 byte
  body limit. Only the first review carries the summary and verdict. The worker reconciles
  uncertain writes by run and part before replay. It keeps accepted identities when a content
  refusal shrinks outstanding work. At one inline it tries body delivery where possible.
  If the initial connection fails before sending a review or standalone comment, the worker
  can retry that write. A response timeout or failed read-back still requires confirmation.
- **Wait:** `PostProgress` schedules the next part at least 60 seconds after settlement without
  consuming a failure attempt. On refusal, `ReviewFailed` carries the reason and provider delay.
  The latest applicable deadline wins. Both the ceiling and spacing are conservative choices.
- **Recovery:** exhaustion or an indivisible refusal leaves a failed posting round. An admin's
  **Retry posting** sends `ResumePosting` under the round lock. `ReviewPostingResumed` returns
  that round to reviewing without `ReviewRequested`. The scheduler checks the claim, open PR,
  head, round and hold. The worker checks the live PR again before delivery. The original
  generation, verification and harness steps stay finished.
  Cancellation and terminal failure events are checked against the review stream and round
  before they can change the status or cause cleanup of a replacement run.
- **Completion:** only one logical `CommentsPosted` with the primary reference, URL and actual
  verdict plus all inline thread references can complete the round. A partial delivery leaves
  the work item waiting. The saved result supports replay after a lost acknowledgement.
  A late `ReviewSuperseded` stays on the timeline but cannot change the status of a later
  `ReviewRequested`, even when both runs share a commit.

### S7 — State View: live status
- **View `ReviewStatusView`:** folds S2–S6 events into per-PR progress; pushed over WebSockets to
  the dashboard so the review timeline animates in real time.

### S8 — Conversational loop (Translation + Automation)
- **Trigger:** Bitbucket `pullrequest:comment_created` where the parent is a bot comment / @mention
  (bot-authored comments dropped at ingress; a `/command` body becomes `ManualCommandReceived` instead).
- **Adapter:** → `AuthorReplied {prId, threadRef, authorText}`.
- **View `ReviewThreadView`:** maintains the thread's conversation history.
- **Saga:** on `AuthorReplied` → `AnswerFollowUp` → `LlmProvider` (worker fetches thread history from
  the SCM) → `FollowUpPosted` → `CommentSink` replies **in the thread** (first-class port).

### S9 — Cancellation (Translation + Automation)
- **Trigger:** Bitbucket `pullrequest:fulfilled` / `pullrequest:rejected` (PR merged/declined), or an
  operator cancel from the dashboard.
- **Adapter:** → `PullRequestClosed {repo, prId, reason}`.
- **Saga:** on `PullRequestClosed` → `CancelReview` → Decider emits `ReviewCancelled` → CANCELLED.
  In-flight workers see the stale/cancelled run at their next stage boundary and abandon (ADR-013) —
  no LLM spend completes, no comment lands on a closed PR.
- `PullRequestClosed` also stamps the read-model's `pr_state` (MERGED/CLOSED, by `reason`) — this
  is independent of the cancel-only-when-in-flight rule above, which is unchanged (a review already
  COMPLETED just gets its `pr_state` updated, no `ReviewCancelled`). Symmetrically, a
  `PullRequestEventReceived` (S1) stamps `pr_state=OPEN` on the registered review.
- Manual re-review: `ManualCommandReceived{review}` → (saga) → `RequestReview{force=true}` (FR-12).

### S10 — (later) Memory & analytics
- **View `MemoryView`:** projects `ReviewCompleted` + `AuthorReplied` (accepted/rejected findings)
  into learned per-repo preferences.
- **Plugin `MemoryContextProvider`:** on `ContextRequested`, contributes learned preferences as
  another `ContextContributed` — closing the loop with zero change to S4.
- **View `MetricsView`:** per-author / per-repo stats from the same log (author is on every event
  since S1 — the "collect per-user later" hook is free).

### S11 — Reconciliation review
- **Trigger:** `ReviewRequested` for a PR that already has a posted prior run
  (`review_status.last_posted_commit` set) — the same S3–S5 fetch/context path runs first.
- **Saga:** on `ContextAssembled` → `GenerateReview {..., priorRun}` — the orchestrator packs
  `PriorRun {headCommit, summaryCommentId, findings}` from `review_status.posted_findings_json`
  (snapshotted at the prior `CommentsPosted` behind a commit-match guard, ADR-019).
- **Worker:** two claim-guarded LLM calls. A **reconcile call** (`LLM:reconcile` claim; prior findings
  + best-effort thread transcripts + the incremental diff via `DiffSource.fetchCompareDiff`, full-diff
  fallback on a force-push/compare failure) produces one `FindingVerdict{RESOLVED|STILL_OPEN|
  ACKNOWLEDGED|SUPERSEDED|UNCHANGED}` per prior finding — `UNCHANGED` means the follow-up commit does
  not touch or affect that finding at all; a deterministic backstop also downgrades any `STILL_OPEN`
  verdict to `UNCHANGED` when its finding's own anchor line doesn't fall inside a changed hunk of the
  incremental diff — hunk-level, not file-level, so fixing one part of a file no longer keeps every
  other prior finding in that file "open" (no downgrade when the incremental diff is unavailable).
  Then the standard **review call** (`LLM` claim) runs with an "already reported" exclusion section
  built from the same prior findings, followed by a deterministic filter that drops any new finding
  whose anchor collides with a `STILL_OPEN` or `UNCHANGED` verdict.
- **Event:** `ReviewGenerated {..., verdicts, reconcileUsage}`.
- **Saga:** on `ReviewGenerated` → `PostComments {..., verdicts, priorSummaryRef}`.
- **Plugin (`CommentSink`):** acts per verdict — closing verdicts resolve-first (`resolveThread`;
  GitHub GraphQL, GitLab discussion PUT, Bitbucket Cloud comment-resolve POST — an unknown provider, or
  a thread the adapter cannot find, degrades to `UNSUPPORTED` → reply-only rather than reporting a
  resolve it did not perform); a thread a human
  already resolved (`ALREADY_RESOLVED`) skips the reply; `STILL_OPEN` always replies without resolving;
  `UNCHANGED` findings get no thread interaction at all — no claim, no reply, no resolve; genuinely new
  findings post fresh inline comments; the summary is rewritten in place (`updateComment`, fresh-post
  fallback). Every reply/resolve holds its own `comment_idempotency` claim (`reply:<threadRef>`,
  `resolve:<threadRef>`) so redelivery repeats zero external calls.
- **Event:** `CommentsPosted {..., threadOutcomes}` → Decider → `ReviewCompleted`.
- **View:** `ReviewThreadView` marks resolved threads; `review_status` re-snapshots
  `posted_findings_json` (commit-guarded) for the *next* follow-up and carries a transient
  `answering` flag (set when a follow-up reply is dispatched, cleared on post or terminal failure)
  that the summary/detail API surface as a "responding" indicator while the bot works; the detail
  API/UI render a reconciliation card (closed/still-open counts, verdict rows, resolved-thread check
  icons; `UNCHANGED` renders as a muted dashed-circle badge, counted as open, with no thread
  affordance since none exists).
- **Note:** a first review (no prior posted run) takes the untouched S3–S6 path — `priorRun` is null
  and the exclusion/verdict machinery never engages.

## Given / When / Then (a couple of examples)

```
GIVEN  PullRequestEventReceived{prId=42, commit=abc}
WHEN   RequestReview{prId=42, commit=abc}
THEN   ReviewRequested{prId=42, commit=abc}

GIVEN  ReviewRequested{prId=42, commit=abc}     // same commit already reviewed
WHEN   RequestReview{prId=42, commit=abc}
THEN   (no event — idempotent)

GIVEN  DiffFetched{prId=42} ; ContextContributed{JIRA} ; ContextContributed{RULES}
WHEN   all registered providers responded (or timeout)
THEN   ContextAssembled{prId=42, context={jira, rules}}
```

## Why this shape serves the goals

- **No sync processing:** every slice is `event → saga → command → event`. Nothing blocks.
- **Plugin-first:** S4/S5/S6 attach behavior by subscribing to events; new providers/capabilities
  are new subscribers (S9 adds memory + the code knowledge base without editing S1–S8).
- **Replayable & auditable:** the whole review history is the event log — rebuild any view,
  answer "why did the bot say X", and derive analytics after the fact.
- **One bot, all PRs, author-agnostic:** S1 carries `author` as data; nothing gates on it.
