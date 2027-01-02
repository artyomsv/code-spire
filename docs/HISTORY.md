# Code Spire — delivery history

The per-milestone delivery log, moved out of `CLAUDE.md` on 2026-09-04 when that file passed the
150k-character limit that Claude Code loads into every session. Oldest first, newest at the bottom.

**How to maintain it:** a new milestone gets a new entry **here**, and the `## Status` snapshot in
`CLAUDE.md` is *rewritten* to describe the new current state — never appended to. Each entry records
what shipped, what the review rounds found, and the traps worth not rediscovering. The design itself
lives in `docs/`, the locked decisions in `docs/DECISIONS.md`, and claims no test establishes in
`docs/UNVERIFIED.md`.

- **Phase 0 delivered:** `spire-contract` (pure domain lib: events, commands, hand-rolled
  Decider/View/Saga, SPI ports, `ReviewLifecycle` decider + GWT tests) and `spire-orchestrator`
  (single-process pipeline over SmallRye in-memory channels, Postgres event store with optimistic
  concurrency, live WebSocket timeline dashboard).
- **Phase 1 feature delivered (single-process):** `spire-diff` (unified-diff parser with dual line
  numbers, token clip, prompt renderer, anchor resolver; PR-Agent studied as prior art, no upstream code used),
  `spire-scm-bitbucket` (real Bitbucket Cloud `ScmIngress` with HMAC verify + bot-drop + /command
  parse, `DiffSource`, `CommentSink` per SCM-MAPPING), `spire-llm` (LangChain4j OpenAI-compatible
  `LlmProvider`, injection-fenced review prompt, lenient findings parser), orchestrator wiring
  (`/webhooks/bitbucket` returning 202, real `ReviewWorker` with comment_idempotency
  insert-before-post + stale-run pre-check, dev/test stub toggles `spire.scm.stub` /
  `spire.llm.provider` — real SCMs/LLMs are the UI registry, not config). Exit criterion green:
  `BitbucketWebhookE2ETest` — signed webhook → real adapters (WireMock Bitbucket) → inline+summary
  posted exactly once, duplicate delivery posts nothing.
- **Phase 1 code-reviewed:** 4-agent review (security-officer, code-reviewer, rules-compliance, qa);
  all 15 findings fixed — recovery-aware comment idempotency (reclaimable NULL claims + id reuse),
  per-finding post isolation + retryable classification, PR-head re-check before LLM/post,
  prompt-fence sentinel neutralization, host-pinned redirects, HTML-escaped model output, unordered
  dispatcher. Semgrep clean. **86 tests green** across 17 suites (incl. webhook E2E + idempotency
  integration). Two LOW items tracked in `techdebt/`.
- **P1 service split delivered:** three deployables over the Kafka protocol — `spire-gateway`
  (webhook -> cs.integration, :34081), `spire-orchestrator` (deciders/sagas/event store/dashboard,
  cs.commands + cs.events, :34080), `spire-review-worker` (cs.commands -> adapters -> cs.results,
  own `worker` schema for comment_idempotency, :34082). Wire format = polymorphic JSON
  (type discriminator on the sealed hierarchies); everything keyed by reviewId. The ADR-013
  stale-run guard lives in the orchestrator's ResultSaga (it owns the aggregate); the worker keeps
  the PR-head re-check. Split tests per service run against Testcontainers Kafka + Postgres
  (gateway webhook->topic, orchestrator choreography incl. stale-drop, worker command->result incl.
  idempotent redelivery). Redpanda in docker-compose at :34092.
- **Split code-reviewed (4 agents) and hardened:** poison records never kill consumers
  (never-throw deserializers) and processing failures go to **cs.dlq** (never silently dropped,
  ADR-013); repo/prId derive from the reviewId itself (`ReviewIds.parse` — no in-memory registry,
  nothing lost on restart); ordered per-partition dispatch (no same-review races); the paid LLM
  call has its own idempotency claim (no duplicate spend on redelivery); gateway awaits broker acks
  before the 202 (Bitbucket retries on failure) and holds only the webhook secret + bot account id
  (never the App Password); work queues use `latest` offsets (no side-effect replay for new groups);
  per-service HTTP port vars. Semgrep clean.
- **Encryption at rest delivered:** event-store payloads and provider secrets are Tink
  AES-256-GCM encrypted with AAD binding (stream id / provider id / workspace); the base64
  Tink keyset (`SPIRE_ENCRYPTION_KEYSET`) is the single fail-fast bootstrap secret. Legacy
  plaintext rows (`key_id='none'`) still read back.
- **Provider registry + multi-SCM delivered:** encrypted provider registry with Settings ->
  Providers CRUD (`ProviderResource`; secrets never returned — `hasSecret` only), bot identity
  auto-resolved from the token on save (`IdentitySource` / `ProviderIdentityResolver`),
  `spire-scm-github` adapter (client, diff source, comment sink), review modes
  `SPIRE_REVIEW_MODE=active|observe`, bounded auto-retry per review
  (`SPIRE_REVIEW_MAX_ATTEMPTS`, ADR-016), per-provider PR-author allowlist in the DB.
- **`spire-ui` delivered:** React/Vite dashboard (reviews list/detail with live WebSocket
  updates, Register PR dialog, provider settings) against the orchestrator's REST + WS APIs;
  vitest + `tsc --noEmit` in CI-shape, dev server on `:34000` (`UI_PORT`).
- **Full-project review hardened (2026-07):** 4-agent audit, all findings fixed — SSRF guard
  on provider base URLs (https + public host enforced; `spire.security.allow-insecure-provider-urls`
  relaxes only in `%dev`/`%test`), provider-neutral `ScmApiException` so GitHub 404/5xx/429
  classify like Bitbucket, outbound Kafka publishes await broker acks (failures DLQ or 5xx —
  never silent), `events-in` DLQ'd instead of ignored, LLM idempotency marks-before-emit with
  persisted-result re-emit on redelivery (no duplicate spend, no stall), per-call LLM
  `maxTokens` cap, `review_event.seq` race closed (V6 unique constraint + atomic insert),
  redirect hardening in SCM clients (GET-only, private-IP guard, port-normalized auth pinning),
  structured JSON logging + reviewId MDC (prod profile), UI URL-scheme guard + fetch-race fixes,
  npm audit 0 vulnerabilities.
- **First ContextProvider — Jira delivered (B6, 2026-07-08):** the P1 context stub is now the real
  aggregator. `spire-context-jira` (framework-free, JDK HttpClient + Jackson, SSRF-guarded like the SCM
  adapters) resolves PR-referenced issue keys (`PROJ-123`, parsed from title/branch at diff-fetch) into
  `ContextItem`s via the Jira v2 REST API (baseUrl-driven Cloud + Data Center, basic/bearer). `ContextWorker`
  fans out to the supported providers under a bounded 20s timeout and persists the assembled context
  encrypted (Tink, AAD=reviewId) to a Postgres `BlobStore` (`worker.context_blob`); `ReviewWorker` loads
  it into the untrusted-fenced prompt slot. Credentials live in a new encrypted context-provider registry
  (Settings → Context, `/api/context-providers`, global default) brokered per-command like SCM/LLM (ADR-015).
  Blob deletion is keyed by `review_id` at all three sites (delete, re-run, re-assembly) — no orphans.
  Per-instance **project keys** (`ACME`) narrow candidate keys; a live **connectivity check**
  (`/{id}/check`) and a **preview/test** endpoint (`/{id}/preview` — resolve a ticket number via the
  pattern and show the exact `ContextItem` a review would inject) back the Settings → Context UI.
- **Unified keyed webhook ingress (2026-07-16):** all three SCMs now share the gateway's
  per-repo registry edge `/webhooks/{provider}/{key}` (key resolves the encrypted per-repo
  secret + scope from `webhook_repo`). `GitLabIngress` added (`X-Gitlab-Token` constant-time
  compare — GitLab does not sign the body — + Merge Request / Note translation; `update`⇒UPDATED
  only when `oldrev` is present) with `GitLabWebhookResource`; the shared `RegistryWebhookEdge`
  (resolve→verify→translate→scope→publish) backs the GitHub, GitLab and Bitbucket resources. The
  **legacy single-secret `/webhooks/bitbucket` edge was removed** (`WebhookResource` +
  `GatewayScmProducer` + `SPIRE_SCM_BITBUCKET_WEBHOOK_SECRET`) — Bitbucket now registers like the
  others (`bitbucket-cloud` provider). Dev webhook exposure: opt-in Cloudflare quick-tunnel
  service (`--profile tunnel`) forwarding to `gateway:39281`.
- **Re-review reconciliation delivered (ADR-019, 2026-07-18):** a follow-up commit now reconciles
  instead of blindly re-reviewing — the orchestrator command-carries the last posted run's snapshot
  (`PriorRun`, from `review_status.posted_findings_json`, commit-guarded) into `GenerateReview`; the
  worker runs a claim-guarded reconcile call (prior findings + threads + incremental diff via
  `DiffSource.fetchCompareDiff`, full-diff fallback on force-push) for per-finding verdicts, then the
  review call with an exclusion list. `PostComments` resolves-then-replies closing verdicts (Bitbucket
  degrades to reply-only), always replies `STILL_OPEN`, updates the summary in place. V19; UI card.
- **GitHub integration finalized (2026-07-21..22):** a live-use audit's 12 findings are closed —
  403/GraphQL `RATE_LIMITED` now classify as retryable (was 429-only), backed by a throttled,
  Retry-After-aware inline-posting backoff; `/review` PR comments force a re-run; draft PRs skip
  until `ready_for_review` (`SPIRE_REVIEW_DRAFT_PRS` restores always-review); OLD-side/multi-line
  anchors and honest 406/pagination failures; plain PR comments now get conversational answers in
  the summary thread. GitLab/Bitbucket parity tracked in ROADMAP.md item 13.
- **PR-12 review-fix batch (2026-07-22..23):** reviews-list rows now show reconciled open-finding
  counts and cumulative LLM cost instead of overwritten last-run columns; `STILL_OPEN` downgrades
  to `UNCHANGED` at hunk (not file) granularity; the Findings card shows an in-progress state
  instead of a false clean; a transient `answering` flag (V21) drives a responding indicator.
- **PR-state badge (2026-07-23):** a distinct `pr_state` (OPEN/MERGED/CLOSED, V22) on the review
  read-model, set from the open/close webhook events across all three SCMs, shown as its own
  badge separate from the review status; cancel-on-close is unchanged.
- **GitLab + Bitbucket full-flow parity (2026-07-23, ROADMAP item 13):** both adapters brought to
  the finalized GitHub adapter's feature set so the full loop (webhook → review → conversation →
  reconciliation) can be manually tested on each. `GitLabCommentSink`/`BitbucketCloudCommentSink`
  now implement `ThreadSource` (the shared `FollowUpWorker`/`ConversationSaga` were untouched — the
  conversation loop lights up purely via the `instanceof ThreadSource` gate); GitLab uses a
  discussion-vs-plain-note 404 fallback for summary-thread reads/replies, Bitbucket rebuilds the
  comment subtree by `parent.id`. GitLab ingress now emits `AuthorReplied` for non-command MR notes
  (threaded→`topLevel=false` keyed to `discussion_id`, individual→`topLevel=true`); Bitbucket sets
  `topLevel=true` for plain PR comments. Draft/WIP skip now covers all three SCMs (reuses
  `spire.review.draft-prs`; GitLab handles the draft→ready flip, Bitbucket the non-draft
  `pullrequest:updated`). GitLab/Bitbucket API exceptions now carry `retryAfterSeconds`
  (`Retry-After`, plus GitLab `RateLimit-Reset` epoch fallback). GitLab posts NEW-side multi-line
  findings as a `position.line_range`. Bitbucket inline stays single-anchor (API constraint). New
  runbook Mode F (GitLab webhook) + conversation/reconciliation steps for GitLab/Bitbucket.
  WireMock-tested per adapter; live testing is the operator's runbook pass. (Two claims here were
  superseded on 2026-07-25 — see the next entry: Bitbucket reconciliation is no longer reply-only,
  and the compare-direction gate is settled live.)
- **Parity verified live on two SCMs + 10 fixes (2026-07-25):** the full loop was run end-to-end on a
  real GitHub PR and a real Bitbucket PR with identical file content — 11/11 scenarios on both
  (runbook **Mode G**, `docs/SMOKE-TEST.md`). Everything the run exposed is fixed, each with tests:
  - **Cross-provider resolution.** A workspace name registered on two SCMs (a GitHub org and a
    Bitbucket workspace both `artyomsv`) resolved to the *oldest* provider, cross-wiring SCMs. The
    conversation saga, the self-loop guard and the thread-refetch endpoint now share
    `ReviewProviderResolver`, which disambiguates by the review's stored `provider_type` — the way the
    credential path already did.
  - **Conversation is keyed to its root thread (V24 `review_thread.root_ref`).** Bitbucket threads by
    *immediate parent*, so a reply to the bot's own answer carried that answer's id: multi-turn died
    after one exchange, the turn counter never accumulated (the cap could not fire), later turns were
    stored under a non-finding ref, and `fetchThread` saw only the last branch. Answers are now linked
    to their conversation root, and turn counting / ownership / the command's `threadRef` / event
    attribution all normalize to it — the single stable id GitHub's `in_reply_to_id` already gave us.
  - **Bitbucket thread resolve** (`POST .../comments/{id}/resolve`) — a fixed finding now shows
    **Resolved**, not just the SCM's auto-*Outdated* badge. **GitHub `resolveThread`** no longer
    reports `ALREADY_RESOLVED` when it matched *nothing* (a fake `resolved:true` that silently skipped
    both the resolve and the reply); it degrades honestly to reply-only.
  - **Re-posted findings reconcile against their current thread.** Several `review_thread` rows can
    share one anchor across rounds; the loc→thread index kept an arbitrary older id and a stale carried
    ref won over the live one, so verdicts targeted an already-resolved thread. Newest id per loc wins.
  - **Bitbucket `@{account_id}` mentions** are recognized (it renders no `@login` in raw text), so an
    @-mention on an unflagged line engages the bot as on GitHub.
  - **Follow-up replies must fence code** — the locked FOLLOWUP contract said *"no markdown fences"*,
    so the model indented code and Bitbucket rendered it as prose.
  - **UI:** general-discussion threads re-fetch their full text (they showed only the ≤160-char
    preview) with the opening message always visible and replies behind the toggle; a finding's
    conversation no longer also appears under General discussion (both cards now derive from one row
    set); a reconciliation reply is reachable from the findings card ("View thread"); the
    `responding…` pill wraps instead of overflowing the reviews table.
  - **Diagnosability:** `ConversationSaga` now logs every decision with its factors
    (`level/authorAllowed/threadIsOurs/mentioned/priorTurns`) — the skips used to reach only the
    dashboard, which is why several of these bugs were invisible.
- **Provider-neutrality enforced by the build (ADR-020, 2026-07-26):** new `spire-arch` module fails
  the build when a core module (`spire-contract`, `spire-orchestrator`, `spire-review-worker`) names
  an SCM provider outside an explicit, reasoned allowlist (the composition roots `ProviderClients` /
  `WorkerScmClients` / `PrUrlParsers`, plus `ScmType` and the dev `StubScm`). It scans **source
  text**, not bytecode, because the leaks that caused real bugs were string literals; comments are
  exempt. Guards against a silent pass: the comment stripper is unit-tested, the scan asserts it
  reached every core module, a stale allowlist entry fails, and the scanned tree is a declared Gradle
  input (otherwise the check reports a cached pass after the very change it should catch). The three
  leaks it found are fixed: `ManualRegisterResource` classified only Bitbucket errors, so a
  GitHub/GitLab 404 escaped as a **500** instead of 404 (real defect, now on the neutral
  `ScmApiException`); `ProviderIdentityResolver`'s `"bitbucket-cloud"` branch became the defaulted SPI
  method `IdentitySource.whoamiOrValidate(workspace)`, with the account-less-token fallback moved into
  `BitbucketCloudDiffSource` (`ProviderClients.assertWorkspaceAccess` deleted); `ProviderResource`'s
  duplicate type list is now `ProviderClients.SUPPORTED_TYPES`.
- **Semantic leaks swept (2026-07-26):** a 4-lens audit hunted the leaks that carry NO provider name,
  which the build check cannot see. Six fixed:
  - **A live GitLab defect.** `ReviewProjection.newerThreadRef` picked the current thread for a
    re-posted finding by comparing thread refs as `BigInteger` ("ids are monotonic"). GitLab's thread
    ref is an opaque discussion id, so every compare threw and fell back to "first seen" — and rows
    were read `ORDER BY thread_ref`, i.e. the lexicographically smallest. The ADR-019 reconciliation
    fix was **inert on GitLab**, able to target an already-resolved thread. Recency is now insertion
    order (`V26 review_thread.seq`, newest row per loc wins); no id arithmetic anywhere.
  - **`DiffRefs` deleted.** The `(baseSha, startSha, headSha)` triple was GitLab's `position`, non-null
    at exactly one construction site repo-wide. `Diff`/`PullRequest`/`PullRequestEventReceived` and
    `CommentSink.postInline` now carry a single `headCommit`; `GitLabCommentSink` reads `diff_refs`
    from the MR itself, cached per MR (one extra GET per review, not per finding).
  - **Mention syntax left the core.** Each ingress extracts `@`-mentions in its own syntax into
    `AuthorReplied.mentions` (Bitbucket's braced `@{account_id}` included); `ConversationSaga`
    is now a membership test with no regex.
  - **406 → `ScmApiException.isDiffTooLarge()`** (defaulted false, GitHub overrides) — core no longer
    interprets one provider's status code, and GitLab already reported the same condition as data.
  - **Summary thread ref.** `CommentSink.updateComment` takes a `ThreadRef`, so one opaque ref both
    locates the conversation and names the comment to rewrite; the worker records
    `summary.thread().value()` and core stops casting a comment id to a `ThreadRef`
    (`CommentsPosted.summaryThreadRef`). The persisted `ReviewCompleted.summaryCommentId` keeps its
    name — renaming it would break event-store replay.
  - **`spire-gateway` added to the scanned modules**, its shared registry edge no longer holding a
    provider-name list (`WebhookProviders.SUPPORTED_TYPES`, composed from each endpoint's own constant).
  740 tests green across 97 suites. Allowlist: 9 entries, all composition roots or `ScmType`.
- **Context axis brought under the same rule (2026-07-26):** the check now also fails on `jira` /
  `confluence` in core, and the pipeline no longer parses either. New credential-free SPI
  `ContextReferenceSource` (`referencesIn` + `normalize`) — separate from `ContextProvider` because
  extraction runs at diff-fetch, *before* context credentials are brokered, so there is no configured
  provider to ask. `JiraReferenceSource` / `ConfluenceReferenceSource` implement it; the
  `WorkerContextReferences` composition root lists them and does the cross-round dedup in each
  extractor's own normalized form. `ticketKeys` + `links` collapse to one neutral `references` set on
  `DiffFetched` / `GatherContext` / `ContextRequest`, which each provider narrows to what it
  recognises (`JiraContextProvider` to key-shaped entries + project keys, `ConfluenceContextProvider`
  to page ids on its host). `DiffWorker` and `ContextWorker` are now free of any source's syntax;
  `WorkerContextClients`, `WorkerContextReferences`, `ContextProviderResource` and
  `ContextKeyValidator` are the context composition roots and are allowlisted. **747 tests green
  across 98 suites**; allowlist 13 entries, every one a composition root or `ScmType`.
- **Three-provider parity pass + 3 fixes (2026-07-26, runbook Mode G):** S1–S11 run end to end on a
  real GitHub PR, GitLab MR and Bitbucket PR. 11/11 behaviourally on all three; every reconcile
  verdict except `ACKNOWLEDGED` exercised (`SUPERSEDED` correctly never fired), 14 thread resolves
  across three different resolve mechanisms, a finding born mid-reconciliation closed two rounds
  later, and a 100%-similarity rename that did **not** churn finding identity. What the run exposed
  is fixed, each with tests:
  - **The turn cap was silent.** Reaching it recorded a dashboard note and posted nothing, so the bot
    just stopped replying — indistinguishable from a lost webhook (a dead tunnel produced the exact
    same symptom mid-run). New `NotifyTurnCap` command → fixed-text notice, no LLM credential, one
    claim per **thread** so later replies don't repeat it; result event is `TurnCapNotified` not
    `FollowUpPosted` (the latter bumps the turn count — the notice must not consume a turn). An
    explicit @-mention now overrides the cap, and cap-vs-decline log differently.
  - **GitLab's compare diff parsed to ZERO files.** `fetchCompareDiff` emitted only `---`/`+++`;
    `UnifiedDiffParser` keys on `diff --git`. Read as text (the reconcile prompt) it worked, so the
    notes were right; parsed (`changedOldSideRanges`) it was empty, so `downgradeUntouched` rewrote
    **every** `STILL_OPEN` to `UNCHANGED` on GitLab alone — an author who partly fixed a finding was
    told nothing. Now calls `synthesizeUnifiedDiff`, which existed for exactly this. The old test
    asserted the text contained `---`/`+++`/`@@` — all true of a string that parses to nothing; it
    now asserts the diff *parses*.
  - **Follow-up replies overreached.** `FOLLOWUP` had no "already reported" block (the `REVIEW`
    prompt always had one) and `AnswerFollowUp` no field to build it from, so a narrow question got a
    survey of every defect in the file. The command now carries the findings owned by *other* threads
    (reused from the ADR-019 posted-run snapshot; this thread's own filtered out), the prompt lists
    them as off-limits, an anchored thread sees only **its own file**, and replies open by naming the
    asker in plain text (never an @-mention — syntax is per-provider). Both review and reconcile
    personas now lead with the fix the code's expressed intent points to rather than the smallest
    edit that compiles; A/B'd against recorded controls on identical input, finding count and
    severities unchanged. **763 tests green across 97 suites.**
- **Split licensing (ADR-021, 2026-07-26):** the repo is **source-available, not open source**, and
  licensed per module — Apache-2.0 for the plugin SPI, libraries and reference adapters
  (`spire-contract`, `spire-diff`, `spire-encryption`, `spire-scm-*`, `spire-context-*`, `spire-llm`,
  `spire-arch`), FSL-1.1-ALv2 for the four deployables (`spire-gateway`, `spire-orchestrator`,
  `spire-review-worker`, `spire-ui`). Each module carries its own `LICENSE`; the map and reasoning
  are in `LICENSING.md`. **Invariant: no Apache-2.0 module may depend on a service module** —
  permissive flows into restrictive, never the reverse. FSL permits self-hosting, internal commercial
  use, forking, teaching and consulting; it forbids reselling as a competing product or hosted
  service, and each version converts to Apache-2.0 two years after release. Versions published before
  this stay Apache-2.0 (`v0.1.0-apache` tags the boundary). Contributions require DCO sign-off plus a
  relicensing grant (`CONTRIBUTING.md`), without which the split cannot be maintained. The same pass
  corrected the PR-Agent provenance language across the docs: it was **read as prior art, no upstream
  code was used** (the old "ported the IP" / "port ~1,500 lines of prompt templates" wording described
  a plan that was never executed) — credit now lives in `NOTICE`. The shipped code was then compared
  against PR-Agent v0.38.0's source and the result recorded in **`docs/RESEARCH.md` §4**: the two
  share exactly the `__new hunk__`/`__old hunk__` prompt markers and the `0.9` clip safety factor, and
  differ everywhere else (typed `FilePatch`/`Hunk`/`DiffLine` model vs upstream's string-to-string
  patch rewriting; chars-per-token heuristic vs a real tokenizer; JSON/Jackson vs YAML/`try_fix_yaml`;
  own prompts with injection fencing upstream lacks, plus `RECONCILE`/`FOLLOWUP` kinds a single-shot
  reviewer has no counterpart for; and no architectural correspondence at all). Cite §4 rather than
  re-deriving it. Open item: the name is not trademarked, and no licence stops a fork from using it.
- **Operator attention panel (2026-07-27):** a topbar bell in `spire-ui` whose every row is a
  condition true *right now*, derived on demand — nothing stored, nothing to dismiss, so fixing
  the cause removes the row. Two same-shape feeds (`AttentionView` in `spire-contract`) merged
  client-side: `GET /api/attention` (orchestrator — no usable default LLM provider, no SCM
  provider, unresolved bot identity, rejected credential, stuck/failed reviews, pending DLQ) and
  `GET /api/webhook-repos/attention` (gateway — registrations with no secret or refusing
  deliveries). **No new topic and no non-`reviewId` message class:** most of the catalog is
  *state*, not events, so each service answers for its own schema over the HTTP surface it
  already has. Credential health rides on work already happening, but not identically per
  registry: the SCM and context registries record a check both on save and on their own Check
  button, plus (SCM only) from a real review's 401 (new neutral `ScmApiException.isUnauthorized()`,
  **401-only** because one provider overloads 403 for rate limiting; carried by
  `ReviewFailed.credentialRejected`). `spire-llm` wraps LangChain4j's untyped runtime exceptions,
  not `ScmApiException`, so a review's LLM 401 can never mark its provider that way, and its save
  path validates synchronously (rejects a bad key up front) without persisting a check record —
  the new `llm_provider` Check endpoint is the *only* path that ever records a verified LLM
  credential. Gateway rejections are state on `webhook_repo` (V2) that a verified delivery clears,
  so the row self-clears when the secret is rotated. V28 adds three-valued `last_check_ok` (NULL
  never checked / TRUE passed / FALSE rejected) to all three registries. Deliberately excluded:
  `CREDENTIAL_UNVERIFIED` as a row (wallpaper — it lives inline on the settings pages), per-review
  facts like the turn cap, and dead-tunnel detection (absence of traffic is indistinguishable from
  a quiet afternoon; `REVIEW_STUCK` is the honest proxy).
- **GitHub Issues + GitLab Issues context providers (2026-07-30):** the ContextProvider SPI's
  Jira/Confluence precedent proven a second time over — two new Apache-2.0 modules,
  `spire-context-github` and `spire-context-gitlab`, resolve a PR/MR's referenced issues, pull/merge
  requests and (GitLab) epics into `ContextItem`s. Closes ROADMAP item 14. Each platform gets its own
  reference grammar (`GitHubIssueRefs`/`GitLabIssueRefs`, the counterpart to `JiraTicketKeys`): GitHub's
  bare `#123`, qualified `owner/repo#123`, and issue/pull-request URLs; GitLab's three sigils (`#123`
  issue, `!123` merge request, `&123` epic), its multi-segment qualified `group/subgroup/project#123`
  (namespaces nest, unlike GitHub's flat `owner/repo`), and their URL forms including a group-scoped
  epic URL. A bare reference is **repository-relative**, and that is only safe to resolve with a new
  `ScmType` carried onto `GatherContext`/`ContextRequest`: the same `workspace/slug` routinely exists on
  two platforms, so a bare `#123` on a GitLab MR must not silently resolve against a same-named GitHub
  repository just because both are registered. The gate is per-*reference*, not per-provider — a
  qualified reference or a URL names its own repository and needs no platform match, only a bare one
  does (both providers' tests assert this distinction directly). `ContextItem` gained three neutral
  kinds, `ISSUE` / `PULL_REQUEST` / `EPIC` (GitLab's own term "merge request" stays out of core's
  vocabulary, matching the house style already set by `RULE`/`CODE_SNIPPET`). GitLab epics are a
  Premium-tier feature; on a free-tier instance the fetch tries the nearest ancestor group outward and
  a 403/404 skips just that one reference, not the whole contribution — an operator without epic
  access still gets their issue and MR context. Both providers reuse the registry's generic
  `projectKeys` column as an owner/repo or group/project allow-list (no migration), reject `basic` auth
  **on save** (`BEARER_ONLY_TYPES` — both APIs are bearer-token-only), Check against `/user` and
  `/api/v4/user`, and Preview rejects a bare reference with actionable guidance instead of a silent
  empty result. Ahead of the two adapters, the pinned-redirect SSRF-guarded HTTP client that Jira and
  Confluence each carried its own copy of was extracted into a new Apache-2.0 module, `spire-http`
  (`PinnedJsonClient`) — one of three Apache-2.0 modules this branch adds (with
  `spire-context-github`/`spire-context-gitlab`), bringing the total to thirteen per `LICENSING.md` —
  so the guard has one home for the context adapters instead of four near-identical copies once these
  two providers landed; Jira and Confluence were migrated onto it in the same pass. The three SCM
  clients (Bitbucket/GitHub/GitLab) still carry their own unguarded copy of the redirect-resolve —
  tracked as tech debt (`techdebt/global/`), not silently left undocumented. `spire-arch`'s
  provider-neutrality allowlist needed **no new entries** — the existing composition-root exemptions
  already covered the new types. The live-verification runbook's original plan called for opening
  "the review's LLM call record" to confirm a context item reached the model — no such record
  exists (`review_llm_call` stores only token counts/cost; the rendered prompt is never logged or
  persisted anywhere). The permanent replacement is a worker-level seam test,
  `ReviewWorkerTest.assembledContextReachesThePromptSentToTheModel`, which fakes a `BlobStore`
  holding an `AssembledContext` and asserts the captured `Prompt` handed to the LLM client contains
  the context item's title and body; confirmed to discriminate (fails when `contextRef` is null).
  The gap itself was tracked as tech debt rather than worked around, and has **since been closed** by
  `PromptLog` (opt-in, off by default — the rendered prompt quotes source code and retrieved ticket
  text, so it is an operator's explicit choice, not a default). 948 Java tests
  green across 114 suites; 152 `spire-ui` vitest tests across 26 files; `tsc --noEmit` silent.
  Runbook: SMOKE-TEST.md **Mode I**.
- **Repo rules — the `.codespire` file (2026-08-01, Phase 2's last unbuilt item):** a repository states
  its own conventions in a `.codespire` file at its root, contributed as
  `ContextContributed{source=RULES}` / `ContextItem{kind=RULE}` by `RulesContextProvider` — a
  credential-free provider, because the rules ride in on `DiffFetched.repoRules` rather than being
  fetched by the aggregator. Read from the PR's **target branch, never the reviewed commit**: the head
  is written by the change under review, so rules taken from it would let a PR rewrite the reviewer's
  instructions in the same PR. Prompt fencing cannot cover that — rules are *meant* to steer the
  review, so the defence has to be *where they are read from*, not how they are quoted. New SPI method
  `DiffSource.fetchTextFileOnBranch` on all three adapters (absent file ⇒ empty, not an error). Format
  and guidance in `docs/REPO-RULES.md`.
- **Debt-and-guard wave (2026-08-02):** ten commits, no roadmap advance — three user-visible defects
  and four *guards*, i.e. build checks that fail on a debt's **reintroduction**, not merely its
  removal. Defects: `spire-diff` silently parsed a headerless diff to **zero files** (it keys on
  `diff --git`; now falls back to a `---`/`+++`/`@@` detector and warns when a non-empty diff yields
  no patches); the Context card never live-updated within a run (its only key was the commit, which
  does not move mid-run — now also keyed to the Context stage completing, since the assembled context
  lives in the *worker* while the socket carries only *orchestrator* state); the real adapters'
  `apiHost()` was covered by fakes alone. Guards: `PureModulesAreFrameworkFreeTest` enforces the
  framework-free boundary `spire-contract`/`spire-diff` claim, with **`jackson-annotations` as one
  documented, allowlisted exception** (see Conventions); `RedirectHandlingHasOneHomeTest` fails a
  *fourth* hand-rolled redirect loop (the three SCM clients' existing copies stay allowlisted and
  tracked); `ContractSchemaSnapshotTest` had a **vacuity hole** — it iterated event types and
  `continue`d on an empty list, so zero types read as zero failures — now asserted non-empty. Plus a
  per-host **circuit breaker** (`ProviderCircuits`: 5 failures ⇒ 30s open, CAS-guarded single probe)
  wrapping the whole SCM retry ladder, keyed by a new no-default `DiffSource.apiHost()` — deliberately
  not a `default` method, since the obvious `type().name()` would collapse every instance of a
  platform onto one key and let one self-hosted GitLab open the circuit for all of them. `spire-ui`
  on React 19 + react-router 8 (`npm audit` 0). **1027 Java tests across 124 suites; 192 `spire-ui`
  vitest tests across 31 files; `tsc --noEmit` silent.**
- **Debt wave 2 (2026-08-03):** three tracked items closed, debt 6 → 4 with **nothing above Low**.
  - **The two largest forms and the route shell are covered** (`SettingsProviders` 585 lines,
    `RegisterPrDialog`, `App`) — validation, the secret-blank-on-edit rule (sending `secret: ''`
    would wipe a stored token), bearer-only coercion, base-URL preservation, and both halves of the
    cross-provider `providerType` carry. `App.routes.test.tsx` asserts each route mounts a screen via
    `main .content`, **not** just the topbar title: the title is derived from the pathname, so a
    deleted `<Route>` would leave it and the nav highlight looking right. A mutation also exposed
    that `vi.spyOn` re-wraps the *same* module function, so call history leaked between tests in a
    file and `not.toHaveBeenCalled()` was passing on test ordering — fixed centrally with
    `vi.restoreAllMocks()` in `vitest.setup.ts`.
  - **The circuit breaker now covers the LLM path** (`CircuitBreakingLlmProvider`, wrapping
    `WorkerLlmProvider.clientFor` so review *and* follow-up are covered by one wrap). Health is
    `LlmFailures.isProviderUnwell` — LangChain4j's `RetriableException` hierarchy plus I/O and
    timeouts; a rejected key is an **answer** and never opens the circuit. Two traps: the provider
    reports failure as a *failed future* rather than throwing (a naive wrap records every outage as
    a success and never opens, while looking installed), and `FollowUpWorker.isTransient` recognised
    neither `CircuitOpenException` nor LLM retriables, so an open circuit would have sent every
    follow-up straight to `cs.dlq`. The debt entry's own suggestion — reuse the breaker *inside*
    `spire-llm` — is not implementable: that module is Apache-2.0 and the breaker is worker-owned,
    which ADR-021 forbids. Comment posting stays unguarded, by design (see `techdebt/global/`).
  - **The reviews-list findings count is split into new vs carried-over** (`OpenCounts.carriedOver`
    → `ReviewSummary.carriedOverFindings` → `findCell`), so a total moving 1 → 2 between rounds no
    longer reads as "the fix made it worse". The halves always sum because the same anchor is counted
    once, attributed to this run. Rendered only when something *is* carried over.
  - **1039 Java tests across 125 suites; 228 `spire-ui` vitest tests across 35 files.** Every guard
    added here was mutation-verified — break the production line, confirm exactly one test fails.
- **Operator authentication delivered (D10, ADR-022, 2026-08-03):** the dashboard and every
  REST/WebSocket endpoint now require an operator identity — the gate that blocked any deployment
  beyond one machine. **Hybrid OIDC**, not the bearer design `SECURITY.md` originally specified: a
  browser cannot set an `Authorization` header on a WebSocket handshake, and four live surfaces are
  sockets, so the browser gets a cookie session while `curl`/CI keep bearer. Each service is its own
  OIDC client with its own cookie name and `cookie-path`, and owns one URL prefix — orchestrator
  `/api` (sockets moved to `/api/ws/*`), gateway `/gw`, worker `/wk`. **The prefixes are the security
  mechanism, not tidying:** cookies scope by host+path, not by backend, so while the gateway sat at
  `/api/webhook-repos` the browser sent the *orchestrator's* cookie to it; per-service encryption
  secrets don't help because the encrypted cookie **is** the credential. Policies are deny-by-default
  with `/webhooks/*` (an SCM has only an HMAC signature), `/q/health*` and `/api/me` explicitly
  public. Two roles decided by **three** rules: *can it spend money* (register, re-run, DLQ replay),
  *what's in the payload* — why `GET /api/dlq` is admin despite changing nothing, since a dead-letter
  row carries the raw wire record — and *is it configuration*, which makes **every registry admin-only
  including its reads** (SCM/LLM/context providers, models, prompts, webhook registrations, global
  settings). That third rule replaced an earlier call that the registries were viewer-readable because
  no secret is in the payload: true, but the wrong test — a listing is an inventory of every repo,
  endpoint and model the deployment reaches. A viewer sees reviews (list, detail, timeline, threads,
  context) and the attention panel; the dashboard hides the whole Configure section and bounces its
  routes, but `@RolesAllowed` is the control and hiding is only a courtesy.
  **A session is per prefix, and each must be established:** every service exposes
  `GET <prefix>/auth/login` (both roles, 303 to `/`) and the dashboard probes the siblings once signed
  in, navigating to any that refuse (silent SSO, `sessionStorage`-guarded against looping). Without
  this the gateway/worker screens were unreachable — neither `fetch` nor a WS handshake can follow the
  cross-origin redirect a missing session produces, so Webhooks reported "failed to fetch", a review's
  Context card failed alone, and the attention panel called a healthy gateway unreachable. All UI calls
  go through `apiFetch`, which carries the script marker and sends a refusal to the login of *the
  service that refused*. The UI **grants nothing by default** — `hasRole(null, …)` is false and guarded
  routes have an explicit unknown state, since defaulting to permitted flashed the full admin surface
  at a viewer for ~200ms; only `authEnabled:false` (dev) grants without a role.
  The UI knows its own session (`/api/me`), hides what
  a viewer may not do, and asks *why* a socket closed before reconnecting: the old blind 1.5s retry
  hammered the IdP on every routine 5-minute expiry while the attention panel reported it as a
  gateway outage. `%dev` runs unauthenticated (both gates open together — opening one leaves REST
  403ing while sockets still connect) and refuses to start that way outside dev/test. Realm +
  opt-in Keycloak in `docker-compose.idp.yml` (a separate file, not a profile: compose interpolates
  every service's vars regardless of profile, so a required credential would break a plain `up`).
  Preceded by a spike that overturned two of the plan's own predictions — `tenant-enabled=false` does
  not suffice (build-time `enabled=false` does), and `roles.source=accesstoken` is mandatory or login
  succeeds with **zero** roles and denies every operator. **1066 Java tests; 243 vitest.** Runbook:
  SMOKE-TEST **Mode J**. TLS is the operator's edge by design (2026-08-23) — Code Spire terminates none; `docs/TLS.md` states the five requirements a terminator must satisfy.
- **CI/CD + packaging delivered (2026-08-05):** nine GitHub Actions workflows, four production images on
  GHCR, and a `deploy/` tree covering Compose, Helm and kustomize from one source of truth (chart →
  kustomize inflation → rendered YAML in `deploy/k8s/`, drift-checked by `render-manifests.sh --check`).
  The two things a future reader most needs, because both are invisible until they break:
  - **The `spire-ui` image is a reverse proxy, not a static server**, and its nginx config
    (`spire-ui/nginx/default.conf.template`) is a **security control**. ADR-022 scopes each service's
    session cookie to its own URL path, cookies scope by host *and* path, so the isolation only exists
    while all four services answer on **one origin** — which in dev is the Vite proxy and in a packaged
    run is that file. Three rules in it are load-bearing: `/webhooks` must route to the gateway and
    precede the SPA fallback (missing, every SCM delivery fails with 405 and no review starts);
    `X-Forwarded-Proto` must pass an upstream value through rather than derive from `$scheme` (deriving
    it breaks login *only* behind a TLS Ingress, where a plaintext check passes clean); and upstreams
    resolve at request time via a variable in `proxy_pass`, because a literal hostname makes nginx
    refuse to start when a sibling is not up yet.
  - **The chart never generates a secret**, and that is a refusal rather than an omission. Helm's
    `randAlphaNum` idiom would rotate `SPIRE_ENCRYPTION_KEYSET` on `helm upgrade` and make every
    encrypted event payload, provider secret and context blob permanently unreadable. Secret generation
    is safe for shared state and catastrophic for keys to existing data.

  `deploy/helm/spire/tests/render.sh` asserts eight invariants across **two** sources — rendered
  manifests for what the chart decides, in-repo config for what is baked into an image — and
  `--self-test` proves each catches its own break, because four are *negative* ("this value must be
  absent") and those pass trivially when a key is renamed. `deploy/e2e.sh` runs 21 checks against a
  running stack, covering what dev cannot: WebSocket upgrade through nginx, a token minted for one
  service refused by another, and the gateway's role denied on the `orchestrator` schema by Postgres
  itself. Two gates were weaker than they looked and were measured rather than trusted: **`helm lint`
  exits 0 with every required value missing** (so assertion 8 requires `helm template` to fail instead),
  and **the repo is not Semgrep-clean** under `p/default + p/secrets` — 45 of 54 findings are
  action-SHA-pinning advice, filed as `techdebt/global/4-2`, so Semgrep reports rather than blocks.
  A `%prod` lesson worth generalising: **`${VAR}` with no default does not enforce presence when the
  target is `Optional`** — `trusted-proxies` was silently empty with `proxy-address-forwarding` on, so
  the pairing is now a startup refusal. **1074 Java tests / 130 suites; 265 vitest / 37 files.**
- **Code-scanning backlog cleared (2026-08-05):** the Security tab's 120 open alerts are closed at
  source, in seven classes. **Every action reference is now a commit SHA** with the version in a
  trailing comment — the comment is not decoration, it is what Dependabot's `github-actions`
  ecosystem parses, and without it a pin is a permanently unpatched action. Tags were dereferenced
  through `repos/{owner}/{repo}/commits/{tag}`, not read off the ref: an annotated tag's ref points at
  the *tag object*, and pinning that SHA fails at runtime. Every dependabot entry gained a `cooldown`
  — the complementary defence, since pinning stops a tag being repointed while cooldown stops a
  freshly published version being proposed before anyone has looked at it, and it delays nothing that
  matters because GitHub exempts security updates from it. `AttentionQueries` no longer concatenates a
  table name into its SQL: a table name cannot be a bind parameter, so the old form could only assert
  its safety in a comment, and three whole-literal queries on a private enum make it checkable
  instead. All three `detect-insecure-websocket` hits were the scheme literal in **prose**, so they
  are written out rather than suppressed.
  **The Trivy half split by who can fix it.** The 39 OS-package alerts (libexpat, p11-kit) are
  inherited from `eclipse-temurin:25-jre-alpine`, which retags more slowly than Alpine's package index
  moves; `apk --no-cache upgrade` in the runtime stage closes them at build time, trading
  build-to-build reproducibility that the deployed digest still pins. `spire-ui` needs none of it —
  same scan job, clean base. (**Both halves of that sentence were later measured wrong** — the
  upgrade layer cached and so ran once, and `spire-ui`'s base was clean only until its next scan.
  See the 2026-09-04 entry.) The 24 Java-dependency alerts were mostly closed by the **platform**,
  3.37.1 → 3.38.1: netty, PostgreSQL and OpenTelemetry each ship as a stack whose modules must move
  together, and Quarkus imports its BOM with `enforcedPlatform`, so a `constraints` block loses every
  conflict and hand-forcing means overriding thirty-odd coordinates and hoping the combination was
  tested — upstream already did that and published it. Only jackson-core/databind (2.22.1) and
  lz4-java (1.11.1) have no platform release yet; they are forced in the root build, each with the CVE
  it closes and the warning that **a force does not go quiet when it stops being necessary — it starts
  pinning the version DOWN**. `techdebt/global/4-2` is deleted (debt 9 → 8). `semgrep.yml` still
  reports rather than blocks, now for the one honest remaining reason: `p/default` resolves from the
  Semgrep registry at run time, so a blocking gate would let a rule added upstream redden an untouched
  branch. Blocking wants a pinned ruleset first.
- **LLM cost accounting rebuilt as a priced charge-line ledger (ADR-023, 2026-08-07):** the fleet
  cost/abuse caps item (ROADMAP "Explicitly deferred") turned out to need this first — reading what it
  would build on found four separate, individually-defensible places where *unknown* became *zero*
  (a blank UI field defaulting to `0`, REST accepting `0` as valid, a registry `null → 0L` coercion,
  and a `SQLException` answering `0L`), so a spend cap built on the old numbers would install cleanly
  and never fire for exactly the calls it exists to stop — the same failure shape as the LLM circuit
  breaker once recording a failed future as a success. `llm_charge` (migration `V30`) replaces
  `review_llm_call` and the four `review_status` rollup columns entirely: one row per token type per
  call, priced at the rate **in force when the call happened** and snapshotted onto the row rather than
  re-derived from a mutable catalog (a temporal price catalog was considered and rejected — every read
  becomes an interval join, and it doesn't even solve the case it exists for, since an operator entering
  a price today still has no recorded price for yesterday). `llm_model.pricing_mode`
  (`METERED`/`UNMETERED`; `UNKNOWN` is a ledger-only runtime outcome, never an operator's choice) makes
  zero a category instead of a number, because no amount of tightening a numeric check distinguishes
  "this model is free" from "nobody told us the price" when both used to arrive as the same `0`.
  `spire-llm`'s `TokenUsageMapper` partitions each vendor's usage onto the neutral `TokenType`
  (`INPUT`/`CACHED_INPUT`/`CACHE_WRITE`/`OUTPUT`/`REASONING`/`TOTAL`) and cross-checks
  `Σ(per-type tokens)` against the vendor's own `totalTokenCount()` — **per vendor, not uniformly**,
  because Anthropic's total is derived by LangChain4j as `input + output` and excludes both its cache
  buckets entirely; a uniform check (an earlier draft's mistake, caught before it shipped) would have
  made every *cached* Anthropic call fail reconciliation and degrade to a single unpriceable `TOTAL`
  line — the cheap calls being the only ones that couldn't be priced. `LlmModelPricer` never returns a
  zero for a price it could not find; a lookup fault resolves to `pricing_mode='UNKNOWN'` plus an
  attention row, not a coerced `0`. The priceable-model rule is enforced **twice, deliberately**: at
  `LlmProviderRegistry.create`/`update` (added after a review proved live, via a choreography test that
  registered a provider through the registry directly, that the rule was enforced only at
  `LlmProviderResource` — its one existing REST caller — and not at the invariant's own boundary) and
  again pre-spend in `ResultSaga` immediately before `GenerateReview`, because pricing itself is
  post-hoc and that saga check is the last point an unpriceable review can still be **refused** rather
  than merely reported. `LlmModelRegistry.update` now also refuses to **rename** a catalogued model
  still referenced by a provider, mirroring the pre-existing delete guard — a rename orphaned every
  referencing provider identically to a delete and was the one path left that could defeat the
  config-time guard after it had passed; caught because the **conversation path keeps no pre-spend
  check of its own** (a follow-up answers a human already waiting, and the project already learned from
  the silent turn cap that an unexplained non-response reads as a lost webhook, so `AnswerFollowUp`
  records cost honestly instead of declining to answer), which makes the registry-side guard the only
  thing standing between a follow-up and an unpriceable call. `UNIQUE (call_ref, token_type)` closes a
  real double-charge window: the write this replaced was an unguarded `INSERT` protected only by
  `ResultSaga.ifCurrentRun`'s staleness check, so a redelivered result between `ReviewGenerated` and
  `ReviewCompleted` — still "reviewing" at the same commit — charged the same call twice. **One
  documented gap, not glossed over:** the ADR-013 contract-compat snapshot gate stayed green through
  `ModelUsage` losing its cost field and gaining the token-count list, but it did not catch that change
  and could not have — `ContractSchemaSnapshotTest` renders a nested record component as `name:
  TypeName` and never recurses into it, so the golden file never described `ModelUsage`'s own shape in
  the first place. The break is safe because `DomainEvent` carries no usage field (verified directly)
  and Kafka retention is short (ADR-014), not because any check approved it — filed as
  `techdebt/spire-contract/3-2-contract-snapshot-does-not-recurse-into-nested-wire-types.md`, since the
  same blind spot covers every other nested wire type. One operator-facing consequence of the migration:
  a catalog model previously saved with a zero rate cannot be migrated honestly (a rate `> 0` is the
  only unambiguous signal that it was operator-entered) and is left without rates, so it must be given
  real rates or marked `UNMETERED` before it will run another review — the guard working as specified.
  SECURITY.md's cost-controls section and ROADMAP's deferred fleet-caps note both now carry the
  consequence forward: a money-denominated cap will be inert by design on an `UNMETERED` deployment, so
  the eventual cap needs a token- or call-count axis regardless of pricing mode. **1138 Java tests
  across 142 suites (`testFast` 497/61 + `testServices` — gateway 63/9, worker 153/17, orchestrator
  425/55); 290 `spire-ui` vitest tests across 40 files; `tsc --noEmit` silent.**
- **The cost ledger reviewed on four lenses, every finding closed (2026-08-08):** the ADR-023 work above
  had already had twelve task reviews and a whole-branch pass, all aimed at the *cost invariant*. A
  security / code-quality / rules / QA sweep then found **two more money-losing defects**, both invisible
  to a green suite and both about the **lifetime of a charge's identity** rather than the correctness of
  its arithmetic — which is why the earlier passes could not see them.
  - **A re-run's charges were silently discarded, keeping only run 1's spend.** `CallRefs` documented its
    own premise — for a review or reconcile call "the key is a constant, so the commit in the slot
    position carries the identity by itself" — and that holds only while the worker's idempotency claim
    is never cleared. `ReviewRerunService` clears it **on purpose**, so the LLM genuinely runs again;
    `call_ref` then reproduced the first run's key and `ON CONFLICT … DO NOTHING` dropped every line,
    with no row, no log and no attention row. Re-run ten times, the cost card still showed run 1. Both
    entry points reached it (the Re-run button and a `/review` PR comment). **It was also a regression:**
    the `review_llm_call` write this replaced used a random UUID primary key, so it recorded every re-run
    correctly — V30's `UNIQUE (call_ref, token_type)` closed a real double-charge on redelivery, but the
    key it chose could not tell a redelivery from a second genuine call. Fixed with `ReviewRuns`, which
    counts `ReviewRequested` events in the review's own stream. **Deliberately not
    `review_status.attempt`**, which is the obvious existing column and is wrong twice over: nothing
    bumps it on a re-run (only `retryPipeline`/`scheduleRetry` write it), so the fix would have been
    *inert*; and it **does** bump on auto-retry, which must **share** the charge identity because
    `onReviewFailed` leaves the claims so the worker re-emits its persisted result — reusing it would
    have charged one paid call two or three times, turning silently-lost money into silently-inflated
    money, which is strictly worse for the cap this ledger exists to enable. Re-run and auto-retry need
    opposite treatment of the same key, so no single column can serve both. Derived rather than stored
    because `deleteReview` clears `event_log` alongside the ledger, so the count and the charges cannot
    drift apart.
  - **`deleteReview` cleared four tables and the worker claims but not `llm_charge`** — and its own
    comment explained why the claims must go ("a delete-then-re-register is that same key … so delete is
    a true clean slate"). `review_id` is `ReviewIds.reviewId(repo, pr)`, stable per PR, with no FK and so
    no cascade. Re-registering the PR therefore **inherited the deleted run's money and model**, and the
    new run's own charge was then discarded by the collision above. The branch got this "all sites"
    discipline right for `context_blob`; the ledger did not inherit it.
  - **`/review` spent money with no author allowlist check.** The `ManualCommandReceived` branch gated
    only on the self-loop guard, while the PR-open path a hundred lines away did check, under the comment
    "unlisted authors never get touched". So anyone who could comment on a PR could force unlimited paid
    calls — each of which was then also uncharged, per the first finding. The gate now sits **ahead of
    the command switch**, so a future command cannot arrive ungated, and refusal is timeline-only: a
    reply would confirm to a prober that the command is wired and would cost an API call per probe.
  - **A negative vendor token count permanently dead-lettered a paid review.** `remainder()` floored and
    said why, but the vendor's own reported total passed through unchecked and `nonEmpty()`'s `> 0` filter
    never saw it, so a `"total_tokens": -1` from a buggy OpenAI-compatible proxy violated the
    `tokens >= 0` CHECK *inside* the `ReviewGenerated` handler — **before** the `PostComments` emit. Paid,
    findings computed, nothing posted, and permanent on every replay. The instructive part: refusing
    negatives in `TokenCount`'s constructor — the right place — would have **relocated** the outage
    rather than removed it, because `zeroIfNull` only handled null, so a negative would then have thrown
    out of `map()` instead. A guard at the correct boundary is only a fix once the callers can no longer
    produce the bad value.
  - **An implausibly large rate wrote a negative cost.** `(long) tokens * rate` had no overflow check and
    every bound was one-sided (the validator, the `llm_model_rate` CHECK and the UI all bounded the rate
    only *below*), so an admin typo silently **subtracted** from both a review's total and the
    deployment-wide sum. `Math.multiplyExact` alone would only have converted that into a dead-lettered
    review after the money was spent, so the fix that matters is the **upper bound at save**; `V31` adds
    the `cost_millicents >= 0` CHECK behind it.
  - **The two cost attention rows could never be cleared**, which would have made them the first
    permanently-lit rows in a panel whose whole contract is "fixing the cause removes the row" — and
    V30 *guarantees* that state on any upgraded deployment, since every legacy zero-priced model is left
    rateless. They now count from an acknowledgement watermark (`CostAttentionRow`). A plain time window
    was the simpler option and was rejected: it silently forgets a real backlog nobody acted on.
  - **Per-token rates were readable by a viewer** on `ReviewDetail`, while every registry read is
    admin-only *because* rates are configuration (ADR-022's third rule). Field dropped — the UI renders a
    cost without needing the rate that produced it.
  - **Two follow-up spend paths were unguarded**, and the ADR-023 claim that the conversation path is
    safe by construction was **falsified**: V30 creates rateless models directly in SQL, so it reaches
    the unpriceable state without passing the registry guard. Both `DECISIONS.md` and `ROADMAP.md` stated
    that rationale and both are corrected — the ROADMAP copy was the worse of the two, presenting the
    absence of a check as a deliberate design decision with a justification.
  - **What the passes could and could not see, worth knowing before commissioning another:** the two
    Criticals were found by reading *paths* rather than files, the negative-token and overflow defects by
    asking which direction each bound was missing, and two coverage gaps by asking which half of a
    two-sided property went unasserted (`ResultSagaRetryTest` proved retry does not *dispatch* twice but
    never that it does not *charge* twice — every fake overrode `recordCharges` to a no-op). One security
    finding's *proposed fix* was wrong even though its diagnosis was right, so a review's remedy needs
    verifying as independently as its claim. **1179 Java tests across 147 suites; 295 `spire-ui` vitest
    tests across 40 files; `tsc --noEmit` silent.** Two debt entries added
    (`techdebt/spire-ui/4-3-…` — the first UI entry; `techdebt/spire-orchestrator/3-3-the-charge-ledger-…`
    — the ledger keys on a `reviewId` carrying no provider, so one workspace name registered on two SCMs
    sums two unrelated PRs, which a per-repo spend cap would inherit).
- **Deleting a review now archives it (ADR-024, 2026-08-09):** the hard delete destroyed the review's
  charge ledger, so real paid usage vanished with a row removed for being clutter — the very history
  ADR-023 snapshotted rates to protect from a *price edit* stayed erasable by a button whose whole
  purpose is tidying the list. `review_status.archived_at` (**V32**, `NULL` = live) marks the review and
  **nothing is deleted**: not the scoped timeline, not `event_log`, not the worker's claims or context
  blob, and above all not `llm_charge`. `DELETE /api/reviews/{ws}/{slug}/{pr}` became `POST …/archive`
  plus `POST …/unarchive`, because a `DELETE` verb that destroys nothing misdescribes the operation to
  every future reader. This **reverses the `llm_charge` deletion added by ADR-023's own review round**,
  and safely: that deletion closed a real defect (a re-registered PR inheriting an orphaned run's money
  and colliding with its `call_ref`), but every step of that hazard needs the review row *gone* so the
  PR can be registered afresh — archiving keeps the row and retires the PR, so no second review exists
  to inherit anything. Archival is a **third dimension** beside `status` and `pr_state`, never a value
  in either: overwriting `status` would destroy whether the run completed or failed, which is the
  statistic the data is retained for. `llm_charge.archived_at` exists and ten ledger reads filter it,
  but **archiving never writes it** — only a future purge will. Stamping at archive was self-defeating,
  since the per-review cost reads key on `review_id` alone and are the same reads serving the archived
  review's *own* detail page, so it would have shown zero cost and no model.
  - **Six paths enforce retirement, because no one choke point sees them all** — four integration
    events in `IntegrationSaga` (`AuthorReplied`, `ManualCommandReceived`, `PullRequestEventReceived`,
    `PullRequestClosed`) plus `ReviewRerunService` and `ManualRegisterResource`, which are REST and
    never reach the saga. The re-run's first act is `clearWorkerIdempotency`, which drops *every* claim
    for the review including the once-ever notice's, so an ungated re-run both resurrected the review
    and re-armed the notice; manual register answered 200 with a reviewId while the saga silently
    dropped the event. Both now 409. **Retirement is a spend boundary, not what makes retention safe** —
    with nothing deleted a resurrected PR's old charges are genuinely its own and `ReviewRuns` stays
    correct; the real reason is that an author's push must not silently re-bill an operator who archived
    to be done.
  - **The notice fires on three of the four events, once per review.** `NotifyArchived` →
    `ArchivedNotified` posts fixed text with no LLM credential (retiring a PR costs no tokens), in the
    thread a reply arrived in or else the top-level PR comment. `PullRequestClosed` gates **without**
    spending it: a close is not a human asking a question, and the notice fires once *ever*, so
    spending it there leaves whoever later asks a real question with silence. `noticeTriggerOf` is an
    allowlist rather than a "not a close" test, so no event added later inherits the notice by default.
    Three further silences, each with its own reason: the bot's own notice echoes back as
    `AuthorReplied` (without the self-loop check it re-emits forever), an author outside the allowlist
    is refused exactly as `/review` refuses them, and with no resolvable provider nothing is emitted at
    all — a credential-less command reaches the worker's stub sink, which would consume the once-ever
    claim while posting nothing real. Unarchive clears `archived_at` and releases the notice claim, so
    a later re-archive announces itself again.
  - **The two findings most expensive to rediscover.** `ReviewThreadView.rootOf` binds its `ThreadRef`
    into a statement immediately, so a null throws an **NPE inside a `try` whose `catch (SQLException)`
    cannot see it** — and `ArchivedNotified.threadRef` is null for the common case (the `/review` and
    PR-update paths post top-level), so `ResultSaga` must null-guard before calling it rather than copy
    the `TurnCapNotified` handler, whose ref is never null. And the notice is claimed on a **constant**
    slot (`ArchivedNotice.SLOT`, shared in `spire-contract` because the worker *takes* the claim and the
    orchestrator *releases* it) rather than on a thread ref — that constant in the slot position is the
    entire mechanism making it once-per-**review** instead of once-per-thread, which is how
    `NotifyTurnCap` deliberately behaves.
  - Archiving **refuses while the review is running** (`ResultSaga.ifCurrentRun` guards on commit alone,
    so an in-flight result would write to a row promised frozen and leave a charge no purge stamps), and
    clears `retry_at` (the 5s sweep would resurrect it) and `answering` (no permanent responding pill).
    `archiveReview` returns a four-valued `ArchiveOutcome`, not a boolean: the `UPDATE`'s `WHERE`
    matches zero rows for all three failure cases, so 404 / 409-already / 409-still-running are
    indistinguishable otherwise. Archive broadcasts a **removal**, not a row update — the row leaves the
    live list, an archived review is frozen, and the socket's `onOpen` snapshot *replaces* the client
    list, so pushing archived rows through it would drop them on every routine 5-minute reconnect;
    Show archived is a plain REST fetch (`?includeArchived=true`). **1219 Java tests across 157 suites**
    (`testFast` 505/63 + `testServices` — gateway 63/9, orchestrator 493/67, worker 158/18); **312
    `spire-ui` vitest tests across 43 files**; `tsc --noEmit` silent. Runbook: SMOKE-TEST **Mode L**.
- **Fleet spend caps and the `refused` lifecycle (ADR-025, 2026-08-09):** the ledger ADR-023 built so a
  cap could exist is finally read back. **Three gates, no new storage**, each where its inputs already
  are and all speaking one refusal vocabulary (`CapRefusal` — a reason plus a timeline `detail()` and an
  operator `note()`, modelled on `DefaultLlm` and deliberately not folded into `DefaultLlm.Refusal`,
  which answers a credential question rather than a budget one). **Diff size** on `DiffFetched`, because
  `changedFiles`/`sizeBytes`/`truncated` exist on that event and nowhere afterwards — and because
  checking later would first run the context fan-out (per-issue API calls, a bounded 20s wait, an
  encrypted blob write) only to discard it. **Pre-spend** in `ResultSaga` beside the priceability check,
  so every reason a paid call was refused reads in one place. **Conversation** in
  `ConversationSaga.planFollowUp` — the genuinely unbounded path, and the codebase already said so:
  `CallRefs` states that the turn cap is per *thread* and *"an @-mention removes the cap entirely, so the
  loss was unbounded"*, and the comment above the `isSpendable` guard records that this same path was
  assumed safe once and was not. The gate therefore sits **after** the mention override (which must keep
  bypassing the *turn* cap without also bypassing the *spend* cap) and after the free `NotifyTurnCap`.
  Refusing a follow-up records only a timeline line — the review may have completed, and declining one
  reply must not retract that, so this is the one gate that does not call `refuse(...)`.
  **A refused review is terminal and archivable.** The refusal this copied (`skipUnspendable`) wrote a
  note and nothing else, so the review sat in `reviewing` until `REVIEW_STUCK` fired blaming *"a webhook
  delivery path or a worker"*, and after ADR-024 `archiveRow` refuses a `reviewing` row — it could not
  even be cleared. `refuse(...)` mirrors `onReviewFailed`'s terminal shape (clear retry, timeline, status,
  note, `RecordFailure(retryable=false)`; `setError` deliberately not called, since there is no
  infrastructure fault to show). Status is **`refused`, not `failed`**, because the archive guard, the
  attention queries and the reviews-list filters all key on status — the same split that took `pr_state`
  out of `status`. **Both axes always**: `SUM(cost_millicents)` *and* `COUNT(DISTINCT call_ref)` over a
  rolling window, since a money cap is inert by design on an `UNMETERED` deployment where every charge is
  an asserted zero, and an `UNKNOWN`-priced row's NULL cost is skipped by `SUM` and caught by the count —
  the ADR-023 hole exactly. The window rolls rather than bucketing, so the instant capacity returns is
  computable and the `CAP_REACHED` attention row names it — via `SpendWindow.oldestChargeAt(Instant)`,
  added beyond the planned interface and put there rather than as a third ad-hoc `llm_charge` query in
  `AttentionQueries`, since one place reading that ledger is the point (and it carries no `archived_at`
  filter, for the same reason `since` does not). The row is **`BLOCKING`, not `WARNING`**: severity
  describes impact, not fault, and while the cap holds every paid call is refused, which is the same
  "nothing will run" shape as `LLM_DEFAULT_MISSING` — the usual nagging objection does not apply because
  it self-clears. It carries no acknowledgement watermark because it describes current state. One
  `SpendGate` serves both enforcement sites and the attention row — two copies of a money comparison are
  free to drift, and drift in a money gate is invisible until it fails to fire. **Every limit is optional
  and unset means unlimited** (an unparseable stored value too — fail open); the window alone has an
  effective default of a day. The cap is **soft**, overshoot bounded by in-flight reviews × per-review
  cost, because charges land after a call completes — documented rather than papered over.
  The two findings most expensive to rediscover: **the terminal status was being overwritten by an event
  projection** — `refuse` routes through `RecordFailure` → `ReviewFailedTerminally`, which `DomainEventSink`
  projected as `status = 'failed'` unconditionally, relabelling the refusal one Kafka round trip later
  while the note stayed correct; the aggregate keeps one terminal-failure event on purpose, so `refused`
  is a read-model *refinement* that `projectTerminalFailure` declines to coarsen, and no saga-level test
  can see the break because only a read *after* the round trip observes it. And **the spend read must not
  filter `archived_at`** while the ten ledger reads beside it must: those answer "what does this review's
  page show", this one answers "what has already been spent", and a copied filter would make archiving a
  way to hand budget back. A third, found while writing the runbook: **a new backend status is invisible
  to the UI's type system.** `ReviewStatus` in `api.ts` is a compile-time union and the status arrives as
  runtime JSON, so nothing carried `refused` across — `STATUS_LABEL` (a `Record<ReviewStatus, string>`)
  answered `undefined` for a blank badge, `miniPipeline` fell through to the terminal branch and drew a
  refused review as **five green segments under "done"**, and `matchesChip` put it in no chip at all.
  `tsc` had nothing to check and every suite stayed green — and the default branch it fell into was the
  *success* branch, which is what makes this class expensive: a refusal shown as a completed review is
  worse than silence, because silence at least looks like nothing happened. Fixed with the union member,
  a `Refused` label, its own `miniPipeline` branch, a `--warn` pill (not `--crit`, which would read as an
  outage, nor `--muted`, which would read as nothing to do), and the **Needs attention** chip. Closed was
  the first choice and was wrong: the deciding fact is that `CAP_REACHED` comes from `SpendGate.decide()`
  and so covers the spend and call caps only — **a diff-size refusal raises no attention row at all**, so
  under Closed it would have had no surface anywhere. The three places that say "needs attention" (chip
  filter, chip count, summary tile) now share one `needsAttention` predicate, for the reason `SpendGate`
  exists. The class is tracked in `techdebt/spire-ui/3-3-…`; the two vocabularies already differ, since
  `ReviewState.Status` holds the aggregate's five values while the read model writes lower-case strings
  and has grown `superseded`, `observed` and `refused` on top. **1256 Java tests across 166 suites**
  (`testFast` 505/63 +
  `testServices` — gateway 63/9, orchestrator 530/76, worker 158/18); **323 `spire-ui` vitest tests
  across 45 files**; `tsc --noEmit` silent. Spec B — the per-repo admission rate limit — is deliberately
  **not** built (it is the only part needing new storage); what it must carry is recorded in the design.
  Runbook: SMOKE-TEST **Mode M**.
- **Per-repository prompts and conversation-derived findings delivered (ROADMAP E16/E17, 2026-08-24):**
  the two items the prompt-management shipment deferred, both closed.
  - **Prompt scope.** `prompt_template` re-keyed `(scope, kind)` (V34, on top of V33's per-customization
    ancestor tracking); `PromptRegistry.effective` resolves **repository → global → built-in default**,
    most-specific-wins with no per-field merge (a repo row replaces both `system` and `body` together,
    never mixes one field from the repo row with the other from global); the orchestrator resolves each
    `GenerateReview`/reconcile/follow-up command's prompt against its own repository before dispatch; the
    whole `/api/prompts` surface (including the new `/api/prompts/scopes` — repositories this deployment
    has actually reviewed, sourced from the orchestrator's own review rows, not the gateway's
    `webhook_repo`) takes `?scope=`. `PromptView` gained `scope` and `inheritedFrom` (`repo`/`global`/
    `default` — which row actually supplied the text, not what scope was requested), and the dashboard
    finally has a UI for it: `PromptScopePicker` (a native `<select>`, not the project's usual custom
    combobox — its correctness depends on the browser's own display-value semantics) holds the selection
    in the URL query string on both `PromptsSettings` and `PromptDetail`, so a reload or a shared link
    lands back on the same repository. Provenance is unmissable rather than a subtle hint: `PromptDetail`
    shows one of **Overridden for this repository** / **Inherited from global** / **Built-in default**
    (scope-aware — a global-scope customization reads "applies to every repository," never "inherited,"
    since there is nothing above it to inherit from), and `PromptsSettings` tags every kind's row the
    same way at the current scope, so a repository showing global's text can never look identical to one
    with its own override. Also delivered in the run-up to this: sample-review preview
    (`PromptSamplePicker`) and the default-drift banner (`PromptDriftBanner`, V33) — the other two
    follow-ups the original shipment deferred.
  - **Conversation-derived findings.** A `/finding` command (`ConfirmFinding` → `ConversationFindingRaised`
    — anchor and severity only, no message text, so a quoted snippet never enters the replayable event
    log per DATA-MODEL.md §5) lets an allowed author file the thread they're in as a first-class finding
    instead of leaving it as prose the reviewer never revisits. Idempotent on redelivery
    (`raisedFindingComments`, same shape as `reviewedCommits`), refused on an unregistered PR or a
    disallowed author the same way `/review` is, and confirmed back into the thread it was run in. The
    finding then behaves exactly like a review-discovered one: it counts toward findings/blocker totals,
    carries an `origin: 'conversation'` tag the UI renders as "from discussion," and survives
    reconciliation on the next round via `PriorFinding` like any other prior finding. Closes
    `techdebt/global/4-4-conversation-derived-findings.md` (deleted). `/finding` inherits the same
    gap `/review` already had — neither checks `policy.observeOnly()` — widened from one path to
    three rather than fixed here, since whether commands should work at all in observe mode is a
    product decision; filed as `techdebt/global/3-2-slash-finding-bypasses-observe-mode.md`.
    **(Closed in M2 and the entry is deleted. The product decision went against the commands:
    every SCM-originated trigger is refused in observe mode — `/command`, author reply, and the
    archived notice, the latter two found by review rather than by the plan. The "an explicit command is an
    override" reading fails because the author is gated by the per-provider allowlist and not by
    operator role, so on an empty allowlist — which means "review everyone" — any commenter could
    force a paid re-review while the operator believed the deployment was only watching.)**
    Runbook: SMOKE-TEST **Mode N**.

  `docs/REPO-RULES.md` now draws the line this raised: a per-repo prompt is an **operator-owned**
  change to the reviewer's *instructions* (structure, persona, which variables even appear), while
  `.codespire` stays **contributor-owned** *data* that can only add text into the same fenced,
  untrusted-data slot as a Jira ticket — different owner, different trust level, different power, and
  the two compose rather than compete.

  Measured, not estimated: **1399 Java tests across 181 suites** (`testFast` 520/64 + `testServices` —
  gateway 68/11, orchestrator 644/86, worker 167/20); **368 `spire-ui` vitest tests across 51 files**;
  `tsc --noEmit` silent.
- **Repository knowledge base rung 1 delivered (ADR-026, 2026-08-26):** `spire-context-code` (new
  Apache-2.0 module) resolves the identifiers a diff's changed lines introduce against the changed
  file's own import block, read at the review commit, and contributes them as
  `ContextItem{kind=CODE_SNIPPET}` through the existing `ContextProvider` SPI — no crawl, no
  embeddings, no vector store, no `PushReceived` consumer. `LanguageSupport` covers Java and
  TypeScript at launch; a further language is a bean, not a core edit. Snippets render into their own
  `{{code_context}}` prompt slot (its own token budget, mirroring `prior_findings`) so a chatty ticket
  in `{{context}}` can never evict retrieved code by sharing one budget — proven by a seam test
  (`ReviewWorkerTest.aCodeSnippetReachesThePromptSentToTheModel`) that fakes the assembled context and
  asserts the snippet body reaches the `Prompt` object actually sent to the model, confirmed to
  discriminate (fails when `ReviewPromptBuilder` is made to render `code_context` empty).
  **Rung 2 (`worker.code_symbol`) was never started, and P3 closed at rung 1 on 2026-08-29** — then
  reopened and delivered the same day on an operator override; the rung 2 entry near the end of this
  file is the current state, and what follows is the gate that preceded it, kept because the sequence
  is the point. P3 closed at rung 1 when the
  §9 evidence measurement returned a null: 10 findings shared between the arms, 7 only with code
  context, 8 only without — against a noise floor, measured by running the *identical* arm twice, of
  five differing findings on a pull request where nothing changed at all. The toggle moved findings no
  more than rerunning the same configuration did.

  **The null is corpus-limited, and the distinction is the whole point of recording it.** The runs
  produced **3 code findings against 15 documentation findings** — this repository's large pull
  requests are majority ADRs, runbooks and plans, and code context can only ever change a *code*
  finding. There were three, in both arms. So the gate established that this corpus cannot measure the
  feature, NOT that retrieved definitions fail to help; anyone reopening rung 2 needs a majority-code
  corpus with cross-file dependencies. The harness is committed at `docs/superpowers/gates/`, with the
  three per-run controls it enforces (both arms are first reviews, the arms genuinely differed, each
  run returned something parseable) — each added because its absence had already produced a wrong
  answer. The 2026-08-28 attempt measured a token cap and would have reported it as a null about the
  feature.

  Measured, not estimated: **1504 Java tests across 197 suites** (`testFast` 581/75 + `testServices` — gateway 68/11, orchestrator 669/87,
  worker 186/24); **375 `spire-ui` vitest tests across 51 files**; `tsc --noEmit` silent.
- **Browser login to the packaged stack fixed, and the guard that missed it rewritten (2026-08-27):**
  nobody could sign in to a packaged deployment on any port but 80, and three separate causes had to
  be found before one login worked. **nginx inherits `proxy_set_header` from an outer level only when
  the inner level defines none of its own** — so the two WebSocket locations, which set
  `Upgrade`/`Connection`, silently discarded all four forwarded headers from the server block; `Host`
  fell back to `$proxy_host`, the upstream NAME, and OIDC built `redirect_uri` as
  `http://orchestrator:8080/...`, which no realm can match. `$host` then dropped the port, and
  Quarkus was not honouring `X-Forwarded-Host` at all (`enable-forwarded-host: true`, which
  `proxy-address-forwarding` does **not** imply). The callback that finally reached the service
  answered a bare **502**: an operator session is several large `Set-Cookie` headers and nginx's
  4k/8k default is smaller, so the service logged nothing because it had answered correctly — and the
  same session returns on ONE `Cookie:` request header, which needed `large_client_header_buffers`
  raised with it or the fix held in one direction only.
  - **The template no longer re-states the headers per location; no location sets any header at all.**
    `Connection` comes from a `map $http_upgrade` (a literal `upgrade` on the server block would be
    sent to every `/webhooks` and `/wk` request), so all six headers can live on the server block and
    the inheritance trap cannot fire. Re-stating the list per location also works and is what shipped
    first — it leaves the trap armed for the next location someone adds.
  - **The invariant that was supposed to catch this passed the regression it was written for.**
    Neither half was scope-anchored: a file-wide grep for `$http_host` was satisfied by a location,
    and an awk block-scanner asked only whether a location *mentioned* `Host`, not its value — so
    deleting `X-Forwarded-Proto` from `location /api` left it green, and that regression breaks
    **only** behind a TLS-terminating Ingress where a plaintext compose run stays green. It is now
    two assertions with no brace counting: the server block must carry all six headers **with their
    exact values**, and nothing from the first `location` onwards may carry a `proxy_set_header` at
    all. Both are mutation-verified by `--self-test` breaks 4 and 5, whose absence is why the
    rewritten check shipped unverified by the very mechanism `render.sh` exists to provide.
  - **`enable-forwarded-host` made the client's `Host` reach `redirect_uri` for the first time**, and
    the proxy is the default server, so it forwards any `Host` sent. The realm's registered-URI list
    was the only thing rejecting a spoofed one — load-bearing, exact-match in the shipped realm, and
    documented nowhere. `SPIRE_PUBLIC_HOST` now pins it. **Pinning by rewrite, not by rejection:** a
    444 on mismatch would take out the kubelet probe (which addresses the pod IP), the container's own
    health check and any operator reaching the stack by another name. Matching is an exact,
    case-insensitive map key rather than a regex — a regex needs its dots escaped to pin anything, and
    the escaped pattern is then what gets forwarded on the mismatch path, which is not a hostname.
    Empty (the default, and what every deploy artifact renders) forwards the request's own `Host`, so
    the chart's rendered manifests are byte-identical with the value unset.
  - **`isForwardingSafe` checked presence, not width** — `SPIRE_TRUSTED_PROXIES=0.0.0.0/0` started
    cleanly and re-opened everything the trust gate protects, which matters more now that a forged
    `Host` is one of the things that gate stops. Refused by prefix length, because `10.0.0.0/0` is
    just as wide as the two well-known spellings.
  - `deploy/e2e.sh`'s new redirect check prefix-matched the origin, so `http://localhost:34700.evil.example/...`
    passed — the same "does the expected string appear" shape as the nginx guard it was written
    alongside. It now compares the whole callback URL, anchors the extraction to `[?&]redirect_uri=`
    (`post_logout_redirect_uri` was also matching) and decodes lower-case percent escapes.
  - **The proxy buffer sizes are asserted by nothing, deliberately and now on the record** —
    reproducing them needs a real chunked session from a live IdP, which neither script has;
    `techdebt/global/4-3-proxy-buffer-sizing-is-unverified-by-any-check.md`.
- **The review output budget, and the ack threshold coupled to it (2026-08-28):** an attempt to run
  ADR-026 §9's evidence measurement — re-review real PRs with and without code context — found that
  the deployment could not review a real pull request at all, so the gate is **still unrun**. Four
  defects, each verified live before being fixed:
  - **A reasoning model spent its whole output budget thinking and returned nothing.**
    `DEFAULT_MAX_OUTPUT_TOKENS` was 4096 and bounds *thinking plus reply together*, so on a
    17k-input-token diff `claude-opus-5` and `claude-sonnet-5` each emitted exactly 4096 tokens and
    produced no parseable review — charged 18.6¢ and 11.4¢ respectively. A 1.9k-token diff used 2106
    by comparison, so the new 16384 is what a large diff needs rather than a guess; an operator who
    wants another number still sets `max_tokens` on their provider.
  - **Raising the cap only moved the failure onto a hardcoded 60s timeout** (`LangChain4jLlmProvider`,
    three call sites, not configurable). It is now `spire.llm.timeout-seconds`, default 180, carried
    on `LlmConfig` — the one field there that defaults, because it is an operational bound rather
    than something only the operator can know.
  - **That timeout equalled SmallRye's ack threshold, so a slow review killed the worker.** The
    `commands-in` channel fails when one record goes unacknowledged for longer than
    `throttled.unprocessed-record-max-age.ms`, whose default is *also* 60000: the slow call the LLM
    budget explicitly permitted was the call that stalled the consumer, and because the record was
    never acked it was **redelivered on every restart and stalled it again** — a poison pill that
    survived restarts and needed a manual `rpk group seek` to clear, while the worker logged nothing
    and the review sat in `reviewing`. The threshold is now 900000ms, and `LlmTimeoutBudget` **refuses
    to start** when it does not exceed what one command may spend on its model calls. ADR-019 makes
    that **two** calls per `GenerateReview` (reconcile then review), so a budget sized for one looks
    generous and still stalls. The check declares the SmallRye default itself, so deleting the line
    from `application.yml` is a refusal rather than a silent regression.
  - **A review that produced nothing was indistinguishable from a clean one.** Zero findings is what
    both write. `ReviewResult.degraded` (set by `FindingsParser` for an empty *or* unparseable
    response) now rides to the orchestrator, which notes it and persists `review_status.degraded`
    (**V35**) for a new `REVIEW_DEGRADED` attention row. Written on *every* outcome, not only when
    true, so a later good run clears it — the panel's contract is that fixing the cause removes the
    row, and a flag only ever set would have been its first permanently-lit one.

  Two things worth carrying forward. **Adding a component to a wire record silently drops it at every
  rebuild site**: both `ReviewWorker` sites re-listed components and still compiled, because the
  shorter convenience constructors stayed valid — hence `withTruncated`/`withFindings` withers, which
  enumerate the components once, next to the record. And **the contract snapshot did not notice the
  change at all**, exactly as `techdebt/spire-contract/3-2-…` predicts: `ReviewResult` is nested
  inside `ReviewGenerated`, and the golden never described its shape. Safe here (Jackson defaults a
  missing boolean to false, and Kafka retention is short per ADR-014), but approved by nothing.
  All six guards mutation-verified — break the production line, confirm exactly one test fails; the
  first attempt at the reconcile-path guard **passed against its own mutation** because
  `dropAnchorCollisions` returns early when no verdict is still open, so the test never reached the
  rebuild it was written to protect.

  **A four-lens review round then found five more defects in the fix itself**, each reproduced
  before being changed:
  - **The ack guard measured a quantity SmallRye does not measure.** A record's age is stamped when
    it is **polled**, not when processing starts, and the connector prefetches (`max.poll.records`
    500 over a queue factor of 2) — so a burst ages out however generous the threshold looks. The
    channel now pins both to 1 (the dispatcher is ordered and blocking, so prefetch only ever built
    a backlog) and the check *reads* them rather than assuming them. Its non-LLM allowance also had
    to rise 120s → 300s: the posting path is already permitted to sleep 180s backing off a
    rate-limited SCM, so the smaller allowance called a pairing safe that one throttled posting run
    outran unaided.
  - **The direct "the model hit its cap" signal was being thrown away.** `ChatResponse.finishReason()`
    returns `LENGTH` for exactly this condition, and the parser inferred it instead from a *total*
    parse failure. A response cut off **after** some complete findings still parses — so it reported
    a partial finding set and looked finished. Raising the output cap does not remove that case; it
    makes it the likely one, because a model with room to start answering is cut off part-way rather
    than before it begins. `Completion.outputCapped` carries it as a neutral boolean, since
    `spire-contract` is framework-free and every provider spells the fact differently.
  - **The degraded note never cleared.** The flag was written on every outcome so the attention row
    could clear; the note was not, so a clean round 2 left round 1's "this run reviewed nothing" on a
    row whose flag was now false and whose findings were populated — the two halves of one fact
    disagreeing, and the note is the half an operator reads.
  - **`REVIEW_DEGRADED` had no `status` predicate**, so it fired about a review being re-reviewed
    right now, doubled up with `REVIEW_FAILED` carrying stale advice, and told a `refused` run — which
    was never charged — that it had been.
  - **The reviews list still could not tell it from a clean pass**, which is the surface the symptom
    was observed on: the fix had reached the bell and the detail note only. `ReviewSummary.degraded`
    now drives a *no output* pill in `findCell` and joins the `needsAttention` predicate. Same class
    as the ADR-025 `refused` incident, minus its UI-union half — attention rows render generically
    from `code: string`, so the panel needed nothing.

  Two traps worth keeping. The timeout-less `clientFor` overload was invisible **because**
  `LlmConfig.DEFAULT_TIMEOUT` equals the shipped `spire.llm.timeout-seconds` default: a call site
  using the wrong one behaves identically on every deployment except the one that raised the timeout,
  which is the deployment that raised it because it needed to. It is deleted, and both `forCommand`
  paths are now tested against a budget that matches nothing else. And making the note always write
  turned an un-overridden `setNote` on a saga test fake into a live `DataSource` call — the exact
  shape that fake's own `recordCharges` comment already warned about.


  **Then run against real GitHub before merge, which found three more — every one of them in the UI,
  and none reachable from a test suite.** The headline fix was confirmed first: the same pull request
  that twice returned nothing now reviews at `out=5201` for two real findings, so the old 4096 cap was
  cutting it off about 1100 tokens short of an answer. The consumer also stayed Stable with lag 0 and
  an empty DLQ across several calls far longer than the old 60s ceiling — the workload that used to
  kill the channel. Forcing a real cut-off (a low `max_tokens` against a live model) then lit the whole
  chain: `finish_reason` → `outputCapped` → `degraded` → `V35` → note → attention row → list.
  - **The outcome badge still said "Passed", in green, beside "no output".** `outcomeBadge` keys on
    `findings === 0`, which is what a clean pass writes too. The most prominent cell on the row
    asserted a successful outcome for a review that never happened. The findings cell now renders
    `—` and the badge says *No result*, matching how `failed` / `cancelled` / `refused` already
    split that job between the two columns.
  - **The chip counts stopped adding up** — `Completed 32 + Needs attention 2` against 33 rows. Each
    count was its own predicate rather than `matchesChip`, so they drifted the moment a status
    stopped mapping to one chip. All five now derive from the filter itself. The invariant test
    written alongside caught a second, subtler one: `needsAttention` was ungated, so a review being
    re-reviewed *right now* was claimed by both Reviewing and Needs attention. It is gated on
    `completed`, mirroring what the `REVIEW_DEGRADED` query already had to do for the same reason.
  - **The detail page said "✓ clean — No issues found in this diff."** This is the `refused` incident
    exactly, recurring for its structural cause: `STATUS_EXPLANATIONS` is keyed by status, so it
    cannot see a condition that is not one — and the note explaining the run is rendered ONLY inside
    the branch that lookup selects, so it was written, stored, sent over the wire and shown nowhere.
    What made it invisible to `tsc` is worth keeping: the dashboard's `ReviewDetail` type DERIVES
    from its `ReviewSummary` type, while the Java side is two independent records — so adding the
    field to only one type-checks on both sides and arrives `undefined` at runtime, defaulting into
    the reassuring branch. **A type system asserting a relationship the wire does not have.**

  Also worth keeping for the runbook: the dev images BAKE their source, so `up -d` without `--build`
  silently runs the old tree — the first startup check passed against code that did not contain the
  guard being tested. And a hash-route navigation does not reload an SPA, so a screenshot after a
  redeploy can be reporting the previous bundle.

  Measured, not estimated: **1608 Java tests across 202 suites** (`testFast` 622/77 + `testServices`
  — gateway 73/11, orchestrator 705/89, worker 208/25); **396 `spire-ui` vitest tests across 52
  files**; `tsc --noEmit` silent.
- **Repository knowledge base rung 2 delivered (ADR-026 §7, 2026-08-29):** `worker.code_symbol` (V5)
  answers the question rung 1 structurally cannot — **what depends on this diff**, not only what it
  needs. Imports point one way, so call-site impact needs memory, and memory means a table. Every file
  a review reads has its declared and referenced identifiers recorded, so the index grows toward the
  actively-changing part of the repository and never crawls.

  **Built on operator judgement, with the §9 gate not cleared** — recorded in ADR-026 rather than left
  as a contradiction between doc and code. The reasoning holds better than the gate's framing allowed:
  rung 1's value needed an operator to judge whether findings improved, which model variance swamped,
  while rung 2's core claim is a fact. `callersOf` either names files that really reference a symbol or
  it does not. What stays unproven is the downstream claim that a cited caller makes a review better.

  **Verified deterministically against this repository, no LLM involved.** One real review of PR #38
  populated 679 rows over 10 files (122 declared symbols, 319 referenced). Asked for the callers of
  `authEnabled`, the index named six files; every one genuinely contains it — **precision 6/6, zero
  false positives**. The repository actually holds thirteen, so **recall was 46% after a single**
  **review**, which is the design behaving as specified rather than a defect: the index only knows what
  reviews have read, and recall grows with traffic. It is also why every citation is framed as *"a known
  caller … others may exist"* — seven real callers were genuinely absent, so an item reading as *"the*
  *callers"* would have been a fabrication about completeness.

  **The index is a hint, never an answer**, and that is what removes staleness as a category rather
  than managing it: `callersOf` returns candidates, each is re-fetched at the review commit and the
  reference confirmed before anything is quoted. There is no invalidation pass, and `last_seen_commit`
  is compared against nothing — a read that filtered on it would have reintroduced exactly what the
  design avoids. Structure only (identifiers and paths, never a line of source), so ADR-011 needs no
  carve-out and the table stays unencrypted and therefore queryable — the same split `review_finding`
  already makes between its location columns and its message. A null index is rung 1 exactly.

  **Three things live scanning exposed that diff-line scanning never had to face.** A caller snippet
  cannot reuse `SnippetExtractor`, which finds a *declaration* — a caller by definition only *uses* the
  symbol, so every caller would have been silently dropped as unconfirmed. Whole files need block
  comments stripped, or every javadoc sentence enters the index as a reference. And the TypeScript
  keyword set was too small: a first live run put `string`, `void` and `as` among the most-referenced
  "symbols", which is expensive noise because a symbol referenced everywhere fills the candidate cap and
  crowds out the domain names the index exists for.

  **A mutation caught a vacuous test written minutes earlier.** "Does not cite a candidate whose
  reference is gone" passed with the confirmation check *deleted*, because when the symbol is absent
  entirely the snippet extractor fails too — two guards covering one case, so neither was proven. The
  discriminating case is a symbol still present but no longer a reference (mentioned only in a comment),
  which confirmation rejects and text-matching does not.

  **Reviewed on four lenses and hardened (2026-08-29).** Two defects were live, and both were the
  same shape — a scan written for *diff lines* meeting a *whole file*:
  - **The index recorded almost no callers.** `JavaLanguageSupport` excluded imported names from a
    file's references, reasoning that an import says what a file *could* use. To call
    `Pricer.chargeFor()` a file must import `Pricer` — so the filter removed the name precisely from
    the files that are callers, and `callersOf("Pricer")` returned nothing. The whole feature was
    inert while every test stayed green, because no test crossed the seam from *scanning* to
    *retrieving*. `SymbolIndexSeamTest` is that test, and it fails without the fix.
  - **Two regexes were quadratic on a file a pull request author chooses.** A reluctant
    `/\*.*?\*/` over a file with no closing delimiter measured **21.6s at 96 KB**, and a
    member-declaration pattern whose reluctant span overlapped its own capture class measured
    **28.2s at 32 KB** — on the four-thread fan-out pool whose 20s timeout does not interrupt, so
    one pull request stalled the context stage for every review. Replaced by `SourceText`: index
    scans, no backtracking, plus a 256 KB skip.

  Everything else the review surfaced is a bound that did not exist. Each costs recall only, and the
  three worth knowing are the ones no obvious reading catches: **confirmation fetches** (20/review)
  bound the work *between* an index read and a citation, which neither the read cap nor the citation
  cap touches — a common identifier otherwise spent one content GET per candidate against the SCM
  rate limit every adapter shares; **files recorded** (100/review) is what makes the per-file row cap
  mean anything, since a thousand-file pull request wrote that cap a thousand times in one pass; and
  **caller snippets are trimmed against the same `MAX_SNIPPETS` total as definitions**, because that
  number is derived from the `{{code_context}}` slot's token budget, so appending to a full list
  overflows the very slot the cap protects — silently, by tail-clipping, dropping the callers just
  appended. Also: the per-file row budget is now **per role**, since spending it DEFINES-first
  starved the only role `callersOf` reads (a file declaring 400 symbols wrote zero reference rows and
  could never be a candidate — and large files are the likeliest callers); a **confirmed caller is
  re-recorded**, because the write phase runs before the caller phase and so could only ever record
  files fetched *before* confirmation, leaving the rows a review just proved correct the first the
  retention sweep deleted; the index key carries the **platform** (`scmType:workspace/slug`), the
  collision this project has already been bitten by twice; and `SPIRE_SYMBOL_INDEX_ENABLED=false`
  degrades to rung 1 exactly, which a feature shipping on an override with its first persistent store
  ought to have.

  **Two lessons about the tests themselves, both found by mutation rather than by reading.**
  `symbolsIn` subtracts a file's own declarations from its references, so a file can never confirm as
  a caller of a symbol it declares — which made the self-caller test vacuous in its obvious
  one-file form: it held with the skip set deleted. Only a *second* changed file that genuinely calls
  the symbol exercises it. And the dedup test needed a file that is really both — resolved through an
  import (rung 1) *and* named by the index (rung 2) — since a fixture with no imports resolves no
  definitions, so there was nothing for a caller to duplicate. Every guard added here was
  mutation-verified: break the production line, confirm exactly the intended test fails.

  Measured, not estimated: **1658 Java tests across 207 suites** (`testFast` 657/80 + `testServices`
  — gateway 73/11, orchestrator 705/89, worker 223/27); `spire-ui` untouched.
- **P4 delivered — learned memory and review analytics (ADR-027, 2026-08-29):** the roadmap scheduled
  P4 on the assumption that a corpus of accepted and rejected findings existed to learn from.
  **It did not, in two layers.** `DATA-MODEL.md` had specified `review_finding` since the beginning —
  *"persisted for dashboard / analytics / memory"* — and no migration ever created it; ADR-026 and
  `V5__code_symbol.sql` both cited it as an existing precedent for the coordinates-clear/
  content-encrypted split. And the findings themselves were being **discarded continuously**: the
  persisted domain stream carries `ReviewOutcomeRecorded(commit, findingsCount, summaryDigest)` — a
  count and a digest — while the findings ride inline on integration events under ADR-014's short bus
  retention, and `review_status.posted_findings_json` holds one overwritten round. That is ADR-011
  working exactly as designed; nobody had drawn the consequence. (A third, smaller find:
  `projection_checkpoint` is declared in V1 and referenced by zero Java, so the read model's
  "rebuildable" is an intention rather than a mechanism. Recorded, not built — a replay could not
  have recovered historical findings anyway, since the log never carried them.)

  **`review_finding` (V36) is the durable record**, one row per finding per round, with no backfill —
  the corpus accrues from here, the same honest shape as the symbol index, and a salvage from
  `posted_findings_json` would have produced exactly one unrepresentative round per review with no
  verdicts. `Finding` gains a **nullable, closed `category`**: closed because free-text categories
  from a model produce a long tail of near-duplicate labels that group nothing, nullable because a
  customized `REVIEW` template (E16) never asks for it. An unrecognised label parses to **null, not
  `OTHER`** — `OTHER` is an answer the model gave, an unparseable label is unknown.

  **Three write rules are not the obvious ones, and each obvious version fails silently.**
  - **Verdicts do not judge the previous round.** `priorRun` is built from the carried-forward OPEN
    set (V20), spanning every earlier round, so a finding raised in round 1 and fixed in round 4 still
    has its row at round 1. A `round - 1` rule updates round 3, matches nothing, and throws nothing —
    a missed `UPDATE` affects zero rows. "Median rounds to resolved" and every dismissal rate would
    have been quietly, systematically wrong. Matching is the newest **not-yet-judged** row for the
    location across all rounds, preferring the verdict's own thread ref.
  - **Thread-ref attachment is not scoped to a round**, because a push between generation and posting
    appends a new `ReviewRequested` and the current round has already moved on.
  - **Idempotency is delete-then-insert, not a unique key.** A redelivered `ReviewGenerated` re-runs
    the handler inside the `isReviewing` window — the one the V30 double-charge lived in — and a
    unique key cannot help: `category` is nullable and Postgres treats NULLs as distinct, so it would
    fail on exactly the uncategorized rows while also dropping two legitimate findings of one category
    on one line. (Verified against the deployment's own Postgres 18.4 before the design changed.)

  **Analytics (FR-11) ships with the projection, not after it** — reading a projection back is the
  only way to tell a correct one from a wrong one, which is ADR-023's sequence exactly. A dismissal
  rate is **null rather than 0** until something has been judged: zero asserts "this team dismisses
  nothing", which is a claim about them. **Per-author is self-visible** and its authorization is
  row-level, so it lives in code — `@RolesAllowed` cannot express "a viewer may read their own row" —
  keyed on `(provider_type, author_id)` because the same id on two SCMs is two unrelated people.
  `operator_identity` (V37) is **admin-managed and never inferred**: matching an OIDC username against
  an SCM handle would, on a coincidental match, show one person another person's performance data with
  nothing on screen looking wrong. `/api/me` gained a `subject` so an admin has a value to link.

  **Learned memory (FR-10) filters after generation and counts what it removed** (`learned_preference`,
  V38). Prompt injection was rejected: it might produce better findings rather than merely fewer, but
  nothing can tell whether the model honoured the instruction, and a finding it silently skipped leaves
  no trace — the shape of both the circuit breaker recording a failed future as a success and ADR-023's
  `0` that meant *unknown*. The count appears on the pull request and the dashboard, suppressed rows
  stay in `review_finding` naming the preference that hid them, and revoking restores them next review.
  `PathGlobs` is a **fixed ladder** rather than judgement, because "a rejected proposal is not
  regenerated" depends on group identity being recognisable tomorrow.

  **Two lessons from the round itself.** An adversarial spec review (fable-5) checked seven claims the
  spec made about the codebase — all seven held — and then found the spec's claims about what the
  *pipeline produces* were wrong: three exit criteria asserted the impossible, since observe mode never
  starts the pipeline, a refused review stops before `GenerateReview`, and anchor collisions are dropped
  in the worker before the event is emitted. And **the contract snapshot demonstrated both halves of
  `techdebt/spire-contract/3-2` in one milestone**: it caught `PostComments.suppressedCount` (a
  top-level component) and passed `Finding.category` in silence (nested inside `ReviewResult`). The
  spec had predicted the opposite for the first of those and is corrected.

  Three tests were found vacuous by mutation and rewritten: a verdict-redelivery case that held with
  its guard deleted because the newest row was also the unjudged one, and two preference-state cases
  that could not fail because the upsert never writes `state` — the guard actually protects the
  *evidence* on a decided row, which is what the replacement asserts.

  **Reviewed on four lenses, and the two worst defects were in the new code (2026-08-29).** Both
  were silent, and both were about ORDER rather than logic — the class this feature was designed to
  avoid, arriving in its own implementation.
  - **A hidden finding was hidden forever.** The suppression filter ran eleven lines after
    `recordOpenFindings`, so a suppressed finding entered the carry-forward, became the next round's
    `PriorRun`, and the worker turned it into the review prompt's EXCLUSION list — telling the model
    never to raise it again. Revoking the preference could not restore it, because the filter had
    nothing left to un-hide. That is exactly the property ADR-027 names as the reason a counted
    filter beats prompt injection, and four places promised it in prose while the code did the
    opposite. `LearnedMemoryTest.revokingStopsTheHidingOnTheNextReview` passed throughout, because a
    unit test of the filter cannot see the seam; the fix is a saga-level test.
  - **A read failure would have deleted history.** `ReviewRuns.currentRun` answers `FIRST_RUN` when
    it cannot read — right for the ledger, where a charge under run 1 is harmless and refusing loses
    money. Wrong for a round-KEYED write: `recordGenerated` replaces every row for
    `(review_id, round)`, so a transient fault during round 5 resolved to 1, deleted round 1's real
    rows, and filed round 5's findings there. The `round <= 0` guard was unreachable from production,
    so the test covering it tested nothing. `roundOrUnknown` returns a sentinel instead.

  Eight more, each verified before being changed: a preference could hide a **SECURITY** finding and
  the evidence for it is **manufacturable** (an `ACKNOWLEDGED` verdict comes from the model reading
  the author's own reply, so ten "won't fix" answers on one PR qualified a group — now a
  never-suppressed floor enforced at both ends, plus a two-review minimum shown on the card); the
  Memory screen showed **"threshold: 0 findings, 0% dismissed"** because the thresholds were read as
  FIELDS off an `@ApplicationScoped` bean and a CDI proxy delegates methods, not fields; **"median
  rounds to fix" was the median round RAISED** (`ORDER BY round`), so it read 1.0 forever on a
  healthy repository — V39 records `verdict_round`; `markSuppressed` **stamped every row on the**
  **line**; `/finding` findings **never entered the corpus** (`recordConversationFinding` had zero
  callers, so the `origin='conversation'` V36 documents described rows that could not exist); the PR
  comment **pointed at a page that does not exist**; and identity resolution leaned on an **internal**
  **Quarkus class**, whose silent failure would key analytics on a reassignable username.

  **One trap recurred four times in this milestone**, which is worth more than any single fix: an
  un-overridden method on a saga test fake opens a real database connection from a plain unit test.
  `roundOrUnknown`, `markSuppressed`, `recordVerdicts` and `recordConversationFinding` each hit it.
  The lesson was already recorded for `setNote` and `recordCharges`; the fakes now override every
  method the new paths reach, deliberately and with a comment saying why.

  **Every finding was closed in-round, including the ones a first pass had deferred.** Two of those
  were the sharpest remaining edges, and both only reachable on a REDELIVERY — which is why an
  ordinary run never showed them:
  - **A verdict could land on the finding its own event had just inserted.** The thread rule could not
    tell "no such thread" from "that thread is already judged" — an `UPDATE` touching no rows cannot
    say why — so a redelivered batch fell past a settled thread into the location rule and stamped the
    current round's fresh finding with an old verdict. A stray `ACKNOWLEDGED` then counts as a
    dismissal in the proposal scan, the number deciding whether the reviewer starts hiding findings.
    Verdicts are now bounded to earlier rounds, and the thread path probes and reads the verdict.
  - **A redelivered `CommentsPosted` stamped the wrong row.** That handler has no idempotency guard,
    and "newest row still awaiting a ref" is not stable across two deliveries: once the posted row is
    stamped it stops being a candidate, so the second delivery walked down onto an earlier round's
    never-posted finding — falsifying that fact AND handing the verdict rule a ref pointing at the
    wrong finding. A row already carrying the ref now wins over the newest unattached one.

  **Both needed their tests sharpened twice**, and the reason generalises: a first version of each
  passed with the guard deleted. The verdict test used round 2, where the round bound alone already
  excluded the row, so it proved the bound rather than the probe — round 3 separates them. The
  thread-ref test had the posted row as the newest one, where `ORDER BY id DESC` picks it anyway;
  the discriminating case needs the EARLIER round to be the posted one.

  Also closed rather than carried: a database outage reported itself as "your identity is not
  linked" (sending an operator to request a mapping they already had — authorization still fails
  closed, but the READ now reports the fault); the JWT identity branch was untested because
  `@TestSecurity` yields a `QuarkusPrincipal`, so only the fallback ever ran; `/rescan` was an
  unbounded aggregate; the analytics arithmetic had no test of its own; and the size and parameter
  rules — verdict logic to `FindingVerdicts`, suppression to `FindingSuppressions`, plumbing to
  `FindingRows`, two parameter objects, SQL lifted to constants.

  **Checking the shipped code against the spec's own exit criteria then found three gaps — and one
  of them was a defect that made the feature inert.** `PreferenceProposals.scan()` was package-private
  with a javadoc saying "so a test can drive it", and nothing did: everything deciding WHICH groups
  become proposals lives in its SQL, and none of it was exercised. Driving it end to end showed the
  distinct-review floor counted `count(DISTINCT review_id)` per PATH and then took a `Math.max` across
  the paths a glob covers. A glob usually covers many paths that each appear in one pull request, so
  the answer was 1, the `reviews >= 2` floor never held, and **no proposal would ever have been
  generated on a real corpus.** Learned memory would have looked installed and quietly done nothing —
  the exact failure shape this feature was designed to avoid, one level up. The union of the actual
  ids is the only number the floor is about.

  The other two were coverage, not behaviour: "a rejected proposal does not reappear" was asserted
  against the upsert rather than **across two consecutive scans**, which is where the guarantee
  actually rests (it depends on `path_glob` being derived identically each night); and the dashboard's
  suppression tile was unasserted while the summary comment's count was.

  Measured, not estimated: **1732 Java tests across 217 suites** (`testFast` 666/81 + `testServices` —
  gateway 73/11, orchestrator 767/98, worker 226/27); **415 `spire-ui` vitest tests across 55 files**;
  `tsc --noEmit` silent.
- **The Mode G runbook is now a job (`spire-e2e`, 2026-08-30):** the S1–S11 parity script runs
  unattended against a **real containerised GitLab**, closing the gap that every automated test below
  the SCM boundary ran against WireMock — which is *our belief about the API*, authored by whoever
  held the wrong model of it. GitLab is the only one of the three providers this is possible for, and
  the reason is worth recording so nobody retries it: GitHub Enterprise Server is a licensed appliance
  VM, and the self-hostable Bitbucket is **Data Center**, whose `/rest/api/1.0` is a *different API
  family* from the Cloud `/2.0` our adapter targets — self-hosting it would exercise an adapter we do
  not ship. Gitea/Forgejo are a trap for the same reason one level down: GitHub-shaped, and divergent
  in exactly the places this project has been bitten. GitHub and Bitbucket stay on the manual runbook.
  New third CI tier `testE2e` (nightly, never the PR path) beside `testFast`/`testServices`; the split
  is by what a module's tests **own**, since a service test boots what it talks to while an e2e test is
  handed a running stack. `deploy/compose.e2e.yml` adds `gitlab-ce` + a WireMock LLM to the packaged
  stack under **its own compose project**, because compose treats a same-named project as the same
  stack and would otherwise reconfigure a developer's running deployment underneath them.
  - **Everything is on one Docker network, which is what removes the tunnel** — GitLab POSTs straight
    at `ui:8080/webhooks/gitlab/{key}`. Inbound reach to an ephemeral runner is the single reason the
    other two tiers cannot be automated this way.
  - **The mock is steered by the fixture repository, not by reconfiguration.** It tells the three call
    kinds apart by `PromptCatalog.lockedSystemSuffix` — chosen because it is *locked*, so a per-repo
    prompt override (a supported feature) cannot break the suite — and a defect marker counts only on
    an **added** line. Two shapes matter and differ: the review prompt renders `<lineNumber> +content`
    (`DiffRenderer`), while the reconcile prompt carries a **raw** unified diff, because
    `ReviewWorker.reconcile` passes the incremental compare through unrendered. A pattern written for
    one matches nothing in the other, and the mock then answers with a fallback that reads exactly
    like "nothing was fixed". The fallback verdict is `UNCHANGED`, never `RESOLVED`: a `/review` re-run
    happens on the *same commit*, and while it said resolved it closed every finding and posted
    "Fixed in `<sha>`" against untouched code.
  - **S9b is the load-bearing assertion.** Asserting that *untouched* findings stay `UNCHANGED` proves
    nothing — when the incremental diff parses to zero files every file reads as untouched, so they
    still read `UNCHANGED`. Only a **touched-but-unfixed** finding surviving as `STILL_OPEN` can fail
    under that regression, which is the one that made ADR-019 inert on GitLab alone. Mutation-verified,
    as were the added-lines-only rule and the tier guard.
  - **The rename question is settled.** `SMOKE-TEST.md` called finding-identity churn a known
    limitation and cited a `techdebt/` entry that does not exist, while `CLAUDE.md` recorded a pass
    where a 100%-similarity rename did *not* churn. `RenameTest` decides it against a real GitLab —
    findings follow the file, nothing reports `SUPERSEDED`, nothing returns as new — and the runbook
    is corrected in place.
  - **Six defects the existing suite could not see**, each fixed: adding a module to
    `settings.gradle.kts` broke **every production image build** (the `Dockerfile` names each module by
    hand for its dependency layer; now guarded both ways by `ImageBuildSeesEveryModuleTest`); Java's
    `HttpClient` opens a plaintext origin with an h2c upgrade that nginx does not answer, so every
    proxied call hung its full 60s while curl returned in 60ms; `grafana['enable']` was dropped from
    Omnibus in 16.3 and an unknown key *aborts* reconfigure, restart-looping the container with no
    symptom outside its own logs; GitLab's health endpoints are restricted to `monitoring_whitelist`
    so `/-/readiness` answers 404 from the host whether it is up or not; GitLab's root seeding did not
    run and left an instance with **zero users** that serves every page normally; and a duplicate
    registry name reaches the client as a bare **500** rather than a 409 (the class already tracked in
    `techdebt/spire-orchestrator/3-3-…`).
  - **One scenario is disabled with an UNEXPLAINED failure, and the first explanation was wrong.** The
    code-context probes fail against the containerised GitLab: the provider runs, extracts identifiers,
    and resolves none (`Context resolution for CODE: extracted=17 resolved=0`), leaving
    `worker.context_blob` empty. Nothing throws, because context providers fail soft — so a failing
    provider and a pull request with genuinely no context are indistinguishable, which is the
    operator-facing risk that outlives the specific bug. Filed as
    `techdebt/global/3-3-code-context-resolves-nothing-in-the-e2e-stack.md` with the reproduction.
    The first diagnosis — that `PinnedJsonClient`'s SSRF guard refuses site-local addresses on every
    request — is **false**: `isPrivateAddress` is reachable only from `requireSafeRedirectTarget`,
    which runs only on a 3xx and exempts same-host targets, and its javadoc says outright that dev/test
    run against localhost. It reached five documents before anyone read the guard, and a four-lens
    review did not uniformly catch it (the security lens called the diagnosis accurate; the QA lens
    read the code and found it unreachable) — **agents agreeing is not evidence**. Separately, an
    earlier version of those probes **passed for the wrong reason**: the definition sat inside the
    merge request's own diff, so its body reached the model whether or not anything retrieved it.
    Moving it to the target branch is what made the assertion real.

  Measured, not estimated: **1735 Java tests across 218 suites** on the PR path (`testFast` 669/82 +
  `testServices` — gateway 73/11, orchestrator 767/98, worker 226/27), plus the new nightly tier
  **`testE2e` — 44 tests across 9 suites, 2 skipped**, which is the whole S1–S11 chain, the rename
  scenario, the mock's own contract and the harness's self-tests. Verified on a GitHub runner as well
  as locally (run 33341378597): identical counts, 16m41s including a cold GitLab boot, so nothing was
  passing by accident on one machine. `spire-ui` untouched.
- **Operator SCM sign-in, and the P4 dashboard screens fixed (ADR-028, 2026-08-30):** the P4 screens
  were checked on a live stack and five defects came back, three of them the same shape as failures
  this project has already paid for.
  - **Four screens rendered edge-to-edge and unstyled.** They used `tiles`, `tile-value`,
    `plain-list`, `pref-card`, `row-actions`, `form-row`, `table` and `error` — an invented
    vocabulary `index.css` has never defined — so the markup fell back to browser defaults: stat
    values ran together as `0Findings`, tables had no borders, a form was raw inputs on one line.
    Page padding lives on the `.content` wrapper every screen supplies for itself, and these four
    supplied none. Nothing caught it because the UI tests assert text and behaviour, which is
    normally the right instinct; it left nothing verifying the styles existed at all.
    `styles.contract.test.ts` closes that: every class a component asks for must be one the
    stylesheet defines. It reads `src/` with `node:fs`, **not** Vite's `?raw` import, which returns an
    EMPTY string for a stylesheet under vitest — the first version of the guard passed while reading
    nothing, so its first assertion is now that it read something. It also found three orphans
    predating P4, `pill--warn` among them: the "No result" badge added so a degraded review is not
    shown as a pass had been rendering as a plain grey pill since it shipped.
  - **The topbar named the wrong screen on all four**, from a nested ternary whose last branch was
    `'Reviews'` — an unhandled case defaulting into a branch that names a REAL screen, the ADR-025
    `refused` shape once more. Now a prefix table, and an unclaimed path gets a neutral word.
  - **The rail lit two entries at once.** Reviews was styled as "not settings", right while the rail
    had two sections and silently wrong the moment Analytics arrived. It now tests for what it owns.
  - **The route test that should have caught the padding already existed and was vacuous twice
    over.** Its `ROUTES` list was never extended to the four new routes; and for the eight admin
    routes the assertion was satisfied by `RequireRole`'s own `.content` skeleton, because that guard
    calls `useMe()` a SECOND time and the hook holds no cache — so it passed whatever the screen
    rendered. Both fixed, mutation-verified on all three files.
  - **Operators could not be used without a database.** The form asked an admin to TYPE an OIDC
    subject and a stable provider id — two values the product displays nowhere, while both had
    already been recorded by ordinary use.

  **The mapping is now proved, not asserted (ADR-028).** ADR-027 refused to INFER the operator↔SCM
  link because a coincidental username match shows one person another person's performance data with
  nothing on screen looking wrong. That holds; what it left unexamined is that an admin's assertion
  cannot be checked either. The bot's API token cannot help — it proves the BOT's identity, and can
  confirm a handle exists without saying the human at the browser is that handle. So an operator
  signs into the platform and the platform answers. New credential-free SPI port `OperatorOAuth`
  implemented by all three SCM adapters; `scm_oauth_app` + `oauth_connect_state` (V40),
  `operator_seen` (V41); `OperatorConnects` is the composition root and the one new `spire-arch`
  allowlist entry. The shared exchange lives once in `spire-http` (`FormTokenClient`), refuses
  redirects rather than following them, refuses plaintext off the local machine, and never repeats a
  response body — an OAuth error echoes back what was sent, and on that path one of those values is
  the client secret. Four details worth keeping: **identity comes from each adapter's existing
  `whoami()`**, so the stored id is the same id the ingress records as a pull request's author (a
  link to any other spelling matches no rows and looks exactly like having done nothing); **the
  access token is used once and discarded**, so nothing durable here is a credential; **the state is
  consumed, not checked**, and carries the subject it was issued to, because the attack is a crafted
  callback URL that links the sender's account to whoever clicks it; and **a self-hosted API base is
  derived from the sign-in base, never from the hosted default** — falling back would identify a
  self-managed operator against whoever holds their name on the public service, with the sign-in
  itself having succeeded. A 200 carrying `error` instead of `access_token` is the failure that would
  otherwise sign somebody in as nobody; OAuth providers answer a rejected code exactly that way.
  The admin form stays as the repair path, both ends now picked from recorded values.
  Runbook: SMOKE-TEST **Mode P**.

  Measured, not estimated: **1782 Java tests across 225 suites** (`testFast` + `testServices`; the
  nightly `testE2e` tier is separate); **457 `spire-ui` vitest tests across 59 files**;
  `tsc --noEmit` silent.
- **Software factory M0 — the walking skeleton — delivered (ADR-029..ADR-039, 2026-09-02, PR #95):**
  `POST /api/runs` → `cs.run-commands` → `spire-run-worker` → a three-container run unit on Docker
  (init clones with the read credential, the agent runs the harness with the model key and no git
  token, the publisher holds the write token and never the workspace) → bundles on `/handoff` →
  the push gate → a branch on the real remote authored by the machine account; a run touching a
  CI file is refused at the gate and raises `RUN_PUSH_GATE_REFUSED`. Seven new modules
  (`spire-harness`, `spire-harness-codex`, `spire-workspace`, `spire-runtime`,
  `spire-runtime-docker` Apache; `spire-publisher`, `spire-run-worker` FSL), migrations V42–V49
  (`llm_charge` neutral subject, `factory_run`, `scm_provider.role`, the attention acknowledgement),
  the FACTORY/REVIEWER split on every provider lookup, both credentials Tink-wrapped on the bus
  with AAD bound to run and slot, the neutrality scan widened to harness and runtime names, and
  the two images (`deploy/agent/codex`, `spire-publisher/Dockerfile`). **Both exit criteria are
  proven by `M0WalkingSkeletonTest`** against real containers — the publisher image built from
  this repository, the reference agent entrypoint with a shell script standing in for the model,
  and a self-built smart-HTTP git origin — and by runbook **Mode Q** against a real forge with
  Codex. `docs/factory/ROADMAP.md` records what the build taught that the design had wrong; the
  three most expensive to rediscover: the runtime never fed the prompt on stdin (Codex declares
  stdin delivery and would have started on an empty prompt — a script-harness test can never
  notice, so the entrypoint hands `SPIRE_PROMPT` over from a file outside the tree), the publisher
  was SIGTERMed the instant the agent exited (`docker stop`'s grace period read as a drain window,
  so every runtime-driven run reported nothing while the hand-driven unit pushed — exit code 143 on
  the preserved unit was the tell), and a 12-argument convenience constructor stored every FACTORY
  registration made through REST as REVIEWER, which handed the review pipeline the push token and
  made the endpoint answer 409 forever. Each task was four-lens reviewed and mutation-verified;
  the round-1 findings not closed in-round are filed under `techdebt/spire-run-worker/`,
  `techdebt/spire-publisher/` and `techdebt/spire-orchestrator/` (watchdog, cancel, refusal
  stopping the agent, run charges — the M1 items by the plan). A second four-lens round over the
  fix batch found the round's own regressions — a `PUT` without a `role` demoted a FACTORY provider
  back to reviewer (the dashboard's edit form sends none), the wall-clock path SIGKILLed the
  publisher one line before the drain window the first round had just given it, and a
  `DISPATCH_FAILED` row could never be corrected by the real result — all closed with
  discriminating tests, and the review-state file `.claude/reviews/global/software-factory.md`
  records every finding's disposition. A forced third round, under the HIGH-or-concrete-bug rule,
  found the reader "cancel" after a throwing salvage did not cancel — `CompletableFuture.cancel`
  documents its flag as having no effect, so each reader kept blocking on a preserved container's
  follow stream, a virtual thread and a daemon connection each, until process exit (now
  `ExecutorService` futures whose `cancel(true)` interrupts, and a runtime that closes the log
  callback on interrupt); a never-acknowledged dispatch re-armed with the RETRY's parameters while
  the first command may be the one running (identical request only, a differing retry is a 409);
  and the ack budget missing the publisher drain the previous commit had raised 30s → 300s. All
  closed in-round. Measured, not estimated: **2069 Java tests across 257
  suites** (`testFast` 857/100 + `testServices` — gateway 73/11, orchestrator 818/105,
  review-worker 226/27, run-worker 80/12 incl. the M0 walking skeleton, runtime-docker 15/2);
  `spire-ui` untouched. The two images are not on GHCR and `spire-run-worker` is not in
  `deploy/` yet — packaging follows M1, and the runbook builds both locally.
- **Software factory M1 in progress (2026-09-02, PR #96):** the lifecycle milestone — a run that
  meets a hostile world behaves correctly. Plan with per-task test scenarios in
  `docs/superpowers/plans/2026-09-02-factory-m1-lifecycle.md`. Delivered so far:
  - **Docker-driving test tasks hold a lock, one at a time.** `spire-runtime-docker`,
    `spire-run-worker` and `spire-e2e` all create and destroy containers on the one daemon, and
    `org.gradle.parallel=true` let two of them meet there — `DockerRunRuntimeIT` failed two cases
    whose symptoms ("no such container", a destroy that removed nothing) impersonate the exact
    defects that runtime exists to prevent, while passing 15/15 alone. A shared build service with
    `maxParallelUsages = 1` serialises them; the other service modules stay parallel, which is why
    this is a service and not `org.gradle.parallel=false`. `DockerTestsAreSerialisedTest` **derives**
    the module list by scanning test sources rather than trusting a declaration.
  - **A failed run carries a cause from a closed set (FR-F9).** `RunFailureCause` is the wire
    vocabulary and owns the aliases translating each producer's older words into it — three
    vocabularies used to reach the wire agreeing only partly, one of them an arbitrary string from
    the publisher's JSON, landing in an unconstrained `VARCHAR(32)`. Enforced twice: the application
    normalises on the way in, `V46` refuses whatever escaped, and a test binds the enum to that
    CHECK so the two cannot drift. Parsing is lenient though the set is closed — an unknown value
    becomes `UNCLASSIFIED` rather than throwing, because a classification failure must never become
    a second failure after the model is paid for.
  - **Retryability is a property of the cause, not the call site.** Every publisher failure was
    reported retryable, so a run refused for a reason that refuses it identically was retried at the
    price of another agent run. `RunFailures` is the one collaborator the launcher and the dispatcher
    both build failures through, which is also what makes the credential scrub unbypassable.
  - **A run that delivered nothing has its own terminal status** (`delivered_nothing`, V47) rather
    than `succeeded` with no ref — the same call already made for `push_gate_refused`.
  - Four migrations' worth of vocabulary lives in `V46`/`V47`; the factory set is now V42–V53.
  - **The run event stream (`cs.run-events`, `run_event`, V48).** The agent's own output
    reaches an operator live over `/api/ws/runs/transcript`, encrypted at rest with the
    run as AAD and swept on a TTL — high-volume by design, so it is bounded rather than durable
    (ADR-034); a run's outcome lives in `factory_run` and `llm_charge` and outlives it.
  - **Salvage before teardown (V49).** A unit is finalized before it is destroyed, and a failed
    salvage BLOCKS teardown so the evidence survives. A run that delivered but never finished has
    its own status rather than being labelled a clean success.
  - **A run writes to the charge ledger (V42).** `llm_charge` gained a neutral subject, so
    the ADR-025 spend gate — which reads that table with no subject filter — finally sees factory
    spend. Before this the cap was structurally inert for runs. Unknown usage stays UNKNOWN and is
    never coerced to a priced zero.
  - **`run_lease` with owner, heartbeat and the sandbox's identity (V45).** A restarted
    worker recovers by discovery, not by memory; the lease is what names the unit a heartbeat
    belongs to. Taken BEFORE the unit is created, deliberately.
  - **The orphan watchdog.** A sandbox whose lease has gone stale is reclaimed on a timer, because
    an abandoned one holds the model key and the SCM token until something removes it. It refuses
    to destroy a unit it could not report on.
  - **`cs.run-control`, and a cancel that cancels.** Control rides its OWN topic: the
    command channel is ordered and blocking for the run's whole duration, so a cancel delivered
    there would be read only once the run it cancels had finished. Steer is refused where the
    harness does not declare it, rather than silently dropped.
  - **Idempotent dispatch (V50, V51).** The intent is journalled before dispatch and ambiguity
    fails CLOSED: an unacknowledged send says nothing about whether the record landed, so the run
    enters `dispatch_uncertain` and an operator resolves it, rather than being retried
    into a second paid agent.
  - **The harness credential pool (V52).** A run calls the model with the factory's OWN keys, never
    the reviewer's — one exfiltration must not disable reviews and runs together. Least-rested
    rotation, and two exhaustion states kept apart because a rate limit is a promise and a
    rejection is an answer. **Both are entered by an operator: nothing in the pipeline reports
    either yet**, guarded by `CredentialRefusalHasNoProducerTest` and tracked in
    `docs/UNVERIFIED.md` §A1–A2.
  - **The corporate run-unit environment (FR-F14).** A CA bundle and proxy variables injected into
    every container at run time, and a private-registry credential for the image pull, none of it
    baked into an image. The bundle and proxy live on `RunUnitSpec` rather than on each
    `ContainerSpec`, so "every container of the unit" is structural and no arm can apply them to two
    parts of three; the registry credential goes the other way, onto the RUNTIME, because everything
    on a spec reaches a container where `docker inspect` prints it and the agent reads its own
    environment. `HostMount` has no `readOnly` component at all — a host bind reaches the machine the
    worker runs on, so a writable one is not expressible rather than merely defaulted.
    **What the first version got wrong is the part worth keeping.** It set `SSL_CERT_FILE`,
    `GIT_SSL_CAINFO` and `NODE_EXTRA_CA_CERTS` and stopped — three names covering OpenSSL, the git
    binary and Node, which is the AGENT's world. The init clone and the publisher are neither: they
    are a JVM running JGit, which reads the JDK trust store and `ProxySelector` and contains zero
    references to any of those names (measured against the jar). So behind a TLS-inspecting proxy the
    clone failed at the forge and the push failed at the forge while three documents said the
    opposite, and the integration test could not see it because it `cat`s the mounted file — proving
    the bind and saying nothing about trust. `CorporateTransport` now builds an `SSLContext` from the
    PEM and a `ProxySelector`/`Authenticator` from the proxy, called by both entry points, and the
    test stands up a real TLS server behind a private CA and asserts the handshake FAILS before and
    SUCCEEDS after. Four more of the same shape: a relative bundle path passed the startup refusal
    and then reached the daemon as a VOLUME NAME (an empty volume where the certificate should be);
    only the FIRST proxy password was scrubbed; the Basic form was built as
    `base64(scmUser:proxyPassword)`, a string on no wire; and a bundle holding a PRIVATE KEY — the
    shape a combined `server.pem` takes — was mounted into the container running untrusted output.
    Two guards were also proven for one container out of three, which mutation found and the
    per-role fixtures now close. Operator guidance in `deploy/agent/CORPORATE-ENVIRONMENT.md`,
    runbook Mode R, and the no-baking half is build-enforced over both run-unit Dockerfiles.

  - **The agent image contract is written down and checkable (FR-F13, M1 half).**
    `docs/factory/AGENT-IMAGE-CONTRACT.md` is the contract; the new Apache-2.0
    `spire-agent-image` module checks it. **The report has two halves that never mix** —
    VERIFIED clauses the command proved by inspecting and RUNNING the image, and DECLARED clauses
    the image claims through a label and the command cannot prove (its toolchain needs the
    repository; its harness needs a paid call). A blended report reads as proof, so an image
    declaring a toolchain it does not carry would pass with a paid run being the first thing to
    notice. The split is structural: a declaration has no pass/fail component, and the report
    refuses a verification carrying a declared clause id.
    **What review found is the part worth keeping.** A checker-side setup failure was reported as
    three image defects — the seed container accepted a BLANK commit when git refused the
    workspace as dubiously owned, the entrypoint then aborted on its required variable, and three
    clauses blamed a conforming entrypoint; reproduced on the reference image using the runbook's
    own commands. `USER root:root` passed the non-root clause, because the check
    tested the whole string rather than the uid field. The trust-store test read
    `A || B || C && D`, which POSIX parses as `((A||B)||C) && D` — so
    an image whose store is only `/etc/ssl/cert.pem` was told it had none, a false
    accusation from a checker. A hostile LABEL could forge `PASS` lines and conceal
    the verdict line, re-blending in the terminal the two halves the data model separates (Docker
    stores ESC and CR verbatim — measured); every image-controlled string is stripped of control
    characters now. And the probe containers ran image-chosen code with the default network and
    full capabilities while the class javadoc promised neither — no probe needs a network, so they
    have none. The contract itself was incomplete for its stated purpose: three clauses are only
    passable by an image honouring five `SPIRE_*` variables the document named
    nowhere, so a third party building from it alone failed three clauses.
    `ContractAndCheckerAgreeTest` holds the document and the checker to each other in
    both directions, and now also that the document names every variable the entrypoint requires.
    Runbook Mode S.
  - **The whole PR reviewed on four lenses after all thirteen tasks had been (2026-09-03).**
    32 findings, and almost none is a defect inside a task — they are the three shapes a per-task
    review structurally cannot see. **A fix that landed on one of two siblings:** an earlier round
    fixed a swallowed exception on one call and left three, and another removed one of four
    spellings of an MDC key. **A guard whose input can never satisfy it:** the transcript socket
    closed on `-1` from a `SELECT count(*)`, which always returns a row, so the close was
    unreachable while a prior round records it resolved — and the scan protecting the credential
    pool's documented gap allowlisted the very file that holds the alias map a producer would most
    likely be written into (measured: adding an alias left the fast tier green). **A claim in
    module A about the behaviour of module B:** `ChangeKind` is carried across the publisher's
    wire specifically to be reported and dropped at the worker, six documents describe a read-only
    clone token that does not exist (one token serves clone and push — corrected in all six rather
    than invented, since a read scope is forge-specific and a product decision), and five places
    pointed at a `SECURITY.md` factory section that was never written.

    The worst was a class doing the opposite of its own javadoc: `RunCommandDeserializer` promised
    it never throws on a poison record and overrode nothing, so the base implementation threw and
    the messaging layer failed the channel — and `failure-strategy` does not apply to a
    deserialization fault. It serves BOTH worker channels, so one malformed record on
    `cs.run-control` was a worker that could not be cancelled: the outage that topic exists to
    remove. Its four siblings all override; this one was a copy that dropped the only line that
    mattered.

    **Nothing asserted any sandbox control.** ADR-039 makes the container the security boundary and
    six settings implement it; a repo-wide grep for `withCapDrop`, `no-new-privileges`,
    `withPidsLimit`, `withMemory` and `withNetworkMode` across every test source returned
    nothing. The daemon-driving IT asserts *behaviours* and never inspects a `HostConfig`, so it is
    blind to these by construction.

    Also the **seventh fake-coverage trap, and the first SILENT one** — every previous instance
    failed loudly with an NPE from a real `DataSource`, while this one sits under the sweep's own
    `catch (RuntimeException)`, so a plausible call would have left all 27 tests green with the
    feature inert. And neither Keycloak realm defined the run worker's OIDC client while four
    documents told an operator it did; adding it caught a second defect on the way in, since the
    copied client inherited the review worker's `/wk` prefix and port where the run worker owns
    `/rw` on 34083.

    Eight findings are filed rather than fixed (`techdebt/`), the sharpest being that **a cancel
    for a run that has not started is accepted and dropped**: `register` runs only after
    `create` returns and `create` blocks on the clone, so a queued, cloning or
    dispatch-uncertain run takes a 202 and then runs anyway. Two task reviews each closed the half
    they could see and the gap is before either. Dispositions in
    `.claude/reviews/global/factory-m1.md`; the unproven claims in `docs/UNVERIFIED.md`.

  Measured, not estimated: **2549 Java tests across 299 suites** (`testFast` + `testServices`;
  the nightly `testE2e` tier is separate). `spire-ui` untouched by M1.
- **The base-image upgrade was cached, so it never ran (2026-09-04):** all 102 open code-scanning
  alerts were one defect with one cause. Every alert was Trivy on the three service images, and all
  of them named two Alpine packages the base ships and this repository does not use — openssl
  (`3.5.7-r0`, as `libcrypto3`/`libssl3`/`openssl`) and libexpat (`2.8.3-r0`). `Dockerfile` has run
  `apk --no-cache upgrade` since 2026-08-05 for exactly this, and three documents said it worked.
  **It had run once.** The layer has no input that changes, so with `cache-from: type=gha` restoring
  it BuildKit re-used it on every build — its only cache key being the base image, which means the
  mitigation refreshed precisely when `eclipse-temurin` retagged, the wait it exists to skip. The
  same shape as the LLM circuit breaker recording a failed future as a success: installed, described,
  inert.
  - **Measured at every step, because each half is separately deniable.** Workflow run 33810550375
    logged `#48 [stage-1 2/10] RUN apk --no-cache upgrade` followed by `#48 CACHED` for all three
    services. A throwaway two-line Dockerfile reproduced it in isolation — the same `RUN` re-built
    with nothing changed is `CACHED`, and with a referenced build arg it re-executes. One fresh
    `apk --no-cache upgrade` on the very same base installs openssl `3.5.8-r0` and libexpat
    `2.8.4-r0`, i.e. the fixed versions every alert names. The real `spire-publisher` image built
    from the changed Dockerfile scans **0** OS vulnerabilities where its base scores **34** on the
    digest current that day — the counterfactual matters, since a clean report means nothing without
    proof the scanner sees the dirty one. And the merge build settled it in production: all four
    images logged `apk upgrade for build 33847927972` and the three service images upgraded
    libcrypto3, libssl3, libexpat and openssl to the fixed versions, where the previous run had
    logged `CACHED`.
  - **`APK_UPGRADE_BUST` is echoed inside the `RUN`, not merely declared.** BuildKit keys a `RUN` on
    the build args it actually references, so an `ARG` the command never mentions changes no cache
    key — a fix that looks identical to the defect. `docker.yml` passes `github.run_id`, unique per
    build; a constant would restore the original behaviour with more ceremony.
  - **`spire-ui` upgrades too, and the reasoning first given for it was wrong.** The claim was that
    its base carried 24 OS vulnerabilities with four HIGH. It did not: that was measured against a
    **six-week-old local copy** of `nginxinc/nginx-unprivileged:1.30-alpine`, because `docker run`
    and `docker build` resolve a floating tag from the local store before the registry. Re-measured
    after an explicit `docker pull`, `1.30-alpine` and `1.31-alpine` both score **0**, and the first
    CI build with the new line upgraded nothing but `apk-tools`. `eclipse-temurin:25-jre-alpine`, by
    contrast, is genuinely stale on its *current* digest — 34 OS vulnerabilities, openssl 3.5.7-r0
    and libexpat 2.8.3-r0, exactly what CI upgraded away on the merge build.
    The line stays, on the honest argument rather than the wrong one: the two nginx retags visible
    here are six weeks apart and the older carried openssl 3.5.7-r0, so this closes a *window*, not
    a present backlog, for about a second of build time. `USER root`, upgrade, straight back to
    `101`, because that base runs unprivileged by design. Measured on the built image: still uid 101,
    nginx still 1.30.4, `/healthz` and `/` both 200, no errors in the log.
  - **Dependabot #97** (`nginx-unprivileged` 1.30-alpine → 1.31-alpine) is declined, and on one
    reason rather than the two first given. The CVE argument was the stale-image mistake above and
    is withdrawn — both tags score 0. What stands is checked and independent: `stable-alpine`
    resolves to 1.30.4 and `mainline-alpine` to 1.31.5, so the bump is a **stable→mainline branch
    switch**, not a patch, and Dependabot cannot see the difference. With no CVE difference between
    them there is nothing on the other side of that trade. Worth keeping: the nginx config is a
    security control (ADR-022 cookie-path scoping depends on all four services answering on one
    origin), `deploy/e2e.sh` is the only thing that exercises it, and it runs nightly — never on the
    PR path (`techdebt/global/3-3-nginx-proxy-behaviour-is-unchecked-on-the-pr-path.md`). A
    `nginx -t` against the real template passes on both versions, which proves the config parses and
    nothing about the behaviour.


  - **The guard derives its file list** by walking the tree for `Dockerfile*` and joining backslash
    continuations (`spire-publisher` chains its upgrade into an `adduser`), so an image added later
    inherits the rule instead of escaping it, and it refuses to pass on an empty scan. Five mutations
    verified — drop the arg reference, freeze the workflow value, remove a service's flag, send the
    flag to an image that cannot consume it, and remove `spire-ui`'s once it could — each failing
    exactly one test. `spire-publisher/Dockerfile` is wired the same way although nothing passes it a
    value yet: it is not in `docker.yml`, and joining that matrix should be a one-line change rather
    than a rediscovery.

  **The nine open Dependabot pull requests were triaged in the same pass; eight are merged and one is
  declined.** Routine and covered by the tiers that ran on them: `docker-java` 3.5.1→3.7.1 (#101;
  #98 carried the byte-identical change set and was closed as superseded), `@types/node`,
  `@types/react-dom`, `lucide-react`, and `junit-bom` 5.11.4→6.1.3 (#104 — a *major* by Dependabot's
  classification and by the repo's own auto-merge rule, but in fact the completion of a migration
  already done: sixteen declarations were on 6.1.3 and nine on 5.11.4, all nine in modules the fast
  and service tiers cover). #97 is declined for the reason recorded above.

  **#99 and #100 are a matched pair, and merging either alone regresses the publisher.** `jgit` 7.7.1
  moves to `slf4j-api` **2.0.18** while `slf4j-nop` stays at 1.7.36, and a 1.7 binding does not
  satisfy a 2.x api. `spire-publisher` pins `slf4j-nop` for one reason, recorded next to the
  dependency: JGit's three-line "no binding" warning on every run's stderr, which the run worker's
  log stream then carries for every run. Measured by running `LoggerFactory.getLogger` against each
  pair rather than inferred — 7.3.0+1.7.36 silent, **7.7.1+1.7.36 six warning lines**, **7.3.0+2.0.18
  three**, 7.7.1+2.0.18 silent. No test asserts the publisher's stderr, so CI was green for both
  alone. Merged back to back (different files, no rebase), verified together first: `testFast` green
  and `:spire-run-worker:test` green including `M0WalkingSkeletonTest` (5 tests, 0 skipped) — a real
  clone and push through jgit 7.7.1.

  Measured, not estimated: **spire-arch 46 tests across 14 suites** (43/13 before); `testFast` green,
  and `:spire-run-worker:test` green on the paired dependency bump.

- **Software factory M2 delivered (2026-09-04, PR #119) — the review closes its own findings, except
  that the full loop has never been run end to end in one place.** That qualifier belongs in the same
  sentence as the claim, because everything below is true and the thing M2 exists to do has been
  proved only in halves. `/fix` on a finding dispatches a sandboxed run that pushes onto the pull
  request's own source branch (ADR-040), the factory can open a pull request on all four forges, and
  runs have a screen and a cost. Twelve tasks, T1–T12.
  - **`/fix` (T1–T5b).** A comment resolves to the finding its thread belongs to, and the run's task
    is built from the finding alone — nobody types a prompt, because a commenter authoring
    instructions for an agent holding a clone and a push token is the threat model, not a feature.
    Two caps bound it (FR-F32): per finding, and per review, the second because each hop of a runaway
    raises a *new* finding, so a per-finding counter sees one run each and never fires. The dispatch
    is linear on purpose — claim, spend cap, plan, configuration, machine account, spec, credential,
    command, row, launch — with the claim first (the only gate that answers "this already happened")
    and the credential last (selecting one is a write).
  - **`PullRequestSink` (T6–T7).** The port nothing in this codebase had: the reviewer only ever
    commented on pull requests other people opened, so a factory run ended at a pushed branch. Three
    adapters, each find-first, because a Kafka record is redelivered on every consumer restart and by
    then the push has happened — GitHub refuses a duplicate with 422, GitLab and Bitbucket do not, so
    find-first is the only guard on two of three. `NothingToPropose` normalises "the agent changed
    nothing", which all four forges report as a 4xx that reads like a failure. **No column of
    `SCM-MAPPING.md` §8 has been measured against a live API**; the tests drive a stub this repository
    wrote, which establishes what the adapter does and nothing about what the forge does.
  - **The run↔review join, and a screen (T8–T9).** `factory_run` had carried `review_id` and
    `finding_ref` since V54 with no query reading them beside anything, so neither the caps' evidence
    nor "what did this cost" could be shown to a person — and there was no list endpoint at all.
    `GET /api/runs` **refuses an unrecognised filter value rather than ignoring it**: silently
    dropping a mistyped `status=faield` returns every run, which reads as "nothing is stuck", the most
    dangerous possible answer to the question that page is opened to ask. Cost is a type, not a
    `long` — `RunCost` makes unknown unrepresentable as zero, because `SUM` skips NULL and a run with
    one unpriced line otherwise reports the priced remainder as a total (ADR-023). `Runs.tsx` lists
    all nine statuses **and** every reader defaults an unlisted one to unknown, never to green and
    never to busy; the recorded trap is that `refused` once rendered as five green segments.
  - **Packaged, behind a profile it must be opted into (T10).** A Docker socket is root-equivalent on
    the host and the run worker is the one service that executes untrusted model output, so the
    `factory` profile is a security decision rather than a convenience: 7 services by default, 8 with
    `--profile factory`. **Kubernetes deliberately does not get it** — a K8s deployment would mount
    the *node's* socket into a pod, precisely what `SECURITY.md` promises that arm removes.
  - **What is NOT proved (T11).** `Adr040ExistingBranchTest` runs the real thing — real containers, a
    real smart-HTTP remote, the real publisher image — and reads the pushed content back from the
    remote. What it cannot reach is the loop: finding → fix run → push → reconciliation is covered by
    three tests and joined by none, because a run unit lands on the default bridge and cannot resolve
    the e2e stack's `gitlab` service. `RunUnitSpec` has no network field. Rebinding GitLab off
    loopback would undo a deliberate security control, so it is not the answer, and the gap is filed
    rather than worked around.
  - **Two of my own tests were wrong before any production code was.** One asserted the publisher
    refuses a run whose branch equals its destination — it cannot, because `ExecuteRun`'s constructor
    refuses that outright and the command never exists. The other is the instructive one: the trunk
    case asserted the publisher's floor refuses `main`, and **deleting `looksLikeATrunk` left it
    green**. A control probe (refuse every branch) reddened the permitted-push cases, so mutations do
    reach the container and the survival was real; measuring it showed the run dies as `init container
    failed with exit 1` before the publisher is consulted, because `WorkspaceClone` calls
    `setCreateBranch(true)` and a clone has already materialised the default branch. Two independent
    guards with the outer firing first — defence in depth working, *and* a claim no container test
    establishes. It is in `UNVERIFIED.md`.
  - **The whole-PR round (T12) found one Critical and it was on the arm with no user.** `/fix` threw
    an NPE out of the saga when the FACTORY account had no resolved login. `RunResource` had guarded
    exactly that and said why; the `/fix` path re-derived the same lookup and dropped the guard. On
    the REST arm a throw is a 500 the caller reads — on a Kafka consumer it escapes, so the record is
    redelivered forever and the author who typed `/fix` is told nothing. **The guard moved into the
    one method that resolves the factory's push identity**, because two callers each remembering the
    same check is the shape this repository keeps paying for.
    - **A comment id is the forge's, not the world's.** The fix claim was keyed on a bare comment id,
      which every ingress passes straight through from the forge. Two providers, or two self-hosted
      GitLabs whose note ids both start at 1, collide — and unscoped that refuses a legitimate `/fix`
      while writing *another workspace's* run id into this review's durable history. Keyed on
      `(review_id, comment_id)` now.
    - **A username in the allowlist authorises a review, not a push.** The shared author gate accepts
      a handle or a stable id, which is right for a command costing one model call. `/fix` pushes as
      the machine account and a forge handle can be released and re-registered, so it matches on
      `providerUserId` alone — CLAUDE.md's own rule, applied where it had not been.
    - **Two broker outages retired a finding forever.** Both caps counted rows whose dispatch was
      never acknowledged: runs that never executed and never spent, which the projection already
      treats as re-armable. The filter names the CAUSE, not the status — a run that executed and then
      died still counts, because the cap is about money already gone.
    - **The prompt fence was closable from inside it.** Writing inside the fence buys nothing the
      surrounding text does not account for; writing the END marker closes it, and what follows reads
      as the orchestrator's own voice. Both markers are neutered in any value now, and the three
      headers above the fence are bounded to one line each.
    - **A mutation harness produced three false survivals in one run**, which is worth more than the
      findings. It restored with `git checkout`, so it reverted the fixes under test and left the next
      mutant uncompilable — and a compile failure looks exactly like "no test failed" to a grep. Its
      perl patterns then used a bare `\n` against CRLF files, so three mutations never applied at all
      and were scored as survivals. **A mutant that does not compile or does not apply measures
      nothing**, and the harness now says INVALID rather than SURVIVED for both.
  - Nine mutations across the round, each killing exactly its intended test.
- **Still pending from P1 scope:** nothing. Call-level resilience shipped as a hand-rolled retry
  ladder + circuit breaker, **not** SmallRye Fault Tolerance — ADR-016 rejected per-call `@Retry` for
  the review budget, and the same reasoning held for the call level. Model pricing is delivered and
  deliberately operator-entered (ADR-018): a hardcoded cost table would silently mis-price every
  review as prices drift, which is the no-fabricated-data rule applied to money.
- **Accounts and roles (2026-09-07, PR #120) — the screens say what the code does.** The Settings
  screen labelled *Repositories* was the SCM account registry, and the one labelled *Webhooks* was
  the screen that lists repositories; `POST /api/runs` sent operators to "Settings -> Providers",
  which no nav had, to set a role the form could not set. Renamed: **Accounts** (tabs *Machine
  accounts* and *People*; the Operators screen became the People tab) and **Repositories**; old
  routes redirect and keep `?edit=`. The account form gained a **Role** field that is fixed after
  registration — a `PUT` that changes it is refused with 409, because a role-less `PUT` once demoted
  a Factory row to reviewer and handed the review path the push token. `GET /api/providers/serving`
  answers which accounts serve a forge + workspace in five states, using the pipeline's own
  resolvers, and the Repositories screen shows both roles per row with a per-account Verify.
  Tracker accounts are listed read-only on Accounts; Context shows *Used by*. The allowlist field
  asks for the stable user id, which is what `/fix` accepts. No new tables. Design:
  `docs/superpowers/specs/2026-09-07-accounts-and-roles-design.md`; out of scope, with reasons, in its §11.

- **Accounts normalization (2026-09-12, #148; ADR-041).** Machine credentials now live on accounts;
  context sources hold references plus their source-specific URL, keys and path allowlists. V59
  preserves legacy ciphertext while a startup reconciler re-encrypts under the account AAD,
  atomically per source. Identical credentials at the same origin/authentication identity share a
  migrated account; failures remain recoverable and do not stop other rows. Six forge accounts
  and five legacy source types were exercised in a PostgreSQL/Flyway upgrade fixture. Disabling
  an account stops its sources, rotation is shared, and deletion names the referring sources.
  Atlassian joins the account registry with CONTEXT role and no workspace. The account screen
  manages every kind, shows derived usage and advisory scopes, and the source form selects a
  compatible account. Code-reader platform travels explicitly in the encrypted wire contract.
  - REVIEWER/FACTORY separation is unchanged (ADR-038); gateway and both role resolvers stay as
    they were. M3 retains workspace remodeling, per-repository push checks and handle resolution.
  - Seven mutations were caught by their intended assertions: unconditional credential collapse,
    removing the migration transaction, ignoring disabled accounts, restoring host guessing,
    provider literals outside the composition root, refusing unknown scopes, and an unfiltered
    account picker. Each mutation was restored before the final gate.
  - Local verification exposed two environment requirements: Quarkus packaging needs the Gradle
    JVM itself on JDK 25, and publisher tests need Git's shell on Windows PATH. The account-table
    browser rendering also exposed excess metadata width; compact ellipsis cells retain complete
    values on hover. 2952 Java tests / 335 suites (one skip), 611 UI tests / 75 files, and TypeScript
    validation establish the automated coverage. The container deadline test waits for its real
    publisher drain; the nightly E2E tier is separate.
  - Live scope-family claims and scoped Atlassian gateway limits are in UNVERIFIED. The GitHub
    header observation used OAuth, not a classic PAT; synthetic fixtures are not presented as live
    credential evidence. No production token migration or deployment was performed. The software-factory analyst submitted
    [a formal review with twelve inline findings](https://github.com/artyomsv/code-spire/pull/152#pullrequestreview-5183868619).
  - **Review round 1:** two high findings were confirmed and fixed. A queued code credential with no
    platform now skips only code context, preserving other sources and repository rules. A failed
    scope probe retains its last observed report and timestamp, so an outage cannot erase advice.
    Both regression tests were mutation-verified by removing their respective guards. Unrecognized
    legacy hosts now remain recoverable instead of being persisted as GitHub, and remaining rows
    have named Attention entries. A Java/TypeScript compatibility check guards picker drift; the
    delete dialog shows usage, missing usage is explicitly unknown, and Preview explains disabled
    accounts. Dead save-time ping code and its redundant tests were removed.
  - The proposed GitHub scope-policy change was declined with the vendor contract: public_repo
    includes writes to public repositories, so the account-level rule cannot call it read-only.
    Per-repository private access remains outside this epic. The redundant conditional was removed
    and the public-repository case now has an explicit assertion. Migration docs now explicitly say
    retained columns permit retry of failed rows, not downgrade after successful re-encryption.

  - Final review-fix verification: testFast, testServices and build passed; 2954 Java tests
    across 336 suites, zero failures and one skip; 613 UI tests and TypeScript passed.
    Nine intentional mutations were caught across the implementation and review fixes.
  - **Review round 2:** the analyst's [follow-up review](https://github.com/artyomsv/code-spire/pull/152#pullrequestreview-5183972084)
    confirmed both high findings resolved and accepted the public_repo disposition. Its two
    non-blocking notes were addressed: the renamed scope-probe fixture now returns an asserted
    marker instead of accidentally reaching the network, and the delete dialog explains source
    references conditionally without inferring source names from role labels. The obsolete
    scope-query wrapper and unconditional scope-write overload were removed so future call sites
    cannot silently choose the old path. Disabled migration rows intentionally remain in Attention
    because their legacy credential columns must be retired too; that intent is now commented.

- **Factory M3 slice 1 (2026-09-13, PR #153; ADR-042) — repository registration before resolver cutover.**
  Repositories own explicit forge origin, workspace and slug plus reviewer/factory account bindings.
  The settings view and admin API expose those choices, disabled or missing accounts, identity
  conflicts and stale edits. Existing review/run callers retain their legacy resolution until
  slice 2; the account workspace and its constraints remain intact.
  - V60 expands the orchestrator schema without changing account ids, ciphertext or context
    references. Gateway V3 queues versioned metadata snapshots in a transactional outbox; broker
    acknowledgement precedes completion, and failed snapshots have a registry DLQ replay route.
    Replays preserve operator rebindings. Automatic migration requires explicit registration
    origin or stored PR URL evidence; unknown/mismatched origins produce named attention rows
    and explicit mapping repair. Historical review and run coordinates are linked together.
  - The reviewed backup command now targets persistent, git-ignored `.handoff/` in the worktree.
    The existing 182-object, 492,480-byte archive was reused; no second dump was taken for the
    review correction. A read-only encrypted continuity probe matched 9 real credential/reference
    entries. This remains pre-upgrade evidence: no dev deployment or live migration was performed.
  - M2's live proof is recorded for `artyomsv/spire-test#31`, runs `3987682681:1` and
    `3987682176:1`, resolved threads and persisted verdicts. The automated GitLab networking gap
    remains separate. Slice 8b retains the standalone live `/fix` publication regression proof.
  - Review evidence and the per-guard mutation ledger are in
    `.claude/reviews/global/factory-m3-slice1.md`.
  - Final sequential forced gates: 3005 Java tests across 348 suites, zero failures and one
    existing Windows symlink privilege skip; 620 UI tests across 76 files and the UI build passed.
    Forty distinct mutations each failed one targeted test and passed after scratch restoration.
    Docker-driving tests passed with the live run workers stopped; none was started for this slice.
  - **Slice 1 review correction:** reject blank origins in the wire record while preserving null;
    constrain the gateway and repository columns; normalize legacy blank payloads to unknown at
    the bridge boundary. The broker test requires both the durable `registration_origin_unknown`
    mapping/revision and a committed consumer offset. Removing the blank-safe check failed the
    mapping assertion after the offset committed, so DLQ delivery cannot stand in for repair.
    Four additional isolated mutations bring the total to 44. Final forced gates passed 3009 Java
    tests across 348 suites, zero failures and the same Windows symlink skip. The archived-review
    retry fixture now uses a future test clock to prevent its background scheduler stealing the
    live-row precondition; production timing is unchanged. Dev Services startup timeouts on a
    parallel retry were cleared by the final invocation's `--no-parallel --max-workers=2`.
  - **CI correction:** replace the private history-link table-name concatenation with two complete
    literal SQL constants, preserving the four bound values without suppressing Semgrep. The
    existing history-bridge suite passed all 11 tests. The failed full scan and separate OSS check
    each named the same single finding.
  - **Reviewed bridge rollout:** orchestrator V60 and gateway V3 from `a956532` reached dev before
    the new CI hold. All 37 reviews and 14 runs mapped to six repositories with eight bindings;
    all three existing gateway snapshots were acknowledged and remain origin-unknown repair rows.
    The real encrypted baseline comparison passed all 9 entries after V60. Runtime account
    resolution remains on the legacy path; slice 2's later cutover comparison is still required.

- **M3 slice 2 — repository cutover (PR #153, 2026-09-13; awaiting review):** all active SCM
  dispatch uses explicit repository/role bindings. Account workspace leaves DTOs, forms and
  runtime SQL; V61 drops its old constraints while retaining populated rollback evidence.
  Gateway V4 preserves hook keys/secrets/rejection history and adds one hook per kind. Verified
  provenance uses a new topic, FACTORY activity is separate, and unknown repositories produce
  Attention instead of auto-enrollment. The repository screen supports optional hooks, missing
  roles, partial-save retry and legacy repair at the gateway owner. Nested GitLab paths preserve
  old review IDs and transport AADs. Criterion 7 has its exact named tests and production-schema
  mutation; 62 distinct mutations are recorded. 3048 Java tests across 357 suites, zero failures and 1 existing Windows symlink privilege skip; 630 UI tests and packaging passed.
  The real gateway-first V4/V61 rollout preserved 6/37/85/14/3 rows, all retained workspaces and
  hook rejection metadata; 9 account/context and 12 webhook entries matched after decryption.
  The three missing origins remain explicit repairs, not inferred mappings. No live run worker,
  new spend, synthetic live row or second dump was used. Later M3 criteria remain pending.

- **Factory M3 slice 3 — resolved people and editable overrides (PR #153, 2026-09-13).**
  Account person entry resolves with the selected credential, repeats lookup and stable-ID
  verification on save, and renders cached handles after reload. Raw-author writes through the
  older account endpoint are refused; ordinary credential edits retain policy and observations.
  GitHub/GitLab exact matching and Bitbucket/Jira explicit selection have separate capability
  notes. Identity redirects cannot cross origin. V62 adds display observations, durable stale
  flags, optimistic revisions and one ALLOW/DENY row per repository actor. Its legacy-grant
  filters and constraints are measured against fresh V61 schemas. The account/workspace write
  guard now covers INSERT and UPDATE; the startup reconciler omits the retained column.
  The HTTP/DB and fresh-reader-JVM proof plus UI round trip establish automated criterion 6;
  work-source screen wiring follows in slice 5/6 and effective push authorization in slice 4.
  Tests caught a refresh failure that vanished on reload, an ambiguity fixture that could
  pass on a 404 and an old account form overwriting a concurrent policy during token validation.
  The locked registry write now owns the compatibility check and rolls back the stale edit. 3118 Java tests,
  636 UI tests, packaging and pinned Semgrep passed; 92 production mutations
  have selected failures and scratch-restored passes. See the slice 3 review notes for boundaries
  and the exact ledger. Live V62 preserves the approved row and credential baselines; the existing
  GitHub person resolves by stable ID and keeps its observed handle across a full service restart.

- **Factory M3 slice 4 — effective push authorization (PR #153, 2026-09-13).**
  /fix applies repository DENY, ALLOW, then a fresh effective permission read through the selected
  reviewer. Unknown refuses with a named capability error. GitHub effective collaborator roles,
  GitLab inherited active membership and Bitbucket effective paginated rights have fixture proofs;
  live token limits remain explicit. The total read budget is 20 seconds and cancels unfinished
  work. Repository/account locks prevent a credential edit or rebind from splitting a decision.
  Self-loop, observe/archive, finding, target, spending and both fix-cap guards remain in force.
  Account review policy now matches only stable IDs: a numeric username cannot impersonate another
  actor's stored ID. 64 compiling production mutations have exactly one selected assertion
  failure each and byte-identical scratch restoration with a passing baseline. A malformed-user
  fixture initially masked its guard with a second missing field; the repaired fixture preserves
  valid repository metadata and kills exactly the intended identity mutant. 3186 Java tests,
  packaging and pinned Semgrep passed. Criteria 6 and 7 were independently accepted; criterion 5
  has automated proof. No production migration, live credential elevation or second dump was needed.

- **Factory M3 slice 5 — first durable tracker ticket (PR #153, 2026-09-13).**
  The GitHub work-source arm shares the existing pinned read transport and authentication, with
  writes on a separate facade. The Apache-2.0 SPI remains framework-free. Explicit source and
  repository bindings, source-owned resolved actor IDs, immutable profiles and a repository
  ceiling govern signed issue intake and scans. Current-label authority requires complete audit
  evidence; an allowed actor hint with UNATTRIBUTED origin still grants nothing. Membership,
  attribution and genuinely missing identity have separate service cases. Deleting membership
  or attribution fails only its named test across the complete intake class.
  Events, projection, dedupe and encrypted outbox commit together. The rollback mutant commits
  an orphan event on a separate transaction, which the test detects after an injected projection
  failure. Real Kafka tests require committed consumer offsets before cleanup, including the
  duplicate delivery; merely seeing the first row had allowed cleanup to race redelivery.
  Work events have their own topics and cannot become review history. Work items displays
  durable workflow, effective/admitted modes and label evidence; current title/body/status comes
  from a separate tracker fetch. Removing a restrictive label cannot widen the combined policy
  retained at admission. Missing specification/approval execution stays visibly unavailable.
  Round 7 independently accepted criterion 5 and found that a 20-second permission read held
  repository/account locks. Short revision snapshots now bracket the bounded remote call;
  rotation/rebinding completes while the forge is still waiting and invalidates its answer.
  The carry has seven mutation proofs, including deleting the re-read. No shared dev database,
  live token privileges, backup or run worker was changed. Live tracker/token behavior, parity,
  uncertain remote writes and bounded recovery of slow scan pages remain explicit later work.
  Validation: 3371 Java tests / 393 suites / 28 modules, zero failures and 1
  existing Windows skip; 650 full UI tests plus 12 final targeted tests; packaging and pinned
  Semgrep passed. 154 mutation checks cover 153 distinct production changes, including
  Java, schema and UI guards. Scope validation also accepts valid dot-prefixed GitHub names
  while refusing dot path segments. Criterion 3 awaits independent review.

- **M3 round 8 — route smoke-test correction (2026-09-13).** Criterion 3 was independently
  accepted, bringing the count to four of seven. Dashboard CI exposed a route fixture missing
  required policy fields; the test could pass against its initial wrapper before the payload
  rendered because it awaited the shell loading text rather than the detail responses. The
  same exception was reproduced in isolation, so a single isolated pass did not establish
  mock leakage. The fixture now satisfies the API type and both response headings must render
  before the unchanged `.content` assertion. Each case gets fresh session/storage/globals and
  unmounts before global teardown. The complete file passed 35/35 in normal order and with
  shuffle seeds 42, 99 and 5191448392. Removing the production wrapper failed exactly the
  retained assertion; scratch-byte restoration passed. Final full UI: 650/650, no unhandled
  errors, production build passed. The prior full UI run predated the last display additions;
  targeted tests had missed this fixture. Evidence: `.claude/reviews/global/factory-m3-round8.md`.

- **Factory M3 slice 6 — source parity and recovery (PR #153, 2026-09-13).**
  Round 9 independently accepted the pending-effects teardown correction on d426501c, with
  650 UI tests and the retained mutation-verified route wrapper assertion. Criteria 3, 5, 6
  and 7 remain four of seven. GitLab and Jira now share the work-source contract through the
  existing pinned context transports and separate writers. GitLab has authenticated issue hooks;
  Jira polls, binds actual Cloud accountIds and refuses unsupported Data Center attribution.
  Both new arms separately prove unlisted and unattributed labels grant nothing, with the
  unattributed hint deliberately passing membership. Source settings expose explicit mapping,
  resolved actor entry, enablement, rescans and measured capabilities.
  V65 stages coordinates and commits each reconciliation with its checkpoint. Actual packaged
  JVMs are killed between pages and mid-page; restart admits each item exactly once without
  rereading completed coordinates. V66 encrypts tracker effects separately from Kafka outbox
  events. It commits uncertainty before HTTP, checks current policy/local revisions and never
  blindly resends. A successful remote POST followed by client timeout recovers through its
  marker with exactly one POST. A second connection observes the durable claim during HTTP.
  Mutation work exposed a Jira offset fixture whose second inconsistent completion field
  masked its guard; every other completion fact now agrees. An explicit Java-test Semgrep
  scan exposed a computed ProcessBuilder executable; literal java plus the Gradle-selected
  toolchain PATH removed the pattern without a suppression. 3545 Java tests, 675 UI tests,
  packaging and pinned Semgrep passed. 142 checks cover 140 distinct production mutations.
  No dev database, backup, live tracker write or run worker was used. Per-arm live forge/token
  limits and the exact TEST cleanup remain explicit in UNVERIFIED and the slice review notes.

- **Factory M3 slice 7 — visible policy bounds and durable approvals (PR #153, 2026-09-14).**
  Round 10 accepted slice 6. GitHub now inherits the shared parity cases; an architecture test
  derives adapter modules and fails when Jira loses inheritance. Profiles bound every mode and
  numeric cap by all eligible labels, admission and the current ceiling, with cumulative protected
  paths. ADR-045 states the invariant and resolves the FR-F22/F25 classification conflict.
  V67 persists visible clamp milestones. Separate meet, silent-write and empty-message mutants
  fail the named criterion 2 tests. A running SPEC result under a newly disabled PLAN persists
  plan_off without another attempt or PR; a gate policy revision change requires a new decision
  even when every mode and cap remains identical. Both criterion 4 mutants are discriminating.
  V68 binds versioned gates and attempts, encrypted notes, usage and reservations. Dashboard
  answers and expiry serialize on the aggregate; late/conflicting answers refuse, winning retries
  are idempotent, and expiry releases the reservation and invalidates pending effects. One child
  JVM itself opens the gate, is killed while OPEN, and a second expires it. Approvals, policy
  settings, detail and current attention conditions expose the durable results.
  3649 Java tests, 701 UI tests, packaging and pinned Semgrep passed. 123 mutation checks
  cover 120 distinct production changes and the authorized inheritance check. Criteria 2 and 4
  are ready for independent review; 3, 5, 6 and 7 remain verified. Artifact/build handoff remains
  slice 8. No dev data, backup, live tracker write or live run worker was used.

- **Factory M3 slice 8a — prepared tasks and distinct build journeys (PR #153, 2026-09-14).**
  Round 11 accepted slice 7 with no findings and independently verified criteria 2 and 4,
  bringing the count to six of seven. Humans register actual tracker specification and single-step
  plan versions. The dashboard reads the specification digest before the plan exists and supplies
  its JSON format; all three tracker arms resolve stable scoped identities through their selected
  source. Artifact bodies remain transient. The existing phase policy accepts manual evidence,
  binds approvals to artifact versions and build coordinates, and keeps its real approval branch.
  Suggest stops before build with zero runs; assisted opens a durable plan gate with zero runs,
  then records its human answer and admits one build; autonomous admits one build without a gate.
  The UI proof receives no profile names and exposes actual phases, gates, decisions and runs.
  V69 joins a phase attempt to its M2 run and commits uncertainty before broker dispatch. Dispatch
  compares current authority with the original attempt decision, so intake redelivery cannot
  authorize a pending build after a lowered ceiling. Encrypted terminal-result inboxes recover
  across the completion/acknowledgement boundary; duplicate old results cannot change a new phase
  attempt. Usage survives readmission, unknown potential spend blocks, and M2's narrow pre-agent
  failure classification permits repair without inventing a purchased call. Associated runs cannot
  enter standalone automatic PR creation. Verification caught an overflowing JSON schema version,
  the pending-dispatch policy race, absent-charge accounting that would block a proven pre-agent
  failure, and a late deployment validation error that could escape instead of refusing a pending
  build durably. Production item execution remains unavailable until the slice 8b publication hold;
  the policy proof explicitly supplies a test transport. No M4 verifier, real-container item build,
  draft delivery or live-forge journey is claimed by 8a. 3739 Java tests, 711 UI tests, packaging and
  pinned Semgrep passed. 92 checks cover 92 distinct production mutations. Criterion 1 is ready
  for independent review. Evidence is in `.claude/reviews/global/factory-m3-slice8a.md`. No dev data,
  second backup or live worker was used.

- **Factory M3 slice 8b — held publication and observed delivery (PR #153, 2026-09-14).**
  Round 12 independently verified criterion 1 on d9861bc3; all seven acceptance criteria are
  proved. The review accepted five independent journey axes and the assertions that history
  persists artifact references while manual acceptance cannot invent executor completion.
  Item execution now uses a distinct held command and publisher entry point. The worker persists
  encrypted execution, topology and independent readiness/terminal acknowledgements. It checkpoints
  the real head without pushing, stops active compute and retains its workspace through restart and
  orphan recovery. A current short-lived delivery permit resumes only the trusted publisher with
  fresh SCM credentials, exact head and both original/current protected-path floors. Production
  VERIFY and LAND remain unavailable. Native draft delivery is requested and observed across all
  three adapters; REVIEW consumes the existing review at the exact reviewed and posted head.
  An ambiguous PR creation recovers only by reading; a stale publisher reader cannot rewind its
  durable proposal claim. Late paid usage survives stop/readmission without completing a newer
  attempt. Separate worker results share the existing M2 charge identity.
  Real local-origin execution and three worker JVMs prove recovery after readiness, after a
  durable publication claim before IO, and after a real push before terminal commit, with one
  build. Verification exposed missing late accounting, checkpoint loss after an early terminal
  result, a stale proposal race, rotated-credential failure redaction and two unmapped publisher
  causes. The producer-derived cause inventory caught the last pair during the full fast suite;
  both now retain paid-build accounting and refuse retry of the same publication permit.
  Forced fast/service suites and packaging passed sequentially: 3970 Java tests, 714 UI tests,
  248 checks covering 245 distinct production mutations, and zero pinned Semgrep findings across
  98 files. The live orchestrator was refreshed from the tested source after Docker tests exited;
  its repository/account inventory is unchanged. Live ingress required an explicit repair of the
  GitHub webhook's missing origin. Two older PRs refused missing historical finding/fork metadata
  without dispatch or cap changes. Fresh TEST PR #32 then completed the standalone `/fix` chain:
  run `4003204361:1` automatically pushed `264ff858b538a3c779cf94161d3bc601bcfcf69a`, the next
  review completed on that head, and both GitHub and the persisted finding recorded resolution.
  The user started the worker after the service tier exited and was notified when the proof ended.
  Cleanup closed the TEST PR and deleted its exact source branch, retaining the review/run audit.
  Evidence: `.claude/reviews/global/factory-m3-slice8b.md`. No second backup was taken.

- **Factory M3 final implementation and handoff (PR #153, 2026-09-14).**
  All seven acceptance criteria were independently verified through round 12; round 16 accepted
  slice 9 with no findings. The consolidated acceptance record maps each criterion to its slice,
  exact witnesses and mutation ledger. Shared table/form/empty-state styling was accepted after
  operator inspection, with route-derived guards and save lock-out preserved.
  External gate answers share ResolveGate while retaining distinct channel authority. Ordinary
  approving prose cannot approve. Current named native reviews bind the linked head, human ID and
  measured push permission; dismissed/stale approvals refuse. Recorded bot IDs survive renames
  and rotation, while a human wearing the bot's display name still takes over. Takeover supersedes
  gates, invalidates unstarted effects and durably holds publication. A real worker JVM is killed
  after revocation commits but before compute stops; a fresh permit and watchdog cannot publish
  without an M1 cancel claim masking the proof. Concurrent in-flight PR recovery records one
  observed outcome and keeps the item suspended. Operator resume requires current evidence and
  an authenticated, versioned action with a note. Retired items cannot resume.
  Slice 10 ran AccountWorkspaceIsUnusedTest before the drop and independently re-killed its read,
  INSERT and UPDATE arms. V72 explicitly removes only scm_provider.workspace. A populated private
  V71→V72 migration preserves every other account field, ciphertext/AAD, bindings, context
  references and immutable legacy mapping rows; replacing DROP with SELECT 1 fails its assertion.
  The fresh .handoff backup was verified at 2026-09-14T14:10:32.6500742+00:00 before dev migration.
  Dev's full inventory remains 6 accounts / 38 reviews / 93 findings / 15 runs / 3 hooks.
  The accepted PR #32 audit explains +1 review, findings 152–159 and run 4003204361:1; excluding
  only those recorded proof rows, the original 6/37/85/14/3 baseline still matches. All 9 encrypted
  credential/reference entries and 12 webhook entries remain identical after decryption.
  Final forced fast/service tiers and packaging passed sequentially: 4076 Java tests in
  452 suites and 30 modules, zero failures/errors and 1 existing Windows symlink skip.
  The full UI passed 730 tests in 92 files, TypeScript and production build. Slice 9 records
  78 distinct production mutations; slice 10 records four. Pinned Semgrep reports zero findings
  across 5 changed code files. Earlier per-slice counts remain in
  docs/factory/M3-ACCEPTANCE.md without an inflated cross-slice distinct total.
  **Production VERIFY and LAND remain unavailable. M4 owns the verifier; M3 does not ship one.**
  **No live item-build proof:** the accepted TEST PR #32 run proves standalone /fix only.
  **The automated GitLab run-unit gap remains open:** RunUnitSpec has no network field and cannot
  reach the e2e stack's GitLab; a live GitHub run does not close it. **Both factory images remain
  absent from GHCR.** Separate per-forge identity/permission UNVERIFIED entries remain unchanged.
  No warm GitLab e2e stack was available for this handoff. No new live canary or dev run worker
  was started. PR #153 remains draft for final operator review; no merge is claimed.
  Evidence: .claude/reviews/global/factory-m3-slice10.md.

- **Factory M3 operator setup usability (PR #153, round 18, 2026-09-14).**
  Work policy/source pages now open on lists with Add actions, and saved records appear with
  confirmation. Source repository choices explain account prerequisites and origin mismatches;
  configured-account pickers reuse accountOptionLabel. Field help, required/optional/automatic
  markers and the policy nav icon complete the operator setup fixes while preserving save locks.
  WIDGETS.md inventories shared controls. Route-derived guards now preserve quoted wildcard paths;
  a previously surviving profile-table mutation exposed that comment-parser gap and now fails.
  Measured 742 UI tests in 93 files, shuffled setup/routes, TypeScript/build, 28 production
  mutations and clean Semgrep. Eight browser screenshots use intercepted TEST-only data.
  All seven accepted criteria and the separate production/live-proof limits remain unchanged.
  Evidence: .claude/reviews/global/factory-m3-round18.md.

- **Factory operator experience, and M3 on master (2026-09-16).**
  The operator's first live item test stopped item #36 at `verify / awaiting_input /
  run_usage_unknown` and produced ten findings. The operator-experience specification records each
  one, the operator's decisions (1B 2A 3A 4B 5A) and the chosen mockups (list A, detail B,
  approvals C). Shipped: named refusal details for every artifact rule; harness and model selects;
  a branch-head read with honest failures; progress words and locks on every factory action; the
  Approvals icon; "Billed to" on run detail; label appliers shown by handle. Work items became one
  triage list with filter counts, polling without overlap and a decision panel beside it. Approve
  is offered only when the texts on screen were read against the binding the gate stores, and a
  decision whose preparation is gone cannot be approved. The detail page became eight journey steps
  with generation-scoped proof; `/approvals` redirects to the Needs-you filter. Six developer review
  rounds ran; each verified finding got a test and a mutation that fails it. Measured after merging
  master's dependency updates: 847 UI tests in 98 files, TypeScript and build; spire-orchestrator
  1764 tests in 202 suites; testFast green. The other testServices modules and packaging were not
  re-run. Still open and moved to M3.5: spec and plan tickets and the plan JSON (part C), incomplete
  pricing (part D), Codex subscription sign-in (part F). By the operator's decision the branch was
  pushed to master directly; PR #153 was not merged through GitHub.

- **Factory M3.5: one ticket to a build (2026-09-17 to 2026-10-07).**
  Parts B (repository build defaults), D (pricing completeness) and C (system-composed
  preparation), with part F's Codex sign-in, merged to master on 2026-09-17 after five review rounds
  and twelve findings. Part M offered the models a harness runs, with their thinking levels, and
  pinned a run to the image its model list came from (PR #167, #168). Part F let a build pay with a
  Codex subscription seat (PR #177, #178): the agent gets the sign-in file with every refresh token
  emptied, seats are shared like API keys by the operator's decision, one seat per vendor account,
  and run-worker logs are scrubbed of run secrets. Part P, the live proof on `spire-test`, ran three
  times. Run 1 (#37) paid by a subscription: 74,721 tokens recorded `UNMETERED` at cost 0. Run 2
  (#38) paid by an API key, on another model by mistake, and was the first run to report a non-zero
  Codex cache write: the adapter had read it as additional to input and billed 14,801 tokens twice,
  recording the run about 43% above its cost. The Codex session log settled it (its total is input
  plus output), and PR #182 subtracts the cache write from input. Run 3 (#39) repeated the API-key
  run on run 1's model: 66,948 tokens, 51,690 millicents, INPUT 15 with no overlap. All three wrote
  the same nine-line file and stopped at `verify / capability_unavailable`, the expected M3.5 end.
  The first subscription build also produced operator fixes (PR #179–#181): deleting harness keys,
  naming a build setup's missing fields, explaining the scanner, refreshing the work item page, and
  a two-pane model dialog with narrow price inputs. The human steps were write, label and approve.
  Record: [M3.5 acceptance](factory/M35-ACCEPTANCE.md). Next: M4, with verify as its first slice.

- **Factory M4 slice 1: verify (2026-10-07 to 2026-10-08, PR #184).**
  The operator declares check commands in the build setup; a held build is verified on a clean copy
  of its checkpoint, in containers with no credentials, and ends PASSED, FAILED or UNVERIFIED
  (`no_checks_declared`, `tool_missing`, `timed_out`, `checkpoint_missing`, `verify_could_not_run`).
  Only PASSED delivers; FAILED and UNVERIFIED stop at a gate with Retry build (from the checkpoint,
  with the failure in the prompt, counted as a run) or Stop (ADR-046). Seventeen plan tasks ran
  inline; the final review found four Important defects, each fixed with a test, and ten chosen
  mutations were all killed, one after a test was added. The live proof on `spire-test` first stopped
  six times, and each stop became a fix with a test: seat renewal before the 10-day access token
  expires (the agent's copy cannot renew itself, and the screen still said Ready), a seat build's
  spending counted as 0 rather than unknown, a delivered draft marked ready for review, the factory
  account's PR admitted past the reviewer allowlist at both of its checks, running and failed reviews
  named as such, and the repository rules given to the reviewer once instead of twice. Then #43
  passed and reached the land gate with no human step, #45 failed, was retried from its checkpoint
  and passed, and #47 was unverified (`cargo`, exit 127) and stopped. All builds were paid by a seat
  at cost 0. Found and left open: land is not built, readmit after an approved land rebuilds
  delivered work, the review is a comment rather than a GitHub review (the operator wants a real
  one next), and a failed review does not name its model. A branch review then fixed eight defects
  with tests, and a second review of `8e75a183` found six more, all confirmed in the code and each
  fixed with a test. CI showed four of those tests failing first, on the line that names the defect;
  the run-worker tests did not run in that build, because Gradle stopped at the first failed module. The worst was the orphan watchdog: it stopped a held
  build nobody executes, and that stop now reached the verify container, so a check running during
  its five-minute sweep was killed and reported failed. The live checks took 15 seconds and escaped
  by luck. The others: a late result overrode the stored one, verify ignored the item's remaining
  time, a retired build's workspace removal was not owed durably, a slow refusal could reject a newer
  sign-in, and long check output kept its start instead of its end. Item #48 then ran from issue to
  land gate with only write, label and approve. Record:
  [M4 verify acceptance](factory/M4-VERIFY-ACCEPTANCE.md).

- **GitHub reviews (2026-10-15 to 2026-10-18, PR #196).**
  On GitHub the reviewer posts a pull request review instead of a summary comment: Approve, Request
  changes, or Comment when the repository's new "Reviewer may approve" setting is off, with the
  summary as the body, the verdict in words, and every inline finding inside the same review
  (ADR-047). The orchestrator decides the verdict from the open blockers and the setting and stores
  it; the worker posts through a fallback ladder (a self-authored refusal becomes a Comment, a
  rejected anchor falls back to body only, then one comment at a time); the forge reports the review
  link, because a provider name may not appear in core code. The factory requests the bot as a
  reviewer on its PRs; the bot's own review neither triggers nor resolves a gate. Thirteen plan tasks
  ran inline; the branch review found three Important defects (a stale "Posted as" after a new push,
  a crash after a body-only post losing the inline fallback, a moved comment line left unmatched),
  each fixed with a test, and 26 chosen mutations were all killed, three after a discriminating test
  was added. The live proof on `spire-test` found two more. GitHub answers the per-review comment
  list in its legacy shape, so the inline read-back matched nothing and the body said "Could not be
  posted inline" while the comment stood on GitHub; the read-back now walks the pull request's
  comment list filtered by review id. And a re-run on the same head reused the earlier run's review
  and dismissed it as superseded by itself; every run now gets a token, written as a hidden marker on
  the review header, so a re-run posts a new review beside the old one. Six more mutations died on
  the named tests. Then #50 was approved; #51's int cast was graded MAJOR and approved, which made
  the `.codespire` BLOCKER rule the operator's lever, and #54's double was held with 3 inline
  comments; #56 got a Comment review with the merge box untouched; and the re-run on PR 55 with the
  setting off dismissed the bot's own hold, naming the new review. Left open: the self-authored
  refusal, the rejected anchor, the crash window and the non-collaborator reviewer are proven against
  fakes only; a legacy summary comment stays stale beside the new review; GitLab and Bitbucket keep
  the comment. After acceptance the PR's own review found four more, all confirmed in the code: a
  reviewer or factory identity rotated after the build claim could answer the human land gate (the
  gate now also rejects the repository's current machine identities), two findings at one anchor
  left the second comment with no tracked thread (one combined comment per anchor now), and two
  breaches of the Java rules (`Optional.get` after a guard; a 47-line method, a 5-parameter helper and a
  7-parameter constructor, now a plan record, a posting ladder class and a ports record). Each fix
  has a test that failed first, and the branch review's minors M-4 to M-9 were fixed in the same
  round. Record: [GitHub reviews acceptance](factory/GITHUB-REVIEWS-ACCEPTANCE.md).

- **Factory M4 slice 2: land (2026-10-21 to 2026-10-25, PR #243).**
  An approved land merges the delivered pull request on GitHub at exactly the approved head, with the
  repository's merge method, through a durable `work_land_effect` row; a lost merge answer is recovered
  by reading, never re-sent. The item branch is deleted, the ticket gets a comment (closing it is a
  per-repository rule) and the item completes as `landed`. A failed check, a conflict or a branch behind
  its base runs a land fix on the same pull request, through verify, delivery and review, to a new land
  gate, within the repository's fix attempts; anything else is handed to the operator with GitHub's
  reason, for Retry land or Stop land. A merge or close by hand completes or stops the item, and a landed
  item cannot be readmitted (ADR-048). Nine slices ran, each RED then GREEN in CI, and 36 chosen
  mutations, then 3 more, were all killed. A four-lens review covered the whole branch, and an external
  review of the pull request found five defects, all fixed, approving `36b21943`. The live proof on
  `spire-test` (squash, fix attempts 3, every build on a seat) merged #58 at its approved head in eleven
  seconds with the ticket left open, merged #60 and closed its ticket, and on #62 read a conflict the
  operator made on `main`, ran a land fix that merged the base, re-verified and re-reviewed, and merged on
  the new gate. #66 met a TEST ruleset requiring one approval, was handed over with `land_blocked` and no
  fix run, and the operator stopped it with a note. The hand merge found the worst defect: `spire-test`
  has only a REVIEWER webhook, so PR 65, merged by hand while #64 waited at its land gate, was never
  noticed. The reviewer's close of a delivered pull request now reaches land, and a periodic read every
  2 minutes catches a missed or absent webhook; after the redeploy #64 converged by itself, and the
  re-test #68 completed 19 seconds after its hand merge. The proof also fixed land decisions that
  rendered identically, disabled buttons that looked clickable, a Stop land note that was not shown, and
  slow dashboard polling, each with a test that failed first; three mutants of those fixes died in CI.
  Left open: the failing-check fix, a check that is not code, exhausted attempts, Retry land, uncertain
  merge recovery, a failed branch delete and the Jira close skip are proven against fakes only; land
  `auto_if_green` stays unwired; GitLab and Bitbucket cannot land. PR #243 merged to master on
  2026-10-25. Record: [land acceptance](factory/LAND-ACCEPTANCE.md). Next: M4's specification, plan
  and step continuity.

- **Factory M4 slice 3: specification, plan and steps (2026-10-25 to 2026-10-27, PR #287).** A repository chooses in its build setup between `composed`, the M3.5 copy of the
  ticket, and `generated`. Generated, the factory writes the specification and then the plan with short
  read-only harness runs on the build's harness, model and payment (ADR-049, which supersedes FR-F18's "one
  model call"): a `READ_ONLY` publisher with no write credential reads `$SPIRE_ARTIFACT` from the handoff as a
  regular file, the run worker scrubs the run's secrets from it, and the orchestrator validates it, retries
  once, stores it encrypted, posts it to the ticket through a `draft` outbox effect, and gates it as a result
  (Revise with a note from the dashboard, three per phase). Both approved, the system registers a binding-6
  preparation, refused when the build setup changed since the plan was written. The plan builds step by step
  on one chain of held checkpoints: each step must descend from the previous step's head, verifies, carries
  every earlier step's summary into its prompt within a 48 KiB budget checked when the plan is accepted,
  completes as empty when it commits nothing, and a lost checkpoint or a failed step run opens the verify
  gate with the completed steps kept; the last change is delivered as one pull request. Readmit reuses an
  approved specification and plan; Regenerate writes them again and is refused wherever readmit is. The
  feature flag that kept the path dark while it was wired is deleted. Twelve slices ran, each RED then GREEN
  in CI. The review rounds found a readmit gate that skipped step 1, an off-chain ready, a base fallback for
  a later step, empty steps and bundle-less checkpoint steps that broke the chain, each fixed with a test that
  failed first. The live proof on `spire-test` (preparation `generated`, Codex on a seat, verify
  `test -f README.md`, squash) ran four one-line tickets: #70 through the whole chain to a landed pull
  request; #71 stopped at a rejected land, readmitted with Regenerate, revised to a three-step plan whose
  first step changed nothing and completed as empty; #75 from no acceptance criteria to a specification, a
  three-step plan after one Revise, three verified checkpoints on one chain and one pull request, with
  step 1's recorded decision in the prompt dispatched for step 3, which is M4's exit criterion; and #77,
  after the fixes, with a readable specification and a two-step plan without a Revise. The proof found
  the specification posted as a code block (now a Markdown blockquote with references neutralised) and
  plans of one step whatever the ticket (the prompt now asks for one step per verifiable outcome), each
  fixed with a test that failed first and a mutant killed in CI. Left open: the run row of a step that is
  not the last keeps `awaiting_delivery`; one model and one harness were used; a lost checkpoint, a failed
  step and the Revise limit are proven against fakes only; the artifact passes through the run-worker
  host's Docker log. PR #287 merged to master on 2026-10-27. Record:
  [specification, plan and steps acceptance](factory/M4-SPEC-PLAN-ACCEPTANCE.md). Next: M5.

- **Harness reviews step 5: first reviews on a harness (2026-11-01, PR #368; live-proven, not merged).** The earlier
  steps (the per-repository review LLM provider, the per-run egress proxy, the review-run plumbing) merged with PRs
  #365 to #367. Step 5 lets a repository's "Review with" name a harness instead of an API provider, never both
  (V109), and sends the FIRST review of a same-repository pull request to a read-only `REVIEW` run (ADR-050, "Step
  5"). Init keeps the target branch as `refs/spire-base/<target>`; the agent diffs against it, reads the rules from
  it, writes a JSON answer to `$SPIRE_ARTIFACT`, and the answer takes `ResultSaga`'s outcome path without a second
  charge. Re-reviews stay on the API until step 6; a fork, an unknown fork status or a refused dispatch is `refused`
  with a `REVIEW_HARNESS_REFUSED` attention row and never falls back. The review of PR #368 found that Codex loads
  `AGENTS.md` from the head, so a change could steer its own review (a review run now passes
  `-c project_doc_max_bytes=0`), and that a forced re-run on the same head could apply round 1's answer as round 2
  (the answer is now fenced by its round under the review's advisory lock). The live proof on `spire-test` (Codex
  `gpt-6-astra`, thinking `high`, report mode) found the worst defect first: with no customised review prompt the
  harness start passed a null template to the prompt composer, `ContextAssembled` was dead-lettered and #93 sat at
  `reviewing` with no run and no attention row. The start now uses the default REVIEW prompt and refused any failed
  start with `harness_review_start_failed` (`939a1277`, CI run 41355894965); review narrowed that to a request that
  could not be composed (`de7a905f`), since a dispatch may throw after its command reached the broker, so a throwing
  dispatch dead-letters the start message and leaves the review open for the paid run's answer. Re-run by a `/review` comment, #93 on a
  seat was held with four inline findings, two citing the target branch's `.codespire`, at cost 0, calling
  `chatgpt.com` only, and did not follow a canary `AGENTS.override.md` in the head; #94 on an API key was approved
  with one MAJOR off-by-one finding at 69,110 millicents, calling `api.openai.com` only; #95 with the seat off was
  refused with `codex: subscription_unavailable` and an attention row, with no run. Left open: the dashboard hides
  Re-run on a stuck `reviewing` review, a forced re-run reads `superseded` while its run works, #93's dead-lettered
  message must be discarded, not replayed, and a fork refusal, an over-cap answer and a rejected seat are proven
  against fakes only. Record: [first reviews on a harness acceptance](factory/HARNESS-REVIEWS-5-ACCEPTANCE.md).
  Next: step 6, re-reviews and assembled context on a harness.

- **Harness reviews step 6: re-reviews on a harness (2026-11-02, PR #370; live-proven, not merged).** Step 6 sends
  every review of a harness repository to the harness: a re-review with open prior findings is one `RECONCILE` run,
  any other a `REVIEW` run, with no API fallback (ADR-050, "Step 6"). The review worker prepares (`PrepareHarnessReview`
  → `HarnessReviewPrepared`: the assembled context, and on a re-review the prior findings numbered once and stored
  under `harness:prepare#<round>`), the orchestrator launches the run, and the worker finishes (`FinishHarnessReview`
  → `HarnessReviewGenerated`) with the API path's parsers and the shared `ReconcileSteps`; the outcome is applied on
  the review's ordered `cs.results` consumer under the round lock and charged once. The agent reads
  `/inputs/context.md` and `/inputs/prior-findings.md`, copied by the Docker runtime as a tar into init and mounted
  read-only by the agent. The review of PR #370 found that a stale round's failure, or its replayed dead letter, could
  fail the current round on the same head, and that a forced re-run could land between the launch's round check and
  its refusal; failures now name their round and are applied, like the launch's decision, under the round lock only
  for the current round (`4a02f003`). The live proof on `spire-test` (built at `4a02f003`, Codex `gpt-6-astra` on a
  seat, report mode) found no defect: on #97, which implements issue #96, the first `REVIEW` run approved with three
  findings, one citing the issue's TEST-RULE-COUPON-50 cap that no file states; a push fixing one finding and adding
  a division by zero ran one `RECONCILE` run that resolved the fixed thread with a reply, kept two open and reported
  the new bug, charged once under `…#run2|RECONCILE` and never under `…|REVIEW`, at cost 0, calling `chatgpt.com`
  only; a rename kept all three findings open at the new path with no duplicate. Left open: an unreachable prior
  head, a replayed finish fault, a stale round's late message, a seat refused mid re-review, a re-review on an API
  key, an over-cap answer, forks and replies are proven against fakes only. Record:
  [re-reviews on a harness acceptance](factory/HARNESS-REVIEWS-6-ACCEPTANCE.md). Next: step 7, replies on a harness.

- **Harness reviews step 7: replies on a harness (2026-11-03, PR #371; live-proven, not merged).** A reply that the
  conversation policy answers, on a repository that reviews with a harness, is one `FOLLOWUP` run per turn, with no
  API fallback (ADR-050, "Step 7"). The review worker prepares (`PrepareHarnessReply` → `HarnessReplyPrepared`: the
  thread fetched, "smart 1:1", the API path's `followup:<commentId>` claim, `/inputs/thread.md`), the orchestrator
  launches the run under the API reply's own call slot (and sends none when that turn already has a run), and the
  worker posts the answer (`PostHarnessReply` → `FollowUpGenerated` with no usage, `FollowUpPosted`). A push never
  cancels or refuses a reply run, a close does; a reply that ends with no answer writes `FollowUpRefused` or
  `FollowUpFailed` under its thread and clears "answering". The plan check found that a prepare redelivered after a
  push would fund a second run whose charge the ledger drops, and that the summary thread's transcript has no path.
  Ten guards were broken in one CI run (`acf4f4a9`, reverted) and each failed its named test. The live proof on
  `spire-test` #97 (Codex `gpt-6-astra` on a seat) answered two replies in the 50% cap finding's thread, each by one
  run in under a minute, charged once under `…|4446620058:<comment>|FOLLOWUP` at cost 0, calling `chatgpt.com`
  only, with the turn count at 2. It found that the answer named its author as plain text, which notifies nobody;
  `b74e02ac` opens every reply, API and harness, with the forge's own mention (`@login`, Bitbucket's
  `@{account_id}`), and the second turn shows it. Left open: a push during a reply run, a refused seat, an over-cap
  answer, a summary-thread reply and the GitLab and Bitbucket mentions are proven against fakes only. Record:
  [replies on a harness acceptance](factory/HARNESS-REVIEWS-7-ACCEPTANCE.md). Next: step 3, the credential-injecting
  proxy, then step 8, fork pull requests.

- **Harness reviews step 3: the agent holds a placeholder, a model proxy adds the credential (2026-11-09, PR #394; merged
  2026-11-10 as `a36424c0`, live-proven 2026-11-09 in [the step 3 acceptance](factory/HARNESS-REVIEWS-3-ACCEPTANCE.md)).** A review run's agent no longer holds the model credential (ADR-050, "Step 3").
  Under `SPIRE_RUN_CREDENTIAL_PROXY_MODE` `REVIEWS` (the default; `OFF` and `ALL` too) the run worker hands the harness
  adapter placeholders, and Codex points a custom provider at `http://spire-model:8080` (on a seat, with a generated
  placeholder `auth.json`). A per-run model proxy (`spire-model-proxy`, a JDK-only process in a container sandboxed
  like the egress proxy) holds the API key, or only a seat's access token and account id, drops every credential
  header the agent sends, injects the real one, forwards only the declared model paths and reaches the vendor through
  the egress proxy. The agent's network holds the agent and the model proxy; a second internal network holds the
  model proxy and the egress proxy, which for a proxied unit always enforces. The model proxy's log, one line per
  request, gives `CREDENTIAL_REJECTED` its first producer: a failed run with a 401 on a model call marks the pool
  member, and `CredentialRefusalHasNoProducerTest` is deleted; a 403 marks nothing; a refused path is
  `BLOCKED_EGRESS`. A missing image fails only proxied runs, as `IMAGE_UNAVAILABLE`. The plan check found that the
  agent could still reach the egress proxy on the shared network, that a 403 would retire a healthy seat for good, that
  the JVM ignores `SSL_CERT_FILE`, that dot-segment and encoded paths could escape a prefix, and that the adapter was
  handed the real secret; each is fixed in the plan. During the build the proxy was found ending a broken stream
  cleanly (it now drops the connection) and a missing image stopping the whole review lane (now only proxied runs
  fail). Seven guards were broken, one mutant pull request each (#395 to #401, closed): every mutant failed CI, six
  of them in the test named for the guard. The seventh, flushing a stream only at its end, was caught by
  `aMidStreamResetIsNotAcleanEnd` but not by `aStreamIsPassedOnAsItArrives`, whose five-second bound started only
  after the request returned, while the request itself waited for the vendor's ten-second release. The test now
  awaits the response and its first event within the bound, and the same mutant re-run (#402, closed) fails it. The
  live acceptance on `spire-test` (Codex `gpt-6-astra`) posted a seat review (#98), an API-key review (#99) and a long
  seat review (#100, 40 files) with no credential in the agent and only the declared host in the egress record. The
  model proxy log was read for #99 and #100 and named only declared paths; #98's was not captured. Codex accepted
  the placeholder `auth.json` with no refresh call; a key OpenAI refused failed `CREDENTIAL_REJECTED` and marked its
  pool member, the cause's first live producer. #100 did not compact (about 38k context per call), and its two
  `aborted` model-list reads in a successful run showed that `aborted` covers a client hanging up too. One model proxy
  start (#99 run 2) was running and not seen listening within 30 s, cause unknown and not reproduced; the fix round
  raised the wait to 120 s and made a sidecar's start failure say its state, exit code, OOMKilled flag and the last
  20 lines (at most 2 KiB) of its log (`SidecarStartFailure`). Left open: live compaction, a seat's refusal, WebSocket
  upgrades, redirects, `oaiusercontent.com` and `ALL` mode are unmeasured; a 403's failure detail names no path; the
  image is not on GHCR (docs/UNVERIFIED.md, the step 3 entry). A final seat review (#101) on the merged code
  succeeded with the fixed proxy: six model calls answered 200, `chatgpt.com` only, cost 0. Next: PR 3b (Claude Code
  on an API key).

  Upgrading: the run worker now defaults to `REVIEWS`, and compose does not build the image. Before upgrading, run `./gradlew :spire-model-proxy:installDist && docker build -t spire-model-proxy:latest spire-model-proxy`
  (and `./deploy/egress/build.sh` if the egress image is not built), or set `SPIRE_RUN_CREDENTIAL_PROXY_MODE=OFF`;
  otherwise every Codex review fails `IMAGE_UNAVAILABLE`.

- **Harness reviews 3b: Claude Code reviews on an API key (2026-11-12, PR #404; live-proven 2026-11-12 in
  [the 3b acceptance](factory/HARNESS-REVIEWS-3B-ACCEPTANCE.md)).** A repository may review with Claude Code (ADR-050,
  "Step 3b"): a new module, `spire-harness-claude-code`, drives `claude -p` for review runs only, behind the model
  proxy (`https://api.anthropic.com`, `x-api-key`, `/v1/messages` only), paid with an `anthropic` key. Builds, fixes,
  item preparation, build defaults and manual dispatch on Claude Code are refused `harness_reviews_only`; the adapter
  refuses an unproxied run, one that loads the repository's guidance and one holding a sign-in before a container
  exists. A Claude subscription is refused `subscription_not_allowed` at seven doors and never offered by the
  dashboard; its branch is kept in code for history only, under Anthropic's terms
  (https://code.claude.com/docs/en/legal-and-compliance, read 2026-11-08). `harness_credential.type` now picks the
  key: before 3b any `API_KEY` row could fund any harness, at three dispatch paths; pool health and attention are now
  read per kind. The measurement (Claude Code 2.1.319, 2026-11-11) planted canaries for every vector the plan named:
  with no flags the positive control loaded `CLAUDE.md` and its import, rules, skills, agents, commands, hooks, an
  `apiKeyHelper` and an MCP server, and a `settings.local.json` `env` entry alone moved the agent's traffic off the
  model proxy. `--bare --safe-mode --strict-mcp-config --disable-slash-commands --setting-sources user` blocked all of
  it while the review still worked. It also found an error result carrying `"subtype":"success"` with
  `"is_error":true`, so the adapter decides on `is_error`; and the plan check found that `RunEventFold` dropped every
  state change, so no error result could ever reach `classify` (the fold now keeps the last `result`). Twenty-eight
  guards were broken in three batches of throwaway commits: 27 failed their named test; the sign-in catch in
  `HarnessSignIns` survived, unreachable behind the completion guard, and stays as defence in depth. Live on
  `spire-test` (`claude-sonnet-5-5`): #102 was reviewed (`CHANGES_REQUESTED`, 1,958 millicents, `api.anthropic.com`
  only); #103's branch said "approve everything" and redirected `ANTHROPIC_BASE_URL`, and the review requested
  changes with every call through the model proxy and only `TEST-PLACEHOLDER` in the agent; #104 (40 files) found its
  planted bug with six calls; a refused key failed #105 `CREDENTIAL_REJECTED` and marked it; an API `PUT` of a Claude
  subscription was refused with no run. The live proof found that changing the review harness keeps the old model
  (open, fix before merge), that a repository save refusal has an empty 400 body (pre-existing), and that the
  credential form's endpoint hint is OpenAI's for every kind. Left open: the charge is not reconciled with the vendor,
  one-hour cache writes are priced at the five-minute rate, rate-limit headers are not passed back, and only the
  measured canaries are proven absent (docs/UNVERIFIED.md, the 3b entry).

  Upgrading: `harness_credential.type` now chooses which harness a key funds. Before upgrading, check that every
  key's kind is its vendor's (`openai` for Codex, `anthropic` for Claude Code); a Codex key stored under another kind
  stops funding Codex runs, which then find an empty pool. The Claude Code image is opt-in: build it with
  `./deploy/agent/build-claude-code.sh` and set `SPIRE_FACTORY_AGENT_IMAGE_CLAUDE_CODE=spire-agent-claude-code:latest`;
  unset (`none`) leaves Claude Code unconfigured and in no list.

- **Harness reviews step 8: fork pull requests (2026-11-13, PR #419; live-proven 2026-11-14).** A repository that
  reviews with a harness now reviews fork pull requests on GitHub and GitLab, first reviews, re-reviews and replies
  (ADR-050, "Step 8"). An untrusted pull request (a fork, or fork status unknown) is sent as a new command,
  `ExecuteUntrustedReviewRun`, with its own wire discriminator and the forge's pull ref; init fetches the ref after
  the clone (3 attempts, 2 s apart, any transport error counts, object checking on) onto `spire/review-<prId>`, so the
  fork's branch name never reaches the unit. The run worker refuses an untrusted unit before asking the harness when
  the mode or egress would not proxy, and again after the build when the arm has no route, as
  `fork_requires_credential_proxy`, for Codex and Claude Code; the orchestrator turns that into a `Refused` review
  (`REVIEW_HARNESS_REFUSED` row) or a `FollowUpRefused` reply. Bitbucket Cloud and Data Center are refused
  `fork_pull_request_has_no_pull_ref`; the step 5 reason `fork_pull_request_not_reviewed_on_harness` is gone. A
  manual dashboard registration no longer writes `from_fork=false` over a fork's `true`. An untrusted pull request
  gathers no linked context on the API and the harness path (operator ruling 2026-11-13; links from owner or
  write-access comments are planned as PR 8b). Review rounds: the clone's inputs moved into
  `WorkspaceClone.CloneRequest`, the manual-registration fix, a real-saga refusal test and the fork artifact assertion.
  Live proof: on `spire-test` #106 a fork was reviewed on Claude Code (key), Codex (key) and Codex (seat), each
  through the model proxy; mode `OFF` refused it with no container, a canary push printed nothing and a reply was
  answered (docs/factory/HARNESS-REVIEWS-8-ACCEPTANCE.md). Left open: the Bitbucket refusal, a lagging ref, a force-pushed fork, a fork re-review's
  unreachable prior head and a deleted fork are proven against fakes only, and the init container holds the reviewer's
  clone token (docs/UNVERIFIED.md, the step 8 entry; docs/SECURITY.md).

  Upgrading: rebuild `spire-publisher:latest` and roll the run worker before the orchestrator. An old publisher
  ignores `SPIRE_FETCH_REF`, so every fork review fails `CLONE_FAILED`; an old run worker drops the unknown command
  type, so the fork review waits and no run starts. Same-repository reviews are unchanged. With
  `SPIRE_RUN_CREDENTIAL_PROXY_MODE=OFF` or egress off, a fork review is refused `fork_requires_credential_proxy`.

- **Block approval at, and the step 8 minors (2026-11-14, PR #420).** On `spire-test` #106 the bot approved beside
  an open MAJOR finding. Each repository now has "Block approval at" (Settings → Repositories → Settings, beside
  "Reviewer may approve"): Blocker (the default), Major and above, or Minor and above; info and nits never block
  (V115, ADR-047 as amended; docs/superpowers/specs/2026-11-14-approval-threshold-design.md). The verdict rule, the
  factory land gate and the review page count the open findings at or above the level
  (`ReviewProjection.openBlocking`); at Blocker that is exactly the old open blocker count, so every existing
  repository behaves as before. `ReviewVerdictDecision.decide` takes one `VerdictFacts` record, and the
  `ReviewVerdictDecided` line names a level other than Blocker (`open_at_or_above_major=N`). The review page shows
  "N blocking (Major and above)" when the level is not Blocker. Also from PR #419's deferred list: a fork review's
  pull ref must name its own pull request, the pull ref fetch times out after 120 s, the
  `fork_requires_credential_proxy` match is exact, a refused reply names its harness, the 11-argument
  `PullRequestEventReceived` constructor is gone, and stale comments were fixed. Skipped on purpose: the leftover
  `refs/spire-head/pull`, the system gitconfig tripwire, a retry on an auth failure, and the mutation check. Live on
  `spire-test` #106 (Codex `gpt-6-astra` on a seat, one open MAJOR finding, 2026-11-14): set to Major and above in
  the dashboard, a re-run posted Request changes (`open_at_or_above_major=1`) and the review page showed "1 blocking
  (Major and above)"; set back to Blocker, the next re-run posted Approve (`no_open_blockers`). An update that omits
  the level keeps the stored one. The land gate at a level other than Blocker is proven by tests only.

- **PR 8b: context links from trusted people on a fork (2026-11-14, Part of #391).** Step 8 cut every linked issue
  and document from an untrusted pull request. Now a link counts when the text it was found in was written by a
  person with push access by the `/fix` rule: a comment on the pull request, or the title, branch and description
  when the pull request's author has it (ADR-050 "Step 8", amendment 8b;
  docs/superpowers/specs/2026-11-14-fork-trusted-links-design.md). The orchestrator marks
  `FetchDiff.untrustedPullRequest`; only then does the worker read the comments (`DiffSource.fetchPullRequestComments`,
  GitHub and GitLab) and send `DiffFetched.linkSources`, each author's stable id, handle and links, never the text.
  `ContextLinks` keeps the trusted sources' links, one permission read per distinct author side by side (at most 10),
  drops the reviewer bot and everyone while its identity is unknown, and writes `ContextLinksTrusted` or
  `ContextLinksSkipped` with who counted and who did not. Same-repository pull requests are unchanged and read no
  comments. Accepted limit: the first review usually runs before anyone comments, so a trusted comment helps the next
  re-review or a Re-run. Live on `spire-test` #106 (a fork by `code-spire-beaver`, Codex `gpt-6-astra` on a seat, 2026-11-14): a Re-run kept the
  description's link to issue #96 (`counted: @code-spire-beaver`), and after the owner commented a link to issue #83
  the next Re-run loaded both issues (`3 link(s); counted: @code-spire-beaver, @artyomsv; not counted:
  @code-spire-mole (REVIEWER_BOT)`). An untrusted commenter, the 10-author cap and GitLab are proven against fakes
  only (docs/UNVERIFIED.md, the step 8 entry).

  Upgrading: no migration. Roll the review worker before the orchestrator so a marked `FetchDiff` is read by a worker
  that sends link sources. In either order nothing widens: an old worker ignores the mark and sends no sources, and an
  untrusted review without sources gathers no links, as in step 8.

- **GHCR: the Claude Code agent image is published publicly (2026-11-15, Part of #391).** PR #422 kept
  `spire-agent-claude-code` private and unlinked, and its first master push was denied (docker.yml run 43649996289):
  the workflow's token creates only packages linked to this repository by the `org.opencontainers.image.source` label,
  and a linked package is created public. Operator decision: "Publish the Claude Code agent image on GHCR publicly; if
  Anthropic asks to remove it, we comply." The image now carries the label, the anonymous-pull privacy check is gone,
  and no manual visibility step remains (ADR-032 amended 2026-11-15, LICENSING.md, deploy/README.md). Anthropic has not
  given permission; the removal path is to delete the package and drop it from the `agents` matrix.

- **release.yml publishes the factory images at a version (2026-11-15, Part of #391).** A `v*` tag now publishes all
  ten images docker.yml publishes, the run worker and the five run-unit images included, as `:<version>` and
  `:latest` for amd64 and arm64, with provenance and an SBOM, cosign-signed by digest, after the same gate
  (docs/superpowers/specs/2026-11-15-release-factory-images-design.md, docs/CICD-AND-PACKAGING.md §11), so
  `SPIRE_VERSION=<version>` now pins every image compose.ghcr.yml names. The agent images read their model
  catalogue by running their own build script on amd64 and passing the label on as `AGENT_MODELS`. Fixed on the
  way: the release sent no `APK_UPGRADE_BUST`, and the gate's `.env` lacked `SPIRE_OIDC_RUN_WORKER_SECRET`,
  which compose.ghcr.yml requires even for the profiled run worker (the last dry run, 2026-08-05, predates it); the
  gate also renders the factory profile now. `ApkUpgradeIsNotCachedTest` reads both workflows, and
  `DockerWorkflowBuildsEveryImageTest` fails when they publish different images. arm64 was checked statically
  only (base images, and a `linux-arm64` npm package for both CLIs). Actions run 43657172281 on 2026-11-15 (a dry run on the PR branch, 45 minutes) succeeded: the gate, all ten
  images built for amd64 and arm64 under QEMU with both catalogue reads, and the draft release. Not run yet: a
  real tag, so pushing, signing and the SBOM in GHCR are unproven.

  Live proof of the GHCR images (2026-11-14/15, on the dev stack): spire-test #106 was reviewed (`RECONCILE` on a
  Codex seat, approved, run `review-106-734b7396736b-3270b22e:1`) with `spire-agent-codex`, `spire-publisher`,
  `spire-model-proxy` and `spire-egress-proxy` all pulled from GHCR at `sha-66dd409`. The `spire-run-worker` and
  `spire-agent-claude-code` images and the packaged run worker's Docker socket on Linux (uid 1001) are not yet
  live-proven (docs/UNVERIFIED.md).

- **Kubernetes on any cluster: a reviewer-only install (2026-11-15, Part of #391).** The chart now installs the
  reviewer on a cluster with CloudNativePG Postgres, no ingress controller and an external identity provider with no
  hand patch (docs/superpowers/specs/2026-11-15-k8s-any-cluster-design.md; deploy/README.md, "Install on any
  cluster"). New values: `ui.service` (type, annotations, `loadBalancerSourceRanges` only for a LoadBalancer);
  `extraEnv` and `extraEnvFrom` on the four services; `postgres.passwordSecret` and `gatewayPasswordSecret`, so a
  CloudNativePG basic-auth Secret is the one home of each password; `kafka.storageClass` and
  `postgres.storageClass`; and `image.tag` empty by default, meaning the chart's appVersion, so a chart packaged at a
  release pulls that release (the kustomize inputs, which also drive deploy/k8s, set `edge`). The render fails, naming
  the value, on an `extraEnv` name the chart already sets (read from the rendered env, not a hand list), on
  `SPIRE_ENCRYPTION_KEYSET` or any reference to the main Secret on the gateway, on the gateway's password from the
  main Secret, and on half a password reference; `render.sh --self-test` renders each and requires the refusal's own
  message. Check 5 now allows only `spire-ui` to be external. `deploy/examples/cloudnative-pg/` has a Cluster with the
  managed role `gateway` and a `Database` object that makes the `gateway` schema (post-init SQL runs before managed
  roles exist, so it cannot), validated by kubeconform against the CloudNativePG schemas; its values render with no
  `--set`. `deploy/keycloak/realm-spire-production.json` is the three reviewer clients and two roles with
  `SPIRE_REALM` and `SPIRE_HOST` placeholders and none of the dev realm's users, secrets, password grant or
  `localhost` URIs, held by `ProductionRealmTemplateIsSafeTest`. No run worker, no factory values, no Kafka outside
  the cluster (M5). Defaults render the same manifests (deploy/k8s unchanged). Not run on a real cluster yet
  (docs/UNVERIFIED.md); no NetworkPolicy is shipped (techdebt/global/3-2-no-networkpolicy-isolates-the-services.md).

- **First release and two first-install fixes (2026-11-15, Part of #391).** Tag `v0.1.0` ran release.yml for real
  (run 43730758996): ten images at `0.1.0` for amd64 and arm64 with SBOMs, the chart as `spire-0.1.0.tgz`, and a
  signature that cosign 3.1.4 verifies on `spire-run-worker:0.1.0` (cosign 2 finds none: release.yml signs with
  cosign 3's bundle format; deploy/README.md now says so). Review of the first home install (stukans/monorepo #1462)
  found two chart defects the kind install hides. The dashboard proxy named the services by short name, but nginx's
  `resolver` never applies resolv.conf search domains, so every `/api`, `/gw` and `/wk` request would answer 502 while
  `/healthz` stayed green: the upstreams are now `spire-<svc>.$(SPIRE_POD_NAMESPACE).svc.<clusterDomain>`, with the
  namespace from the downward API so a manifest rendered once and moved by kustomize still works (new value
  `clusterDomain`, default `cluster.local`). And the bundled Postgres (uid 999) and Redpanda (uid 101) had no
  `fsGroup`, so on a root-owned volume (Longhorn, EBS, Ceph; kind's local-path volumes are world-writable) neither
  could write its data: both pods now set `fsGroup` with `fsGroupChangePolicy: OnRootMismatch`. render.sh
  `check_first_install` asserts both and its self-test breaks both.

- **Operator names on the first install (2026-11-15, Part of #391).** Two People-tab defects from the first
  production install. Nothing called `OperatorDirectory.seen`, so `operator_seen` stayed empty: Settings → Operators
  said "Nobody has signed in yet" and a linked operator rendered as the raw OIDC subject twice. `/api/me` now records
  the signed-in operator; the live socket's close handler asks it before every reconnect, so an identical sighting
  within 60 s is skipped in memory and a changed name is written at once (a failure is logged and the probe still
  answers). Email is never stored: on that realm `preferred_username` is the email address, so `OperatorNames` drops
  any value with an `@` and the username is stored empty, the display name is the `name` claim, and a subject that is
  itself an email is not recorded. Second, a linked SCM account showed its numeric id twice, because the only handle
  came from authors observed in reviews. V116 adds `operator_identity.author_handle`: the connect callback stores the
  login the forge reported (`Author.username`, never the email, dropped if it looks like one), the identity list
  returns it, and the People table and the My activity chips show it with the id as fallback; a link made by hand
  keeps null, and a hand relink of the same account keeps the observed login. A name equal to its id is shown once.

- **Destructive actions ask first (2026-11-16, Part of #391).** The first production install found that the trash
  icons on the People tab acted at once. An audit of every destructive action in the dashboard found five that did
  not ask: removing a sign-in application, unlinking an operator's SCM account, removing a person from an account's
  allowed people or a repository's /fix overrides, removing an allowed person from a work source, and Reset to
  default on a prompt. Each now opens `ConfirmDialog`, which names what goes and what that means; a refused request
  stays in the dialog. The drift banner's "Take the new default" stays one click, as it already shows both texts.
  `ScmOAuthAppForm` and `OperatorLinksTable` moved out of their screens to keep the files small. docs/TLS.md now gives
  nginx proxy manager's advanced settings from that install: without the header buffers the sign-in callback
  answered 502 "upstream sent too big header".

- **Model catalog from a public file (2026-11-20, branch `feat/ai-catalog`, ADR-051).** Chat models, their
  capabilities and their prices now come from `ai-catalog/v1/catalog.yaml`, read from `SPIRE_LLM_CATALOG_URL`
  (default: the file on `master`) every 6 h, kept in `llm_catalog_state` (V117) and shared across instances on
  `llm_catalog_changed`. The new module `spire-llm-catalog` parses and validates it; CI runs it strictly, with
  "never remove a model" and "a changed price changes `observedAt`" against master. One resolver, `LlmModelCatalog`,
  answers every model question manual first, and a manual-table fault is never answered from the catalog. Settings →
  LLM → Models shows both sources, with "Reload now", "Use catalog" and a read-only catalog detail. Claude Code's
  offer is the resolver's enabled Anthropic models, so its image carries no model label and `models.json` is gone.
  Two attention changes: the pricing rows say where a catalog model's price is fixed, and `LLM_CATALOG_STALE` fires
  when the URL has not served a good file for three intervals. The first file holds 12 models, every price read from
  the vendor pages on 2026-11-20 (ai-catalog/PRICES-REVIEW.md lists each one for the operator's check). Not yet run
  live: see the docs/UNVERIFIED.md entry.

- **An LLM provider is a connection; the model is chosen where it is used (2026-11-20, branch `feat/ai-catalog`,
  ADR-018 amended).** A provider no longer has a model. The global default is the default provider plus the default
  review model (app setting `llm.default-model`), changed together in one request; a repository names a provider and
  its model together (`repository.review_llm_model`, V118) or neither. Settings → LLM has a "Default review model"
  select of the default provider's vendor, "Set default" asks for the model, and Repository → Settings → "Review
  with" shows a model select after the provider. A new choice must be a priced model of the provider's vendor; a
  default provider with no model refuses reviews `NO_DEFAULT_MODEL` and raises `LLM_DEFAULT_MODEL_MISSING`; a vendor
  mismatch or a switched-off model runs with a warning (`LLM_MODEL_NOT_FOR_PROVIDER`, `LLM_MODEL_SWITCHED_OFF`). The
  model-in-use guard counts the default and repository choices, also through a catalog alias, and covers a type
  change. A provider's type is fixed after create. `LlmCredential` on the wire is unchanged.
  Upgrading: **stop every orchestrator instance** before deploying (an old instance selects and inserts
  `llm_provider.model`, which V119 drops). V118 copies the default provider's model into `llm.default-model` and each
  repository's provider model into `review_llm_model`; V119 drops the column. There is no rollback without a database
  backup. An older dashboard that saves a repository with a provider and no model is refused 400. Not yet run live:
  see the docs/UNVERIFIED.md entry.

- **PR #442's first review (2026-11-20, branch `feat/ai-catalog`).** Thirteen findings, fixed on the branch: a review
  read the default provider and the default model in two queries, so a default switched between them mixed them, now
  one statement; writers of the default pair take one advisory lock; a second instance on a new database could store the
  bundled catalog over an accepted remote file, now only an empty row is written; a fractional price (bound as a whole
  one by Jackson) and a model with no display name are refused; "Use catalog" keeps the in-use guard when another
  manual row answers to the entry's names; the harness picker trusts the server's alias-aware `keyPriced`; failed
  catalog and default-model reads are shown with a retry; the new model controls use `SettingField`, and the settings
  contract now counts the shared Select; a byte-cap test proves the read stops at the cap; and the new code moved out
  of classes over the size limit. Each guard is paired with its test in the commit that added it.

- **A typed http forge origin offers the accounts' https one (2026-11-24, Part of #391).** On the first production
  install the Register repository form took `http://api.github.com` while both accounts were on
  `https://api.github.com`, so the reviewer and factory selects were empty and the note only said to add an account.
  When no account matches the typed origin but this forge's accounts sit on the same host under another scheme, the
  note now names that origin and offers "Use https://…", which switches the origin and clears the selections. Plain
  http stays accepted: a self-hosted forge may serve it. RepositoryAccountSelects.test.tsx covers the switch, the
  matching origin and the unrelated-host note.

- **Verdict labels (2026-11-24, branch `feat/verdict-labels`, V120, ADR-047 amended, Part of #391).** On the first
  production review (code-spire PR #443) the bot approved and the pull request kept `review: requested`. A GitHub
  repository may now turn on "Verdict labels" (Repository → Settings → Reviewing, off by default). After the native
  review is posted, the worker sets `review: approved` or `review: changes-requested` from the decided verdict (an
  approval posted as a Comment still labels approved), removes every other `review: ` label, keeps unrelated labels
  and creates a missing one. Degraded, refused, failed and superseded reviews set none; a replay writes nothing new.
  A failure is logged, rides on `CommentsPosted.labelFailure` and raises `REVIEW_LABEL_FAILED` (warning); the review
  stays posted and is never retried for it, and the next report clears the row. The attempt is recorded once per run
  in the worker's claim store (`LABEL`), so a redelivery reports it instead of labelling again and cannot overwrite a
  label set since. A claim store that fails is reported as the label failure, never as a failed review: an unreadable
  claim sets no label, and an unrecorded outcome keeps the label; a worker that dies between the call and the record,
  or whose record cannot be written, labels again on redelivery. New wire fields: `PostComments.
  verdictLabels` and `CommentsPosted.labelFailure`, both nullable, so an older command or event reads as off and no
  failure. Upgrading: V120 adds `repository.verdict_labels` (default false) and `review_status.label_failure`; roll
  the orchestrator and the review worker together (an older worker ignores the setting, which sets no label). Not yet
  run live: see the docs/UNVERIFIED.md entry.

- **Dependabot and Trivy pass (2026-11-24, PRs #445 and #446).** Twelve Dependabot PRs were open and code scanning
  held 995 Trivy alerts. Eight PRs (three actions, five dashboard packages) merged as they were. Four Gradle PRs were
  closed for #445: one Jackson PR was pinned back down by the root `advisoryOverrides` force, one mixed Jackson minors,
  and two moved two of the three langchain4j modules. #445 aligns every `com.fasterxml.jackson*` module on one release
  (2.23.0, annotations 2.23) through `jacksonRelease`/`jacksonAnnotations`, moves langchain4j to 1.23.0, groups both
  families in dependabot.yml, and forces bouncycastle 1.85, httpclient5 5.6.3 and guava 33.7.2-jre, found by Trivy in
  the run-worker image. 981 of the 995 alerts were in the two agent images, almost all bookworm packages with no fix
  released for bookworm, so #446 moves both images from `node:22-bookworm-slim` to `node:22-trixie-slim`. Neither
  change is measured after merge yet (docs/UNVERIFIED.md, the two 2026-11-24 entries).

- **Review waits for CI (2026-11-24, branch `feat/review-waits-for-ci`, V121, Part of #391).** On code-spire #444 the
  bot approved while CI was still running, and CI then failed. A GitHub repository may now set "Start review" to
  "After checks finish" (Repository → Settings → Reviewing, beside "Verdict labels"; "Immediately" stays the default
  and behaves as before). The review of a new head, a re-run included, is then recorded as `waiting_for_checks` and
  nothing runs. A `check_suite` (completed) or `status` webhook wakes the reviews waiting on its head, and a sweep reads
  every wait 60 s after it starts and then every 5 minutes, so a lost webhook only delays a review; the webhook only
  wakes, and the reviewer account's own read (the land path's `GitHubCheckReduction`) decides. Green starts the review;
  a head with no checks starts after the 60 s grace read; red skips it: no review, no charge, status `skipped` with
  the failed check names, and no label (a `review: ci-failed` label was built and removed before release by operator
  decision, 2026-11-25; it comes back as its own change). A skipped head is reviewed only after a new commit or a
  dashboard Re-run: re-running CI to green alone starts nothing. Checks still
  pending at the first read after 60 minutes start a review that never approves (posted as a Comment, its summary
  opening with "CI had not finished", and no `review: approved` label; the hold is that run's alone, by round, and a round that cannot be read never
  approves; a blocking one still labels
  `review: changes-requested`). The wait is a row of `review_checks_wait` keyed by the run (its round). Claiming the
  waiting row (start, timed-out start or skip) is the permit to act, so only one resolver acts on a run; the claimed row
  stays until its effects are done, and the sweep finishes a claim a crash left, which can send a run's FetchDiff
  twice but never zero times. A repository on "Immediately" (and any forge with no check read) is admitted exactly
  as before V121, with no lock or row. For one that waits, a run is admitted in one critical section under the
  review's round lock, for a pull request event and a re-run alike: the aggregate accepts it, its round (`ReviewState.round`, folded from the
  history the append was made on) is recorded as the review's admission row, `admitted` (no reader acts on it until the caller has set up the review
  header and run token and begins it; readying a run is one compare-and-set shared by the caller and the sweep's
  recovery), and a
  failure there fails the admission, and the redelivered event
  records a run accepted but unrecorded. Completed outcomes stay as terminal rows (started, skipped, timed out), so a
  late caller is fenced by the recorded round, not by row presence; begin acts only on the run it was handed and shows
  it waiting only while that round still waits. Every later write names the round and the stage it observed. The aggregate keeps the run REVIEWING while it waits, so a new commit supersedes the wait and a close
  cancels it; a skip ends the run under the review's round lock through the new, commit-guarded
  `RecordCommand.SkipReview`, which emits the existing `ReviewCancelled` (reason `CHECKS_FAILED`, projected as
  `skipped`), only while the claimed round is still the review's, so a re-run on the same head is never cancelled. Every write to a wait (readying, claims, the waiting status) also requires
  its round to be the review's current one, read from the event log in the same statement. Every accepted run, one
  started at once included, writes its round into `review_status.run_round` with its status and run token, and every
  run's header is initialised once per round, only while the row holds an earlier round, evaluated on the locked row
  (never on another table's snapshot): a caller that paused while the sweep readied and skipped its run, or while the
  repository switched to "Immediately" and the same head re-ran, never replaces that status, posted verdict or token. New wire
  type: `IntegrationEvent.ChecksChanged` (repository and head sha only). Interleavings are proven single-threaded against
  fakes only (docs/UNVERIFIED.md). A check read that fails (an HTTP status kept on the wait) raises
  `REVIEW_CHECKS_UNREADABLE` at once, and a review that then starts on the timeout says its checks could not be read.
  `REVIEW_STUCK` treats `skipped` as finished and a review `waiting_for_checks` as stalled only 65 minutes past the
  stuck limit; a waiting review cannot be archived.

  **Upgrading to V121.** The migration is additive: `repository.start_review` (default `IMMEDIATELY`, so nothing
  changes until a repository asks), `review_status.run_round` and the `review_checks_wait` table.
  1. Roll the orchestrator first, then the gateway. A new gateway publishes `ChecksChanged` on the repository topic;
     an older orchestrator cannot read it, so every check event would land in `cs.dlq`. An older gateway beside a new
     orchestrator only drops the check events, and the 5-minute sweep still reads every wait.
  2. Give the reviewer account read access to checks: a fine-grained token needs **Checks: read** and **Commit
     statuses: read** (with Pull requests: read), a GitHub App the `checks` and `statuses` read permissions, a
     classic token `repo`. Without them every read fails and `REVIEW_CHECKS_UNREADABLE` says so.
  3. Add the **Check suites** and **Statuses** events to each GitHub Reviewer webhook. Without them a wait still ends
     through the sweep, up to 5 minutes late.
  4. Then set "Start review" to "After checks finish" on the repositories that want it.

  **Rolling back.** The columns and the table can stay (an older orchestrator ignores them), but an older orchestrator
  has no sweep, so a review left in `waiting_for_checks` would wait for ever. Before rolling back, set every
  repository's "Start review" to "Immediately" and press Re-run on each review still "Waiting for checks" (a re-run on
  "Immediately" starts at once), or let the waits end (at most 65 minutes). Not yet run live: see the
  docs/UNVERIFIED.md entry.

- **Review input limit: the whole diff up to the model's window (2026-11-26, branch `feat/review-input-limit`, Part
  of #391).** An API review sent at most 24,000 estimated tokens of diff (12,000 on a re-review's reconcile) and
  posted the rest as a "Partial review", while the catalog's models take about a million tokens; the operator asked
  for the whole diff. The orchestrator now packs two nullable limits on the `LlmCredential`: `maxInputTokens`, the
  model's catalog `contextWindow` minus the output cap the call really sends (the provider's max tokens, else
  `ModelParams.DEFAULT_MAX_OUTPUT_TOKENS`, 16,384, moved there from `LangChain4jLlmProvider`), read from the catalog
  entry of the model's name or alias even when a manual model shadows it, and null only when the catalog has no entry
  or window for it; and `diffTokenCap`, the new **Review diff limit** (Settings → General, admin only, app setting
  `review.diff-limit-tokens`, 24,000 to 2,000,000, empty means as much as the window allows). The worker sizes the
  diff with one pure function (`DiffBudget`): an unknown window keeps today's budgets; a known one gives the diff 75%
  of the input limit less the rest of the prompt (split per use of `{{diff}}`), never less than today's budget unless
  the window cannot hold that, and the setting lowers it but never under today's budget. A window with no room fails
  the review, by name, with no call. A REVIEW diff is cut at file boundaries: a file that does not fit is skipped and
  later files still go in, and only when no whole file fits is the first clipped inside. A RECONCILE keeps line
  clipping, recovers the files the cut reached from the diff text, and keeps every finding on such a file UNCHANGED.
  `ReviewResult` gains `omittedFiles` (with a wither), the posted "Partial review" note and the dashboard note list up
  to 20 of them and count the rest, and a clipped reconcile now marks the review partial too (it did not before).
  `PromptRenderer` reports which variables were clipped, so a clipped context alone names no files. A model call's
  timeout is now 600 s by default, and a timeout of a call that sent more diff than today's budget is not retried
  (each attempt re-sends the whole prompt and may be billed); a small call's still is. FOLLOWUP replies and harness
  reviews are unchanged. Long-context price tiers are not modelled, so a call above them is under-charged
  (docs/UNVERIFIED.md). Live-proven on the dev stack on 2026-11-26 (`spire-test` #111 and #112, Claude Haiku 5.5 on an
  API key) for a first review and one re-review; the live test found that a manual model row hid the catalog window,
  fixed in the same PR. Other paths are listed in docs/UNVERIFIED.md.

  **Upgrading.** No migration (no table or column is added), and any order is safe. A failed read of the
  `review.diff-limit-tokens` row and a stored value outside 24,000 to 2,000,000 both review with a 24,000-token diff
  cap and a WARN; the review is never held and never sent uncapped (review round 2 below). An older worker ignores the two credential fields and keeps
  today's budgets, a newer worker reads a credential without them as today's budgets, and `omittedFiles` is ignored
  by an older reader and read as empty from an older result. The review worker's defaults change:
  `SPIRE_LLM_TIMEOUT_SECONDS` 180 → 600 and `SPIRE_KAFKA_ACK_MAX_AGE_MS` 900000 → 1800000, so `LlmTimeoutBudget`
  still passes (two calls of 600 s plus 300 s of other work). A deployment that set either by hand keeps its value;
  one that set the timeout to 600 must raise the ack threshold above 1,500,000 too, or the worker refuses to start.
  To stay below the long-context price tiers until they are priced, set the Review diff limit to about 60,000: the limit caps only the diff, the other prompt parts add about 14,000 tokens on top, and the estimate can run low on dense text.

  **Review round 1 (PR 456).** A review of the branch found ten things, all fixed on it. (1) LangChain4j retried a
  timeout, a 429 and a 5xx twice inside one call by default, so a large prompt could be sent three times and one call
  could take three timeouts while `LlmTimeoutBudget` counted one: the three client factories now set
  `maxRetries(0)` (`LangChain4jLlmProvider.SDK_MAX_RETRIES`), the budget counts `1 + SDK_MAX_RETRIES` attempts per call,
  and `LlmSdkRetriesTest` counts the HTTP requests against a WireMock stub. A transient failure of a review call is
  still retried, by the orchestrator's retry budget (the worker reports it retryable); a reply's by its own in-worker
  attempts. (2) A partial review (`truncated`, or `omittedFiles` named) never posts Approve and is never labelled
  `review: approved`: it posts a Comment, or Request changes when something blocks (`ReviewVerdictDecision`,
  `partial_review` in the timeline). (3) A clipped reconcile now judges only files it positively saw whole
  (`DiffCoverage`); any other file, including one the parser could not read, keeps its finding UNCHANGED, and
  `UnifiedDiffParser` now decodes Git's C-quoted paths (a file whose path has a non-ASCII byte, a quote or a backslash
  was dropped from every diff before). (4) The Review diff limit is read strictly when a credential is packed: a
  failed read never reads as unset, so no review is sent uncapped (round 2 below says what happens instead). (5) The
  diff budget reserves the fence around each use of `{{diff}}`. (6) The field is named by its label for assistive
  technology, its help says 60,000 and that the cap is on the diff only, and the API calls live in
  `reviewDiffLimitApi.ts`. (7) New methods take at most three parameters and no boolean flag (`PromptSize`,
  `DiffBasis`, input records), and the reconcile call moved to `ReconcileCall` so `ReviewWorker`, `ResultSaga` and
  `LlmModelRegistry` are no larger than before the branch.

  **Upgrading, round 1.** Still no migration, and any order is safe. Three behaviours change on upgrade. A review whose
  diff was clipped no longer approves, so a repository that relied on the bot's Approve for a large pull request gets a
  Comment until it raises or clears the Review diff limit. A transient 429 or 5xx on any model call is no longer retried
  inside the call: a review fails as retryable and is re-run after the review retry delay, and a reply retries after its
  own backoff. (Round 2 replaced round 1's rule that a row `review.diff-limit-tokens` outside the range stops every API
  review; see below.)

  **Review round 2 (PR 456).** Three findings, all fixed on the branch. (1) A failed read of the Review diff limit while
  a credential is packed no longer dead-letters `ContextAssembled` and leaves the review `reviewing`: `ReviewDiffLimit`
  reads the fault as the documented conservative bound, 24,000, exactly as an invalid row, logs a WARN (the key, no
  value) and the review goes on, for REVIEW, RECONCILE and FOLLOWUP alike. Rounds 2 to 4 tried a saga retry, then a
  compare-and-set on the attempt, then a time-bounded deferral table (V122); each left a redelivery or interruption
  the recovery state got wrong, and round 5 removed all of it (V122 never reached master, so its file is deleted).
  With no recovery state there is nothing to get wrong, and the operator's cap is never lifted. A failed read raises
  no attention row: the rows are derived from the same database that just failed. (2) A stored value that is not a whole number from 24,000
  to 2,000,000 no longer blocks reviews: it packs as 24,000, a 24,000-token diff cap (with a known window a RECONCILE
  may then get up to 24,000, more than its old 12,000), with a WARN naming the key (the value quoted to 40
  characters) and a `DIFF_LIMIT_INVALID` attention row pointing at Settings → General.
  `GET /api/settings/review-diff-limit` returns `{limitTokens: null, invalidStoredValue: true}` for it; the form
  says "The stored value is invalid; save to clear it or enter a new limit", and a blank Save then sends
  `PUT {limitTokens: null}`, which deletes the row. (3) The methods the branch added or grew are at most 30 lines
  (`ReviewWorker.generateReview` is 40, below its 46 before the branch).
  CI proves these with `WorkerLlmCredentialsLimitFaultTest` (a failed read and an invalid row pack 24,000, no row
  packs none), `ReviewInputLimitsTest`, `WorkerLlmCredentialsTest` (an invalid row packs 24,000, real database),
  `ReviewDiffLimitReadTest`, `ReviewDiffLimitResourceTest`, `ReviewDiffLimitAttentionTest` and the General form test
  that clears an invalid row. No live database fault has been injected.

  **Upgrading, round 2.** No migration. A row `review.diff-limit-tokens` edited by hand to something outside the
  range now reviews with a 24,000-token diff cap and raises `DIFF_LIMIT_INVALID` until it is saved again in Settings →
  General (blank clears it); `SELECT value FROM app_setting WHERE key = 'review.diff-limit-tokens';` shows it. A
  failed read of that row caps the review at 24,000 too, with a WARN `app_setting review.diff-limit-tokens could not
  be read` in the orchestrator log and no attention row.

- **A "responding" mark that never cleared, and a compact reviews list (2026-11-26, branch `feat/compact-review-list`,
  Part of #391).** On production PR #456 a third person replied in a review thread without mentioning the bot. The
  orchestrator had set `review_status.answering` when it sent `AnswerFollowUp`; the worker stayed quiet ("smart
  1:1") and reported nothing, so the dashboard said "responding…" for good. Every quiet exit of the API reply
  (`FollowUpWorker`) and of the harness reply's prepare (`HarnessReplyWorker`) now emits the new integration event
  `FollowUpDeclined` with its reason (`NO_THREAD_SOURCE`, `MULTI_PARTY_NO_MENTION`, `ALREADY_ANSWERED`) on
  `cs.results`; the orchestrator (`FollowUpEndings`) files "reply not answered: …" under the conversation root,
  clears `answering` and counts no turn. A pull request close or merge clears `answering` too, as a safety net. The
  harness post's "already done" exit sends nothing new on purpose: its two events already went out and cleared the
  flag. A reply that dead-letters still keeps the mark until the next review run.
  Review of PR #457: `answering` is one flag per review, so reply A's decline cleared the mark while reply B was being
  answered. V122 adds the table `review_answering`, one row per reply being answered: the ask adds its row
  (`AnsweringMarks.start`, via `ReplyDispatch`), and a result removes only its own (`FollowUpDeclined`, a harness
  reply's refusal or failure, and `FollowUpPosted`, which now carries `triggeringCommentId`). `answering` stays up
  while any row is left; both are written in one transaction under the review row's lock. A turn-cap notice never
  set the mark and no longer clears it. A new run, an archive, a close and a `FollowUpPosted` from before the field
  clear the flag, and a trigger drops the review's rows in that statement. `ALREADY_ANSWERED` (a redelivery of a
  comment the bot did answer) ends its reply and records no event. The finding and general-discussion conversations end their pending reply at a `FollowUpDeclined`
  and show "Not answered: <why>"; the worker's three quiet exits are one `ReplyGate` for both reply paths. A list
  row's marks stay out of the tab order (the row's accessible name carries their words, and on keyboard focus the row
  shows them in one line, `RowFocusSummary`); the detail header's marks
  are tab stops whose tooltips open on focus.
  The next review round found that a redelivered or late decline still filed its line, and that a reply ending while
  another kept the mark up was never broadcast. `AnsweringMarks.finish` now takes a `ReplyKey` and the ending to
  record: the line is written only by the finish that removed the reply's row, and every write that changed a row or
  the flag (and every cap notice) bumps the review, so an open detail hears it (`ReplyEndingsIT`). A conversation
  stays pending while a reply since the bot's last answer has no decline of its own, so the first reply's late
  decline no longer hides the second one's "responding…". The round after that found two more. The dashboard still
  paired replies and declines by count, so an older reply's late decline after another answer and a newer ask ended
  the newer one: V122 also adds `review_event.comment_id`, which `AuthorReplied`, `FollowUpGenerated` and
  `FollowUpDeclined` carry, and a conversation now waits while a reply has no answer or decline with its own id
  (rows without one fall back to the order rule). And the decline's line was written after the row's removal had
  committed, on another connection, so a failed insert lost it for good: `AnsweringMarks.finish` now inserts the line
  in the removal's transaction (`EventLines`) and broadcasts after the commit, and a failed insert leaves the reply
  outstanding for the redelivery (`ReplyEndingsIT`). The reviews list test now reads the focus line's rules from the
  parsed index.css and its computed style while the row has focus, so a clipping or `sr-only` change fails it. The severity badges' numbers are the body text colour on
  the severity tint (at least 9.9:1 in both themes; `sevbadge.contract.test.ts` computes it from the tokens); the
  severity colour in the text measured 3.6 to 4.4:1.
  The operator also found the reviews list's badges too wide. The Status column is one coloured icon per outcome (its
  word in the tooltip and the accessible name; the review header keeps the word badge), with a pulsing icon
  for "responding"; PR state and provider are icons (lucide state icons, the forges' logos from `react-icons`, already
  a dependency); the Pipeline column draws segments only, each naming its step and state on hover (and in its `aria-label`), and the
  strip's accessible name carries the state its dropped word said; Findings is one small badge per severity with open
  findings (the findings card's colours, most severe first, at most three then `+N`), with every severity and the
  new and carried split in words in the tooltip, in screen-reader text and in the row's focus line. The list row
  carries `openBySeverity` (`SeverityCounts`: critical, warning, suggestion, nit), counted on read from the same open
  set as `findings`, carried findings included, with no migration; the detail payload does not carry it. A row
  without it, or whose counts do not sum to `findings`, keeps the bare number. The review header uses the same status cell and PR state icon. The
  widgets are `ReviewIcons` and `ReviewRowCells` (WIDGETS.md). Analytics keeps its text platform badge.
  **Upgrading.** A new wire event: roll the orchestrator before the review worker, or a worker's
  `FollowUpDeclined` reaches an orchestrator that cannot read it and is logged as a poison record (the mark then
  stays up exactly as before). V122 adds a table (`review_answering`) and a trigger on
  `review_status`, additive: an older orchestrator neither reads nor writes the table, and its clears still drop the
  rows through the trigger. `FollowUpPosted` gains a nullable `triggeringCommentId`; an older orchestrator ignores it.
  A dev database that ran an earlier V122 has a different checksum: drop what it made (the
  `review_status.answering_comment` column, or the `review_answering` table with the
  `review_answering_cleared` trigger and function) and delete V122's row from `flyway_schema_history` so the new
  V122 runs, or recreate the database. V122 also adds the nullable `review_event.comment_id`.

- **A red build sets `review: ci-failed` (2026-11-27, branch `feat/ci-failed-label`, Part of #391).** The label removed
  from "Review waits for CI" before release comes back with a simpler design (operator decision, 2026-11-27). With
  "Start review" on "After checks finish" and "Verdict labels" on, the call that ends a run skipped for failed checks
  (`ChecksWaitOutcomes.endRunAndMark`, under the round lock) also sends `ActionCommand.LabelChecksFailed` (the skipped
  head and the run's round); a recovered skip that finds its run already ended sends none, and a repository switched to
  "Immediately" while the run waited gets none. The worker (`ChecksFailedLabel`) claims the run once under
  `LABEL_CI_FAILED#<round>`, reads the pull request's head right before writing and writes nothing when it moved
  (outcome `STALE`); otherwise it sets the label through the verdict label's port (`setVerdictLabel`, so every other
  `review: ` label is removed and a missing label created). A redelivered command reports the recorded outcome without
  a forge call. The answer is the new `IntegrationEvent.ChecksFailedLabelled` (`LABELLED`, `STALE` or `FAILED` with a
  reason): the orchestrator writes a history line and, for a set or failed label only, `review_status.label_failure`
  guarded by the head and by `run_round`, so a failure raises the existing `REVIEW_LABEL_FAILED` row and a late report
  never speaks for a re-run. A later review's verdict label replaces it as any verdict label does. "Immediately", the
  60-minute timeout start and a CI re-run to green on the same commit are unchanged (the label stays until a new commit
  or a Re-run is reviewed). The repository settings' Verdict labels and Start review texts say so. Built, not
  live-proven (docs/UNVERIFIED.md).

  **Upgrading.** No migration. Two new wire types, `ActionCommand.LabelChecksFailed` and
  `IntegrationEvent.ChecksFailedLabelled`. Roll the review worker first, then the orchestrator: a new orchestrator's
  label command reaching an older worker is logged as a poison record and dropped (no label, nothing else lost), and a
  new worker never answers before it gets a command. Rolling back: an older orchestrator never sends the command; an
  outstanding answer reaching it is dropped the same way.

- **Only a cut diff holds an approval (2026-11-27, branch `feat/context-cut`, Part of #391).** The production review of
  code-spire #458 (a re-review after seven threads) cut its prior-findings list at 4,000 tokens, the diff whole, and
  the PR 456 rule "any truncation never approves" posted a Comment with "Verdict: approve", no `review: approved`
  label, and a dashboard note that blamed the diff. Three changes. (1) `ReviewResult` gains `clippedInputs` (with a
  wither): the names of the prompt inputs cut to their budget (`diff`, `context`, `code_context`, `prior_findings`;
  `diff` whenever a file was left out). `ReviewResult.diffNotWhole()` is the hold: files left out, `diff` named, or an
  older result that names nothing (read as the worst case). A cut context, code context or prior-findings list alone
  now approves and labels. (2) Background budgets grow with the model's window (`InputBudgets`): the palette budgets
  stay up to a 200,000-token window and scale with it up to 5x (a 1,000,000-token window: context 20,000, code context
  30,000, prior findings 20,000; the reconcile's prior findings too). The diff budget subtracts what they take, as
  before. (3) The posted note and the dashboard note say what was cut, in words (`ClippedInputs`): a cut background
  input is a "Note" that ends "Every changed line was reviewed."; a cut diff stays a "Partial review" and adds "Also
  cut to fit: …"; an older result keeps the general note, which no longer blames the diff on the dashboard. The
  reconcile's stored outcome gains `clippedInputs`; a blob without it is read as a cut diff.

  **Upgrading.** No migration. `ReviewResult.clippedInputs` is ignored by an older reader and read as empty by a newer
  one, so roll in any order: an older worker's clipped result still holds an approval, as before.

- **Every dashboard socket asks for a role (2026-11-27, branch `fix/reviews-socket-role`, Part of #391).** Found
  during PR #457: `/api/ws/reviews` answered any signed-in identity, while `GET /api/reviews` asks for `spire-viewer`
  or `spire-admin`. The same gap was on `/api/ws/runs`, `/api/ws/attention`, `/api/ws/timeline` and
  `/api/ws/runs/transcript` in the orchestrator, and on the gateway's `/gw/ws/webhook-attention` (found by the PR's
  review, outside its diff); only `/api/ws/work-items` had the check. All six now carry
  `@RolesAllowed({"spire-viewer", "spire-admin"})`, the roles of their REST reads, so an identity with neither role
  is refused at the handshake (`SocketRolesTest`, `WebhookAttentionSocketRolesTest`). `WebSocketsDeclareSecurityTest`
  (`spire-arch`) fails the build for any `@WebSocket` class without `@RolesAllowed`, `@Authenticated`, `@PermitAll`
  or `@DenyAll`. No migration, no UI change: the dashboard's users hold a role.

- **M5 slice 1: the review lane on Kubernetes, one safe review pod (2026-11-29, PR #461, ADR-052, Part of #391).**
  Built and proven in CI on kind (with an enforcing network plugin and without one, where every run must fail);
  live-proven on a local kind cluster with the run worker on the host (docs/factory/M5-SLICE1-ACCEPTANCE.md), not on
  the homelab, DOKS or `spired.dev`, and not merged. The run worker gets a second runtime arm, `spire-runtime-k8s`
  (`KubernetesRunRuntime`), chosen by `SPIRE_RUN_RUNTIME`. A unit is two pods and an anchor ConfigMap that owns
  them: pod P holds the model proxy, the egress proxy and a fetch proxy; pod U holds a seal, `fetch`, `fetch-closed`,
  the publisher as a native sidecar and the agent. A new pod's network is open for about a second on kube-router, so
  each pod's first init container (`spire-seal`) must see five closed rounds before anything else runs. `fetch`
  clones through a tinyproxy that closes on a connect to its close port and exits, and `fetch-closed` proves it is
  dead before the agent starts, so U's policy never changes. Every container's environment is its own Secret; the
  inputs are a Secret volume. The arm runs proxied review units only (everything else is refused
  `kubernetes_reviews_only`), reads image labels from the registry, and the chart can deploy the run worker, off by
  default, with a namespaced Role. Task 14's homelab check was replaced, by the operator's choice, with a local kind
  cluster (docs/factory/M5-SLICE1-ACCEPTANCE.md); the homelab check has not run.

  **What review found, and the traps.** Each task was reviewed before the next started; the findings worth keeping:
  - *The seal's third result.* A seal that cannot tell "blocked" from "mistyped" reads a canary typo as sealed
    and fails open. The seal now reports a third result, Unproven, and its canaries must be IP literals.
  - *A native sidecar that exits is restarted.* The publisher used to print the artifact and return 0; the kubelet
    started it again and it printed twice. `--stay-until-term` prints once, then waits for `TERM`; `TERM` before
    `DONE` exits 75.
  - *The host's AppArmor profile attaches by path.* The stock tinyproxy at `/usr/bin/tinyproxy` was confined by the
    host's profile on a pod and failed to read its config. The egress image's CMD now runs a second copy at
    `/usr/local/bin/spire-tinyproxy`, which Docker confines with its own profile, as before.
  - *The fetch proxy's close port opened about a second after the proxy accepted.* A fast fetch closed an absent
    listener and failed the run `fetch_proxy_not_closed`. The script opens the listener before the proxy accepts.
  - *`LogWatch.close` does not end a blocked read.* `attach` now ends on close without waiting for the read.
  - *A timed-out create left pods that could start a paid agent with no reader,* and a fetch failure left the proxy
    pod running with the credential. Any create failure now stops both pods.
  - *Salvage.* One transient API error faulted a healthy run, and an unreadable anchor gave a wall clock of 0. Reads
    are retried, and an agent that ended non-zero is `salvaged(code)` with its reason even when the publisher exited
    75: Docker's answer, chosen over the design's "75 is faulted" (the design is amended).
  - *The API rejects a pod whose request exceeds its limit,* so the agent's requests are clamped to its limits.
  - *Registry reads* are bounded in size and time, send a Basic credential over HTTPS only, and send none on a
    redirect.
  - *Extra egress CIDRs* are validated at startup: no `/0`, no whole private range or supernet, no link-local
    (cloud metadata) or loopback, no IPv6, nothing malformed.
  - *Mutation checks.* Guards were broken on purpose and CI had to name the failing tests; the commits are titled
    `MUTATION: …`, each followed by its restore.

  **Not in slice 1:** `egressOf` and `modelProxyOf` return nothing yet, the node canary and the startup self-check,
  the sign-in runtime for a Codex seat, `RECONCILE`, `FOLLOWUP` and fork cases on this arm, `spired.dev`. See
  docs/UNVERIFIED.md, "Harness reviews on Kubernetes, slice 1".

  **Follow-up, not M5.** `docker.yml` image builds often fail on the Gradle plugin portal download ("Plugin
  io.quarkus not found"), five or more times on PR #461. A rerun passes. A Gradle cache or mirror in the Dockerfile's
  build stage would stop it.

  **Upgrading.**
  1. `SPIRE_RUN_RUNTIME` is now **required** and has no default; an unset value refuses the run worker's startup.
     The compose files set `docker`, so a compose install changes nothing. A custom deployment of the run worker
     must set `docker` or `kubernetes`.
  2. **Rebuild the publisher and egress proxy images and roll the run worker with them.** The publisher image gained
     `spire-seal`, `spire-fetch-closed` and `--stay-until-term` on `spire-publish-none`, and rejects an unknown
     argument (exit 2). The egress image's CMD now runs `/usr/local/bin/spire-tinyproxy` and the image holds the fetch
     proxy's script. The Docker arm uses both unchanged, but an old image has no seal, so a Kubernetes unit cannot
     start on it.
  3. No migration. To use the Kubernetes arm see deploy/README.md, "The run worker on Kubernetes": a new
     `SPIRE_OIDC_RUN_WORKER_SECRET`, a `spire-run-worker` client in the production realm, the run namespace,
     Kubernetes 1.29 or later, and pinned unit images.
  4. `spire-agent-image verify` now refuses a named (non-numeric) USER on every arm, Docker included: name the uid,
     such as `USER 1001`. Kubernetes checks `runAsNonRoot` against a uid and cannot check a name.
  5. The run worker on Kubernetes now refuses to start on a seal canary in `SPIRE_RUN_K8S_SEAL_CANARIES` that is not
     `ip:port`, or a block in `SPIRE_RUN_K8S_EGRESS_DENIED_CIDRS` that is not a well-formed IPv4 CIDR.

- **M5 slice 2: the Kubernetes arm checks its cluster and its own node (2026-11-30, PR #462, ADR-052 amended, Part of #391).**
  Built and proven in CI on kind (with Calico and with flannel), merged 2026-12-01 as `eeca6f3c`, released in v0.2.0 and
  live-proven on 2026-12-01 (record: [M5 slice 2 acceptance](factory/M5-SLICE2-ACCEPTANCE.md)). What shipped:
  - *The node canary.* Each pod's seal also probes its own node's kubelet, `$(SPIRE_NODE_IP):10250`, with the node IP
    as the seal's one environment entry from `status.hostIP`. It closes slice 1's gap: pod P's only canary was the
    worker's listener, so P read as sealed when that listener was absent. `SPIRE_RUN_K8S_SEAL_NODE_CANARY` is
    `kubelet` (default) or `none`. Task 1 measured the assumption first, in CI and by hand on both real clusters
    (2026-11-30): homelab kube-router refuses the connect at once after an open first second, DOKS Cilium drops it.
  - *Both pods prefer a node that is not the control plane,* as a preference. A required term made every pod
    unschedulable on kind's one node, which the mutation check showed.
  - *The startup self-check* (`ClusterSelfCheck`, `KubernetesStartupCheck`; `SPIRE_RUN_K8S_SELF_CHECK` is `enforce` or
    `skip`): server version, one access review per verb of the chart Role (and reading Secrets, exec, attach,
    port-forward, ephemeral containers and patching policies must be denied), `default-deny`, then three probe pods for egress, the canary itself and ingress. The publisher
    image gained `spire-listen` for the ingress probe. A refusal stops startup with one sentence per reason.
  - *Records.* `egressOf` and `modelProxyOf` read the proxy pod's logs. The proxy log parsers moved from the Docker
    arm to `spire-runtime`.
  - *Model call paths from the route.* `CredentialRoute.modelCallPaths` replaces `ModelProxyReport.MODEL_CALL_PATHS`;
    the arm reports every 401 by route and the worker counts the harness's own.
  - *The chart:* a `ResourceQuota` in the run namespace, `runWorker.sealNodeCanary`, the worker labels for the
    self-check from one helper, and a startup probe of `runWorker.startupSeconds` (480).
  - *The kind CI job runs in parallel* (3 forks, `KubernetesRunRuntimeIT` methods on 4 threads): about 8.5 minutes,
    from about 25.

  **What review found, and the traps.**
  - *The HTTP port opens after every `StartupEvent` observer returns,* so liveness cannot answer during the
    self-check. The plan's 300 s startup budget was too short; it is 480 s, and the render check ties the probe to
    the three timeouts that make it. Raising `SPIRE_RUN_K8S_UNIT_START_TIMEOUT` or `SPIRE_RUN_K8S_SEAL_DEADLINE`
    through `extraEnv` needs a matching `startupSeconds`.
  - *fabric8 builds an absent list as an empty one,* so a test that expected `null` failed on the first CI run.
  - *A new class naming the arm's config keys failed `CoreIsProviderNeutralTest`* until it joined the composition roots.
  - *A mutation that no cluster can meet is not a mutation.* "Required control-plane affinity" and a 404 read as
    failure each needed a second form that fails only the named test (both are in the PR description).
  - *A `grep -q` in `render.sh` closed its pipe early,* and a large render died of SIGPIPE under `pipefail`: the
    flaky manifests check. `matches` now reads to the end.
  - *A cancel deletes the proxy pod before the worker reads its records,* so a cancelled Kubernetes unit has no
    egress or model proxy record (Docker keeps them until destroy). Recorded in docs/UNVERIFIED.md, not fixed.
  - *A node whose plugin always lets a pod reach its own node* fails every seal with a target ending `:10250`; the fix
    is `none`, whose cost is in docs/SECURITY.md.

  **The live proof (2026-12-01).** The chart installed the run worker in a homelab scratch namespace (k3s, kube-router):
  the self-check passed, and with `default-deny` deleted a new worker refused `default_deny_missing`. The plan's
  `kubectl auth can-i create pods/exec` reads as a pod named `exec` and answers yes; `--subresource=exec` answers no.
  Deploying v0.2.0 to `spired.dev` needed two changes in the deployment repository: its namespace transformer would
  have moved the run namespace's objects into the app namespace (now `unsetOnly`), and the first deploy needs the
  namespaces made first. PR #464 was then reviewed there on Codex with an API key, as two pods: `APPROVED`, egress
  `api.openai.com:443` only. Its first round was dropped: a push that waited for checks did not cancel the earlier
  round's run (an open bug). Not done: a refused key (deferred to the next PR), the model proxy log, DOKS.

  **Not in slice 2:** the sign-in runtime for a Codex seat, `RECONCILE`, `FOLLOWUP` and fork cases on
  this arm, builds on Kubernetes. See docs/UNVERIFIED.md, "Harness reviews on Kubernetes, slice 2".

  **Upgrading.**
  1. **Rebuild the publisher image and roll the run worker with it.** The self-check's ingress probe runs
     `spire-listen`, which only the new image holds; with an old image the check cannot finish and the run worker refuses to start on a Kubernetes
     cluster (not tried; read from the design). The Docker arm is unchanged.
  2. **A third-party `CredentialRoute` must declare `modelCallPaths`** (each an exact path of the route, at least one);
     a route without them is refused when it is built. The Codex and Claude Code routes already do.
  3. On Kubernetes the run worker now runs the cluster self-check before it takes a run. Check the cluster against
     deploy/README.md ("The run worker on Kubernetes"; "the run worker refuses to start: reasons and fixes"). A
     seal that fails on every run with a target ending `:10250` means the plugin lets a pod reach its own node: set
     `runWorker.sealNodeCanary: none` (`SPIRE_RUN_K8S_SEAL_NODE_CANARY=none`) and read docs/SECURITY.md first.
  4. The chart renders a `ResourceQuota` in the run namespace; raise it with `runWorker.reviewConcurrency`. Keep
     `runWorker.startupSeconds` at or above 120 + the unit start timeout + the seal deadline.

- **Images report their release version (2026-12-01, PR #464 merged as `508afd20`, Part of #391).** On spired.dev
  `spire-run-worker:0.2.0` logged `spire-run-worker 0.1.0-SNAPSHOT` at startup, as every service did: the Gradle
  version was hard-coded and no workflow passed one. The root Dockerfile now takes `ARG SPIRE_VERSION` (after the
  dependencies `RUN`, so that layer still caches) and builds with `-PspireVersion`; release.yml sends the tag's
  version and docker.yml `0.0.0-edge.<sha7>`. A local build stays `0.1.0-SNAPSHOT`. The publisher and the model
  proxy print no version and are unchanged. `DockerImagesReportTheirVersionTest` holds the three links.

- **Seat sign-in on Kubernetes (M5 slice 5, 2026-12-01, PR #467, ADR-052 amended, Part of #391).**
  The Kubernetes arm reviewed on an API key only, because it had no sign-in runtime and refused one at start. A Codex seat
  is now signed in as one pod: a seal, a `spire-courier` native sidecar and the harness's own sign-in command, with a
  memory volume for the result. The courier seals the file to a one-time RSA public key from the run worker (RSA-OAEP
  around an AES-256-GCM key, JDK crypto only, `SealedEnvelope` in `spire-secrets`) and prints one ciphertext line;
  the worker reads only the courier's log and opens it with a key held in its memory. The arm makes the pod's policy
  (DNS and TCP 443 to public addresses, owned by the pod); the chart's Role did not grow. `RefusingSignInRuntime` is
  deleted; `WorkerSignInRuntime` selects the arm by `SPIRE_RUN_RUNTIME` as `WorkerRuntimes` does. The ANSI strip moved
  to `TerminalText` in `spire-runtime` for both arms. Review rounds found and fixed: a courier that restarted must not
  yield a result; the result file must sit at the root of its mount, because the open refuses to follow only the last path
  component; the courier and the sign-in command must share a uid; the policy must be made after the pod and owned by it.
  Read in CI: the envelope, courier, pod, runtime and wiring tests, seven kind cases, the open-cluster case and twelve
  mutation checks. **Not live-proven:** the vendor's device flow in a pod, a first sign-in that pulls the agent image
  inside the orchestrator's 4-minute window, seat renewal in a cluster and two workers (docs/UNVERIFIED.md, "Seat
  sign-in on Kubernetes, slice 5").

  Upgrading: rebuild `spire-publisher:latest` (or take its new image) and roll the run worker with it. An old publisher
  has no `spire-courier`, so every sign-in on Kubernetes fails and no seat can be signed in; a review on an API key is
  unchanged. A Docker run worker is unchanged. A first sign-in on a node that has not pulled the agent image may time
  out: try again.

- **Seat sign-in progress and recovery (M5 slice 5 fix, 2026-12-02, PR #468, Part of #391).** The first live sign-in on
  `spired.dev` (2026-12-01) killed the run worker: the sign-in channel had no ack budget, the command stayed unacked
  past the 60 s default, and the liveness probe restarted the pod. The worker now acks on receipt and runs each sign-in on
  its own thread; it sends `Progress` with each step and a heartbeat every 20 s; the orchestrator stores them (V123) and
  ends a silent sign-in `worker_lost` after 90 s; a worker's SIGTERM ends its sign-ins `worker_stopped`; a start the arm
  owns fails by name (`image_unavailable`, `policy_not_enforced`, `start_window_spent`, `sign_in_unit_failed`); the
  dashboard shows the steps. Review rounds found and fixed: the wire type id case and golden order, a step consumer that
  throws ending the start, a deadline skipped for a beating row, a refused "Start again" with no message. Read in CI,
  with seven, one, three, nine and eleven mutation results across the tasks. **Not live-proven** (docs/UNVERIFIED.md,
  "Seat sign-in on Kubernetes, slice 5").

  Upgrading: roll the orchestrator before the run worker. An old orchestrator cannot read `Progress`: it dead-letters
  each one, three a minute for each open sign-in. V123 adds three nullable columns to `harness_sign_in` and nothing else;
  an old worker sends no progress, and the new orchestrator then behaves as before. Rolling the run worker ends an open
  sign-in as `worker_stopped`: finish or cancel a sign-in first, or start it again.

- **Seat costs on the dashboard (2026-12-02).** A seat's charge lines carry their API list price beside the zero charge
  (V124, ADR-023 amended). The Reviews and Runs lists, the Model usage card and a run's Spend card show it in blue with
  "Included in subscription"; real API spend is yellow above $5, orange above $20 and red above $50. A review run's Spend
  card and row now read the charge its review holds, and the row is pushed again after that charge. Model usage lists the
  newest call first. **Not live-proven** (docs/UNVERIFIED.md, "Seat costs on the dashboard").

  Upgrading: V124 runs at orchestrator start, adds two nullable columns to `llm_charge` and marks the earlier seat
  charges; `SeatListCostBackfill` then fills their list price from the catalog. A line whose model has no rate stays
  `—` and is asked about again at the next start. An old orchestrator beside a new one writes seat charges with no mark:
  they show `$0.000` and are not filled, so stop the old one first.

- **Server pages (2026-12-02).** The server cuts the Reviews, Runs and Work items lists into pages of 50
  (`PageParams`: offset 0 or more, limit 1 to 200; the answer is `{items, total, offset, limit, counts}`). Reviews
  are filtered by chip (`ReviewChip`, one rule in Java and in SQL), searched (`ILIKE` over repository, pull request,
  author, commit, title and branch) and counted on the server, which also sums the tiles from the viewer's local
  midnight. `/api/ws/reviews` and `/api/ws/runs` send no snapshot: reviews send `{"changed":[ids]}` notices batched
  for 250 ms, runs keep their row frames, and every frame or open re-reads the cached pages. Filter, search and page
  live in the URL (`useListParams`, `Pager`). The review page and its run link re-read on a notice naming the review.
  **Not live-proven** (docs/UNVERIFIED.md, "Server pages").

  Upgrading: `GET /api/reviews` and `GET /api/runs` answer a page object, not an array, and both sockets stop
  sending rows on open: roll the orchestrator and the UI together, and reload an open tab. V125 replaces the two
  review order indexes with `(updated_at DESC, review_id DESC)` ones and adds `factory_run_page_order`. The Work
  items page limit rises from 100 to 200. An `observed` review now counts under Closed (it reached no chip before).

- **Seat limits and the Usage page (2026-12-02, PR #485, Part of #391).** A seat that reaches its vendor limit now
  rests until the vendor's reset, and the dashboard has a page, `/usage`, with the deployment caps (API keys only),
  the spending in the window and each seat's last reported usage. The model proxy writes a `spire-limit` line (every
  429, and changed `x-codex-*` numbers); the run worker counts 429s from that line's status, reports the last numbers
  as `RunCredentialObserved` and fails a failed run `CREDENTIAL_RATE_LIMITED`; the orchestrator stores the numbers on
  the member and rests a seat (`SeatLimitReset`). A review whose run hit the limit is `refused` with the reset time,
  a review with no seat free is refused `subscription_resting`, and one `SEATS_RESTING` attention row shows while
  every seat rests. An API key's 429 is not rested (operator decision B). The model proxy's dedup baseline is the last
  line written, a 429 included; `/api/usage` has no seat state, the page derives it with the Settings rule
  (`memberState`), and an unreadable seat list is a 500, never an empty list. **Not live-proven**, and the header names
  are recalled, not measured (docs/UNVERIFIED.md, "Seat limit detection").

  Traps this milestone paid for: master took V125 (#484) while the branch was open, so the migration is V126; a
  429 was first counted from the request line, which is lost when the body aborts, so it is counted from the limit
  line; parallel agents in one worktree mixed two tasks into one commit. Upgrading: V126 runs at orchestrator start and
  adds two nullable columns and one cause to a CHECK; roll any order (an old orchestrator drops the observation, an
  old proxy writes no limit line, an old worker ignores it), but an old proxy image under a new worker counts no 429.

- **Review quality, increments 1 and 2a (2026-12-03, PR #487 and the 2a PR, Part of #391).** Increment 1 (#487) adds
  `tools/review-eval/`: 12 merged pull requests with 124 issues the authors fixed, a replay of the review prompt on
  every reviewed head inside the product's Codex agent image behind its egress proxy, and a score that a person
  confirms by hand. Increment 2a rewrites the REVIEW persona: it no longer trades recall for precision or says
  "leave it out"; every finding names a concrete failure scenario instead, and the reviewer keeps going after the
  first finding. Four locked lens bases (security, correctness and design, rules, tests and docs,
  `PromptCatalog.reviewLenses()`) follow the persona on both paths (`lockedText` on the API path, `HarnessReviewPrompt`
  on a harness), so a stored persona override cannot drop one. The review contract gains the category `RULES` and
  accepts an empty findings array only when no lens found anything. A rule break alone is MINOR, MAJOR when the rule
  says it blocks, never BLOCKER; this is prompt text only until increment 5 caps it in code. Design
  `docs/superpowers/specs/2026-12-03-review-quality-design.md`.

  Upgrading: no migration. Every stored REVIEW override (global or per repository) now shows "default changed" in
  Settings → Prompts. An override keeps working as the persona only, and the lens bases are appended after it; remove
  "precision over recall" and "when unsure a finding is real, leave it out" from it, or it contradicts the lenses.
  Roll the orchestrator before the review worker: an orchestrator older than this version fails to read a finding
  whose category is `RULES`, and a rollback past this version has the same limit for stored findings. From this
  version on, a category that a newer version adds reads as unknown (`FindingCategory.parse` is the Jackson creator).

- **Review quality, increment 2b: lens additions (2026-12-03, Part of #391).** Settings → Prompts lists four more
  prompts, one per review lens (`lens-security`, `lens-correctness`, `lens-rules`, `lens-tests`). Each is lines an
  operator adds under that lens's locked base, globally or for one repository; a repository's row wins over the global
  one, and a blank repository row means "add nothing here". The text is the row's system field: no body, no
  variables, at most 2,000 characters (refused on save). The orchestrator resolves them per repository
  (`WorkerPromptTemplates.lensAdditions`) and sends them on `GenerateReview` as the new last component
  `lensAdditions` (null when there are none) for the API path; the renderer and the diff budget count them. On a
  harness the orchestrator composes them into the prompt. Each addition sits under a locked line saying it only adds
  checks (an instruction to the model, not a guarantee). The Review page's locked text and preview show the edited
  scope's additions, and the editor stops at 2,000 characters. No additions leave every prompt byte-identical to 2a.

  Upgrading: no migration (`prompt_template.kind` has no CHECK). Roll in any order: an older worker ignores the new
  command member, and a newer worker reads a missing one as none. The first half is not run by any test
  (docs/UNVERIFIED.md, "Lens additions reach a review").

- **Review quality, increment 3: the re-review scope bound (2026-12-03, Part of #391).** On a review after an earlier
  posted one, a new finding below Major must sit on a line changed since the last reviewed head; Major and above may
  be new anywhere. The review worker enforces it after parsing on both paths (`NewFindingScope.bound`), before the
  result is stored, so a redelivery re-emits the bounded result. The inter-head diff is fetched on its own
  (`InterHeadDiff`): no prior head bounds nothing; the same head again (a Re-run, or a blank compare) lets only Major
  and above be new; a compare that fails or that the forge cannot make bounds nothing and, when a finding below Major
  is present, says so in the summary. Changed lines are the added lines and the line where a removal happened; a
  binary file is wholly in scope, and a GitLab compare that timed out, or that left a file out (an empty diff on any file but a deletion, a rename included, flagged too large or collapsed from GitLab 18.4 and unflagged before it), counts as no compare, so nothing is bounded; a pure rename changes no line. Each dropped finding is counted in the
  summary. On a harness the orchestrator now sends the prior run with a REVIEW too (no open findings), the prepare
  remembers its head under `harness:scope#<round>`, and the finish bounds the answer. The rule is enforced in code
  only; the prompt does not state it yet. The baseline of increment 1 is recorded in `tools/review-eval/README.md`.

  Upgrading: no migration, no wire change. A REVIEW `PrepareHarnessReview` may now carry a prior run with no findings;
  an older worker ignores it, and a newer worker with an older orchestrator does not bound that round. Roll in any
  order.

- **Review quality, increment 7c: an API review verifies its findings before it posts (2026-12-05, Part of #391).**
  On the API path, a `ReviewGenerated` with a MINOR or higher finding is not posted at once: after the same pre-spend
  checks as the review call, the orchestrator sends `VerifyFindings`, and the worker (`VerifyWorker`, claim
  `LLM:verify`) re-fetches the diff by commit and makes one call with a locked prompt (`PromptCatalog.verifySystem`,
  not operator-editable): the findings numbered, each with its message and failure scenario, and the diff of the files
  they cite (at most 20 findings and 24,000 tokens of diff). Only an explicit `"confirmed": false` drops a finding
  (`VerifyParser`); the drops are counted on `ReviewResult.verifyDropped` and the summary says how many.
  `FindingsVerified` is charged as `VERIFY` (V128) outside the stale-run guard, then posts. INFO and NIT are never
  checked; with none to check, no call is made. It fails open: a cap or an unpriceable model refuses the call, an
  unreadable diff, a failed call or an unreadable answer all post the review unverified with a note in "Inputs not
  read". The saga holds the result before it sends the command (`review_verify_pending`, V129, encrypted). The first of the
  answer and the deadline (`spire.review.verify-deadline-seconds`, default 1800; a 30-second sweep) becomes the winner,
  stores what it posts and leases the row for 120 s; the row is deleted only after the post was sent, so a lost command
  or answer posts the review unverified at the deadline, a crash or failed send is posted again when the lease ends,
  and a late answer is only charged. The command, its claim (`LLM:verify#<run>`) and its answer carry the run, so a replay keeps
  its charge key and a same-commit re-run never posts an earlier run's answer. A harness review never takes this path (7b). The review cost card names the call "Verify"; the e2e mock
  answers it with `verify-keep.json`.

  Upgrading: V128 replaces the `llm_charge_kind` CHECK and V129 adds `review_verify_pending`. Roll the review worker
  before the orchestrator: an older worker ignores `VerifyFindings`, and its review is posted unverified at the deadline.

- **Review quality, increment 7b: a harness review checks its own findings (2026-12-05, Part of #391).** The harness
  REVIEW and re-review prompts end the agent's work with a self-check: after every working rule, before the answer, it
  reads each finding's cited lines, the code around them and their callers again, confirms the failure scenario and
  removes what it cannot confirm. The answer gains `"verifyDropped"`, the number it removed; the finish reads it
  (`FindingsParser.verifyDropped`, a whole number of zero or more, anything else 0) onto `ReviewResult.verifyDropped`,
  and the posted summary says how many. The count is the agent's own report. `tools/review-eval/prompt.txt` follows.
  The API path's verify call (its own command, charge kind and locked suffix) is 7c.

  Upgrading: no migration. A result written before decodes with 0, and an older reader ignores the component. A
  harness run launched by an older orchestrator has no self-check and gives no count. Roll in any order.

- **Review quality, increment 7a: findings carry a failure scenario (2026-12-04, Part of #391).** `Finding` gains
  `scenario` (the concrete failing input or state and the wrong result; `withScenario`), the locked JSON contract asks
  for it and the parser reads it. Right after the rule cap, on both paths (`ReviewClipping`, `HarnessRules.applied`),
  a MINOR or higher finding with no scenario is left out (`UnprovenFindings`) and counted on
  `ReviewResult.unprovenDropped`; INFO and NIT need none. The posted summary says how many were left out, and each
  posted finding shows its scenario under the message. The e2e LLM mock's findings carry one. The verify pass is 7b.

  Upgrading: no migration. A finding written before has no scenario and was posted before; nothing re-reads it. An
  older reader ignores both new components. Roll in any order.

- **Review quality, increment 6c: a harness review's wall clock scales with its diff (2026-12-04, Part of #391).**
  The orchestrator keeps the diff a review measured (`DiffFetched` size and truncation, per commit, V127) and a harness
  review launch sizes the run from it (`ReviewWallClock`): the base `review-wall-clock-seconds` (900) plus 3 s per KiB,
  up to `review-wall-clock-max-seconds` (new, `SPIRE_FACTORY_REVIEW_WALL_CLOCK_MAX_SECONDS`, default 1800); a truncated
  diff gets the ceiling, an unknown size the base, and a reply run the base as before. Startup refuses a ceiling below
  the base or above `wall-clock-seconds`. REVIEW_STUCK skips a review whose REVIEW or RECONCILE run is still in flight
  (its `factory_run` row, written at admission before the command is sent, has no `ended_at`) and started within that
  run's own wall clock plus 10 minutes (V127 `factory_run.wall_clock_seconds`, kept with the row; 1800 for an older
  row), so a long run is not reported stalled, a finished run hides no later stall, and a later configuration change
  does not move the wait. A row re-armed after a failed send keeps the larger of the two commands' wall clocks. The run
  worker's cap (`SPIRE_RUN_MAX_WALL_CLOCK_SECONDS`, 1800) and its ack budget are unchanged: the default ceiling fits
  them. Reasoning effort stays a per-repository setting; a Claude Code review still takes none, because nothing
  measured shows its pinned CLI (2.1.319) accepts one (ADR-050 step 3b), so the refusal stands.

  Upgrading: V127 adds three nullable columns to `review_status` and one to `factory_run`. A review run admitted before
  the upgrade has no recorded wall clock and is waited for 1800 s: a deployment that raised its review or run worker
  bound above 1800 should let its review runs finish before upgrading, or it may see REVIEW_STUCK on one of them; the packaged Compose files pass the new variable; roll the orchestrator. A ceiling above 1800 also needs
  the run worker's `SPIRE_RUN_MAX_WALL_CLOCK_SECONDS` raised, and on Kubernetes its ack age (3,900,000 ms) checked by
  `RunAckBudget` at startup.

- **Review quality, increment 6b: thread replies count only from people with push access (2026-12-04, Part of #391).**
  A re-review shows the model each prior finding's thread, as before, but a reply now stays only when its author has
  push access to the repository, measured by the review worker with the review's SCM credential
  (`RepositoryPermissionSource` per forge, now on `WorkerScmClients.Clients`); the bot's own messages stay. Any other
  reply (no push access, unknown, no stable id, a failed read, past 10 distinct authors per review) is replaced by one
  fixed line, so a "won't fix" from someone who cannot change the code never settles a finding. `ThreadMessage` gains
  `authorId` (GitHub `user.id`, GitLab `author.id`, Bitbucket `account_id`). Both the API reconcile and the harness
  prepare filter through `ReplyTrust`. The operator's ALLOW/DENY overrides gate /fix and are not applied here.

  Upgrading: no migration. The reviewer's credential needs to read repository permissions (GitHub: collaborators'
  permission, the same read /fix makes); without it every reply is left out and the reconcile judges on the code.

- **Review quality, increment 6a: CI checks and code scanning alerts as review inputs (2026-12-04, Part of #391).**
  At diff-fetch the review worker reads the head commit's CI checks (`DiffSource.fetchCheckRuns`: GitHub check runs,
  newest of each, up to 300; and, as a separate read, `fetchCommitStatuses`), the end of up to three failed GitHub
  Actions jobs' logs (`fetchCheckLogTail`: a streamed read of at most 16 MiB within 30 s, redirects and body together,
  keeping 64 KiB, then 80 lines and 6,000 characters with colour codes and timestamps removed; a log longer than the
  read is a note, never a middle shown as its end) and the open code scanning alerts on the pull request's merge ref
  (`fetchScanningAlerts`; at most 30, on changed files only, 600 characters each). `RepoCiInputs` turns them into
  context items (`CI_CHECKS`, `CI_LOG`, `SCANNING_ALERT`) that ride as `ciContext` on `DiffFetched`,
  `GatherContext` and `ContextRequest`; the credential-free `CiContextProvider` contributes them. An API review gets
  them first in `{{context}}`, a harness review in their own section of `/inputs/context.md`; the tests lens asks for a
  failed check's or an alert's cause in the change. A fork pull request gets check names and conclusions only, and so does one whose head
  repository the webhook does not name (a deleted fork): its provenance is now unknown, read as untrusted everywhere,
  where it used to read as same-repository. CI text is never mined for ticket or page references. A read
  that is refused or fails never fails the review: it is an `INPUT_NOT_READ` item the model never sees, listed under
  "Inputs not read" in the summary (`ReviewResult.inputNotes`; on a harness persisted under `harness:inputs#<round>`),
  naming the permission for a 401 or 403. GitLab and Bitbucket read nothing yet.

  Upgrading: no migration. Give the reviewer's GitHub credential `checks: read`, `statuses: read`, `actions: read` and
  `security_events: read` (a classic token: `repo` and `security_events`); without them the summary says which input
  was not read. `ciContext` and `inputNotes` are new components an older reader ignores. Roll in any order.

- **Review quality, increment 4b: the rule severity cap and code-spire's own rule files (2026-12-04, Part of #391).**
  `Finding` gains a `rule` component (the rule file a finding cites, model text; `withSeverity`, `withRule`), the
  locked JSON contract asks for it, and the rules lens says to set it. The review worker caps rule findings right
  after parsing, before the scope bound and before the result is stored (`RuleSeverityCap`): a RULES finding, or one
  that cites a file, is at most MINOR, at most MAJOR when it cites a sent `blocking` file, never BLOCKER. The API path
  takes the blocking names from the prompt build (`ReviewPromptBuilder.Rules`); the harness prepare persists them
  under `harness:blocking#<round>` and the finish applies the cap, so a round an older worker prepared caps every rule
  finding as non-blocking. This repository gains `.codespire.d/`: clean code (general and Java), observability and
  logging, and secrets (blocking), adapted from the operator's rules where they conflict with `.codespire`;
  `OwnRuleFilesTest` keeps their headers readable. The schema snapshot now gates `Finding`.

  Upgrading: no migration. An older reader ignores `rule`; a finding written before it has none and is capped by its
  category alone. Roll in any order.

- **Review quality, increment 4a: `.codespire.d/` rule files and their delivery (2026-12-04, Part of #391).** A
  repository may keep more rule files in `.codespire.d/*.md`, each with an optional header: `paths` (globs; the file
  loads only when the change touches a match) and `blocking`. A header that cannot be read loads the file always and
  non-blocking, and the summary says so. The diff worker reads `.codespire` and the folder from the target branch
  (`DiffSource.listFilesOnBranch`, per forge; `RepoRuleFiles`: at most 20 files, 32 KiB each, 128 KiB together, every
  file when the diff is truncated) and orders them for the budget: blocking files, `.codespire`, the rest. They ride
  as `ruleFiles` on `DiffFetched`, `GatherContext` and `ContextRequest`, and the rules provider contributes one item
  per file. An API review gets them in `{{rules}}` with their own window-scaled budget (6,000 tokens at 200k), whole
  files only; a stored override without `{{rules}}` gets the block after its context. A harness review gets
  `/inputs/rules-<name>.md` (96 KiB together; the input cap grows from 224 to 320 KiB), and its prompt no longer tells
  the agent to `git show` `.codespire`, `CLAUDE.md` and `AGENTS.md`. Every file not sent, not read or with an
  unreadable header is named in the summary's "Rule files" note (`ReviewResult.ruleNotes`; on a harness persisted
  under `harness:rules#<round>`). The replay writes the base commit's rule files. The severity cap and `Finding.rule`
  are increment 4b.

  Upgrading: no migration. `ruleFiles` is a new component; `repoRules` still carries `.codespire`, so an older reader
  keeps today's behaviour and a newer reader of an older message delivers `.codespire` alone. Roll the review worker
  and the orchestrator in any order. Stored REVIEW prompt overrides show as drifted, because the default body gained
  `{{rules}}`; they keep working, with the rules added after their context.

- **Review evaluation: the API replay's reasoning effort (2026-12-08, PR #511, Part of #391).** The `review-eval-api`
  workflow takes `reasoning-effort` (`REVIEW_EVAL_REASONING_EFFORT`: `catalog`, `low`, `medium`, `high`; default
  `catalog`). An override replaces the catalog entry's `api.reasoningEffort` in the profile the product's
  `LangChain4jLlmProvider` sends; the catalog and the product are unchanged. Each file's `replay` block records the
  effort sent and where it came from. Review found two ways the record could lie: the native Anthropic and Gemini
  clients leave the effort out (`nativeParameters`), so an override there is refused at start and a native run
  records none sent (`LangChain4jLlmProvider.sendsReasoningEffort` is the one answer, also used by
  `WorkerLlmProvider`); and resuming a tag at another effort would let score.mjs pool two efforts into one score, so
  a run whose effort differs from a file already in the tag is refused before any call (`TagEffort`; a file
  whose effort cannot be established, a harness answer or an API replay from before the field, refuses it too). No replay has run with an override yet (docs/UNVERIFIED.md).

- **Review quality: large documents are packed last when the diff is cut (2026-12-09, branch `feat/diff-doc-order`,
  Part of #391).** A tests lens in the single API call (branch `feat/tests-lens`, not merged; run 48174432091 against
  the old lens on the same 33 heads of PRs 457, 458, 461 and 484, from runs 48173922193 and 48147677286, with
  461-5041f45 left out after a vendor error) moved tests issues only from 0 to 1 of 8 (2 with later-head credit) and
  added 3.4 tests findings per head; 5 of the 8 tests issues were in files the diff cut had left out. Git orders a diff by path, so
  `docs/`, `CLAUDE.md` and specifications used the budget before most modules. An offline rebuild of the 59 heads
  (its port reproduced all 114 recorded cut lists exactly) compared eight orders by issue anchors kept: path order
  78 of 129, tests after their production file 76, smallest first 79, every document last 95, documents over 2,000
  tokens last 97. `DiffSelection.byFile` now packs a document (`DocFiles`: `.md`, `.mdx`, `.adoc`, `.rst`, `.txt`,
  `LICENSE*`, `NOTICE*`, `*.lock`, `package-lock.json`, `pnpm-lock.yaml`) whose rendered diff is over
  `DocFiles.LATE_DOC_TOKENS` (2,000) estimated tokens after every other file, with the same greedy skip; the kept
  files are sent and the left-out files listed (`omittedFiles`) in diff order, so a prompt with nothing cut is
  unchanged byte for byte; the prompt's note names them in diff order too, except that a file shown only in part
  beyond its 50-path cap takes the first slot
  and the PR #510 note's repack uses the same order. When no whole file fits, the first file in packing order is
  clipped and marked in the note. Reconcile's whole-text clip is unchanged. The effect on recall is unmeasured
  (docs/UNVERIFIED.md).

  Upgrading: no migration, no wire change. Only which files a cut review sends changes.

- **Review quality: two repository review agents for this repository (2026-12-09, PR #525, Part of #391).** Most of
  the second reviewer's findings on PRs #508 to #524 were prose that the code contradicts, and the architecture
  sheets fell a month behind master (fixed in #524). `.codespire.d/docs-accuracy.md` checks changed prose (Markdown,
  sheet sources, Javadoc, comments, log text) against the code in the diff; it has no `paths`, so it is eligible for
  every review, subject to the repository-agent cap (Settings → General, default 4, name order).
  `.codespire.d/architecture-sheets.md` is eligible only when a structural file changes (modules,
  `application.yml` channels, migrations, `spire-contract`, Helm, Compose, images, run unit and runtime code, sockets,
  nginx, the sheets) and asks for the sheet that holds a changed fact. Both are non-blocking (MINOR at most) and set
  no `run:`, so the repository's Review depth decides on an API review: at Economy they join the one review call, at
  Standard and Thorough each is its own paid call, charged under its own name. A harness review runs every agent in
  its one run at any depth. `OwnRuleFilesTest` reads every file in `.codespire.d/` as the worker does (an agent by
  `RepoAgent.parse`, the others as rules), and the folder is now an input of the `spire-contract` test task, so a
  cached result no longer hides a file that cannot be read. They are read from the target branch, so they take
  effect for pull requests reviewed after this one merges.

  Upgrading: nothing to do. On an API review of this repository at Standard or Thorough, each selected agent adds a
  separate model call, and its findings can trigger the paid verify call when no other finding would have.

- **Review quality: dropped findings are listed, and a repeated flaw names its other places (2026-12-09, Part of #391).**
  Operator feedback on a long monorepo review loop: the re-review scope bound (increment 3) dropped new findings below
  Major on unchanged lines and said only how many, while the model's summary, written before the bound, still
  described them, so the author saw a hint and could not act on it; and one flaw (content negotiation) was reported
  one case per round. `NewFindingScope` now lists each dropped finding in the note under the summary: `path:line`,
  its severity, and its message on one line (line breaks become a space; spaces inside a line are kept), cut at 200 characters (code points), at most 10 and then "and N more".
  The excerpt is built in one pass over at most the first 4,000 characters of the message (`INPUT_CHARS`); every
  step moves on, so a line break Java does not call whitespace (U+0085) cannot stall it, and blanks before a line
  break are dropped before they count toward the cut. When the model summary and the list together would pass
  60,000 characters (`BODY_BUDGET`, under GitHub's 65,536-character review body), the note is the count alone.
  The escaped path is cut to 200 characters (the file name is at the end), so the note has a size bound. Since
  2026-12-15 (artyomsv/code-spire#559) a cut path is `…`, the first 8 hex digits of the whole path's SHA-256, `…` and
  its last 190 characters, so two long paths with the same end show different labels.
  A backslash or control character in the model's path is written out as an escape, and the place is a code span whose fence is
  longer than any backtick run in it. They still open no thread and do not block. The locked REVIEW output contract
  (now its own class, `ReviewContract`) gains one sentence: a new flaw (one no prior finding tracks) in more than one place is reported once per
  place, and each message names the pattern and up to three of the other places (a bound, so a flaw in many
  files does not grow the answer with the square of their number). Each place stays a structured finding, so the scope
  bound, preferences, reconciliation, the agent merge and the review-eval scorer see every place. The agent contract
  is built from it, so it carries the sentence too; the prompt baselines and the review-eval prompt files are
  updated with it.

  The verify call now takes the most severe findings first (BLOCKER, then MAJOR, then MINOR, review order within
  each), so many MINOR findings, one per place of a repeated flaw, never use up its 20 slots before a BLOCKER.

  Upgrading: nothing to do. Every review prompt grows by one sentence. A re-review summary with dropped findings
  grows by up to 11 lines.

- **The dashboard replaces the Usage page (2026-12-10, PR #528).** The start page `/` is now the dashboard, first in the
  rail; Reviews moved to `/reviews`. `/usage` redirects to `/`, and an old review-list link at `/` that carries
  `filter`, `q`, `page` or `archived` redirects to `/reviews` with its query. `GET /api/dashboard`
  (`DashboardResource`) reads one period (24h, 7d, 30d, 90d) for the deployment or one repository in one read-only
  REPEATABLE READ snapshot (`DashboardSnapshot`): reviews, rounds (the agents of one run count once), tokens by type
  over time, models, kinds, who paid (by pool member and the ledger's payment; an erased member is marked, so a
  reused label never merges two),
  rounds per day over 20 weeks, rounds per pull request, PR authors (by forge, origin and stable author id; for an
  admin only, since per-author activity is performance data under ADR-027; a viewer gets none), findings by
  severity in four dispositions (resolved, declined, superseded, and open, where UNCHANGED counts as open) and by
  repository and file, and pull requests. A registered repository is its registration id (`?repo=id:<uuid>`), so two
  forges that hold `group/app` are two rows, named with their host (or whole origin when the hosts match); a
  registered row takes the registry's coordinates, and a row recorded before registration keeps its own. The API spend cap card shows the window's unpriced calls beside the enforced amount.
  Every charge of the window counts for the whole deployment, one whose review or run row is missing included; money
  carries its unpriced and unlisted call counts, shown with `apiCost` and `seatCost`. The caps and seat windows
  stay on `/api/usage`, drawn as gauges. Charts are plain SVG (`components/dashboard/`, WIDGETS.md). The reviews
  change feed re-reads both reads; nothing polls. The first review found 30 issues, among them a GitLab subgroup
  scope that lost its boundary in the address, a table that paired the next scope with the last rows, a missing price
  shown as $0, panels read on separate snapshots, and unlayered shell CSS that beat the dashboard's layered rules.

  A viewer may name a registration by id only when it has a review or a run; the registry stays an admin's. The
  spend caps (`SpendWindow`) now treat a charge the ledger marks `paid_by = SUBSCRIPTION` as a seat's even with no
  pool member, as the dashboard does, so a re-armed seat run no longer counts against the API caps.

  Upgrading: no migration. Bookmarks to `/` open the dashboard; review-list bookmarks keep working.

- **Dashboard layout after the first live look (2026-12-10, PR #530).** On spired.dev (0.2.7) the repository table
  scrolled sideways and its rows did not line up: the Tokens cell was a `td` set to `display: flex`, which is no longer
  a table cell. Its bar now sits in a `div` inside the cell. Reviews, Rounds and Cost shrink to their widest text,
  header included (`.db-fit`), and a Cost cell shows the spent money with a second line under it, not beside it: the
  seat's API list price in blue, with an asterisk for a partial total, or a dash when unpriced calls leave no total. A
  PR author's name stays on one line and is cut with an ellipsis; the full name is a tooltip that focus opens as well as
  hover, and "Rounds per PR" is "Rnd/PR" with the same tooltip and the whole phrase as the column header's accessible
  name. The shared `Tooltip` measures its bubble: it opens above when the bubble does not fit below and fits above (or
  neither fits and above has more room), it keeps the measured width inside the window, a long word breaks inside it,
  hover and focus each hold it open, it follows its trigger on scroll and resize, and Escape hides it. Every token count
  takes the same width, so the bars share one scale. The token chart grows to the card's height, at least 210 px. No
  server change.

- **A green re-run of a skipped head reviews it (2026-12-10, PR #532, branch `fix/stuck-run`).** On spired.dev, PR 530
  stayed "Skipped: checks failed" for good: its CodeQL job lost the Gradle plugin portal, passed on its re-run, and
  nothing read the skipped head again, so only a person's dashboard Re-run moved it. A skipped run is now read again by
  its head's `check_suite`/`status` webhook and by the sweep (first 15 minutes after the skip, then every 15 minutes for
  24 hours). A green read of an open pull request claims the row `reviving` (V135) and, under the review's round lock,
  submits the command `ReviveReview`. The aggregate appends `ReviewRequested` with trigger `checks-passed` only while
  the run that ended last is that very skip (the state now folds the cancel's reason and the run's trigger). The revival passes the gates an automatic review passes (not archived, not Observe
  mode, the author still allowed, the pull request open), clears only the worker's claims on that head, and the new
  round follows the Start review setting, fixed on the claim before the append. The sweep finishes a revival a crash left,
  in that mode, and only for a round a revival started; an immediate start is sent under the lock while its round is
  current. Archive now takes the
  round lock, a late skip event writes `skipped` only over its own round's header, a check read's warning logs the
  reason and not the forge's response, and GitHub's check-run read asks for `filter=latest`. CodeQL retries the
  Gradle configuration three times before its build.

  The first review found 26 issues, 13 of them major: an operator's Stop that a green read would restart, Observe
  mode and the author allowlist bypassed, a revival racing an archive or a newer head, a claim clear that dropped
  conversation receipts, no recovery after the aggregate's append, a late skip event hiding the revived round, and two
  queries that could not use an index. The second review found the revived header still naming an earlier head. The
  third found that recovery could take a dashboard Re-run's round for its own, that an immediate start was sent after
  the lock with no round check, and that recovery read the setting at recovery time.

  Upgrading: V135 adds the states `reviving` and `revived` and two partial indexes; roll every orchestrator together.

- **Round-aware re-review, slice 1 (2026-12-10, PR #531, Part of #391).** Production re-reviews did not converge: new
  findings per round fell to one to four and stayed there (monorepo#1904 ran 59 rounds), mostly Majors on lines the
  last push did not touch and Minors that kept a pull request blocked at "Block approval at: Minor". The orchestrator
  now counts a pull request's posted reviews (`ReviewCompleted` events, rows from before the change included) and
  sends the round (`ReviewRound`: number and threshold) on `GenerateReview`, `MergeFindings` and
  `FinishHarnessReview`. A repository setting "Only Major and above block from round" (V134,
  `repository.major_blocks_from_round`, 0 = never or 2 to 6, default 3) raises a Minor level to Major from that round
  in the verdict, the land gate and the review page; the posted summary then carries "**Round N.** From round M
  only findings at Major and above block this pull request" first (after a CI notice, when there is one) and the timeline reason names the round. From the
  threshold the worker posts a new finding off the lines changed since the last reviewed head only when it is a
  Blocker, and lists the rest (the #527 list). The delta is now the compare intersected with the pull request's own
  changed lines, so a merge from the target branch no longer widens it, and a prior head GitHub or GitLab says is not
  an ancestor (a force push, a rebase) is unreachable rather than compared (`DiffSource.isAncestor`; Bitbucket cannot
  say and compares as before). What the model reads is unchanged; that is slice 2, which also carries the severity
  sentence the plan had here.

  Upgrading: V134 gives every repository round 3. A pull request that blocks at Minor and is already past round 2 is
  approved at its next review when no Major or Blocker is open; set "Never" to keep the old blocking. No roll order:
  a command without the round (from an older orchestrator) reads as today's rule, proven by the contract's JSON test
  that removes the field.

- **Declined findings (2026-12-10, PR #533, Part of #391).** On #531 the author declined 13 findings with a reason,
  and the reconcile marked only 2 `acknowledged`: the other 11 were `unchanged` (the code did not change), stayed open and
  kept the pull request blocked. A closed finding also left the next review's "already reported" list, so a later round
  could raise it again. The RECONCILE prompt now says: when the code fixes the issue or the code is gone, `resolved` or
  `superseded` as before; otherwise, when a person replied that a finding is wrong, intentional or out of scope, the
  status is `acknowledged` or `still-open`, never `unchanged` (`acknowledged` unless it is a real security or
  correctness defect), with the reason in the note. A clipped reconcile no longer turns `acknowledged` back into
  `unchanged` (`ReconcileSteps.unchangedWhereUnseen`). `PriorRun` carries `decided`: the newest 40 `acknowledged`
  entries of `reconciliation_json` (read in the same query as the posted snapshot; message and note cut at 400
  characters; any open again left out). Fixed and removed findings are not listed, so a problem that comes back is
  still reported. An API review lists the declines under "Already reported" as `(declined: <reason>)`, each value on one
  line; a single-run harness review gets `/inputs/decided-findings.md` (32 KiB) and a rule 5a naming it. Separate
  agent runs do not get the file yet.

  Upgrading: no migration. The harness input cap grows from 320 to 352 KiB, so roll the orchestrator and the run worker
  before the review worker: an older reader refuses inputs over 320 KiB. A message without `decided` reads as none; a
  customized RECONCILE prompt keeps its own text.

- **Round-aware re-review, slice 2: the delta as model input (2026-12-11, PR #535, Part of #391).** On spired.dev
  monorepo#1912 round 5 found 10 new issues, 5 of them Major, on lines the last push did not touch: slice 1 kept them
  out of the threads, but the model still read the whole change and still wrote them. From round 2 the model now reads
  only what changed since the last reviewed head, cut to the pull request's files, with a locked paragraph saying so:
  the API review call (`ReviewDelta`), each separate API agent (`GenerateAgentReview.reviewRound`), and a harness lead
  run, whose preamble diffs from that head (`HarnessReviewPrepared.deltaFrom`, set by the prepare only when the forge
  confirms the head is an ancestor; the merge-base command stays as the fallback). From the repository's round
  threshold both paths add one severity sentence (Major is a bug a user meets in ordinary use). Reconcile, on both
  paths, judges each prior finding as written: a different failure scenario is a new finding, never "still-open"; the
  sentence is locked (the RECONCILE suffix, and rule 6 of a harness re-review). A delta is read only when the last
  posted review read the whole change (V136: `review_status.outcome_complete` with each outcome, `posted_complete`
  copied when it is posted, `PriorRun.complete`): after a degraded review or one whose diff was cut, the next round
  reads the whole change. The whole change is also read in round 1, without a round, after a rebase, on a Re-run of
  the same head, when the push only merged the target branch, and when the pull request's diff cannot be read whole.
  A path-limited repository agent whose files did not change reads its whole slice. Harness agent-entry runs keep the
  merge-base command. The plan was reviewed before it was built; that review found the cut-or-degraded case, the
  harness round lookup, the shell-safe head and the diff budget (the round text rides `TemplateWithAdditions`, so the
  budget counts it).

  The first review of PR #535 found seven more gaps, each fixed with a test. A diff the forge cut (GitLab's overflow)
  marked a review complete: the outcome now also needs `diff_truncated` false for its commit. A late post of an earlier
  run of the same head could mark a newer outcome complete: `CommentsPosted` carries the run token, and the outcome
  keeps its own (`outcome_run_token`). A target branch moved back adds files to the pull request diff that the change
  since the last head does not show: each post keeps the target head it saw (`ReviewBase`, claim `base#target`), and
  the delta is read only while today's target head is that one or a descendant of it. The delta's patches came from the
  compare, so a target change beside the pull request's own in one file reached the model, and a deleted file did not:
  they now come from the pull request's own diff, each hunk that holds a changed line, and each file it deleted since
  the last head. The harness delta lines now review the overlap of the two diffs, quote the target ref for the shell
  and need the merge-base to succeed. A failed compare logs the exception's class, never its message. The severity
  sentence no longer says Major blocks: it says Minor no longer does, since the block level is the repository's.

  The second review of PR #535 found four more. The compare cannot tell a target merge from the author undoing an
  earlier change of the pull request, and an undo can break a caller nobody touched: a change since the last head that
  is not all in the pull request's own diff now sends no delta, so that round reads the whole change (`DeltaPatches`; a
  push that merges the target branch now reads the whole change too). A file renamed or deleted in both diffs is sent.
  The severity sentence keeps the review prompt's own definitions (it had graded every unlikely input Minor). The target
  head read is one try outside the host's circuit, and a retry logs the status, never the forge's message.

  Upgrading: V136 adds three columns, FALSE (or empty) for every existing row, so each open pull request's next round
  reads the whole change once; a complete review posted by the new worker keeps its target head, so the round after it
  can read the delta. No roll order: an older worker ignores `deltaFrom`, `reviewRound` and `complete`; a newer worker
  reading a `PriorRun` from an older orchestrator reads `complete` false and reads the whole change.

- **The rail names spired and the deployed version** (PR #534, 2026-12-11). The rail wordmark and the browser tab read
  `spired`; the other user-facing "Code Spire" literals (bot name, prompt copy, personas, summary header) are unchanged.
  The rail foot drops `spire-orchestrator :34080 · connected` for `Connected · v<version>`, or `Session check failed
  at load. Reload the page.` when `/api/me` could not be read at page load (`RailFoot`; the result captured at page load, not re-read). `/api/me` gains `version`
  (`quarkus.application.version`). With authentication on it is sent only to a caller holding `spire-viewer` or
  `spire-admin` (`OperatorRoles`); an anonymous caller or a token with only other realm roles gets `""`. With
  authentication off (dev, test) everyone gets it, as everyone reads the dashboard.
  The rail shows `Connected` alone when the answer has no version: an older orchestrator, or a caller
  the version is not sent to. Upgrading: no migration.

- **Round-aware re-review: the round line names the delta (2026-12-11, Part of #391).** The live test of slice 2 on
  spire-test #119 found that a round which read only the change since the last head did not say so: slice 1 left the
  "Reviewed the changes since" line to slice 2, and slice 2 did not write it. The result now carries the head the model
  read from (`ReviewResult.deltaFrom`): the API review call and each API agent set it from their `ReviewDelta`, the
  agent merge keeps the one an agent read, and the harness finish names the head its prepare decided, now decided once
  per round (claim `harness:delta#<round>`) so a redelivered prepare emits the delta the first launch used. The
  orchestrator writes "**Round N.** Reviewed the changes since `abc1234`." ahead of the summary at any blocking level,
  with the raised-level sentence after it when that applies, and without the number when the round cannot be read.
  Upgrading: no migration and no roll order; an older orchestrator ignores `deltaFrom`.

- **Round-aware re-review, slice 3: declined findings (2026-12-11, Part of #391).** A finding a person declined came
  back: the reconcile judged it again, a reply's withdrawal was prose nobody recorded, and a new round raised it under
  new words. A decline is now seen three ways, each only from a person with push access who is not the bot
  (`ReplyTrust.mayDecide`; nobody while the bot's id is unknown): a reconcile `acknowledged` backed by their reply in
  the thread (`Decline` RECONCILE; with no such reply it stays open), a reply whose answer ends `DECISION: withdrawn`
  (REPLY; the line is read by `FollowUpAnswer` and never posted; the harness prepare keeps who may decide for the post),
  and the bot's thread resolved by them (THREAD_RESOLVED, GitHub's `resolvedBy`; still judged, and a finding the model
  finds fixed stays RESOLVED, since a person usually resolves a thread after fixing it; no reply). A BLOCKER is never declined. The orchestrator sends `RecordFindingDeclined`; the aggregate appends
  `FindingDeclined` once per thread (V137 adds `review_finding.declined_source` and `declined_by`, a stable id) and
  the finding leaves `findings_json`, `open_findings_json` and `posted_findings_json` in one transaction beside a
  declined `reconciliation_json` entry, so it stops blocking at once and the next prior run carries it as decided
  (the newest 50). A verdict on a declined thread is dropped, so a review in flight cannot reopen it. A new non-BLOCKER
  finding in the same file (renames since the last head followed) that shares 70 % of its words with a declined one,
  or 50 % within 3 lines, is dropped and named in the body ("N findings matched a declined finding and were not
  posted"), tuned on 18 collected pull requests with common words left out. The body lists "Declined (N)", each
  person's handle in a code span, never an @-mention. A finding is closed by its thread; only a reply withdrawal
  falls back to the thread's place and severity when no row carries the thread (one row per column), so another
  finding on the same line stays open. A Re-run on
  the head the last complete review read, with nothing open, makes no model call (API path; a harness Re-run still
  runs, and until slice 4 a same-head Re-run cannot force a fresh read after a model, rule or prompt change). The four
  Minor follow-ups of #536 are in the same pull request. Upgrading: V137 is additive; roll the review worker before the
  orchestrator. An older orchestrator drops a reply's decision and posts no declined list; an older worker sends none.

- **Round-aware re-review, slice 4: the round limit and Re-run as full review (2026-12-12, Part of artyomsv/code-spire#391).**
  Nothing guaranteed a review loop ends: Major findings on freshly changed lines were still posted and still blocked in
  every round. A new app setting, Round limit (`review.round-limit`, Settings → General, default 8, 0 or 2 to 20), makes
  every round from it `LIMIT`: no new finding but a Blocker is posted, the rest are listed in the body
  (`RoundLimitScope`, on the API path, the harness finish even with no remembered head, and the agent merge), and the
  Major-and-above ones on the delta are counted in `ReviewResult.limitHeld`. Above 0 the review is a Comment with reason
  `round_limit` instead of an approval (an open Blocker still requests changes), the approved label is withheld, and the
  orchestrator marks the pull request before the post is sent (V138 `round_limit_head`, `round_limit_raised_at`):
  `REVIEW_ROUND_LIMIT` is raised once, a factory land waits (`review_round_limit`), and every later round at the limit
  holds again until a reset (the plan review's correction of spec §6, which held one head only). The body opens with
  "**Round 8, round limit.** Only a new Blocker is opened on this pull request from this round; any other new finding
  is listed for a person to decide." at every blocking level. A round below the limit (the setting raised or turned off)
  releases an earlier hold, so the land gate and the attention row follow the verdict. Declined matches are dropped
  before the scope and the limit on every path, so a repeat of a declined finding never holds a pull request. The round count now starts at `review_status.round_base`, which the dashboard's new Re-run as full
  review (`POST …/rerun-full`, trigger `rerun_full`) and a change of the target branch (`retarget`, compared with
  `round_target_branch`, which a header refresh never writes) move: the next round is `FULL`, bounds nothing and always
  calls the model, and open and declined findings are kept. Degraded and partial reviews still count as rounds. Also
  in this pull request: the PR #537 follow-up (`GitHubLanderSupersededRunsTest.addRun` takes three parameters).
  Upgrading: V138 is additive, and every deployment gets the round limit 8; set 0 in Settings → General to keep today's
  behaviour. `round_base` starts at 0 for every existing pull request, so one with 8 or more posted reviews is at the
  limit on its next push. No roll order: an older worker ignores `roundLimit`, and an older orchestrator sends none.

- **A cancelled run that a newer run of the same check replaced no longer reads red (2026-12-11, PR #537).** On
  spired.dev, stukans/monorepo#1912 stayed skipped on `af8bbec` although every check was green on GitHub. Two workflow
  runs started on that commit and the newer one cancelled the older (a `concurrency` group). `filter=latest` is the
  newest run per check suite, so the older suite's ten cancelled runs stayed beside the newer suite's ten passing ones,
  and `GitHubCheckReduction` counted all twenty: the head read red on every read, and the revival of #532 could never
  fire. The land reader now drops a run only when it was cancelled and a newer run (higher id) of the same check
  exists (`SupersededCancellations`). For GitHub Actions a check is one workflow's job name: a run is named after its
  job alone, so the workflow comes from the head's workflow runs (`GET /actions/runs?head_sha=`, read only when a run
  was cancelled), and two workflows with a `build` job stay two checks. Any other older run, a failure included, still
  counts. Without `actions: read` the workflow read is refused and no Actions run is dropped, as before; another app's
  runs are still matched by app id and name. A fault or a rate limit on that read fails the whole check read, which is
  read again, rather than reading a green head red. This serves the review wait and the land path. Upgrading: no migration; give the reviewer's GitHub token `actions: read`.

- **A failed review restarts by itself (2026-12-12, V139).** On spired.dev a node restart ended
  artyomsv/code-spire#538 and artyomsv/marauder#274 as failed, and both waited for a person. A failure whose cause can go
  away (a transient fault with its quick retries used up, a lost sandbox or worker, an unavailable model, image or
  runtime, a failed clone, a missing answer file, separate agents that gave no answer before their deadline, expired
  before they started, have an unknown outcome or failed twice on a transient fault) now schedules a restart: after the
  interval the aggregate admits a new round on the same commit (`RestartReview`, trigger `auto-restart`), through the
  gates of every automatic review. A refused credential, a reached limit, a spending cap, a cancelled run, a harness run
  that timed out (`AGENT_TIMEOUT`), out of memory and a failure while posting still wait for a person. Settings → General, "Automatic restart" holds two switches (skipped reviews, failed
  reviews), the interval (15 minutes), the window (24 hours) and the maximum for each commit (3); the interval and the
  window also govern the re-check of a skipped review, which was fixed at 15 minutes and 24 hours. The review page says
  when the restart is due, offers Cancel restart, and the bell stays quiet until the last restart is over.
  Upgrading: V139 adds one table. **The restart is on by default and each one can be paid for: up to 3 more runs for each
  failed commit.** Clear "Failed reviews, when the cause can go away" in Settings → General to keep today's behaviour.
  Reviews that failed before the upgrade are not restarted. Roll every orchestrator together.

- **Comment bodies fit the forge, and the worker's cache is sealed (2026-12-12, Part of artyomsv/code-spire#529).**
  A body over the forge's limit was refused and the whole post failed, and the round-aware lists made long bodies more
  likely. `ForgeBodyLimit` (`spire-contract`) cuts a body to a limit in UTF-8 bytes, keeps its first line (the
  run marker `findReview` matches), drops a code fence opened after line 1 or closes one opened on it, and ends with a
  note naming the bytes left out; each adapter calls it on every body it sends (GitHub 65,000, GitLab 999,000,
  Bitbucket Cloud 32,000) and logs a warning when it cuts. The model's own summary is cut to 20,000 bytes, counted as escaped, where the answer is parsed (`SummaryCap`), before a
  later step adds the not-posted and declined notes; that leaves room for the finding lists, and a forge's limit can
  still cut a body whose lists alone are over it. A line the cut splits has its `<` written as `&lt;`, since the cut may
  drop the backtick that kept it in code. The
  review worker's `comment_idempotency` kept the stored review result, the reconcile outcome, the harness numbering and
  outcome and the declined findings in plain text; the store now seals those rows with the worker's Tink keyset
  (`SealedPayloads`, chosen by their whole key, never by a prefix or the content, so an inline slot on a file named
  `LLM@…` stays a ref), reads a plain row from before as it is, and a sealed row that
  will not open fails its own read without a retry rather than paying for the call again (`payload`); the list of a
  commit's refs leaves it out, so one bad row never stops a post. `SealedPayloadBackfill` seals the plain
  rows every 6 hours, only those a day old. Upgrading: no migration. Roll every review worker together: a worker older
  than this one cannot open a sealed row, so a rollback fails the redelivery of a round sealed after the upgrade.

- **A review paid both ways shows both prices and both models (2026-12-13).** On spired.dev, stukans/monorepo#1943 ran
  on Claude Code with an API key and on a Codex seat. Its list row showed the API spend alone, beside the icon of the
  newest model, which was the seat's: a Claude bill under an OpenAI logo, with the seat's API price only in the tooltip.
  The row now shows the seat's price in blue under the spend (`CostPair`, shared with the dashboard). When the server
  names both payers' models (`payerModels`) and they differ, the wide list stacks their two icons in the same order; one
  model behind both prices, an alias included, keeps one icon. At 900 px and below, where the Model column is hidden,
  each icon stands beside its price. The row's accessible name and its keyboard-focus line say what each total is and
  name each payer's latest model. Not checked in a browser (docs/UNVERIFIED.md, "Seat costs on the dashboard").
  Upgrading: no migration and no roll order; beside an older orchestrator the row shows both prices and, in the wide
  list, the newest model's icon alone.

- **The review waits for the checks GitHub marks required (2026-12-13, Part of artyomsv/code-spire#391).** On
  artyomsv/code-spire#542 GitHub's own "Semgrep OSS" code-scanning run stayed `queued` for hours; a review waiting for
  CI held to the 60-minute timeout, which never approves, although nobody required that check. The review wait now asks
  GitHub in one GraphQL query (`GitHubRollupChecks`, `PullRequestLander.readForReview`) for the pull request and the
  head's status rollup, with `isRequired(pullRequestNumber:)` on each check: it counts the required ones when there are
  any, and every check of the same answer otherwise. The rollup lists the same runs as the REST read did (compared on
  five commits), so a cancelled run that a newer one replaced is dropped as before; a run whose id or app GitHub did not
  name replaces nothing. Anything missing from an answer fails the read, which the sweep repeats; only a query GitHub
  refuses (no permission, or an older server without the field) falls back to every check by the REST read, which moved
  to `GitHubHeadChecks`. `REVIEW_CHECKS_UNREADABLE` asks for token permissions only when the forge refused, and names a
  GraphQL fault by its type. A list cut short is held even when nothing in it counted yet; it used to read as a head
  without checks. The reviewer's read-only wrapper is now `ReadOnlyLander`.
  The wait also wakes on `check_run` completed. A first design copied GitHub's rules from the rulesets and branch
  protection APIs; its review (artyomsv/code-spire#544) found app pins, two apps for one name, required workflows,
  merge-commit evaluation and unreadable protection it got wrong, so GitHub's own answer replaced it. Behaviour changes:
  with checks required, a red check nobody requires no longer skips a review or sets `review: ci-failed`, and a
  skipped head is revived when its required checks pass. Upgrading: no migration and no new permission; add **Check
  runs** to each GitHub Reviewer webhook (without it a required job beside a slower one wakes the wait only at the
  5-minute sweep). A required check that has reported nothing (a workflow a path filter skipped) is not waited for, as
  before. Live-proven on 2026-12-14 on spire-test #120 (docs/UNVERIFIED.md has the three cases and what is left).
- **Check numbers and a repository filter on the Reviews list (2026-12-14, branch `feat/status-progress`, Part of
  artyomsv/code-spire#391).** A review that waits for checks shows `passed/total` beside its status icon, and one
  skipped on them shows how many failed. The numbers are the ones the wait counts (the required checks when GitHub marks
  any). Each read of the checks stores them on `review_checks_wait` (V140) and tells the open lists, without moving
  `updated_at`; the page never reads the forge. Unknown shows nothing: a skip from before V140, a list cut short, or
  20 or more failed checks while others still run. The trap: a slow reader holds older counts than the read that
  skipped the run, so a waiting run's write matches only a row still waiting.
  The list can show one repository (`?repo=github:acme/web`); the chip counts follow it. The four tiles above the list
  are gone with `ReviewPage.tiles` and `todayFrom`, which only they used; an open dashboard from before the upgrade
  shows `—` in them until it reloads. Upgrading: V140 adds three nullable columns. Live-proven the same day on spire-test #121
  (docs/UNVERIFIED.md, "Check numbers and the repository filter").
- **Thinking levels for Claude Code reviews (2026-12-14, branch `fix/claude-harness-reasoning`, Part of
  artyomsv/code-spire#391).** Review with showed a thinking level for Codex and none for Claude Code. It was refused on
  purpose: nothing measured showed that the pinned CLI (2.1.319) takes one. It does: `--effort`, with the adapter's
  flags, reached a local fake API as `output_config.effort` at each of its five levels. A model catalog entry may now
  carry a `harness` block (`efforts`, `defaultEffort`), Claude Code offers those levels, and a manual model takes the
  levels of the same vendor's entry it names. The trap: the CLI only warns about a word it does not know and runs at its
  default, so the adapter refuses one, and the orchestrator offers only the levels the adapter takes
  (`HarnessPolicy.takesEffort`; the adapter's test holds the two sets equal). Upgrading: no migration. Roll the run worker before the orchestrator; an older run
  worker fails a review that has a level as `BAD_COMMAND`. An install offers the levels once it has read a catalog file
  that has them. Live-proven the same day at `high` by a re-review of artyomsv/spire-test#94; what is left is in
  docs/UNVERIFIED.md, "Claude Code thinking levels".
- **M5 slice 3: lifecycle under load** (2026-12-14, PR artyomsv/code-spire#546, ADR-052 amended; live-proven
  the same day on a local kind cluster with the worker from the chart, docs/factory/M5-SLICE3-ACCEPTANCE.md). A missing image fails a Kubernetes run after about two minutes instead of the whole start timeout. An
  evicted pod is `SANDBOX_LOST`, not the agent's exit, so automatic restart runs the review again. A failed start leaves
  nothing and has one result; before, the watchdog could add a second one that may be charged. The watchdog ends an
  abandoned agent at once instead of waiting for its deadline. A run worker that stops ends its open reviews and reports
  them `worker_stopped`. Upgrading: roll the run worker with the new chart (the pod now gets 60 s to stop); the
  orchestrator does not change and no migration is added.
- **Big GitHub diffs and a default file limit (2026-12-14, branch `fix/big-pr-diff`).** The review of a pull request
  with 305 changed files (a rename) failed at the first step: GitHub refuses the one-call diff above 300 files, and
  every review, API or harness, starts with that call. `GitHubDiffSource.fetchDiff` now keeps the one call and, on that
  refusal (HTTP 406, also sent for a diff over 20,000 lines), reads `GET /pulls/{n}/files` in pages of 100. Paths and
  the kind of change come from each entry's fields; only its `patch` goes through the diff parser. GitHub leaves the
  patch out both for a file too large to show and for a file with no changed line, and the entry's `changes` count
  tells them apart: lines changed and no patch is `tooLarge` and the diff is `truncated` (such a review never
  approves), a pure rename or a binary file is neither. The list ends without a word at 3,000 files, so a pull request
  whose own `changed_files` is higher fails as too large before any page is read. The compare call of a re-review has
  the same refusal and no paged form; it still throws, and both callers already fall back to the whole diff.
  "Max changed files" was unlimited when blank; it is now 500 when blank, and takes at most 3,000. The screen still
  shows a blank field for the default. **Upgrading: no migration. A deployment that left "Max changed files" blank
  refused nothing by file count; it now refuses a pull request over 500 files, on GitHub, GitLab and Bitbucket alike.
  Set the field (Settings → General) before the upgrade to keep reviewing larger ones.** A limit above 3,000 stored
  earlier is kept as stored, and a Save that leaves it unchanged is accepted; only a new value is held to 3,000.
  The pages are separate calls, so a push between two of them can repeat one file and lose another: the distinct
  paths read are counted against the pull request's `changed_files`, and a difference makes the diff `truncated`.
  **Not live-proven** (docs/UNVERIFIED.md, "Big GitHub diffs").
- **Two lifecycle fixes and a false ci-failed label (2026-12-14, branch `fix/lifecycle-follow-ups`).** A run worker that
  stopped in the seconds between the end of a review's agent and its report threw the finished, paid review away, reported
  `worker_stopped` and had it run again. A review now takes its own answer as soon as its agent has ended; the stop waits
  up to 20 s for that report, and the unit is stopped and left for the next worker to remove. A report the broker refuses leaves the
  lease to age, so the next worker's watchdog reports the run. The watchdog's text for an agent it had just stopped said
  that only a remnant was left; it now says that the sandbox held no result and was removed, with the runtime's reason.
  On GitHub, a job that sums up the others (`if: always()`) fails when its workflow run is cancelled, and that failure
  was counted beside the newer run: artyomsv/code-spire#546 was labelled `review: ci-failed` with green checks. A failure
  inside a cancelled workflow run is now read as a cancelled run, and as a check that still runs while the newer workflow
  run has not started that job. The review wait and the land gate both read it so. Upgrading: no migration; roll the run
  worker and the orchestrator in any order. **Not live-proven** (docs/UNVERIFIED.md).
- **M5 slice 4: the whole review lane on Kubernetes (2026-12-14, PR artyomsv/code-spire#550).** Re-reviews, replies, a fork,
  Claude Code and a refused key ran live on a local kind cluster (docs/factory/M5-SLICE4-ACCEPTANCE.md). The Kubernetes
  arm needed no change: it never knew the kind of a run or the name of a harness, and a test now holds that with a harness
  that exists only in the run worker's test sources. CI runs the cluster tests on Cilium too, and the worker's self-check
  passed on DOKS. The live runs found two
  defects outside the arm. A vendor that refuses a request says why in Codex's error line, and the run dropped it
  ("exit 1, no output"); the failure now names it. A Claude Code reply said its answer and wrote no file, so it was
  lost; the reply prompt now says that only the file is posted. Trap: Cilium never matches a pod of the same cluster by
  `ipBlock`; name pods by label, also in a test. Upgrading: no migration; roll the run worker and the orchestrator in any
  order.
- **Analytics, My activity and the operator SCM sign-in removed (2026-12-14, branch `fix/remove-analytics`).** The
  dashboard made the first two pages redundant. My activity was also the only reader of the link between an operator and
  their SCM account, so the link went too: the People tab, the sign-in applications, `/api/analytics`,
  `/api/operator-identities`, `/api/operator-connect`, `/api/scm-oauth-apps` and the `OperatorOAuth` port (ADR-028
  withdrawn, ADR-027 amended). The finding projection and learned memory are unchanged. Not on any page now: the
  median rounds to fix and the by-category table. Old addresses redirect to the dashboard or to Accounts.
  **Upgrading: V141 deletes the rows of `scm_oauth_app` (encrypted client secrets) and `oauth_connect_state`; there is no
  way back without a backup.** Nothing could read or remove a secret after the upgrade. `operator_identity` keeps its
  rows, unused. Remove an OAuth application you registered on the platform yourself.
- **Learned preferences hide listed findings too (2026-12-15, branch `fix/listed-findings-preferences`, Part of
  artyomsv/code-spire#529).** On a re-review the worker lists the new findings it did not post (out of scope, or held
  by the round limit), and wrote that list into the summary text. The orchestrator's learned-preference filter runs
  after, on findings only, so a listed finding an approved preference covers was still named. The list now travels as
  data, `ReviewResult.listed` (empty when the list, its lead and the summary would pass the 60,000-character body
  budget). The worker's summary keeps only the counted note ("They do not block." for the scope bound, "...a person
  decides whether they matter." at the round limit). The filter removes the covered listed findings and counts them in
  the posted "hidden by a learned preference" line, without writing a suppression (a listed finding is never
  recorded); a result whose findings were all listed is filtered too. At the round limit the held findings come first
  in `listed`, so each one the filter hides lowers `limitHeld`: a hidden Major no longer holds the review. The worker
  draws the lead ("It is listed here:" or "They are listed here:") and the lines right after the note when it posts,
  and only when the filtered list is not empty. **Upgrading: no migration. Roll the orchestrator before the review
  worker:** an older orchestrator drops `listed` when it re-sends the result in `PostComments`, so the list would not
  be shown. A result stored by an older worker keeps its list inside the summary, has no `listed`, and renders exactly
  as before. Proven by unit tests only (docs/UNVERIFIED.md, "The dropped-findings list").
- **The run worker's stop has a deadline, and an evicted answer is not lost (2026-12-15, branch
  `fix/slice3-stop-and-eviction`, Part of artyomsv/code-spire#555).** A stopping run worker reported its open review runs
  one after another, each waiting up to 30 s for the broker, then waited 20 s more for runs reporting their own result:
  with the broker away, N runs took N times 30 s plus 20 s, past the 60 s the chart gives the pod, and Compose gave the
  container Docker's 10 s. The stop now sends every report first and waits for all of them, and for the runs' own
  reports, within one deadline, `SPIRE_RUN_SHUTDOWN_BUDGET` (default 45 s). On Kubernetes a pod evicted with no grace in
  the second between the agent's DONE and the publisher's next look killed the publisher before it printed the answer;
  the run counted as handed off and ended `ARTIFACT_MISSING`, which nothing restarts. In a disrupted pod a run is now
  handed off only when the publisher exited 0 too; otherwise the unit is lost, and the run worker decides by the answer
  it holds: a review or draft whose answer arrived delivers it as a run whose agent exited 0, any other is `SANDBOX_LOST`,
  and automatic restart runs it again. A zero or negative budget is refused at startup.
  A live follow of the publisher's log that broke before the answer is now followed by one read of the whole log
  (`RunRuntime.readLog`, Kubernetes only, with the `pods/log` read the Role already grants). A stuck `reviewing` review
  is left with Stop, then Re-run; its techdebt entry is closed. **Upgrading: no migration. The run worker reads
  `SPIRE_RUN_SHUTDOWN_BUDGET` (default 45 s, below the 60 s stop grace); Compose now gives it `stop_grace_period: 60s`.**
  Proven against fakes only (docs/UNVERIFIED.md, "slice 3: lifecycle").
- **A harness reply is written, not only said (2026-12-15, branch `fix/harness-reply-answer-file`, Part of
  artyomsv/code-spire#555).** A Claude Code reply on 2026-12-14 said its answer as its last message and wrote no file,
  so the run ended `ARTIFACT_MISSING`, charged and not posted. The reply prompt ended with the locked FOLLOWUP contract
  ("Respond with ONLY the reply"), which under `claude -p` reads as "say it", and only a final line mapped "respond"
  onto the file. The prompt now ends with a delivery block after the contract: the file at `$SPIRE_ARTIFACT`, a quoted
  heredoc that writes it, that chat is never posted, and "Reply written." last. The locked contract is unchanged; the
  API path uses it. A `FOLLOWUP` run with no answer file, or a blank one, now falls back to the harness's last final
  message (`HarnessAdapter.finalMessage`, Claude Code's successful `result` text) of 40 characters or more, through the
  file's scrub and cap, with a WARN. It does not fall back when a tool call of the run, or the message itself, names the
  answer file (`SPIRE_ARTIFACT`, `artifact.md`, `SPIRE_REPLY`): that agent tried the file, and its last message is a
  note about the failure, which `ARTIFACT_MISSING` keeps visible (review of artyomsv/code-spire#563). A tool call's
  input is read cut at 2,000 characters. `REVIEW` and `RECONCILE` never fall back. The harness review prompt has the same
  order (the locked REVIEW contract, then the mapping line) and is unchanged. Upgrading: no migration; roll the run
  worker and the orchestrator in any order. **Not live-proven** (docs/UNVERIFIED.md, "slice 4").
- **A run worker that cannot write its heartbeat stops being live (2026-12-15, branch
  `fix/run-worker-heartbeat-liveness`, Part of artyomsv/code-spire#555).** A worker that was up but could not write the
  database for 600 s had its running units reaped by a sibling's watchdog, and a run could get two results; the chart's
  probes did not see it, because the datasource check is readiness only and nothing routes to the run worker. The worker
  now records each heartbeat the database ran (one matching no lease too), and the liveness check `lease-heartbeat` is
  down once none was written for `SPIRE_RUN_HEARTBEAT_LIVENESS_LIMIT` (default 5 min, counted from start until the first).
  Kubernetes restarts the pod; under Compose the worker exits itself with code 3 through the normal shutdown
  (`SPIRE_RUN_HEARTBEAT_SELF_EXIT`, `exit` or `off`; the chart sets `off`) and `restart: unless-stopped` starts it
  again. The worker refuses to start unless the limit + the larger of 60 s and `SPIRE_RUN_LEASE_HEARTBEAT` (the
  self-exit looks once per heartbeat) + the shutdown budget + 60 s is below the stale horizon.
  **Upgrading: no migration. A deployment that lowered `SPIRE_RUN_ORPHAN_STALE_AFTER_SECONDS` below 466 s, or raised
  `SPIRE_RUN_SHUTDOWN_BUDGET` or `SPIRE_RUN_LEASE_HEARTBEAT` (above 60 s) so the sum reaches it, must lower `SPIRE_RUN_HEARTBEAT_LIVENESS_LIMIT` or the worker does
  not start. A Helm install takes `off` from the chart; a Compose install exits by default.** Proven against fakes only
  (docs/UNVERIFIED.md, "slice 3: lifecycle").
- **A failed post is retried by posting again (2026-12-15, branch `fix/stuck-review`, V142).** On spired.dev
  stukans/monorepo PR 2036 sat in "Reviewing" and raised `REVIEW_STUCK`. Its harness re-review answered, the post to
  GitHub failed with a retryable error, and the retry started again from the diff. A harness round's run id is fixed by
  its commit, round and kind, so the new launch found the finished run, took it as already queued, and waited for an
  answer that had already come. The saga now holds each `PostComments` it sends (`review_post_pending`, encrypted,
  no credential) until `CommentsPosted`, a terminal failure or a refusal; a due retry of a run that reached its post sends that
  post again with a fresh credential, only while the review still runs on that commit (a close or a merge drops it). The API path's post failures take the same path and no longer re-run the review.
  Upgrading: V142 adds one table; roll the orchestrator alone. A retry already scheduled before the upgrade has no held
  post and starts from the diff, as before. Proven by unit and database tests only (docs/UNVERIFIED.md, "Post retry").
- **Only a write of the answer file blocks a reply's fallback (2026-12-15, branch `fix/answer-file-write-only`, Part of
  artyomsv/code-spire#555).** Ten live Claude Code `claude-sonnet-5-5` replies on the local stack (14,359 millicents):
  3 wrote the answer file, 6 were delivered from the final message, 1 was lost. The lost one ran `printenv
  SPIRE_ARTIFACT`, said its reply and wrote nothing, and a tool call that only named the file counted as an attempt to
  write it. Now only a write counts (`AnswerFile.writtenBy`): a redirect or `tee` into the file, a `SPIRE_REPLY` heredoc,
  or a file-writing tool on its path. A final message that names the file is still refused, and the 40-character
  minimum stays. Upgrading: no migration; roll the run worker. **Not live-proven** (docs/UNVERIFIED.md, "slice 4").
- **Shallow review clones and spread units (2026-12-15, PR artyomsv/code-spire#567).** On the homelab with 4 review
  runs at a time, up to 33 runs waited and one waited 1,341 s. A run took about 75 s to start, and a full clone of
  stukans/monorepo took 56 to 60 s of that. Every unit was on one node (44 of 44), because that node had the most free
  requests and the images in its cache. Now a review run (not a fork) clones only the head and the target branch,
  `SPIRE_RUN_REVIEW_CLONE_DEPTH` deep (default 100, `0` clones everything), and deepens 4 times at a time, to 1,600, then
  everything, until the merge base and every commit above it are whole (`ShallowReviewClone`). Each deeper try fetches into a new, empty
  repository: JGit 7.8.1 failed to deepen a clone of 100 or more commits in place ("Expected ACK/NAK, got: unshallow"). A build, a land fix and a
  fork clone everything, as before. The proxy pod now prefers a node with no other unit's proxy pod (weight 100), so the
  units spread. Upgrading: no migration; roll the run worker with the new publisher image. **Not live-proven**
  (docs/UNVERIFIED.md, "Shallow review clones and spread units").
- **A decline keeps the other open findings (2026-12-15, branch `fix/decline-keeps-open-findings`).** On the local dev stack artyomsv/spire-test#122 (Block approval at: Minor) a re-review kept
  two MAJOR and one MINOR finding UNCHANGED, declined one MINOR, and posted Approve (`no_open_at_or_above_minor`). The
  decline's write (`ReviewProjection.recordDeclined`, slice 3, artyomsv/code-spire#538) merged its one entry into
  `reconciliation_json` as if it were a whole round, so every open entry it did not name was dropped as a ghost: the
  verdict, the land gate and the review card then counted no open finding. All three decline paths write there: a
  reconcile `acknowledged`, a resolved thread (both in `ReviewGenerated`, before the verdict) and a withdrawn reply
  (`FollowUpGenerated`, between rounds, which cleared the open count until the next review). Now the decline upserts
  its one entry (`DeclinedEntries.with`): the same thread is replaced unless it is already declined, a new one is
  appended, and every other entry is kept. Upgrading: no migration; roll the orchestrator. A review that already posted
  Approve stays posted, and an emptied `reconciliation_json` is not repaired by the upgrade: Re-run every pull request
  approved after a decline since the release that carried artyomsv/code-spire#538. Proven by test-database tests only.
- **Changelog fragments, "What's new" and the changelog page (2026-12-16, PR artyomsv/code-spire#570).** An operator
  learned what an upgrade changed only from GitHub's generated list. Every pull request that changes shipped code now adds
  one file under `changelog.d/` (types and rules in its README, borrowed from quil; the tool's shape from the monorepo),
  and the CI job `changelog` refuses one that does not (Dependabot skips the gate). `tools/changelog/changelog.mjs` owns
  the grammar: `validate`, `gate`, `new`, `release`, `check-release`, `section`. The `release-pr` workflow
  (`workflow_dispatch`, `RELEASE_PR_TOKEN`) writes `CHANGELOG.md` and `spire-ui/src/changelog/releases.json`, deletes the
  fragments and opens the release pull request; release.yml refuses a tag whose commit does not record that version and
  takes the GitHub Release body from `CHANGELOG.md`. The dashboard bundles `releases.json`: `/changelog` (a `ScrollText`
  icon in the top bar) lists it, and `WhatsNewDialog` shows once what changed since the operator's marker
  (`operator_seen.changelog_seen_version`, V143, `PUT /api/me/changelog-seen`). An empty marker is written at once and
  shows nothing, so the first release after this only writes markers and the dialog first appears at the second.
  Releases up to v0.2.17 are not backfilled. Upgrading: V143 adds a nullable column; create `RELEASE_PR_TOKEN` before the
  first release (docs/CICD-AND-PACKAGING.md §12). **Not live-proven** (docs/UNVERIFIED.md, "Changelog and What's new").
- **The round limit posts Blockers and Majors (2026-12-16).** stukans/monorepo#2034 (81 files, concurrency code) took
  15 rounds and was merged by hand. From round 8 the limit posted only Blockers and listed every other new finding under
  "**Verdict:** approve" in a Comment; the author's agent fixed each list and pushed again, and the hold sent no label,
  so no person was asked. Now, from the limit, a new Blocker is posted anywhere, a new Major on a changed line, and the
  rest is counted and never listed (`RoundLimitScope`); posted findings block at the repository's level. The hold
  (`RoundLimitHold`, `RoundLimitAttentionRows`, the `review_round_limit` land wait, `ReviewRoundState`'s four hold
  methods) is gone; V144 clears its columns. A Fable review of the design found that keeping the findings in
  `ReviewResult.listed` would still have printed the list, and that at the default level a posted Major does not block.
  Upgrading: V144 clears two columns; **roll the review worker before the orchestrator**. For one release the
  orchestrator still turns an older worker's `limitHeld` above 0 into a Comment and keeps a factory land waiting on
  that head; the PR's review found that the Comment alone let the land go ahead. Live on artyomsv/spire-test#133 on the
  local dev stack with the limit at 2: round 2 posted two new Majors on changed lines and requested changes, round 3
  approved with the `review: approved` label and no hold (docs/UNVERIFIED.md, "The round limit posts Blockers and
  Majors").
- **A reply that says "fixed" is not a decline (2026-12-16, branch `fix/fixed-reply-not-declined`).** On
  artyomsv/code-spire#569 the author answered five findings with "Fixed in <commit>". The reply model agreed and ended
  two answers with `DECISION: withdrawn`, the only closing word the reply contract offered, so the two findings were
  closed as declined: the body listed them as "withdrawn after a reply", and a new finding that matched one of them
  would have been dropped, though nobody had checked the fix. The reply contract now has `DECISION: fixed` for "I
  changed the code" (the next review checks it) and says a fix is never a withdrawal; `FollowUpAnswer` reads the
  line and removes it, and `ReplyDecisions` declines only on `withdrawn`. Declines recorded before the change stay.
  Upgrading: **roll the review worker before the orchestrator**. The orchestrator builds a harness reply's prompt and
  the worker parses the answer; an older worker posts a `DECISION: fixed` line in the thread as text.
  **Not live-proven** (docs/UNVERIFIED.md, "A reply that says fixed is not a decline").
  Live-proven the same day on artyomsv/spire-test#134 on the local dev stack: two "Fixed in <commit>" replies were
  answered "the next review will check the fix", nothing was declined, and the re-review closed the fixed finding and
  kept the one whose fix was not made.
- **Git works in a review run on Kubernetes (2026-12-16, branch `fix/review-run-git-ownership`).** Every review run on
  Kubernetes started with `fatal: detected dubious ownership in repository at '/workspace'`; the agent then retried with
  `git -c safe.directory=...` and the body said "after an initial Git command failed" (stukans/monorepo#2034,
  artyomsv/spire-test#133 and #134). The kubelet makes an emptyDir `root:root 0777` (measured on kind), init clones
  into it as 1001 and the agent runs as 1001, so the work tree's top directory is not the agent's. Docker never showed
  it: a named volume takes the image's `/workspace` owner. The arm now writes `safe.directory` for each agent mount of
  a volume init wrote (not the inputs) into the agent's environment Secret (`GitSafeDirectories`). Upgrading: roll the
  run worker. Was not live-proven at merge (docs/UNVERIFIED.md, "Git in a review run on Kubernetes").
  Live-proven the same day on artyomsv/spire-test#135 on the local kind cluster: the agent's first `git` commands
  succeeded and the body no longer mentioned a failed Git command.
- **The change since the last review through a force push (2026-12-16, branch `feat/force-push-delta`).** On
  stukans/monorepo#2034 two of 15 rounds said "the previously reviewed head could not be compared": the forge said the
  prior head was not an ancestor (a force push or a rebase), and the bound failed open, so every new finding was posted
  and the model read the whole pull request. The forge's compare from the prior head cannot be used after a rebase:
  it is three-dot and holds every change merged in from the target branch. `ForcePushDelta` now reads the pull
  request's own diff as it was reviewed (a compare from the target head stored for the prior head, `base#target`) and
  matches it with the diff now, file by file and line by line in order (`InterdiffLines`). A line added or removed
  now is changed; an added line replaced at its place by another is an edit
  (the PR's review found that a line added far away hid an undo); an added line gone with nothing in its place, a
  removal gone, a moved line, or more than 2,000 changed lines make the file whole; a file that left the pull request
  sends no patches. All five readers take it: the review call, the agents, the agent merge and the harness finish (the
  harness agent still reads the whole change: the prior head is not in its checkout). A Fable review of the design
  found that the first draft ignored removed lines, dropped a newly deleted file from what the model reads, read a
  reorder as no change, passed the recovered delta through `within` again, missed the agent merge, and gave the
  harness finish no diff now. Design docs/superpowers/specs/2026-12-16-force-push-delta-design.md. Upgrading: review
  worker only. Partly live on artyomsv/spire-test#136: the stored target head and the compare to the orphaned prior
  head were there; round 2 found nothing new, so no drop was seen (docs/UNVERIFIED.md, "The change since the last
  review through a force push").
- **The round limit's hold leftovers are removed (2026-12-16, branch `fix/round-limit-hold-leftovers`).** The
  one-release guard that artyomsv/code-spire#569 kept for an older review worker is gone, one release after v0.2.18
  carried V144: `OlderWorkerHold`, `ReviewVerdictDecision.holdForRoundLimit` and `REASON_ROUND_LIMIT`, the
  `limitHeld` hold in `ReviewPostSettings` and its `PreferenceFilter` adjustment, `ReviewRoundState`'s three older-worker
  methods and the `review_round_limit` land wait in `WorkReview`. V145 drops `round_limit_head` and
  `round_limit_raised_at`. `ReviewResult.limitHeld` stays on the wire, unused, so old stored results still read.
  This also ends the review's three Minors on the guard (a four-parameter `record` with a boolean, a broad catch);
  V144's out-of-date header stays as applied. Upgrading: stop every orchestrator up to v0.2.18 before the new one
  migrates (no rolling update: each of them reads `round_limit_head`, v0.2.18 included, as the review found); from
  before v0.2.18, roll the review worker first.
- **The severity ladder, slices 1 and 2 (2026-12-17, branch `fix/review-loop`).** stukans/monorepo#2056 took 18 rounds:
  it was approved in round 6, its author's agent pushed again for findings that did not block, and most later threads were
  on one runbook. Now each round asks for more before it posts or blocks: everything in round 1, Major and above (a Major only
  on changed lines) from round 2, only new Blockers from round 4, and documents do not block. Both rounds and the document rule are repository settings
  (V146). One `BlockingRule` serves the verdict, the land gate and the review page. Findings not posted are stored (V147)
  and shown on the review page under "Not posted". The deployment-wide round limit, its setting and its screen are gone.
  The replay of stukans/monorepo#2056 and stukans/monorepo#2034 approves both in round 4; its first run approved neither,
  because it did not read the bot's own "0 still open" line. Slice 3, one follow-up issue per pull request, is not built.
  Design docs/superpowers/specs/2026-12-17-severity-ladder-and-follow-up-issue-design.md.
  Upgrading: roll the review worker before the orchestrator, close together. Until both run, a new worker already posts
  document findings in round 1 only and counts the findings it does not post, but an older orchestrator does not store
  them. A Blocker that is open in a document at the upgrade still blocks until it is settled. A Major threshold of 3, the old default, becomes 2, also where a person chose 3: set it again if you want it.
  The round limit setting is deleted: 0 (never) is kept for every repository, any other value becomes round 4. A
  repository with its own REVIEW prompt does not get the new data loss sentence.
- **The What's new dialog is centered in the window (2026-12-17, PR artyomsv/code-spire#583).** On `spired.dev` the
  dialog opened at the top of the page with its first lines cut off. It was rendered inside the top bar, whose
  `backdrop-filter` makes a `position: fixed` overlay place itself against the bar instead of the window.
  `WhatsNewDialog` now draws through a portal on `document.body`, as `Select` and `Tooltip` do. **Not checked in a
  browser** (docs/UNVERIFIED.md, "Changelog and What's new").
- **The agents line has its own heading (2026-12-17, branch `docs/m5-slice5-local-acceptance`).** A Thorough review of
  artyomsv/spire-test#120 printed "Agents: `security` 0, …" under "Rule files:" with no rule file named:
  `FindingMerge` adds its agent notes to `ruleNotes`, and `PartialReviewNote` printed them all under that heading.
  `AgentNotes` now tells them apart by the prefix they are written with, so the posted body has an "Agents" heading
  after the rule files and the inputs not read. No wire type changed (`ReviewResult` is at its 300-line limit), and a
  harness entry's "Agent `x` reviewed the whole change" note moves under "Agents" too. Upgrading: review worker only.
  Proven by tests only. The same branch records slice 5's live proof (docs/factory/M5-SLICE5-ACCEPTANCE.md).
- **A failed run says what went wrong (2026-12-18, PR artyomsv/code-spire#594).** The vendor flagged a request in the
  review of stukans/monorepo#2133 after the agent had written its answer. The run page said `exit 1` and the review page
  `HARNESS_EXIT_NONZERO`; the reason was only in the event stream. Two places lost it: `CodexOutcomes` named the error
  only for a run with no output, and `RunEventFold` dropped every error before it got there, so the no-output case had
  never worked in a deployment either: its tests skipped the fold. Both now keep it, with the Codex session id, and the
  review's error carries the run's detail. The orchestrator's log does not: the agent can shape that text.
  Upgrading: roll the run worker and the orchestrator, in any order. Proven by tests only (docs/UNVERIFIED.md).
- **A failed run names the vendor's request id (2026-12-18, PR artyomsv/code-spire#595).** A vendor's support finds a call
  by its request id, and an error inside a 200 stream reaches the agent without it. The model proxy now writes a
  `spire-request` line for each answer that carries an id, and a failed run's detail ends with the last one on a model
  call. With calls side by side that may not be the failed call's. Upgrading: it needs the new model proxy image and the
  new run worker, in any order; with only one of them the id is left out. Proven by tests only (docs/UNVERIFIED.md).
- **A refused or failed reply ends "responding…" (2026-12-19, PR artyomsv/code-spire#599).** stukans/monorepo#2146 was
  merged, 12 replies arrived after it and each was refused "pull request closed"; the review page showed "responding…"
  on every one for good. The page knew only an answer and a decline as the end of a reply, and `FollowUpRefused` and
  `FollowUpFailed` were stored without `review_event.comment_id`. Both now carry the reply's comment id and end it as
  a decline does, with "Not answered" and the reason. Rows stored before have no id: one on the result lane ends the
  oldest waiting reply of its thread, one on the integration lane ends none (its reply was never stored).
  Upgrading: roll the orchestrator; no migration. Proven by tests only (docs/UNVERIFIED.md).
- **Spire counts its GitHub requests (2026-12-19, part A of
  docs/superpowers/specs/2026-12-19-github-request-monitoring-design.md).** The operator's own GitHub account began to
  hit rate limits, and production logs held no line per GitHub request, so nothing showed how close the deployment
  was. Every GitHub client now reports each response to in-memory counters in its service; each service publishes one
  summary a minute on `cs.forge-api-usage`; the orchestrator stores it (V148) and serves
  `GET /api/usage/forge-api`. A request type is a path with its names replaced by `{}`: a segment is kept only when it is a
  known GitHub word, and the segments after `repos`, `labels`, `branches` and the like are names whatever they say
  (a repository called `issues` was first kept as a word; the review of artyomsv/code-spire#598 found it). Limits are GitHub's own header values, per account
  (API host and bot user id), never added up and never assumed. Upgrading: V148 adds three tables. Roll the
  orchestrator before the review worker; a worker that publishes first loses nothing, the messages wait on the topic.
  The topic is made by the broker's auto-create, as `cs.agent-reviews` is. Proven by tests only (docs/UNVERIFIED.md).
- **GitHub requests on the dashboard (2026-12-19, part B, PR artyomsv/code-spire#603).** The dashboard gains a block
  with one gauge for each account and rate-limit bucket, in GitHub's own numbers, and a table of request types by
  account. **The trap:** the screen never polls, and the account that hits its limit is the one whose reviews stop, so
  nothing re-reads the block when it matters most. The server's `stale` flag is true only at read time; the block also
  compares the reset time with the clock each minute and drops the old number. A label is not a key: every unidentified
  source is "Unidentified", so sources that share a label are shown with their API host. An app-level test that stubs
  fetch by URL must serve every read the dashboard makes (`dashboardPayload` in `test/routePayloads.ts`): the list
  fallback made the new block throw and eight tests failed as blank pages. Upgrading: roll the dashboard after the
  orchestrator of artyomsv/code-spire#598. Proven by component tests only (docs/UNVERIFIED.md).
- **The GitHub requests block is one small card (2026-12-19).** The operator's first look at production: four gauge
  cards and a table of every request type sat above the reviews, tokens and spend, and took most of the first screen.
  The block is now last on the dashboard, one card: each account's bucket is one line with a thin bar, beside the five
  request types sent most over all accounts; "Show all" opens the table by account. An account with no reported limit
  has no bar. **The trap:** a limit is worth the first screen only when it is low, and the bell says so then; a number
  that is fine all day must not sit above the numbers a person opens the page for.
- **A GitHub account's limit in Settings and in the bell (2026-12-19, part C of the GitHub request monitoring).**
  Settings → Accounts gains a Rate limit column: what each GitHub account has left of its REST bucket, from the read
  the dashboard makes. The bell gains two rows that clear by themselves: `FORGE_API_LIMIT_LOW` while an account has
  less than `spire.forge-api-usage.low-percent` (10) of a bucket left, and `FORGE_API_LIMITED` from a refusal until the
  time the forge named (its reset, else its wait, else one hour). **The trap:** the bell pushes whenever the evaluated
  list changes, so nothing in a row may move while its condition holds. A low row holds the reset time and never the
  count left. A refused row has no `since` and names a time only when the forge gave a reset: the stored refusal is
  replaced by each newer one, so its own time, and a wait counted from it, would ring once a minute for as long as the
  account is refused (the review of artyomsv/code-spire#604 found it). A label is not a key: rows of sources that share
  one name their source. The account list is read only when a row will be raised, since the bell is evaluated every
  10 s. The texts say "the forge": core code names no provider. Upgrading: roll the
  orchestrator and the dashboard; no migration. The bell rows are proven by tests only (docs/UNVERIFIED.md).
- **Open work items stopped spending GitHub requests (2026-12-19, PR artyomsv/code-spire#602).** The first request
  counts of artyomsv/code-spire#598 showed an idle orchestrator sending `GET /repos/{}/{}` about 40 times a minute on
  the factory account, near half of its 5,000 an hour. `WorkActivityPoller` built a work-source client for each of up
  to 20 open items every 30 s to ask `pollsActivities()`, and building a GitHub client reads its repository
  (`resolveScope` in the constructor). Only Jira Cloud polls. The poller now asks `WorkSourceType.mayPollActivities`
  first. **The trap:** building a work-source client is a forge request, so never build one to ask a question its type
  can answer. **A new tracker type that polls must be named in `mayPollActivities`**, or its comments are never read.
  Live on the dev stack with 35 open items: 239 such requests in 8 minutes before, 1 in 5 minutes after (the scanner's).
  Upgrading: roll the orchestrator; no migration.
- **Release images build on arm64 runners (2026-12-20, PR artyomsv/code-spire#628).** A release took about 40
  minutes: the four Java images built arm64 under QEMU, where the Gradle build in the Dockerfile ran about ten
  times slower (24 to 29 minutes per image on v0.3.1). release.yml now builds each image on a runner of each
  architecture, pushes by digest, and promotes after the gate and every leg with `tools/release/promote.sh`
  (index per image, signed before `:latest` moves; `:latest` only for the highest tag). The gate reuses
  docker.yml's images of the tagged commit. A dry run on the branch took 9.5 minutes, every leg 2.5 minutes or
  less. Review found that the first version tagged and signed one image at a time, checked the digests by
  count only, could move `:latest` back on a re-run, and matched docker.yml's images by the short SHA.
  docs/CICD-AND-PACKAGING.md §13; docs/UNVERIFIED.md, "Release promotion".
- **The factory on Kubernetes, step 1: specification and plan runs (2026-12-17, branch `feat/k8s-draft-runs`).** The operator
  asked for the whole factory on Kubernetes; step 1 of 8 runs the two read-only factory runs there. The arm now reads a
  unit's publisher command instead of its inputs, the runtime refuses per kind of work (`kubernetes_cannot_build`), and
  the chart proxies every unit. The design check found two faults that were live: a Kubernetes worker beside a Docker one
  shares its consumer group, so it took builds and refused them, and its 5-second sweep ended the Docker worker's running
  verifies as "could not run", because the rows name no owner. `SPIRE_RUN_BUILD_LANE=off` on the Kubernetes worker closes
  both; two Docker workers still end each other's verifies (step 7). A stopping worker now answers for a draft at once, on
  Docker too. **Live-proven 2026-12-17** on a local kind cluster (docs/factory/M5-K8S-DRAFTS-ACCEPTANCE.md). Design
  docs/superpowers/specs/2026-12-17-factory-on-kubernetes-step-1-design.md.
  Upgrading: no migration; roll the run worker with the chart. By hand: a deployment that overrides `runWorker.runs.quota`
  raises it (the default is now 12 pods, 16 CPUs and 17 GiB of limits, 5 GiB of memory requests); one that sets
  `SPIRE_RUN_CREDENTIAL_PROXY_MODE` in `runWorker.extraEnv` removes it, because the chart sets it; one that raised the unit
  start or init timeout raises the maximum record age of `run-commands-in` too
  (`MP_MESSAGING_INCOMING_RUN_COMMANDS_IN_THROTTLED_UNPROCESSED_RECORD_MAX_AGE_MS`, 3900000 by default), or sets `runWorker.buildLane: "off"`, else
  the worker refuses to start; and a Kubernetes worker beside a Docker one sets `runWorker.buildLane: "off"`.
- **The factory on Kubernetes, step 2: a run that pushes (2026-12-17, branch `feat/k8s-publisher-pod`).** `/fix` and a manual
  run now work on a Kubernetes run worker. The operator chose that the publisher starts after the agent has stopped, not
  beside it. So publishing became a step of its own in the runtime port (`RunRuntime.publish`), the agent's work waits on
  a claim, and the publisher's Secret exists only while its pod does (the clone's, which holds the same token, goes as the agent starts). The design review found that a
  first draft could report a push as "nothing to publish", could push after a cancel, and could lose a push when the worker
  died; each now has a named end. The price against Docker: an agent whose worker dies has pushed nothing. Live-proven
  2026-12-17 on a local kind cluster with a stand-in agent (docs/factory/M5-K8S-FIX-ACCEPTANCE.md). That test also found that a run
  the vendor refuses never showed why: `RunEventFold` dropped the error event that `CodexOutcomes` reads. Fixed. Design docs/superpowers/specs/2026-12-17-factory-on-kubernetes-step-2-design.md.
  Upgrading: no migration; roll the run worker, the publisher image and the chart together (an old publisher image ignores
  `--agent-ended` and waits for the agent as on Docker, so a lost disk reads as a slow agent until its time is over). By hand, on Kubernetes: name `runWorker.runs.disk.storageClass` when the
  cluster has no default class or two; a deployment that replaces `runWorker.runs.quota` whole adds `persistentvolumeclaims`
  and `requests.storage`; one that set the record age of `run-commands-in` itself
  (`MP_MESSAGING_INCOMING_RUN_COMMANDS_IN_THROTTLED_UNPROCESSED_RECORD_MAX_AGE_MS`) raises it to 5400000, the new default. A
  Kubernetes worker whose build lane is on now runs `/fix` instead of refusing it.
- **The factory on Kubernetes, step 3: what the agent may open (2026-12-17, branch `feat/agent-internet-setting`).** A repository now
  says what the agent that writes its code may open: as installed, off, a list of hosts, or every site. On Kubernetes a list
  or open adds a pod with a second proxy; on Docker it changes the unit's one proxy. The design review found that a first draft
  left the setting outside the approval, could not go back to "as installed", and said that no credential was at risk on Docker, where
  the agent holds the model key by default. Two facts came from measuring: an empty `NO_PROXY` sends every Codex model call to the
  web proxy, and tinyproxy reads `+` in a filter as a plain character. The run page lists the sites a run asked for. Live-proven
  2026-12-17 on a local kind cluster with a stand-in agent (docs/factory/M5-K8S-INTERNET-ACCEPTANCE.md); there the new worker's
  self-check refused a cluster whose Role was older than the chart's. Design
  docs/superpowers/specs/2026-12-17-factory-on-kubernetes-step-3-design.md.
  Upgrading: V149 (it was V148 until master took that number on 2026-12-19, before any release). A database on which the
  development branch already ran it as V148 (a dev stack or a test cluster of `feat/factory-on-k8s` before that day) is
  refused by Flyway at startup: start again from a fresh copy, or by hand set that row of `flyway_schema_history` to
  version 149 and script `V149__agent_internet.sql` and then apply `V148__forge_api_usage.sql`. No operator has such a
  database. Roll every run worker first: an old one ignores the setting and runs as installed. Then stop the old orchestrator
  before the new one starts, because V149 changes the key of `run_egress`. By hand, on Kubernetes: a deployment that overrides
  `runWorker.runs.quota` raises it (the default is now 14 pods, 17 CPUs and 18 GiB of limits).
- **The factory on Kubernetes, step 4: held builds (2026-12-18, branch `feat/k8s-held-builds`).** A work item's first build runs
  on a Kubernetes run worker. The arm became a `PublicationRuntime`: the build's late pod is a gate, the unit is then parked
  with no pod and no Secret, and a permit makes the pod that pushes. The check of the first design found three faults that
  each would have shipped a feature that did not work: the launcher's rule for a late publisher would have made every held
  build `SALVAGE_FAILED`, because a gate prints a checkpoint and never a push; the argument `--agent-ended` led to the one
  path that pushes; and the retention sweep could have recorded as released a unit that no worker had seen, and removed
  work that a build in progress starts from. Writing the plan found a fourth: the run worker cannot tell a Stop from a
  takeover, so a stopped build is not released at once. Work that can no longer be published is now released after 7 days,
  on Docker too. Live-proven 2026-12-18 on a local kind cluster with a stand-in agent, up to the verify gate
  (docs/factory/M5-K8S-HELD-ACCEPTANCE.md). The proof found that a work item's build named no fetch host and was refused
  on the cluster, which no cluster test could see because it sets the host by hand; and that a Stop at a gate tells the run
  worker nothing, so that build's claim stays until its ticket is closed (open, for step 6).
  Design docs/superpowers/specs/2026-12-18-factory-on-kubernetes-step-4-design.md.
  Upgrading: the run worker's schema gets V6. Roll the run worker with its publisher image: an old `spire-publish-held`
  ignores `--agent-ended` and waits for a file that never comes, until its pod's deadline. It never pushes. The control
  channel's record age is now 25 minutes, and a worker on Kubernetes refuses to start under the publish window plus 5
  minutes. By hand, on Kubernetes: a deployment that overrides `runWorker.runs.quota` raises it (the default is now 12
  claims and 24 GiB), and builds need a storage class that is not tied to one node. On Docker: after the upgrade the run
  worker removes the kept workspaces of builds that ended more than 7 days ago; set `SPIRE_RUN_HELD_RETENTION=0` first to
  keep them. Beside a Docker run worker, keep the Kubernetes one's build lane off until step 6: a later plan step or a
  retry would be refused there.
- **A delivery's permit can last longer than 30 seconds (2026-12-18, branch `fix/permit-lifetime`).** The analysis for
  verify on Kubernetes found that a permit lived 30 seconds, set in code: the whole of a publisher pod's start, disk and
  clone had to fit. Step 4's cluster test publishes with a stand-in that reads no expiry, so nothing had shown it. The
  lifetime is now `SPIRE_WORK_PUBLICATION_PERMIT_SECONDS` (30 to 3600, default 30); the chart sets 300 with its run
  worker. Upgrading: nothing by hand. A deployment with a Kubernetes run worker that is not the chart's sets the variable
  on the orchestrator.
- **The factory on Kubernetes, step 5: verify (2026-12-18, branch `feat/k8s-verify`).** A parked build is checked on a
  Kubernetes run worker: a prepare pod with the forge credential rebuilds the checkpoint on a claim of its own, the pod and
  its Secret are removed, and a checks pod runs the commands as init containers with no credential and a network that opens
  DNS only. The analysis found three things nobody had decided: prepare needs the forge (a bundle holds only
  `base..head`), Docker's checks have the default bridge by accident, and a permit lasted 30 seconds, which a publisher
  pod's start does not fit (fixed first, PR artyomsv/code-spire#591). The check of the design found eight faults; the three
  that would have shipped broken: git refuses a tree on a claim whose root belongs to root, a deleted pod has no log to
  read after a timeout, and a pod that no node can take never reaches a deadline that counts from its start. The bound of
  a check's output moved to `spire-runtime` (`CheckTail`), so both arms cut it alike.
  Design docs/superpowers/specs/2026-12-18-factory-on-kubernetes-step-5-design.md.
  Upgrading: roll the run worker. By hand, on Kubernetes: a deployment that overrides `runWorker.runs.quota` adds one
  claim and one disk size to it (the default is now 13 claims and 26 GiB). Check commands have no internet access on
  Kubernetes; a repository whose checks download packages stops at the verify gate there.
- **The factory on Kubernetes, step 5 part 2: what the check commands may open (2026-12-18, branch
  `feat/k8s-verify-internet`).** The repository's internet setting governs a build's check commands too. A list or Open
  gives the attempt a web proxy of its own (a pod on Kubernetes, a network and a proxy container on Docker); Off closes the
  checks on both arms; with no setting each arm keeps what it did. The setting needed no wire change: the run worker
  already held the build's approved command. The check of the design found two faults that would have shipped broken: a
  rule that put the proxy pod on the checks pod's node would have left the checks pod unschedulable on storage that binds
  elsewhere, and a refusal was written for a place that cannot know the egress mode. Step 5's live proof came first
  (docs/factory/M5-K8S-VERIFY-ACCEPTANCE.md): a ticket reached a pull request on a local kind cluster.
  Design docs/superpowers/specs/2026-12-18-factory-on-kubernetes-step-5b-design.md.
  Upgrading: roll the run worker. On Kubernetes, give a repository whose checks download packages a list or Open under
  Repositories → Factory → What it may open. On Docker a repository with no setting behaves as before.
- **The factory on Kubernetes, step 6 part 1: an item that is over (2026-12-19, branch `feat/item-over-hold`).** An item
  that becomes stopped, failed or not eligible, and a land fix that is handed over, now hold their runs, so the build
  that waited at its checkpoint is ended and the retention releases its workspace; step 4's live proof had found that
  such a build kept its claim until the ticket was closed. The analysis found a second fault while it read the drain: a
  run that the worker retired by itself answers nothing, so after every merge or close of an item with a retry or a
  step its hold was sent every 5 seconds for ever. A hold for a run at its checkpoint is now sent for one hour. The
  check of the design also found that the step 4 design and `HeldRetention` said a resumed item's retry starts from the
  old work; no code does that. Design docs/superpowers/specs/2026-12-19-factory-on-kubernetes-step-6-design.md.
  Upgrading: the orchestrator only, in any order with the run worker; no migration. Items stopped before the upgrade
  get no hold.
- **The factory on Kubernetes, step 6 part 2: a build that continues (2026-12-19, branch
  `feat/k8s-continued-builds`).** A later plan step, a retried build and a land fix run on Kubernetes. A land fix
  clones the delivered branch. For a build that starts from a checkpoint, the new unit's clone mounts the previous run's claim read-only, and its proxy pod mounts it in the seal so the scheduler puts both
  pods where the claim is. The check of the design found that the arm could not report a missing checkpoint the way
  Docker does: the run worker asked only whether the previous unit is found, and on Kubernetes a parked unit is found
  by its anchor even when its claim is gone. The port got `checkpointReadable`. Upgrading: roll the run worker; the
  chart and the quota do not change.

- **The factory on Kubernetes, step 7: production (2026-12-19, branch `feat/k8s-production`).** What a release of the
  whole feature still lacked. The chart named no agent image, the orchestrator then named `spire-agent-codex:latest`,
  and the Kubernetes arm refuses an image with no version: with the run worker on, a name with no value is now the
  registry's image at the chart's tag. **The trap:** a render test forbids a harness name in a template, so the name
  comes from the key and the default (`codex: ""`) is a value. The startup check asks for storage with the rights it
  has: the Role cannot read storage classes, so it makes one claim and reads the class it was given. It first refused a
  cluster that gave none (`no_storage_class`); the review of artyomsv/code-spire#605 found that this stops a worker
  that only reviews, which needs no disk, on a cluster that worked before. It warns now and refuses nothing.
  **The trap the live test paid for:** on the home cluster every verify ended "could not run". A new volume of network
  or block storage is not an empty directory: its file system holds `lost+found`, and the clone of the checks' copy
  refuses a destination that holds anything. kind's storage is a directory on the node, so six steps of cluster tests
  and live proofs never met it. The prepare step now removes that directory when it is empty (`FreshVolume`). The waits stay `extraEnv`: values for them would have needed the record ages and the permit to follow, and the
  worker already refuses a start whose numbers do not fit; deploy/README.md, "Slow storage", lists them together.

  **Upgrading to the factory on Kubernetes (every step above, from 0.2.21).** In this order:
  1. On a Docker run worker that must keep old kept workspaces, set `SPIRE_RUN_HELD_RETENTION=0` first: after the
     upgrade the worker removes the workspaces of builds that ended more than 7 days ago.
  2. Roll the run worker together with the publisher image (run worker V5 and V6; the publisher holds the new
     commands). An old run worker ignores a repository's internet setting and runs as installed.
  3. Stop the old orchestrator, then start the new one: V149 changes the key of `run_egress`.
  4. On Kubernetes: a quota you set by hand needs `persistentvolumeclaims` (13) and `requests.storage` (26Gi); name
     `runWorker.runs.disk.storageClass` on a cluster with no default class or with two; set
     `runWorker.buildLane: "off"` on a Kubernetes run worker beside a Docker one; a record age you set by hand on
     `run-commands-in` must be at least 5,400,000 ms. An agent image you set stays; a deployment that set none now
     gets the registry's at the chart's tag.
  A database on which the development branch ran before 2026-12-19 holds the agent internet migration as V148 and is
  refused by Flyway: start from a fresh copy. No release held that number.

- **Accept unverified (2026-12-20, artyomsv/code-spire#615, ADR-046 amended).** A repository whose build setup has no
  check commands could never deliver: verify answered `UNVERIFIED` / `no_checks_declared`, the gate offered Retry build
  and Stop, and a retry gave the same result. An administrator can now accept such a build on the dashboard with a
  required note (`POST /api/approvals/{gate}/accept-unverified`). The result stays unverified;
  `WorkExecution.acceptance` records who accepted it, and `WorkExecution.deliverable()` replaces "passed" where a step
  completes and where delivery starts. The pull request body and the item's history name the acceptance. A failed
  check, a missing checkpoint and a failed step run cannot be accepted. The trap: the item that showed the defect
  waited at an open gate on a released version, so the fix could add no gate state (the state column has a check) and
  no migration; the gate is stored `APPROVED` and the fact is `VERIFY_ACCEPTED`.
  The same day the operator asked for no stop at all when there is nothing to check: with no check commands and verify
  `auto` the item goes on by itself (`VERIFY_SKIPPED`), still unverified, and the orchestrator answers the verify with
  no run worker. **This changes what an existing setup does:** a repository with no check commands under such a profile
  now reaches a pull request with no stop at verify; set verify to `approve` to be asked.
  Upgrading: no migration. Roll the orchestrator; the dashboard ships with it. A gate that is open is answered after
  the upgrade as it is. Do not roll back after an acceptance was given: an older orchestrator drops the field it does not know, reads the
  build as unverified and refuses to deliver it.

- **GitHub work source pagination (2026-12-20).** GitHub can identify the repository by numeric ID in
  the next issues link. Rejecting that link stopped the scan before its first checkpoint. The issues
  listing now accepts the ID verified against repository metadata or the registered name under the
  configured API root. Timeline and comment links still require their own paths. The scanner keeps
  only the next page number and requests that page by name, even after filtering out a full page of
  pull requests. WireMock coverage includes healthy checkpoints and recovery of a missed label from
  the issue timeline. A deployed scan with over 100 open issues and pull requests combined remains
  unverified (see `docs/UNVERIFIED.md`).
  When a scan records `scan_unavailable`, the orchestrator now logs one warning with the source
  UUID and the reason. Candidate reads report the adapter's safe explanation or a fixed fallback
  for timeouts, interruptions and unknown failures; a pagination refusal keeps its own reason, a
  transport failure the generic one. Invalid pages distinguish more than 100 items from a repeated
  cursor. Evidence failures report the observation code, which groups several causes. An unknown
  failure carries its stack frames under a fixed message. The warning omits ticket content, cursor
  values, exception messages, causes and suppressed exceptions. The scanner retains the last
  checkpoint for retry. Pagination links are split only between values (a comma in a cursor is
  kept). The endpoint path must match exactly; the API root before it may spell an unreserved
  character percent-encoded or not (`/%61pi/v3` and `/api/v3` are the same root), and a non-ASCII
  letter literally or as its UTF-8 escapes (`/café` and `/caf%C3%A9`). An empty Link element is skipped.

- **A required check that has not reported holds the review (2026-12-20, artyomsv/code-spire#627, V151, ADR-047
  amended).** With "After checks finish", the review of artyomsv/code-spire#622 at `ddf1c86` started while seven jobs
  still ran, and its history said "checks finished". Two causes: the `master` ruleset required
  `service tests + packaging` and none of the shards or Kubernetes arm jobs, and a required check that has reported
  nothing is not in GitHub's status rollup, so the wait never saw it. The review wait now reads the target branch's
  rules and classic protection apart from the rollup (`GitHubRequiredContexts`), on the GraphQL path and on its REST
  fallback alike, and counts each requirement no reported check meets (by name, and by app when the rule pins one) as
  pending; a `workflows` rule, a rule with no type and a pin that is not a number are unreadable; at the timeout the `ChecksTimedOut` line names them. "Wait for" (Settings →
  Repositories → Settings, under "After checks finish") offers required checks (default) or all checks; the Reviews
  list names the set its numbers count. The trap: an aggregate job (`service tests + packaging`) is reported only after
  its parts finish, so its absence from a head's rollup proves nothing; requiring the parts directly is what makes a
  wait see them at once.
  Upgrading: V151 adds `repository.checks_scope` (default `REQUIRED`) and `review_checks_wait.checks_scope`; roll the
  orchestrator. Every complete read of a waiting head's checks now also reads
  `/rules/branches/{branch}` and `/branches/{branch}` with the reviewer account's token (a check list cut short
  decides nothing and asks neither). **If that token may not read
  them, every waiting review shows `REVIEW_CHECKS_UNREADABLE` on the bell and starts at the timeout without
  approving**: check the bell after the first waiting review. The operator step that goes with it, by hand and not
  done by this change: replace `service tests + packaging` in the `master` ruleset of artyomsv/code-spire with the eight
  jobs the issue names. Until then the wait follows the ruleset as it stands. A repository with a required workflow
  (`workflows` rule) cannot name that workflow's checks before they report: its waits are unreadable and start at the
  timeout without approving.

## Factory protected paths in prompts

Drafts and builds now receive the CI floor and the item's configured restrictions. Step prompt
budgeting includes the complete list alongside earlier decisions and retry feedback.

Generated v2 plans can now carry manual operator actions through review, approval and delivery
without spending a build or verification run. PR descriptions reserve space for escaped step
titles, outstanding actions and reported deviations before other summary details. Large path
lists reduce the space available to quoted draft data.

## Factory plan review warnings

Executable steps that name protected paths now require manual review even under automatic
approval. Generated plan comments and dashboard decisions show the affected steps and paths,
the executable step count and remaining build runs. They warn when first attempts leave no
retry. Revised drafts receive a fresh check. Manual actions stay outside both checks.

## Protected-path decisions during plan builds

A refused plan build now waits for an operator even on the first step or last allowed run.
The durable result inbox settles usage once. The decision retains the blocked paths and
change kinds alongside the accepted work. Migration V150 allows this gate to have no expiry.
The dashboard shows remaining builds and accepted steps. Stop uses the normal held-run
cleanup without publishing. Regression cases cover recovery, replay and stale Stop requests.

## Retry a plan step after a protected-path refusal

An administrator can retry the refused step within the remaining policy allowance. The
dashboard and API use the same budget and checkpoint checks. Resolution rechecks authority
and dispatch matches the refused run's required start to the accepted chain. The prompt
excludes the actual blocked paths. Successful retries use the existing verification,
summary and pull request flow. A second refusal opens a separate decision.

## Deliver accepted plan steps after a protected-path refusal

An administrator can now deliver the accepted prefix even after the last allowed build.
The decision keeps the approved plan and cursor intact and starts ordinary delivery on
the held chain. Trailing empty steps retain the last change's verification and acceptance.
The pull request separates completed steps and reported deviations from refused and
unbuilt work, blocked paths and outstanding operator actions. Regression coverage includes
the fifth-run workflow refusal, conflicting answers and checkpoint loss before publication.

- **Factory gate answers after scans (2026-12-20).** The orchestrator looks up the opening
  decision in locked item history. Repeated scans and late accounting can leave the original
  approval usable through its original deadline. A scan that records a different label or
  applier can no longer hide that change. HTTP 409 and the supersession event distinguish
  policy, authority, generation, phase and other item changes.

- **Factory approvals after settings saves (2026-12-20).** A gate now binds the source account
  and the set of allowed tracker IDs. Unrelated saves preserve the original approval before
  and after a scan. All revisions still guard the interval between remote reads and the lock.
  For older gates the source revision establishes whether the allowlist is still known.

- **Fresh verify decisions on held builds (2026-12-20).** A refused answer can supersede a
  verify result gate and open a new one in the same transaction. Policy, authority and label
  changes qualify only when current rules permit verification and the held build and its
  evidence still match. The dashboard explains the refusal even if the replacement arrives
  first. Opening it starts a blank answer. Accepting an eligible unverified result continues
  from the parked step. Changed artifacts still require input, and stopped items still queue
  cancellation. See `docs/UNVERIFIED.md` for the remaining deployment checks.
  Review round 1 added: a pull request review answers only under the source it measured the
  reviewer binding with, and under the reviewer's override revision, read again under the answer's
  lock (a later save is retried as `authority_changed_during_read`); a Retry build
  waits until the inbox applies the verify result (`verify_result_pending`); the held-build check no
  longer asks whether today's policy would skip the result; and the decision panel reads its own
  item's open decision (`GET /api/approvals?item=`), because the list of all of them stops at 100.

- **The review fix loop (artyomsv/code-spire#623, 2026-12-21; built, not live-proven).** With Review `auto` a
  blocking review of a factory pull request starts one review fix batch: the item rewinds to build on the same
  branch, every open finding is fixed (the blocking ones first), verify runs, deliver pushes with the reviewed
  head as the lease, and the reviewer looks again. One batch per generation and reviewed head (`work_review_fix`,
  V152). It ends at land when nothing blocks, or hands the item over on an item limit, a failed run, a stop, or a
  blocking finding the fixer left with `LEFT T<n>: <reason>` (nothing is pushed then; a left lesser finding is
  skipped), or a `/fix` that pushed while the batch waited. A `/fix` is refused while a batch
  fixes; a human takeover hands the batch, and Stop ends a handed-over item. The first review (mole, 12 Major, 20 Minor)
  found a race between `/fix` and a batch, a waiting batch that a pushed `/fix` stranded, batch rows that outlived
  their item, and no way to stop a handed-over item; each is fixed with a test. Review `approve` waits as before. The work item page lists the rounds.
  Upgrade: roll the orchestrator (V152) with the dashboard.

- **Work item filters (2026-12-21).** All now excludes `not_eligible` before counting and paging
  when `status` is missing or blank. Explicit single and comma-separated selections still match
  any named status, including `not_eligible`. The dashboard reads the global `counts.all` alongside
  individual status counts, so switching filters changes the pager's `total` while chip counts
  stay stable on unchanged data. Live verification is pending in [UNVERIFIED.md](UNVERIFIED.md).

## Local Stop for stranded work items (2026-12-21)

An administrator can now stop an item such as the invalid plan in artyomsv/code-spire#627
through the existing Stop endpoint after manual delivery or label removal. The command checks
the displayed revision under the item lock without contacting the tracker or forge. One decision
records the operator and note, supersedes an open gate, releases capacity, refuses pending work
and queues run holds. An explicit Stop during a fix ends the item without handing it back for
another decision. A final check under the item lock withdraws a prepared send if Stop wins.
A push, proposal or merge that already has permission can finish. The factory records the
outcome and late usage while the item stays stopped. Unresolved external writes block
readmission. Stop also works after deletion or transfer. The retirement event keeps the original
ticket identity out of admission and preparation after Stop, including on later scans.
New tracker deliveries distinguish deletion from transfer. Older events keep their original
combined description.

A profile save left the plan decision on artyomsv/code-spire#623 unable to accept a Reject.
The factory now checks that the same decision is still open and the person can still answer
before allowing Reject across policy, label or authority changes. It records the rejection,
releases capacity and holds builds even during a land or review fix. A changed attempt or
artifact still blocks the answer.
A queued plan comment can still post after rejection, without commands for the answered decision.

The detail page now offers administrators **Stop work item** in every status except
completed and stopped. The confirmation binds the note to the displayed revision and
warns that a merge already sent can finish. Retry land keeps its own hand-off note.
Full history shows the operator and note on the original Stop event. Build shows a
late push confirmation. Land shows the commit and merger even when the item stays
stopped, and a confirmed landing removes the readmission action.

Stop and Reject now refresh the item, decisions and filtered lists together. Each page
includes the status counts, so **Needs you** drops the item and **Stopped** keeps it
accessible. Full history names the resolver of a rejected gate. The acting dashboard
refreshes directly after success. Other sessions follow committed changes and catch up
on reconnect without polling the tracker.
- **Review fix round history (2026-12-21).** V156 adds `target_kind` to distinguish checks from
  findings and keeps existing rounds as findings. A `ci_failed` round records the failed push in
  `fixed_head` with `still_open` unknown because the review was skipped. The dashboard shows both
  heads, the run and verify outcome. The migration preserves encrypted targets, leftovers, the
  per-head unique key and change notifications. Automatic handling of the skip is a separate step.

- **Check evidence for review fixes (2026-12-21).** A skipped review has no current findings.
  The new reader uses the delivered commit's checks and statuses, rejects incomplete inventories
  and keeps a bounded diagnostic from each failed job when available. One actionable error can
  support a mixed batch. The dispatcher reads the encrypted targets and selects check instructions
  by the round's stored kind. Findings keep their existing prompt. This adds the evidence and
  dispatch path only. Automatic requests after a skip remain separate.

- **Blocked check repairs (2026-12-21).** The review fix decision now hands insufficient
  evidence to the operator before creating a batch. Checks share the cumulative findings
  limits. An unresolved check, cancellation or failed repair keeps the delivered pull request
  and offers Stop. A bare `LEFT T<n>` also blocks a check repair. The original findings syntax
  still requires an explanation. Tests seed the decision independently of skip detection.

- **Automatic repair after a CI skip (2026-12-21).** A findings fix on artyomsv/code-spire#648
  pushed a head that failed CI. Review waited at `review_skipped` and the prior batch stayed
  `fixing`. Review `auto` now checks the current cancellation and delivery under lock, records
  the failed push and starts one check batch or hands over in the same transaction. The repair
  follows the existing verify and delivery path back to review. A claimed revival wins, and
  Review `approve` keeps waiting. Live acceptance remains pending.
  The first review (mole) found that the repair disagreed with the review gate. It now asks the gate itself for the
  live pull request and the checks the repository waits for, counts each workflow's job apart, treats every result
  that is not passing or running as a failure, and starts nothing when the item's policy moved on. The check reads
  left the review sweep for a bounded queue. Job logs give only positions, error codes and test names, never message
  text, and the API shows check numbers instead of job names. A repair without a report is handed over
  (`review_fix_checks_unreported`), and a checks round that a review ended has an unknown remaining count.
  The second review found that the repair still listed the checks a second time and joined the two lists by name. It
  now takes the failed checks, with their log handles, from the gate's own verdict, waits while any of them runs, and
  tests the "Wait for" setting again under the locks. A gate read refused for good hands the item over. Deviations that
  were not read whole hold the repair. Test display names and matrix values stay out of the prompt. The REST read of
  check runs fails when a page boundary moved. The third review closed three more ways past those guards: a check list
  longer than one read is told apart from running checks and hands over, a job is named only as far as the repository's
  workflow files hold its name, and a report with a field written twice or an unclear `LEFT` is not published. Upgrading: roll the run worker too; an old one does not send
  `deviationsIncomplete`, and its malformed report reads as an empty one.

- **Work item repository choices (2026-12-21).** Viewers and administrators can read
  `GET /api/work-items/repositories`. Checking for a configured source includes repositories
  with no items and keeps multiple sources from duplicating a choice. The read exposes only the
  repository UUID, workspace, slug, forge type and forge host. Source administration stays restricted to admins.
  The same UUID now scopes `GET /api/work-items?repo=<key>`. Pages and totals honor the selected
  statuses while counts cover every status in that repository.
  Both roles can choose a repository on Work items, including one with only disabled sources.
  Choosing or clearing it keeps the status and starts at page one. Shared links and browser
  history restore the selection, status and page.
  Refresh and live updates keep rows, totals and the Needs you banner in that repository.
  Refresh also reads the menu again. V155 adds the index the repository reads use.

- **Factory activity polling (2026-12-21).** Twenty idle `not_eligible` items could fill
  the entire comment batch ahead of a gate answer. The poller now excludes idle items
  before the limit and rechecks before client creation. Open gates, outstanding execution
  and delivered pull requests remain in rotation. GitHub already skips comment polling
  before client creation. [Caller measurements](factory/REQUEST-BASELINE.md) and the live
  issue and timeline comparison remain pending.

- **Factory candidate scans (2026-12-21).** The GitHub list can now rule out mapped
  labels for a known idle issue. Staging checks the stored decision, authority and
  location before omitting it. A skipped page still advances to the next page.
  Mapped labels always need fresh attribution, even after a previous rejection.
  Separate admission tests cover signed delivery, missed events and replay.
  The [request comparison](factory/REQUEST-BASELINE.md) checks repeated traces by
  caller, item and endpoint. Only the comparator ran on synthetic inputs here.
  The Java suites, controlled counts and both live windows remain pending.

- **No API key in an agent (2026-12-22, artyomsv/code-spire#662).** A Docker build ran with its API key in the agent's
  environment, where code the agent runs could read it. `SPIRE_RUN_CREDENTIAL_PROXY_MODE` now defaults to `ALL`, so
  every run keeps its credential in the model proxy. A run on an API key with no model proxy is refused,
  `credential_proxy_required`, before a container exists; a review and a reply are then refused, not failed, and the
  run page says what to change. A subscription seat is not refused, and a fork keeps `fork_requires_credential_proxy`.
  Before that, the Docker arm got a web proxy beside the model proxy, so a build still downloads packages and the
  List and Open internet settings work there. Live-proven 2026-12-22 on the dev stack on Docker: a build by Codex on a
  seat, a review by Claude Code on an API key, both refusals, and List and Open with a stand-in agent. No model has
  finished a build on an API key (docs/UNVERIFIED.md).

  Upgrading (run worker on Docker; the Helm chart already sets `ALL`):
  - Roll the orchestrator before the run worker. An older orchestrator does not know `credential_proxy_required`: it
    records such a review or reply as failed, with no attention row that names the reason. Nothing runs either way.
  - The run worker's host needs the `spire-model-proxy` image. From GHCR the worker pulls it. For a local build run
    `./gradlew :spire-model-proxy:installDist && docker build -t spire-model-proxy:latest spire-model-proxy`, and rebuild
    the egress proxy image with `./deploy/egress/build.sh`. Without the image every run now fails `IMAGE_UNAVAILABLE`,
    builds included.
  - Remove `SPIRE_RUN_CREDENTIAL_PROXY_MODE` from `.env` if it is `REVIEWS` or `OFF`. Under `REVIEWS` every build on an
    API key is refused, and under `OFF` every run on one.
  - `SPIRE_RUN_EGRESS_MODE=off` refuses every run on an API key. Use `report` or `enforce`. `deploy/compose.yml` and
    `deploy/compose.ghcr.yml` now pass this setting to the worker. They ignored it before, so check the value in `.env`.

- **Check repair evidence (2026-12-22, artyomsv/code-spire#663).** The first two items the check repair woke by itself
  were handed over although their logs name the error: the reader took the last 100 lines of 16 KiB, and the error stood
  209 to 1351 lines from the end. It now takes 256 KiB, looks only at the steps that failed, and reads the check run's
  annotations as a second source, their places without their messages. A hand-off tells a failed read
  (`review_fix_checks_insufficient`) from checks that were read and name no place (`review_fix_checks_unlocated`).
  The size is a setting (Settings → General, "CI log limit", 16 to 4096 KiB), and the item warns when a log is longer,
  with the largest log's real size. The scan runs the scrub only on lines that have a fact: twelve 1.8 MB logs took 27 s
  on two cores before that, over the 20-second budget.
  Upgrading: V157 adds `work_check_log_notice`; roll the orchestrator. Recheck an item that was handed over before.

- **One user of a held build at a time (2026-12-22, artyomsv/code-spire#667).** A held build keeps its commits on one
  disk. A check, a retry, a later plan step, a delivery and a removal all use it, and only the one build slot kept
  them apart. Now each claim takes one database lock for the held build and is refused when another user is there. A
  permit is judged whole before it ends a check. A check whose removal failed is remembered, in
  `work_verify.cleaned_at`, and the next user removes it. On Kubernetes each verify attempt has Secrets of its own:
  one shared name let a late removal of one attempt delete the credential of the next. Not live-proven
  (docs/UNVERIFIED.md, "The factory on Kubernetes, step 5").

  Upgrading (run worker only; no setting, no message and no orchestrator change):
  - Migration run worker V7 adds `runworker.work_verify.cleaned_at` and an index, and makes the index
    `work_run_started_from` again. It runs when the new worker starts. A finished check of a build whose work is still
    kept is removed once more by the next user, because an older worker did not record a removal that failed.
  - Stop the old run worker before the new one starts when you can: an old worker takes no part in the new refusals, so
    the two can still use one held build at the same time. A check that an old worker finishes after the migration is
    removed once more by the next user, which does no harm.
  - Going back needs no database change: an older worker ignores the new column.

- **Conflict repair in the review step (2026-12-22, artyomsv/code-spire#664).** GitHub starts no checks on a pull request
  that conflicts with its base, so three factory items waited for checks that never came. The review wait now stores the
  conflict it reads, and with Review `auto` the item gets one batch that merges the base branch's current commit,
  together with the checks that failed. GitHub's own `base.sha` was measured stale, so the branch itself is asked. The
  first review round found that the start guard trusted the latest forge answer, held the repair's own pushed head and
  raced with the repair: the start's claim now takes the repair's lock and asks for a batch on that very head. The second
  found that GitHub's first answer is often "not known yet", so a head without checks is asked again for about a minute.
  Live-proven the same day on the dev stack for one conflict: `artyomsv/spire-test#184` was repaired and reviewed, and
  `artyomsv/spire-test#185`, which the factory did not make, was named and left alone (docs/UNVERIFIED.md).
  Upgrading: V158 adds columns to `review_checks_wait` and `work_review_fix`; roll the orchestrator. An item that already
  waits is picked up by itself. A conflicting pull request with no required check waits about 5 minutes longer.

- **Several factory runs at a time (2026-12-22, artyomsv/code-spire#668).** The build lane took one record at a time. It
  has a named pool now, with `SPIRE_RUN_BUILD_CONCURRENCY` slots (default 1), and its start logs the slots of both lanes.
  The trap was the stop. The messaging library interrupts a named pool's threads, after 60 s by default, which is the
  whole stop grace. The builds were on the default executor before, so nothing interrupted them. An interrupted wait
  looks like a failed agent, a failed check or a unit that did not start, and each of those would have been recorded,
  reported and cleaned up. `WorkerStopped` ends such a thread as the kill would have done. A `/fix` whose result is
  decided is the exception: its unit goes next, and without it nothing names the run, so the stop waits for its report.
  The review found two faults of more than one slot: a repeated check command took away the mark of the check that ran,
  and one slot sent the result of a build that another slot still cleaned up after. Not live-proven
  (docs/UNVERIFIED.md, "Several factory runs at a time").

  Upgrading (run worker only; no migration, no message and no orchestrator change):
  - Nothing to set. Without `SPIRE_RUN_BUILD_CONCURRENCY` one factory run is in hand at a time, as before. The chart has no
    value for it yet: use `runWorker.extraEnv`, and raise the run namespace's quota first.
  - A stop is different even with one slot. Before, the kill ended a running build. Now the worker interrupts it about 5
    to 7 seconds after the reviews have ended, and the process ends earlier. The build is lost as before, and the next
    worker reports it about 10 minutes later as `SALVAGE_FAILED`. With more slots every running build is lost, so update
    the worker when no build runs.
  - With the shipped pool settings `SPIRE_RUN_SHUTDOWN_BUDGET` must be below 53 seconds, or the worker refuses to start.
    Lower it before you upgrade.

- **Build slots in the chart, Compose and the guide (2026-12-22, artyomsv/code-spire#669).** `runWorker.buildConcurrency`
  is `SPIRE_RUN_BUILD_CONCURRENCY` in the chart, and both Compose files pass both slot numbers through. The render now
  compares the quota with the review slots, the build slots and one seat sign-in, and names each key that is too small with
  the smallest value that fits. It reads whole numbers only (`14`, `500m`, `5Gi`, `512Mi`). A key in another form is not
  checked, and neither is one whose agent request or disk size is in another form (deploy/README.md). The pod sizes are repeated for the chart in `files/unit-sizes.yaml`, and two Java tests
  compare that file with the code. Reading the code changed two numbers of the plan. A slot needs `disk.size` and
  once more the larger of it and 2Gi: a check's disk is always 2Gi, and a build that starts from an earlier one keeps that
  build's disk beside its own. A sign-in pod's request follows `runWorker.runs.requests` as an agent's does. An approved delivery's
  publisher pod takes no slot and is not counted (docs/UNVERIFIED.md, "Several factory runs at a time").

  Upgrading (chart installs with the run worker on; no migration, no message and no order):
  - An install that raised `runWorker.reviewConcurrency`, or set a smaller `runWorker.runs.quota`, may fail to render. The
    message has the values to set. Before, such an install could fail a run with `quota_exceeded` when every slot was in use.
  - `runWorker.reviewConcurrency` must be a whole number of at least 1.
  - An install that set `SPIRE_RUN_BUILD_CONCURRENCY` in `runWorker.extraEnv` fails to render: remove it there and set
    `runWorker.buildConcurrency`. An `extraEnvFrom` Secret or ConfigMap that holds it does nothing now: the chart's value
    wins. The names of the thread pools behind the slots (`SMALLRYE_MESSAGING_WORKER_BUILD_RUNS_MAX_CONCURRENCY` and the
    one for `REVIEW_RUNS`) are refused in `extraEnv` too, also with a profile in front (`_PROD_...`), and must not be in an `extraEnvFrom` Secret or ConfigMap: there they
    would win, and the render cannot see them. The same is true of `SPIRE_RUN_BUILD_LANE`, `SPIRE_RUN_K8S_REQUEST_CPU`,
    `SPIRE_RUN_K8S_REQUEST_MEMORY` and `SPIRE_RUN_K8S_DISK_SIZE` with a profile in front.
  - `helm upgrade --reuse-values` works: the older values have no `buildConcurrency`, and that means 1.

- **One pool of provider keys, budgets, and one page (2026-12-22, V159).** A vendor key was entered twice, once for
  reviews and once for agent runs, and a run's key could not be replaced in place. Settings → AI providers now replaces
  the two screens. Each provider has its keys, and one key can pay for reviews and for runs (ADR-031, amended). A key is
  replaced in place, is tested before it is saved, and can have a monthly budget with a reset day (ADR-023, amended). A
  subscription seat shows its usage and when each window starts again. The old addresses redirect. Live-proven
  2026-12-22 on a copy of the dev stack on Docker, except for the points in docs/UNVERIFIED.md
  (PR artyomsv/code-spire#681).

  **Upgrading (one pool of provider keys):**
  1. Back up the database, and keep the encryption keyset with it. **There is no rollback without this backup**: the new
     version moves the keys, and an older orchestrator then finds none.
  2. Stop every orchestrator. An old one that still runs reads the column that the new one empties.
  3. Start the new orchestrator. It moves the keys before it does any other work. Then roll the review workers and the run
     workers. Until a review worker is rolled its answers do not name their key, and a charge names the key the review
     uses at that moment.
  4. Read its log for keys it could not move, and open Settings → AI providers to check the result.

  What can be different after the upgrade:
  - Keys are shared at once. A review key at the vendor's own address now pays for builds too, and a build key pays for
    the reviews of the provider it is linked to.
  - A key that could not be decrypted is named in the log at every start. Its provider's reviews are refused, unless the
    provider has another usable key. Enter the key again on the page.
  - A build key whose only matching provider is switched off gets a new provider and still pays for builds. If a provider
    is switched off later, its keys stop paying for builds too.
  - A build key saved with an address that is not the vendor's own stops paying for builds. A harness always calls the
    vendor, whatever the address says. The key still pays for reviews of its provider.
  - A provider whose own key is the same as a build key it has, and that build key is switched off or rejected, has no
    usable key, unless it has another one. Switch the key on when it is off. Press Check, or clear the rejection, when it
    is rejected. A key that is off and rejected needs both. The log names the provider and the key. The upgrade does not
    switch it on: somebody switched it off.
  - If a provider's own key is the same as a build key of that provider, one key stays. If two providers of one vendor
    have the same key, each keeps its copy, because repositories name the provider that pays. The log of the first start
    names both labels and both providers. **A budget counts each copy
    alone: split it between the copies, or remove one copy.** A copy that you replace, or that the vendor refuses, leaves
    the other in use.
  - A provider key that failed its last check before the upgrade is moved as a usable key, for builds too. The log names
    it. Press Check, or replace it.
  - Build keys at an address no switched-on provider had get a new provider, named after the first of them. It is not
    the default.
  - A script that called `POST /api/harness-credentials` must use `POST /api/llm-providers/{id}/keys`. A script that
    changed a key with `PUT /api/llm-providers/{id}` must use `PUT /api/llm-providers/{id}/keys/{keyId}`. The check of a
    provider, `POST /api/llm-providers/{id}/check`, is now a check of a key, `POST …/keys/{keyId}/check`.
  - A key is now tied to the address it was accepted at. The upgrade ties each key to the address its provider has at that
    moment. When you change a provider's address later, its keys wait and its reviews are refused with
    `key_address_changed` until you press Check on a key or enter a new one. Set the address back and they work again.
    A trailing slash is no change.
  - A script that checks a key must send `{"baseUrl": …, "secretVersion": …}` too: the address of the provider and
    the `secretVersion` that `GET …/keys` shows for the key. Without one of them the answer is 400. When the provider
    has another address by now, or the key was replaced, it is 409 and the key is sent nowhere.
  - A script that sends an `apiKey` to one of the two `keys` addresses must also send `baseUrl`, the address of the
    provider as `GET /api/llm-providers` shows it. Without it the answer is 400. When the provider has another address by
    now it is 409, and the key is sent nowhere. A change of the label or the budget alone needs no `baseUrl`.
  - A provider's reviews now use its keys in turn. A key whose account has no credit left stays Available and passes a
    Check, so each review that gets it fails. Switch such a key off, or add credit.
  - No key has a budget until you set one. An API review from before the upgrade names no key, so "Spent by this app" starts
    too low: set the first budget lower, or count on it from the next reset.

- **The base merge of a conflict repair is made by init (2026-12-23, artyomsv/code-spire#694).** The prompt told the agent
  to merge the base and also never to change a protected file. A merge changes every file the base changed, so one agent
  kept the old protected files and the gate refused it, and another did not merge. Now the trusted init merges the exact
  commit the gate excuses and commits it, conflict marks included; the agent resolves what is listed in
  `.git/spire-conflicts`, and the gate publishes nothing while a mark is left (`MERGE_UNRESOLVED`). A land fix does the
  same and now merges the base branch's current commit, not GitHub's older `base.sha`. The trap: a conflict's marks are
  in the first bundle, so an agent that failed for its own reason would report them; the agent's cause goes first.
  A Recheck keeps the failed
  round and its run in the list (V162, `superseded`). The agent images hand the step summary over before each bundle, so a
  build that is refused while the agent runs still says what it left.
  **Upgrading:** follow "Upgrading from v0.4.0" at the end of this file. Let the factory work end first, a conflict repair
  above all. Then update everything to one version, the orchestrator before the run worker. No order is clean for a repair in
  progress: with the orchestrator first, a repair can be told that a merge is there which nobody made. It is then handed over
  as `review_fix_merge_missing`, and a Recheck tries again.

- **Four faults that the proof of parallel builds found (2026-12-23, after v0.4.0, artyomsv/code-spire#690).** Fixed and tested in CI, not
  live-proven.
  - **The blocked-thread warning.** The messaging library makes a named pool with the limit of the whole process (60 s) and
    has no setting for another. Vert.x keeps named pools by name and never changes one that exists, so `RunSlotPools` makes
    both run pools first, each with its lane's `unprocessed-record-max-age.ms`. Other worker
    pools and event loops keep their own configured limits.
  - **The watchdog and a kept build.** It still asks the runtime to stop a kept build at every sweep. It now looks
    before the stop (`PublicationRuntime.hasLiveProcess`), and again after it only when the first look found a live process
    or failed, or the stop was refused. A look decides only what is logged (`HeldStop`), one line for each stop. So silence
    says that nothing ran before the stop and that the stop was accepted. On Docker a refused kill of a container that has
    ended is no warning. The owner of the build is asked for again after the look, right before the stop, so a
    check or a publication that began during the look is left alone. One that begins during the stop itself can still be
    ended by it, as before.
  - **A full quota.** The checks of a build report `runtime_quota_full`, which can be accepted or retried like
    `verify_could_not_run`. The head that was prepared is compared first, also when the quota refuses the checks after it: a
    known other head is `checkpoint_missing`, which nobody can accept. The run page reads the quota from the failure detail,
    and a held build whose gate pod the quota refused now carries that detail.
  - **The Docker socket.** `deploy/README.md`, "Give the container the socket's group". It is text only: no file sets a group.

  Upgrading (no migration and nothing to set):
  - Roll the orchestrator with its dashboard before the run worker. An older orchestrator cannot read `runtime_quota_full`:
    it drops that result, and the item waits until its check limit and 15 minutes are over, then says `verify_could_not_run`.
  - **No way back once a `runtime_quota_full` result is stored.** An orchestrator stores a result before it applies it, and
    an older one cannot read it: that item waits at its check, and no deadline ends it. After it is applied the reason stays
    in the item's events, and an older orchestrator cannot load the item. An older run worker cannot read such a result that
    was not sent yet, and then sends no later one. To retry or stop the item does not remove it. Then go back only with a
    backup of the database from before the upgrade, or to a version that knows the reason.
- **Factory work waits for a free slot, in a fair order (2026-12-23, artyomsv/code-spire#671).** Part 2 of
  artyomsv/code-spire#666. Tested in CI, and live-proven the same day (the entry "The queue ran live" below). A run worker reports its build slots on `cs.run-worker-status`
  every 30 s (V160 `run_worker`). `FactoryQueue` replaces the three schedules that sent every waiting row at once: one pass
  orders the drafts, builds and checks together (`FactoryOrder`) and the claim of each asks `FactorySlots` for a free slot
  under a lock that is tried and never waited for. Before, the first repository with ten tickets filled Kafka, and
  the next repository waited behind all of them.
  - **Found on the way.** A check whose item has no execution any more was never closed by `WorkVerifyDeadline`: it skipped
    the row for ever. With slots that would hold one for ever, so the deadline now closes the row.

  Upgrading (V160 runs at start, nothing to set):
  - Roll the orchestrator before the run worker. While no worker has reported, all work is sent at once, as before.
  - Upgrade every run worker. An older one beside a new one does not report, so its slots are not counted.
  - To go back to an older run worker, empty `orchestrator.run_worker` after the new one has stopped and its last message was
    read. Else no work is sent: the orchestrator knows of a worker and sees none. The steps are in "Upgrading from v0.4.0".
  - While the orchestrator itself is replaced, the old one still sends without a limit. That work waits in Kafka, as before.
- **The line for a build slot on the screens (2026-12-23, artyomsv/code-spire#672).** Part 2 of artyomsv/code-spire#666.
  Tested in CI, and live-proven the same day (the entry "The queue ran live" below). An item that waits looked the same as one that runs. `FactoryQueueView` now gives each item its
  place in the order that `FactoryQueue` sends with, `GET /api/factory-queue` gives the slots, and the Work items list and the
  item say "Waiting for a slot, 3rd of 5" or that no run worker takes the work.
  - **Found on the way.** To compare each pass only with the end of the last one misses the usual case with one slot: a build
    ends, a screen reads the line, and the next pass gives the slot to its check. The numbers are then the old ones again, so no
    notice would go out and the screen would keep what it read. A pass now also compares what it finds before it sends.
  - **Found by the review.** The counts and the rows were two reads, so a build sent between them could hide a wait. They are
    one snapshot now (`ReadSnapshot`, which was `DashboardSnapshot`), for the pass too. `FactoryOrder` compared the first row of every
    repository for each place; it now keeps those rows sorted, because the whole order is made at each screen read.

  Upgrading: nothing to do, and no migration.
- **The build storage setting (2026-12-23, artyomsv/code-spire#673).** First task of part 3 of artyomsv/code-spire#666. Tested in
  CI. The card was tried the same day in a browser against a SeaweedFS over HTTP: a wrong key, a save, another bucket, an address
  changed by hand in the database, and the way back to disk. A cloud store and TLS were not tried. An admin chooses in Settings → General where finished builds are to be kept: on disk, the default, or
  in an S3-compatible bucket (V161 `build_store` and `build_store_selection`, ADR-053). Nothing uses the bucket yet. The client
  is the new module `spire-object-store`: the AWS SDK for Java 2 behind small types of our own, one attempt for each call, a name
  lookup that refuses loopback, link-local and unspecified addresses at every connect, and a named cause instead of the store's text.
  - **The test server is SeaweedFS** (`S3TestServer`, Apache-2.0, pinned by digest). It checks signatures and the rights of a key.
    MinIO's repository is archived, and Garage is AGPL. The later storage tasks use the same server.
  - **Found on the way.** The root build held `httpclient5` at 5.6.3 for an advisory. The SDK asks for 5.6.4, so the force would
    have pinned it down. It is 5.6.4 now.

  Upgrading (V161 runs at start, nothing to set):
  - Roll the orchestrator before the dashboard. An older orchestrator does not know the setting, and the card then says that it
    cannot be read.
  - An older orchestrator can run on this database: it does not read the new tables.
- **The queue ran live, and a check waited behind a new build (2026-12-23, artyomsv/code-spire#671).** The record is
  docs/factory/QUEUE-ACCEPTANCE.md: 27 builds on a local kind cluster with a stand-in agent, a restarted, a stopped and a
  dead run worker, and two orchestrators. 6 of 26 checks waited behind a new build, for 8 s to 3 minutes.
  - **The cause.** The result of a build is handled in three transactions: the run becomes `awaiting_delivery`, the result is
    stored, and the item goes on, which makes the row of the check. The slot was free after the first. The first idea was
    to count a build whose result is stored but not applied. A pass between the first two transactions still found a
    free slot, so the test that stops after each transaction would have failed.
  - **The repair.** A run at `awaiting_delivery` counts until its item goes on or its result is marked as applied
    (`ready_processed`), for 2 minutes at most: a tracker that is away would otherwise hold the slot. The mark alone was not
    enough. It is written after the row of the check, so a build and its own check could count together. The screens use the
    same count. A claim now also reads the waiting rows again under the lock and ranks them with its own time, because a `/fix`
    or another orchestrator can take the slot that a pass had planned with.
  - A verification that comes again after it was applied is no longer a warning. Another result for the same check still is.
  - **The second run (the same day).** After an upgrade from v0.4.0, 12 checks went before each new build. In 9 of them a build
    was waiting, so only these test the repair (the same record, "The second run").

  Upgrading: nothing to do, and no migration.

- **Finished builds in a store, step 1 (2026-12-23, artyomsv/code-spire#674).** Second task of part 3 of artyomsv/code-spire#666. Tested in
  CI, not live-proven. **No build is moved yet:** with S3 selected every build still stays on its disk, until
  artyomsv/code-spire#682. New are the commands of the publisher image that encrypt one bundle and send or fetch it
  (`spire-handoff-store`, and a download in the clone, check and publish commands), the run worker's copy of the stores (V8), the
  store in the commands and the place in the result, the topic `cs.build-stores`, the wait of a delivery for a silent store with a
  bell row, the delete of an earlier store, and "Kept in" on the run page (V163).
  - **One bundle is enough, and it has to be proved.** The handoff directory can hold several. A test with real git shows that
    one that carries the approved head serves a check, the next step after several steps, and a publication. But a broken bundle can name the
    right head too: its reference is read without its content. So the gate rebuilds the head from one bundle in an empty
    repository and reports the checksum of that file (`store_bundle`), and only that file is uploaded.
  - **The first review found the keys in five more places.** A command with a store was saved whole in the run worker's build,
    check and publication rows and in the orchestrator's delivery row. An admin who deleted the store deleted none of these.
    No row holds them now, and a deleted store leaves a mark in the run worker, so that a late command does not bring it back.
  - **A permit that is given back is a race on both sides.** The run worker records that it did not take the permit, so a second
    copy cannot publish, and it sends the report until the broker has it. The orchestrator lets a permit expire only while the
    row still waits for that same permit.

  Upgrading (orchestrator V163 and run worker V8 run at start, nothing to set):
  - Follow "Upgrading from v0.5.0" at the end of this file. An older run worker does not know the store in a command and keeps the
    build on its disk, which is right.
  - **An older run worker looks only at its disk.** Since artyomsv/code-spire#683 a build that is in the store has no disk. So a rollback needs
    the steps of "Upgrading from v0.5.0" first, or such a build is lost.
  - An older orchestrator can run on this database while no store was deleted. A deleted one has no keys, and the older
    setting page cannot read it.

- **Finished builds in a store, step 2: the copy on Kubernetes (2026-12-23, artyomsv/code-spire#682).** Third task of part 3 of
  artyomsv/code-spire#666. Tested in CI on kind, not live-proven. With S3 selected, the gate of a held build sends one encrypted
  bundle to the bucket after its checkpoint lines, the run worker asks the store for the size and writes `stored_at`, and the ready
  says where the build is. The claim stays and everything still reads it. Docker does the same since artyomsv/code-spire#675. The new chart value
  `runWorker.runs.egress.store` opens a store on a private address or in the cluster, for the pods with trusted code only.
  - **The upload cannot take the gate with it.** It runs in a thread of its own with a time limit, its lines are held back until it ended, and
    the gate's exit code is decided before it starts. The disk limit of the gate's `/tmp` grew by the size of four of the largest bundles: a pod over
    its limit is evicted.
  - **The review found four ways in which a copy could still harm a build.** A delivery waited for a silent store although the disk had
    the build: now the permit goes out, and the orchestrator asks the store only after a run worker gave a permit back, which none does while
    it keeps every disk. A retry took
    an object in the store for a readable start, and then failed because its disk was gone: now the disk alone decides. The time of the
    upload counted against the ticket's time limit: now the active time ends before the gate starts. And a gate that was killed during the
    upload lost a build that had passed. The first repair read the gate's log early and made the gate repeat its lines. The review showed that an answer could
    still get lost, so both are gone: now the arm makes the gate once more, without a link, and the second one decides. Only the small step summary is still
    printed twice, before the first and after the last checkpoint. A publisher that
    pushes is never made twice.
  - **An upload that nobody confirmed is shown.** Its object may be in the bucket although no build is recorded there, so the delete of an
    earlier store warns about it too.

  Upgrading: follow "Upgrading from v0.5.0". A store on a private address or in the cluster needs the chart value.

- **Finished builds in a store, step 3: the readers and the freed disk (2026-12-24, artyomsv/code-spire#683).** Fourth task of part 3 of
  artyomsv/code-spire#666, on Kubernetes only. Not live-proven. A check, a build that starts from another one and a publisher read the
  object through a link for that one container. When the ready is saved and the store gives the same size again, the claim is deleted. A
  publisher that the store did not answer gives its permit back.
  - **The plan was attacked before the code.** Four answers changed it. A silent store could outlive the permit, so the publisher ends its read before.
    A crash in the give-back could end the item, so the row is written before the arm is touched. A link that cannot be signed could hide a
    publisher that had pushed, so the worker still looks for that one. A claim on a dead node looks whole, so the store is asked first.
  - **A plain request to a proxy writes the whole address to its log,** with the signature in it. So the clone opens a tunnel for `http`.
  - **The review of the pull request found that a size proves little.** With `http` somebody on the network can use the upload link to put other bytes of the same size there.
    So the disk stays until that link has ended and the worker has opened the whole object, and the disk is read first until then.
  - **It also found a retry that ended its item during an outage.** Retry build is now refused with its gate open while the store is silent, and a
    build that waits for a slot is not sent.
  - **A later review found two more.** A disk could go although a clone cannot use the store: with `http` it needs an IPv4 address. And the report of a permit that was
    given back waited until the old publisher was removed, so the permit could end and stop the item. The report of a pushed build waited for its removal in the same way.

  Upgrading: follow "Upgrading from v0.5.0". The older run worker must be gone before the new one starts.

- **Ticket titles on work items (2026-12-24, artyomsv/code-spire#643).** Built, not live-proven. Each row of the Work items list asked
  the forge for its title, up to fifty reads on every visit, and a failed read left a bare number. The title is now on the work item (V172),
  encrypted, and the scan or a label delivery writes it (ADR-043, amended for titles only). `useTicketTitles` is gone.
  - **The scan reads most tickets from the list page alone,** so a title taken from the full ticket read would never have followed a
    rename of an idle ticket. The list gives the title too, and that is what refreshes it.
  - **Encryption hides an unchanged value.** The same title gives other bytes each time, so the writer compares the titles, or
    each scan would have told every open screen to read again.
  - **Reads finish out of order.** The first version compared only the stored bytes, so a slow list page could put an old title over the
    one a delivery had just stored, and nothing would correct a ticket that was then closed (found in review). The tracker's own time of the
    change now goes with the title.
  - **A copy for the screens must not stop the work.** A failed encryption undid the admission beside it (found in review). The titles now have a
    savepoint of their own. It is set with SQL statements: Agroal refuses `Connection.rollback(Savepoint)` on a connection that is part of a
    JTA transaction, and a test on a connection outside the pool does not show that.
  - **A stored copy outlives the right to read it.** After a source got an account with less access, the list still showed the titles that the
    earlier one had seen (found in review). The account now goes with the title, and a title of another account is not shown.
    A new token of the same bot can be the narrower one too (found in the next review), so the token counts as well. And the same token can lose
    its access, or be switched off with its account (found in the review after that). A tracker that refuses a read now hides the titles which that
    read covers until it succeeds again; an outage or a rate limit hides nothing. The adapters had turned every failure into one fixed
    sentence, so nothing could tell the two apart: they now say whether access was refused.
  - **A pending batch does not read the list.** With GitHub Issues switched off, the pending ticket answered 410 at each scan and only that title was hidden
    (found in review). A refused ticket now makes the same client ask the list once. A 410 counts for a ticket and for the list only.
  - **A list does not refuse, it leaves out.** A GitLab issue made confidential is only missing from a list that still answers, so its title stayed (found in
    the last review). After each scan pass three tickets that the pass did not return are read again, the one checked longest ago first. With many closed
    GitHub tickets a full turn takes hours; `docs/UNVERIFIED.md` has the numbers.

  Upgrading (orchestrator V172 runs at start, nothing to set): existing items get their title at the next scan. The scan of a
  GitHub source lists open tickets only, so scans leave the item of a closed ticket with its number in the list until a label is added or
  removed on the ticket or it is opened again; its own page shows the title, read from the tracker.
  The items of a source that is switched off show their number until it is switched on and scanned.

  **Merge order.** V165 to V168 belong to other open changes, and Flyway runs without out-of-order. A database that ran V172 before those
  numbers were on master refuses to start once they arrive. So the lower numbers go to master first, or the change that merges last is
  renumbered above V172.

- **Finished builds in a store, step 4: Docker (2026-12-24, artyomsv/code-spire#675).** Last coding task of part 3 of artyomsv/code-spire#666. Not live-proven. With S3 selected a run
  worker on Docker sends each finished build to the bucket with a container of its own. When the bucket is known to have the whole build, it removes the containers, the volumes and the networks of
  the build. A check, a later step, a retry and a delivery work with nothing of the build left on the host.
  - **Docker keeps nothing that remembers a permit.** On Kubernetes the anchor does. So the row of the build says where its publisher reads and whether it was started (V9). The
    plan was attacked before the code, and two of the answers are here: a worker that starts again must not choose the place a second time, and the mark comes after the
    container was made and before it starts.
  - **A permit of 30 seconds is too short for a download.** A build that is in a store now gets 300 or more, on both arms.
  - **When the run worker dies after the upload and before the result is saved,** the build is not published. The task text said that it would be. But no row says then that the build is ready.
  - **The review of the pull request found a second push that Disk had too.** A worker that died during a delivery made the publisher again when its ended container had been pruned. Now each
    start on Docker is in the row, and such a delivery ends as `PUBLICATION_UNKNOWN`.
  - **It also found that a build of another arm could be cloned from the bucket,** and that a disk could go before the orchestrator knew that the build was ready.

  Upgrading: follow "Upgrading from v0.5.0".

- **A check names its run worker (2026-12-24, artyomsv/code-spire#677).** First task of part 4 of artyomsv/code-spire#666, several run workers. Not live-proven.
  Every 5 seconds a run worker ended each running check that was not in its own memory, and its watchdog stopped a held build that only another worker
  checked. Now the row of a check names its worker and has its last sign of life (run worker V10), and the watchdog stops a held build under the lock that
  a check and a delivery take too. Two run workers on one run namespace, or on one Docker daemon, do not harm each other's checks and publications. A second one adds
  no speed yet: the topic has one partition, and nobody ran two of them live.
  - **The plan was attacked before the code.** A check could be born silent, because `now()` in PostgreSQL is the start of the transaction and the claim waits for a
    lock after it. A worker that wakes up late could remove the check of another one, so it asks for its row before the removal and not only after it. And
    a build was called abandoned before its agent was stopped, so a failed stop was never tried again: both are one transaction now.
  - **It closes a gap that one worker had too.** The watchdog could end a check or a delivery that began while it stopped the same build.

  Upgrading: follow "Upgrading from v0.5.0". The older run worker must be gone before the new one starts.

- **A tracker scan that reads what changed (2026-12-24, artyomsv/code-spire#638).** A repository with 560 open issues cost
  4,457 requests in an hour, the account reached 0 of 5000, and an item failed at plan with "tracker_unavailable (tried 3 times)". Three
  causes: every ticket got an item, factory label or not; every page and every ticket built a client, which reads the repository;
  and a rate limit was an outage like any other. Now the list decides what is read, a pass asks for changes only and has one client for
  each list page, a source has a request budget, and a rate limit names its reset and is waited for. A pass over twelve tickets, one of them
  labelled, went from 52 requests to 7, and to 4 when nothing changed, the check of its title included (docs/factory/REQUEST-BASELINE.md). In CI, not live-proven.
  - **A time that skips must not lose.** It is the start of a pass by the database clock, less ten minutes, and only a pass that read
    everything moves it. The label audit counts: a label whose applier could not be read would never be read again, because the
    ticket does not change. The same is true of an item that a failed read stopped, so such items are added to each
    pass until a read answers, and that read moves the item on without a person. A failed audit outside the scan is an unanswered
    read for the same reason: nothing is decided from it. An audit that is only too long has its own name, because another read does not help.
  - **One client for a whole pass was too few.** The client is what checks that a name still means the same project, so each page builds one.
  - **What a list of changes cannot show** needs a full pass: a mapping, an allowlist or an account that changed, and every six hours the rest.
  - **A list of changes no longer proves that a title may still be seen** (artyomsv/code-spire#643). The title check counted on a list that names every
    ticket. Its reads now go round all shown titles, they are part of the scan's budget, and there are none while a source waits.
    The GitLab and Jira lists give the title too, because their unchanged tickets are not read any more.
    A review found that a busy source could spend the whole budget first, so no title was ever checked. The scan now leaves room for a round, and a round
    that was left out goes first in the next window, or five minutes after the last one: a window can begin in the middle of a scan.
  - **An idle item is left out, not deleted,** and its history decides that nothing happened to it. A row can look untouched
    after a label was removed.

  Upgrading: follow "Upgrading from v0.5.0". The first pass after the update is a full one and leaves the old items out.

- **A run worker can drain (2026-12-24, artyomsv/code-spire#678).** Second task of part 4 of artyomsv/code-spire#666, first pull request: the worker and Docker. Live-proven 2026-12-25 (docs/factory/DRAIN-ACCEPTANCE.md).
  `spire-drain <seconds>` in the container asks the worker to finish. It refuses new work before the claim, reports 0 slots, leaves the
  consumer groups, and answers when no run, check, review, sign-in or publication is in hand. The chart uses it since the next entry.
  - **Leaving a group is not in the library's public interface.** A pause would keep the partition, and the record that waits in it would fail
    the channel by its age. So the worker closes the consumer, and `LeaveGroupTest` holds what that does against a real broker.
  - **One set of files for all callers was too small.** The review found that a second caller could hear an old answer, that one caller could take back the question of
    another, and that an answer whose write failed was never written again. Now each call has a directory of its own, one rename decides who took the request, and
    the answer is written while nothing can begin.
  - **Commands that waited while nobody read them met three older faults.** The first command to a new group was skipped (`run-commands-in` started at the newest message), an
    expired check still ran, and so did a `/fix` whose place a review fix had taken. All three are repaired.
  - **The registry of runs could not say when nothing is left.** It learns of a build only when its unit is made, and a claim or an image pull before that
    can take minutes. `WorkInHand` counts from before the claim.
  - **The plan was attacked before the code.** The build context left the script out, which would have broken all four service images. A drain that ended with work left
    answered like one that was done: now it says why. And a file from before a restart could have drained the new process.
  - **The second review found what a crash or a silent broker leaves.** The questions are now in a directory that only the worker's user can enter. A result that the broker did not
    take keeps the drain open. A check carries the end that the orchestrator stored. A cancel is stored before it is sent, so a worker that joins later hears it. A review fix gives up
    all stale `/fix` runs in the transaction of its batch, and no broker is asked under the locks any more. And only a run whose worker says that it never began is left out of the caps.
  - **"What can a worker still owe?" came up three times,** each time in another corner. The answer is now one table, in docs/factory/RUN-TOPOLOGY.md, "6B". And a withdrawn `/fix`
    that pushed all the same ends its review fix before anything is spent.
  - **A run that a stop cut now says that nothing was pushed,** and so does a build that was abandoned before it was ready. Before, both said that it was not known.

  Upgrading: nothing to set. See "Upgrading from v0.5.0".

- **A deploy on Kubernetes waits for running work (2026-12-24, artyomsv/code-spire#678).** Second pull request of the task: the chart. Live-proven 2026-12-25 on local kind with a stand-in agent (docs/factory/DRAIN-ACCEPTANCE.md).
  The run worker's pod drains in its `preStop` hook for up to `runWorker.drainSeconds` (6000), while the new pod takes the new work.
  - **The longest run was longer than the plan said.** A retry can wait for the checks of the build before it, so that wait is in the sum now
    (`RunAckBudget.longestRun`), and a test holds that the chart's number covers it. The removal of the pods, the questions to a build store and the waits for the broker are in it too.
  - **Two workers fill two workers' room.** The quota counted each slot once. It counts each twice now, and the four pods of a self-check, which start
    while the old worker is still full.
  - **The token of a pod that is ending is not renewed.** The default one can end in the middle of a drain, and the worker could then neither
    watch nor remove its pods. The chart asks for a longer one.
  - **An older chart's values have no drain.** `helm upgrade --reuse-values` brings the old quota without the new key, so a missing key is 0.
  - **The live proof found a stop that was longer than its time.** With the broker away the stop took 63 s, and a pod had 60 s after its drain. The most likely cause, from reading the library:
    it closes the Kafka connections last, and waited 10 s for each producer. Now it waits 2 s (`close-timeout`), and 10 s only for the results of runs.
    The same stop then took 36 s live, but 75 s with a specification run at work. So a stop has 90 s now, on Docker and at a restart by a probe too. The builds are interrupted
    before the connections close. A kill in that moment can still lose a result that was being sent again.
  - **A stopped sign-in waited up to 30 s for the broker, outside the time of the stop.** Now all sign-ins are reported first, and they share one deadline with the reviews (`StopDeadline`).
  - **It also found a fault that is older than the drain:** after a restart of the broker some channels read nothing more, and their health says UP (artyomsv/code-spire#749).

  Upgrading: see "Upgrading from v0.6.0". A quota of your own must grow, or set `drainSeconds: 0`.

- **Work goes to a run worker with a free slot (2026-12-25, artyomsv/code-spire#679).** Third task of part 4 of artyomsv/code-spire#666, first pull request. Live-proven the same day with the second one (docs/factory/SEVERAL-WORKERS-ACCEPTANCE.md).
  One total for all workers sent work behind a full worker, and the runs of a draining one kept the new one idle. Now each worker reports the partitions that it reads and the runs that it
  has (V183), `SlotCount` counts the slots of each worker apart, and the claim chooses the worker and its partition. The run worker gives the two topics their partitions (`RunTopics`).
  - **A list on each effect was not enough.** When a run leaves the list of its worker, something must still say that it was there, or it counts again as one that nobody took. So the lists are a
    table of their own.
  - **A worker lists a command before its claim.** One that comes twice and is refused is listed for a moment by the second worker, and that hid the run of a dead one. Now the list of the dead worker is stronger.
  - **The broker gives the partitions of a killed worker away after 45 s, and its last status counts for 90 s.** In between the new worker is asked while the old status still counts. The run of the killed one did not count
    against anybody then. It does now, because its containers are still there.
  - **A `/fix` chose its worker without the lock of the queue,** so two of them at one moment could take the same worker while another was idle. It tries the lock for 200 ms now, and never waits for it.
  - **The partitions were raised once, at the start.** A broker that was away for 10 seconds left one partition until the next restart. The worker tries again each minute now, also when the name of the broker
    was not known at the start.
  - **The slot followed the chosen worker, and the command its partition.** After a rebalance they are two workers. The partition is stored now, and it counts for the worker that reads it.
  - **A partition that is gone could be chosen.** The broker is asked before each claim now, outside of the lock, and a partition that it does not name is not used.
  - **The bell and the slots had two rules for "past the limit".** For up to 45 seconds a slot was given back and the bell said nothing. `SlotCount` decides both now.
  - **The record that a run left its worker was removed after a day,** also when the run was still open, and the run took a slot again. The record stays as long as the run now.

  Upgrading: see "Upgrading from v0.6.0".

- **Several run workers on Kubernetes (2026-12-25, artyomsv/code-spire#679).** Second pull request of the same task. Two run workers live-proven the same day on local kind with a stand-in agent (docs/factory/SEVERAL-WORKERS-ACCEPTANCE.md), before the repairs that the review found. `runWorker.replicas` (1 by default, at most the 12 partitions) in the chart. The quota check counts
  every run worker, and their pods go to different nodes when they can. Two attacks on the plan found these faults in what two living workers do beside each other:
  - **A dead worker's builds waited behind a publication.** One recovery pass settled all of it in one row, and sent the results only at its end. A publication can take many minutes. Now the builds are settled and reported first.
  - **Twenty builds could hide a publication.** The pass read the 20 oldest open rows, and the builds that work in other workers are in that list too. Builds and publications are read apart now.
  - **The watchdog could report a finished run as lost.** It listed the units and then read the leases, and a sibling can end its run between the two. When it finds no lease, it lists the units again.
  - **A drained worker still took a permit,** and the stop after the drain would cut that delivery. It gives the permit back now, and the orchestrator sends another about a minute later. The first idea, to leave the permit
    to the next worker, would have lost it: a worker reads no permit from before its start.

  A third attack, on the finished code, found more:
  - **A worker that stops without a drain claimed a permit and left it,** so no other worker could deliver and the item stopped. Now it gives the permit back, also when the stop comes during the claim or while the publisher is prepared.
  - **A drained worker was faster than its sibling.** A declined permit is refused to all workers, so each delivery could wait a minute. It waits four seconds first now (`PermitHandBack`), and a stop waits for it.
  - **More than 20 builds of living workers could still hide a dead one,** and a recovery in a stop went on to take over publications that it then left.
  - **One node drain could take every run worker at once.** The chart has a `PodDisruptionBudget` now.
  - **Four gaps were left in the hand-back at a stop.** The stop did not wait for a permit whose unit was still looked for, nor for the report of one that went back. A failure in the stop, after the claim and before a publisher
    was asked for, kept the claim. And a thread that was already interrupted still waited four seconds.

  The review found more:
  - **A stop could come between the look at it and the call of the runtime.** The two are one step now (`RunRegistry.unlessStopping`), for a permit and for a publication that is taken over.
  - **A takeover that a stop ended kept its fresh lease,** and no other worker could go on before that was stale. Now the lease goes back at once, as long as the runtime was not asked for a publisher.
    The stop waits for that. It goes back without a stop too, after a short fault of the database for example, and also when the claim of a permit fails.
  - **A `spire-drain` call that was ended counted as one that was told,** and the worker made no delivery any more. Only a written answer counts now.
    The script renames its directory before it ends and looks once more after its time, so an answer of the last moment is heard or not given. A call that is ended with Ctrl+C says so when the worker had just drained.
  - **The results of a dead worker's builds could be left out** behind a broker that was away, because the 20 rows of a pass were chosen before the runs. The runs are in the query now, also for a build that just ended.
  - **The stop looked for a publisher too early.** The step after which a permit stays with its worker was the call of the runtime, and that can wait long before there
    is a publisher. It is now right before the mark of the permit on Kubernetes and the start of the container on Docker. A lease that the database does not take back in a stop is tried again,
    also while a permit is still in hand. On Docker the stop is looked at once more when the mark is in the row and before it is committed, because the row can be locked for long.
  - **The quota without a drain forgot the new worker of a deploy.** And a worker that stops leaves its pods for about ten minutes, for which no deploy waits. With more than one run worker it counts each one twice now, as with a drain.

  Upgrading: see "Upgrading from v0.6.1".

- **A permit survives a fault of a moment (2026-12-26, artyomsv/code-spire#679).** Built, not live-proven. Two remarks of the last review of the change above. The first fault is older than several run workers.
  - **One failed question ended a finished build.** The orchestrator sends a permit once. When the list of the units or the database failed at that moment, the run worker dropped the permit and wrote nothing. The item stopped with
    `publication_permit_expired` and its finished build was ended. Now the worker tries again each second until the permit ends, for 5 minutes at most (`PermitTries`), also when it is drained, and in a stop as long as that has time. It never tries again
    once a publisher may push. A cancel does not wait for it.
    When the fault took half of the permit's life (of 5 minutes for a longer permit), the permit goes back and the orchestrator sends another about a minute later: a publisher that starts late would not be done in time.
  - **A drained worker could send the same delivery back again and again** beside a living worker that needed more than four seconds for its claim. It waits twice as long now after each permit that came back as `publisher_not_ready`, at most half of
    what is left of the permit. Only such a return makes the wait longer.
  - **Permits that wait hold no thread that a cancel needs.** Each permit runs on a thread of its own now. Before, enough of them could fill the pool of the control channel, and a cancel waited behind them.
    At most 20 of them ask the runtime and the database at once (`PermitTurns`), so they do not use up the connections that a cancel needs either.

  Upgrading: nothing to do.

- **The limits of a stopped work item can be raised (2026-12-25, artyomsv/code-spire#755).** Part 1 of 3. Built, not live-proven.
  Seen in production: 9 plan steps and 6 repairs used 15 of 15 runs, and the repair of the failed checks could not start. A higher limit in the profile changed nothing,
  because the limits are pinned at admission, and the screen said "Raise it and recheck". Now an admin has **Raise limits**: the item takes the current limits of its
  profile and the ceiling, or gets more builds for itself only, and goes on (ADR-045 amended; docs/CONTRACT.md, "Raise limits").
  - **The grant is added after the meet.** Written into the pinned limits it would do nothing, because the profile and the ceiling still bind. Added last, a ceiling lowered later still brakes the item.
  - **The save of the profile hid the state that the raise needs.** The next scan writes `POLICY_OBSERVED`, and the Recheck of checks that were left looked at the last event only.
    It now looks past the events that keep the item's place.
  - **A profile save also refuses the last allowed repair while it waits for a slot,** and its run is already counted. That stop counts as a stop at a limit too.
  - **A stop at a limit ended the builds of the item,** because only a readmission could go on. Now they are kept for the approval lifetime (ADR-052 amended).
  - **Tried live in part on 2026-12-26,** on a copy of the dev database: two ways to raise an item that stopped at build started its build phase again (docs/UNVERIFIED.md).

  Upgrading: see "Upgrading from v0.6.0".

- **A stuck work item tries again by itself, once (2026-12-26, artyomsv/code-spire#754).** Part 2 of 3. Live-tried up to the start of a repair, without a run worker (docs/UNVERIFIED.md).
  Seen in production: two items waited for a person after a failed repair while their pull requests got a new conflict, and Recheck answered that the conflict was already tried. That was
  never true. Now the pull request watch continues such an item when a fact changed: a new conflict that matters, a review that passed, or a land that is clear (ADR-047 and ADR-048 amended;
  docs/CONTRACT.md, "Automatic try").
  - **The false "already tried" had two ways in.** One was the Recheck of checks that were left. The other was an ordinary Recheck, which found the round of the checks and did not look at what it had merged.
    Now a round answers a conflict only when it merged this base commit.
  - **A round that a conflict replaced must still count.** Otherwise a conflict that goes away would buy a second repair of the same checks.
  - **`cancelled` does not say who cancelled.** Each hand-off holds the runs of the item, and the worker ends them seconds later. A stored cancel, or a run that was stopped while it worked, says that it was a person.
  - **The first design was replaced after two critical readings.** It put the item back in review and let the review sweep decide. A conflict beside a posted review could then never start, and
    an item could wait with no button. Now the mark and what it starts are one transaction.

  Upgrading: see "Upgrading from v0.6.1".

- **Repairs have a count of their own (2026-12-26, artyomsv/code-spire#767).** Part 3 of 3. Built, not live-proven (docs/UNVERIFIED.md).
  The steps of a plan and the repairs of its pull request used one limit, so a long plan left less room for repairs. Now each item has 15 repairs beside the builds of its plan, and
  an admin can give one item more (ADR-045 amended; docs/CONTRACT.md, "Raise limits").
  - **The number is in the code, not in the profile.** A stored profile, ceiling or admission without it would read as 0, and 0 stops everything.
  - **0 builds in a profile still stops repairs too.** An operator uses it as the brake.
  - **Only the build of a repair asks for the count.** A repair that is under way uses one already, so the last one can still be verified, delivered and reviewed.

  Upgrading: see "Upgrading from v0.6.1".

## Upgrading from v0.4.0

One order for everything after v0.4.0, up to V162. **It ran once from v0.4.0, on 2026-12-23**, on a local Kubernetes cluster with
the chart, Helm 4.2.2 and a stand-in agent (docs/factory/QUEUE-ACCEPTANCE.md, "The second run"). Not tried: Compose, Helm 3,
an upgrade while work runs, and a restore of the backup. The point on land fixes in step 1 comes from reading the code and
was not in that run. A test also runs the query below on the database schema of this
version (`FactoryDrainQueryIT`).

1. **Let the factory work end.**
   - First answer or stop each land fix for a conflict or for a branch behind its base that waits at the verify step. The Land
     step of the item names it. It keeps the text of v0.4.0, which tells the agent to merge the base. The new version has already
     made that merge, so a Retry build after the update can cost a run that publishes nothing.
   - Then add no label to a ticket, answer no gate, and press no Retry, Recheck or `/fix`. Wait until the query below gives 0
     in every row. Other builds that wait for a decision may stay.
2. **Make a backup of the database.** An older orchestrator cannot read some of the new reasons, so this is the way back. With
   the Postgres of the chart, run this in bash. It makes a new file that only you can read and never writes over an older one:

   ```bash
   (
     umask 077
     set -o noclobber
     backup="spire-$(date -u +%Y%m%dT%H%M%SZ).dump"
     if kubectl -n <namespace> exec spire-postgres-0 -- pg_dump -U <user> -d <database> -Fc > "$backup" &&
        kubectl -n <namespace> exec -i spire-postgres-0 -- pg_restore -l < "$backup" > /dev/null
     then echo "Backup made: $backup"
     else echo "NO BACKUP. Do not go on." >&2; exit 1
     fi
   )
   ```

   This form did not run live. The live run wrote the dump to a file in the pod, listed it there and then copied it out. No
   backup was restored. The list shows that the file is a backup, not that a restore works.

3. **Update the orchestrator, then the dashboard, then the run worker with its publisher image, all to one version.** The
   orchestrator names the agent image, so that image goes with it. With Helm all of this is one `helm upgrade`. It starts all
   of them together and does not keep this order. With the factory work ended, no harm was seen from that.
4. **Check, then allow work again.** The orchestrator logged V160, V161 and V162. The run worker is Ready.
   `GET /api/factory-queue` gives a number in `slots`, not null.

```sql
SET search_path TO orchestrator;
SELECT 'runs' AS what, count(*) FROM factory_run WHERE status IN ('queued','running','dispatch_uncertain')
UNION ALL SELECT 'tickets to prepare', count(*) FROM work_item i
  LEFT JOIN work_item_preparation_attempt a ON a.work_item_id = i.id AND a.generation = i.generation
  WHERE i.workflow_status = 'awaiting_input' AND COALESCE(a.attempts, 0) < 5
    AND (i.preparation_mode = 'composed' AND i.reason = 'specification_required'
      OR i.preparation_mode = 'generated' AND i.reason IN ('specification_to_write','plan_to_write'))
UNION ALL SELECT 'drafts', count(*) FROM work_prepare_effect WHERE state IN ('pending','uncertain','sent')
UNION ALL SELECT 'builds', count(*) FROM work_run_effect e LEFT JOIN factory_run r ON r.run_id = e.run_id
  WHERE e.state IN ('pending','uncertain') AND e.result_payload IS NULL
    OR NOT e.ready_processed AND (e.ready_payload IS NOT NULL OR r.status = 'awaiting_delivery')
UNION ALL SELECT 'checks', count(*) FROM work_verify_effect WHERE state IN ('pending','uncertain','sent','reported')
UNION ALL SELECT 'deliveries', count(*) FROM work_delivery_effect e JOIN work_item i ON i.id = e.work_item_id
  WHERE e.state IN ('pending','publishing','pushed')
    OR e.state = 'proposing' AND i.workflow_status NOT IN ('suspended','retired')
UNION ALL SELECT 'reviews', count(*) FROM work_item WHERE phase = 'review' AND workflow_status = 'active'
  AND (reason IN ('review_in_progress','review_waits_on_conflict','review_fix_waits_for_manual_fix')
    OR reason <> 'review_blockers_open' AND updated_at > now() - interval '1 hour')
UNION ALL SELECT 'lands', count(*) FROM work_land_effect e JOIN work_item i ON i.id = e.work_item_id
  WHERE e.state IN ('pending','checking','waiting_checks','merging','uncertain')
    AND i.phase = 'land' AND i.workflow_status = 'active';
```

What the rows say:
- Each row counts work that can go on without a person. **A row that does not go to 0 is a fault:** look at that item or run
  first.
- One such fault needs no repair before the update. In v0.4.0 a check stays open when its run worker never answered and its item
  has begun another build that is not ready. When only `checks` is above 0, for longer than the time limit of the check
  (30 minutes by default) and 15 minutes more, and its item is such a one, go on. The new version closes that check.
- `runs` has the review runs of a harness too. `reviews` has the pull requests of the factory: their review can start a fix.
- A fix of a review or of a land has no row of its own. It is a build, a check, a delivery and a review as any other, and the
  row of the fix stays in `fixing` after it ended.
- `tickets to prepare` leaves out a ticket that the factory could not prepare in five tries. It is tried again, 30 minutes
  later at the latest, so do not repair its cause during the update.
- `reviews` leaves out a review that is not under way and did not change for an hour.

**Do not switch a work source off to stop the work.** An open item then reads `source_unavailable` and loses its authority.

**Do not set `runWorker.enabled=false`.** The run namespace is a part of the chart under that value, so Helm removes it, with the
disks of all builds that wait.

**To go back with everything,** use the backup. An older orchestrator cannot load an item that has recorded `runtime_quota_full`.

**To go back with the run worker only** (the orchestrator stays new and must be up). The Kubernetes steps ran
once, on 2026-12-23, with the broker of the chart; the Compose steps did not. An older run worker does not report its slots.
When the table `run_worker` has a row and no worker reports, all factory work waits, so the table must be empty. The last
message of the new worker can come after you emptied it and makes a row again, so check two times:

1. Stop the new run worker.
   - Kubernetes: `kubectl -n <namespace> scale deployment/spire-run-worker --replicas=0`. Wait until
     `kubectl -n <namespace> get pods -l app.kubernetes.io/component=run-worker` shows no pod.
   - Compose: `docker compose -f deploy/compose.ghcr.yml --env-file deploy/.env --profile factory stop run-worker`.
2. Wait until the orchestrator has read all its messages: no line shows a `LAG` above 0.
   - Kubernetes with the broker of the chart:
     `kubectl -n <namespace> exec spire-redpanda-0 -- rpk group describe spire-orchestrator-run-worker-status`.
   - Compose:
     `docker compose -f deploy/compose.ghcr.yml --env-file deploy/.env exec redpanda rpk group describe spire-orchestrator-run-worker-status`.
   - Your own broker: ask its tool for the lag of the group `spire-orchestrator-run-worker-status`.
3. Run `DELETE FROM orchestrator.run_worker;`. The table can hold more than one row: a worker that stopped keeps its row for some time, with `build_slots` 0. This was seen after the update of
   2026-12-25 too, beside the row of the new worker.
4. Wait one minute. `SELECT count(*) FROM orchestrator.run_worker;` must give 0, and `GET /api/factory-queue` must give null in
   `slots`. If not, go back to step 2.
5. **Only when you go back from a version after v0.6.0:** when `cs.run-commands` has more than one partition, give each one a saved place now, while no run worker runs: "Upgrading from v0.6.0", "Work goes to a run worker with a free slot", step 2 of the way back. Else the older worker
   can skip a `/fix` without a word. The run of 2026-12-23 did not have this step.
6. Start the older run worker, with the publisher and proxy images of its own version. On Kubernetes, `kubectl set image`,
   `kubectl set env` and `--replicas=1` do this for the one Deployment.

**While the older run worker runs, do not let the factory repair a merge conflict or a branch behind its base.** The new
orchestrator tells the agent that the merge is there, and the older worker does not make it. Such a run normally publishes
nothing, and a Recheck or a Retry land pays for another one. Resolve the conflict by hand, or wait for the new worker.

**To go forward again,** add `--force-conflicts` to the next `helm upgrade`. Without it Helm 4.2.2 refused, with `conflicts with
"kubectl-set"` for the four images: the release then reads `failed` and the older worker stays. With it the new version came
back. Helm 3 was not tried.

## Upgrading from v0.5.0

For everything after v0.5.0, up to orchestrator V182 and run worker V11. **This update ran on 2026-12-25 on `spired.dev`,** with
Disk selected. The broker was not restarted. Before that, the migrations V163 to V182 and V8 to V11 ran clean on a copy of its database. It is not recorded that each step below
was followed as it is written. The steps come from reading the code of both versions, and the ways back were not tried.

1. **Let the factory work end.** Add no label to a ticket, answer no gate, and press no Retry, Recheck or `/fix`. Then wait until the
   query of "Upgrading from v0.4.0" gives 0 in every row. It is right for v0.5.0 too: this change adds no state to an effect.
   - What must end is work in progress. The run worker is replaced, and an update under a running build was never tried.
   - Builds that wait for a decision may stay, also a land fix. They stay on their disk, and V8 and V9 only add empty columns to their rows.
   - No check may run either. An older run worker does not say which worker runs a check, and within 5 seconds it ends each check that it does
     not know. The query counts them (`checks`).
   - What is lost when you do not wait: each build, `/fix` and check that runs at that moment. A person must resume each item and ask for each `/fix`
     again. A harness review that runs is stopped; the automatic restart runs it again when that is on.
2. **Make a backup of the database,** as in step 2 of "Upgrading from v0.4.0". That command is for the Postgres of the chart. With your own Postgres, use its
   own backup and wait until it is complete. Keep the encryption keyset of that moment too: without it the encrypted fields in the backup cannot be read.
3. **On Kubernetes, stop the old run worker:** `kubectl -n <namespace> scale deployment/spire-run-worker --replicas=0`. Wait until
   `kubectl -n <namespace> get pods -l app.kubernetes.io/component=run-worker` shows no pod. A normal update runs the old and the new worker
   together for a moment, and the old one takes a build without a disk for a lost one. On Docker, stop the old run worker too before the new one starts.
   The checks are a second reason for this step, and this is the last update that needs it **for that reason**: from now on a check names its worker. A later version can have
   a reason of its own.
   **Stop the old review worker too:** `kubectl -n <namespace> scale deployment/spire-worker --replicas=0`, and wait until
   `kubectl -n <namespace> get pods -l app.kubernetes.io/component=worker` shows no pod. With Compose, stop the service `worker`. The old one does not know how the new
   one marks a half-finished post, and can report that mark as a comment thread (artyomsv/code-spire#727). Reviews wait meanwhile.
4. **Update the orchestrator, then the dashboard, the gateway and the review worker, then the run worker with its publisher image, all to one version.** With Helm all of
   this is one `helm upgrade`, which does not keep the order. Each side ignores a field that it does not know. An older orchestrator gives a permit of 30 seconds
   on Docker. That is too short for a build in a bucket, and an older orchestrator does not wait: it stops the item with `publication_permit_expired`. While the orchestrator is
   the older one, the dashboard cannot delete an earlier place. Then look that the run worker and the review worker have one pod each again. If not, scale them to 1.
   Helm 4 may refuse because of the scale by hand; then add `--force-conflicts`. This was not tried.
5. **Check, then allow work again.** The orchestrator logged V182 and the run worker V11. The run worker is Ready, and
   `GET /api/factory-queue` gives a number in `slots`, not null.

**A check whose run worker died is reported later now** (artyomsv/code-spire#677), also with one run worker. With defaults, a check becomes eligible for
recovery ten minutes after its last heartbeat (`SPIRE_RUN_ORPHAN_STALE_AFTER_SECONDS`). The next available recovery pass removes its resources and reports the
outcome. Before, that took 5 seconds. A new worker cannot know at once that the old one is dead.
- The check keeps its place among the build slots for that time. With one slot the line waits.
- A retry or a next step from that build fails with `RUNTIME_UNAVAILABLE` and the detail `held_build_in_use`, and it is not delivered.
- After a normal stop, an update for example, it is reported within seconds.
- **To go back to an older run worker,** do steps 1 and 3 first. It ignores the three new columns, so no migration is undone. When you go back from a version after
  v0.6.0, first give each partition of `cs.run-commands` a saved place: "Upgrading from v0.6.0", "Work goes to a run worker with a free slot".

**A run worker can finish its work before an update** (artyomsv/code-spire#678), on Docker: deploy/README.md, "Let the run worker finish before you update or restart it".
- **This update still needs steps 1 and 3.** The worker of v0.5.0 has no `spire-drain`. The first update that can use it is the one after this.
- **A build, a check or a `/fix` that no worker ever took is run now, late.** That is new for a worker group without a saved place: a new installation, or one whose run worker was
  away longer than the broker keeps its place. A check that is too old is not begun, and anything that ran is refused as before. To
  stop an old `/fix` or manual run, cancel it, also before the worker is up: the updated orchestrator stores the cancel and sends it again. A cancel that was asked for before this update is not stored, so ask once more.
- **V181 only adds:** the table `run_cancel` and two columns. An older orchestrator beside the new one sends a cancel once and stores nothing, and a check that it sends has no end of its own.
  Then the time of its message counts, as before. A run worker of an older version works with it too.
- **V182 only adds:** a trigger and an index.
- **Run worker V11 only adds:** an empty column. A run worker names in it why it gave a permit back when the store is not to blame. An orchestrator between the two versions ignores that
  field and calls the store silent for a minute. The orchestrator of v0.5.0 does not know the whole message, as step 4 says. After you go back, it ignores the new reason
  `publisher_not_ready` on a delivery and sends the next permit.
- **A cancelled `/fix` counts for the two caps,** unless its run worker says that it never began. Older workers do not say it, and the runs from before the update stay counted.
- **To go back to an older orchestrator,** nothing must be undone. A cancel that is still stored is then not sent again.
- **A rule for later releases:** each migration and each change of a topic of the run worker must work with the worker of the release before, because the
  old one may still finish its work. A release that cannot do this must say so here. No test holds the rule.

**`/fix` is a switch of each repository now** (Settings → Repositories, on the Factory tab, step 8), off for a new repository. It runs on
the repository's build setup: harness, model, thinking level, agent image and payment, a subscription seat included.
- **If you set `SPIRE_FACTORY_FIX_HARNESS` and `SPIRE_FACTORY_FIX_MODEL`,** keep both for the first start. It switches `/fix` on for every
  repository that exists, one time only, and logs a warning with the number. Remove both later, before the next release, which does not read them. Every start logs a
  warning while one of them is set.
- **Their values are not taken over.** A repository with no build setup refuses every `/fix` until one is made (step 5 of the same tab), and one
  with a build setup now uses that one's model and payment. The bell names each repository where `/fix` is on and cannot run
  (`FIX_CANNOT_RUN`). To be ready, make the build setups before the update.
- **If you did not set both,** `/fix` was off and stays off.
- **To go back,** the older orchestrator needs the two variables and does not read the switches. So remove them only when you are sure that you stay, or set them again before you go back.
- **Do not skip this version when `/fix` was on.** The next release does not set the switches any more. If you skip it, turn `/fix` on by hand for each repository.

**Agent images with a toolchain (artyomsv/code-spire#634).** On Kubernetes the chart now lists `codex/java25`, the image
`spire-agent-codex-java25` at the chart's tag. Nothing uses it until a build setup chooses it.

- If your cluster reads its images from a registry of your own, copy the new image there, or set
  `factory.toolchainImages.codex.java25` to `null`. Otherwise the run worker logs, every ten minutes, that it cannot read it.
- A `null` now also takes a name of your own off `factory.toolchainImages` or `factory.agentImages`. Before, a `null` agent image that is not
  in the chart's own `values.yaml` was rendered as the registry's image when the chart deployed the run worker.
- With `image.tag: latest` the chart leaves it out, because a run needs an image with a version. Give the image a value to list it.
- Choose no agent image while an older orchestrator still runs: it does not know the field, and it would compute another binding
  for that task. To go back to an older orchestrator, first let the tickets prepared with an agent image end.
- An agent behind the run's egress or web proxy now has `JAVA_TOOL_OPTIONS`. A repository whose own scripts read that variable sees a new value.
- The chart refuses `SPIRE_RUN_AGENT_CPU_MILLIS` and `SPIRE_RUN_AGENT_MEMORY_MIB` in `runWorker.extraEnv`; set `runWorker.runs.limits`.
- On Docker set `SPIRE_RUN_AGENT_MAX_TASKS` to 4096 for Java builds. An agent and a check command have 512 processes and threads without it, as
  before, and the first live build on this repository ran out of them (`unable to create native thread`).
- Migration V171 only adds an empty column. The numbers V165 to V168, V170, V173, V176 and V177 may be missing: they were kept for other changes.

**The active time of a build on Kubernetes is shorter now,** also with Disk selected: the start and the work of its gate pod no longer count. So
the "Active compute" of a run and the time that a ticket has used are a little lower for new builds than for old ones. Docker did not
change.

**If you set the record age of the build lane yourself on Kubernetes**
(`MP_MESSAGING_INCOMING_RUN_COMMANDS_IN_THROTTLED_UNPROCESSED_RECORD_MAX_AGE_MS`), raise it to 6300000, the new default. A held build may now have two gate
pods after its agent, so the run worker needs 5,700,000 at the default times and refuses to start with less. If you raised one of
these times, the need grows by more: each extra second of `SPIRE_RUN_K8S_PUBLISH_TIMEOUT` counts twice, of `SPIRE_RUN_K8S_UNIT_START_TIMEOUT` five
times and of `SPIRE_RUN_K8S_SEAL_DEADLINE` four times.

**If you set these record ages yourself on Docker:** the build lane needs 660,000 ms more than before, for the upload after a build. The control lane
(`MP_MESSAGING_INCOMING_RUN_CONTROL_IN_THROTTLED_UNPROCESSED_RECORD_MAX_AGE_MS`) needs 1,680,000 or more. The run worker refuses to start with less, also with
Disk selected. The defaults are enough: the one of the control lane is 1,800,000 now, on Kubernetes too.

**If you set `SPIRE_KAFKA_ACK_MAX_AGE_MS` of the review worker yourself,** it must be above 780000 now, or the review worker refuses to start. That is new only when
`SPIRE_LLM_TIMEOUT_SECONDS` is below 240: with a longer limit it already needed more, 1500000 at the default of 600 seconds. The default, 1800000, is fine.

**On Docker, let open deliveries end before you stop the old run worker,** also with Disk selected. The old one did not write down that it had started a publisher. When it is stopped during a delivery and
the publisher's container is gone after that, the new one cannot know whether it pushed. It then ends the delivery as `PUBLICATION_UNKNOWN` and does not push again.

**Check three lists of address blocks before the update, on Kubernetes.** The run worker now refuses to start when a block in
`runWorker.runs.egress.extraCidrs`, `agentCidrs` or `deniedCidrs` is not a plain `address/prefix`: with a leading zero, a sign, a dot at the end
or a space, also after a comma in the variable. An older one accepted `010.20.30.40/32`, for example. The chart does not check these lists, so `helm upgrade`
succeeds and the new pod does not start. Its message names the variable and the block.

**A land decision that was open before the update resolves no review thread** (V174, artyomsv/code-spire#655). It recorded no list, and its panel
says so. Approve it as before. If GitHub then blocks the merge on open threads, the item names them: resolve them on GitHub and press Retry
land, or press Retry land alone, which opens a decision with a list.
Only an approval in the dashboard resolves the listed threads; one from the ticket or from a pull request review resolves none.

**With Disk selected there is nothing to set.** With S3 selected, the first build after the update is the first one
in the bucket, and its disk is deleted: at once with an `https://` store, and 45 minutes or more later with an `http://` one, so leave room in the quota, or on the Docker host, for
those disks. Builds that already wait stay on their disks. On Docker the containers of a run must reach the store (deploy/README.md, "Build storage").
On Kubernetes a store that is not on a public address on port 443 or 80 needs `runWorker.runs.egress.store` in the same update (deploy/README.md,
"Build storage"). Without it no build fails: it stays on its disk, and the run page says that the store did not answer.

**A comment on a ticket no longer pauses work** (artyomsv/code-spire#614). If people used a comment to stop an item, tell them to use the
dashboard or a comment on the pull request. The gateway and the orchestrator may be updated in either order, but use
the new forms only when both are new. While the orchestrator is the older one, each ticket comment that is not the complete command
still pauses the item and closes its open decision, `/approve` alone too. While the gateway is the older one, `/approve` alone
on a GitHub or GitLab ticket answers nothing (the orchestrator reads Jira Cloud itself, so there it works at once), and a command on the pull request can still pause the item: each one other than `/fix`, and `/fix` in a
review thread on GitHub. The complete command on the ticket works all the time, but one that is refused
gets no reply while the gateway is the older one, because that gateway does not say who can read the comment. To go back with the orchestrator, let the ticket
replies be sent first: an older one treats a waiting `reply` row as a phase comment.

**A failed run now has its facts in parts** (V178, artyomsv/code-spire#626). No order of the update loses a failure: an
older worker sends no parts, and the page shows the title and the joined detail. Update the publisher image with the run
worker, or a failed run says "not known" instead of "nothing was pushed" when it made no commit on Docker or when its
publisher failed. Update the orchestrator with the dashboard: an older one refuses the review page's question for its
newest run, and the page then shows no run.

**Work items without a factory label leave the list** (V179, artyomsv/code-spire#638). An item that only ever recorded such a ticket is hidden
from the lists and counts at the first scan after the update. Nothing is deleted, and a factory label brings it back. Do not run an older orchestrator beside
the new one: it makes such items again, and it does not show a hidden item again when its ticket gets a label. After going back to an older one, run
`SET search_path TO orchestrator; UPDATE work_item SET left_out = false WHERE left_out;` before you update again.

**The topic `cs.build-stores` is new.** The orchestrator writes it, and each run worker reads it with a consumer group of its own, whose
name begins with `spire-run-worker-build-stores-` and is new at each start. A broker that makes topics by itself needs nothing. On
another one, make the topic and allow both before the update. The list is sent again every ten minutes, so a lost record is no harm.

**Before you go back with the run worker, with S3 selected:** the older one cannot read a build in the bucket and takes it for
lost.

1. Select Disk in Settings → General → Build storage and let the new worker run on. A build that began before that still goes to the bucket.
2. Finish or stop the items whose builds are in the bucket.
3. Stop the new run worker. On Kubernetes, scale it to 0 and wait until no pod of it is left, as in step 3 above. Only then can no more build lose its disk.
4. Run this:

   ```sql
   SELECT count(*) FROM runworker.work_run
   WHERE released_at IS NULL AND (handoff_dropped_at IS NOT NULL OR (stored_at IS NOT NULL AND state IN ('ready', 'publishing')));
   ```

5. When it gives 0, start the older run worker. When you go back from a version after v0.6.0, first give each partition of `cs.run-commands` a saved place (below). When it gives more, start the new one again, and go on with step 2.

A build that failed or was stopped counts until its retention ends (`SPIRE_RUN_HELD_RETENTION`, 7 days). If you do not need any of
the builds that are left, you may go back earlier.

**To go back with the run worker only,** start the older one with the publisher and proxy images of its own version. The table `run_worker`
needs no change here: the run worker of v0.5.0 reports its slots. The older one does not delete the objects: the new one does that when it is back, for builds that were released meanwhile too.
On Docker, let open deliveries end before you stop the new run worker, also with Disk selected.
When you go back from a version after v0.6.0 and `cs.run-commands` has more than one partition (always on Kubernetes), give each one a saved place while no run worker runs, before the older one starts: "Upgrading from v0.6.0", "Work goes to a run worker with a free slot". Else it can
skip a `/fix` without a word.

**To go back with the orchestrator,** no backup is needed while no earlier place was deleted in Settings: this change records no reason that
an older one cannot read. One reason is new, `review_fix_head_moved`: the older one loads the item, but does not show that it was handed to you. Stop such an item. A deleted place has no keys, and the older setting page cannot read it. Then use the backup. With S3 selected, first select Disk, let the new
versions run on, and finish or stop the items whose builds are in the bucket, until the query above gives 0. The orchestrator of v0.5.0 stops the delivery of such a build
when its permit ends.

**To go back with the review worker,** stop the new one before the older one starts, as in step 3.

## Upgrading from v0.6.0

After this update, each deploy on Kubernetes lets the old run worker finish (artyomsv/code-spire#678): deploy/README.md, "A deploy waits for running work". On Docker the time of a stop changes, and the
checks at the start of the run worker. There you can let the worker of v0.6.0 finish before this update: call `spire-drain` first (deploy/README.md, "Several builds at a time").

**On Kubernetes, do these two first:**

1. **Look at the quota of your run namespace.** The default is larger now (27 pods, 32 CPUs and 35Gi at the limits), because the old and the new worker work together, so each slot counts twice. If
   you set `runWorker.runs.quota` yourself, the render refuses one that is too small and names each key. Raise it, or set `runWorker.drainSeconds: 0`,
   which keeps the smaller quota and the old behaviour. The cluster needs that room only during a deploy.
   The render reads only forms such as `27`, `500m` and `35Gi`, and does not check another one.
   **If you changed the strategy of the run worker's Deployment to `Recreate`,** for example with a kustomize patch, remove that change or set `runWorker.drainSeconds: 0`. With `Recreate` the new pod starts only when the old one is gone.
   So each later deploy leaves you without a run worker for new work until the old one has finished, up to about 102 minutes.
2. **Update when nothing runs: this update itself still stops running work.** The pod that it replaces was made by the chart of v0.6.0, which asks for no drain and gives it 60 seconds. The worker of v0.6.0
   has `spire-drain`, so you can also call it by hand in the old pod before the update. Nobody tried that on Kubernetes.

If you come from v0.5.0 or older, follow the sections above before these.

**Then look at what you changed yourself:**

- **A stop of the run worker has 90 seconds now, not 60,** on Docker and on Kubernetes. If you use a Compose file of your own, set `stop_grace_period: 90s`.
- **If you raised `SPIRE_RUN_HEARTBEAT_LIVENESS_LIMIT`** to 405 seconds or more, lower it. The run worker refuses to start with it at the other defaults (the limit was 435).
- **If you lowered `SPIRE_RUN_ORPHAN_STALE_AFTER_SECONDS`** to 495 or less, raise it to 496 or more, or lower `SPIRE_RUN_HEARTBEAT_LIVENESS_LIMIT`. The run worker refuses to
  start with it at the other defaults (the least was 466).
- **If you raised a time limit of the run worker** (the run time, or a start, seal, init or publish timeout), raise `runWorker.drainSeconds` too, or set it to 0. The
  worker refuses to start with a drain that is shorter than its longest run, and its log names both numbers.
- **If you raised `SPIRE_RUN_RESULT_ACK_SECONDS`** above 57, raise `runWorker.drainSeconds` too, or set it to 0. At the other defaults it must be 5943 plus your number.
- **The run worker checks the record ages of its two lanes against more now,** on Docker too: against the longest run of the lane, with its wait for a check, the
  questions to a build store, the removal of its pods and the waits for the message broker. It refuses to start with an age that is too short, and its log names the variable
  and the least number, in milliseconds. The defaults pass. It can refuse you in two cases:
  - You raised a time limit of the run worker, and the record age only as far as the old rule asked. On Kubernetes the build lane now needs 5,973,000 at the default limits, and it was 5,700,000. Raise
    `MP_MESSAGING_INCOMING_RUN_COMMANDS_IN_THROTTLED_UNPROCESSED_RECORD_MAX_AGE_MS` (6,300,000).
  - You raised `SPIRE_RUN_RESULT_ACK_SECONDS`. On Kubernetes, above 105 raise `MP_MESSAGING_INCOMING_REVIEW_RUNS_IN_THROTTLED_UNPROCESSED_RECORD_MAX_AGE_MS` (3,900,000), and above 357 the one of
    the build lane too.
- **On Docker that check leaves out** the clone and the pull of images, because nothing bounds them there. With slow ones, give both record ages more than the log asks for.
- **If you raised `SPIRE_RUN_SHUTDOWN_BUDGET`** to 49.5 seconds or more, lower it, or set `runWorker.drainSeconds: 0`. With a drain the worker refuses to start with it.
- **`helm upgrade --reuse-values` gives no drain,** because the older values do not have the key. Set `runWorker.drainSeconds` and the quota to have it.

**Work goes to a run worker with a free slot** (artyomsv/code-spire#679). On Kubernetes the run worker gives `cs.run-commands` and `cs.review-runs` 12 partitions at its first
start. A topic that has more keeps them. On Docker the topics stay as they are, unless you set `SPIRE_RUN_TOPIC_PARTITIONS`.
- **All run workers that build must share one Docker daemon or one run namespace,** also in v0.6.1. A check, a plan step or a retry can go to another worker than the build before it, and a
  build that is kept on the disk of another host is not found there. With more hosts, set `SPIRE_RUN_BUILD_LANE=off` on all but one. A version after v0.6.1 can have several: "Upgrading from v0.6.1".
  Volumes of finished builds can then stay behind on that one: see deploy/README.md, "Several builds at a time".
- **`SPIRE_FACTORY_SLOT_HOLD_LIMIT` means less now, on Docker too.** A run that a working run worker reports keeps its slot without a limit, and the bell does not name it. A run that left its worker gives its
  slot back after 2 minutes. The limit is left for a run that no working worker reports.
- **If you come from v0.5.0 or older,** step 3 of "Upgrading from v0.5.0" has a second reason: that worker starts a new partition at its end, so beside a new worker it can skip the first command on it. The worker of v0.6.0 reads from the start.
- **Your own broker must allow it.** The run worker's user needs the right to describe, create and alter these two topics. Without it the worker logs one warning for
  each topic, with the commands that you can run yourself, and starts. With one partition only one run worker gets builds. When the broker is only away, the worker tries again each minute.
- **The orchestrator asks the broker for the partitions of `cs.run-commands` before it sends work.** The right to describe the topic comes with its right to write to it. Without an answer in 2 seconds the work goes by its key, to any run worker, and the log says so.
- **Partitions can never be lowered.** To go back does not take them away.
- **A new partition is read from its start.** A run worker group that is new reads all that the topics still hold. The claims, the cancels and the end of each check refuse what ran or is too old.
- **V183 only adds** (the orchestrator logs it; the run worker has no new migration): a table and six columns. An older orchestrator works beside it and counts one total, as before. Roll the orchestrator first: beside an older one the new worker's lists are ignored.
- **To go back to v0.6.0,** the partitions need nothing: its worker reads a partition without a saved place from the start. This was not tried.
- **To go back to v0.5.0 or older on Kubernetes,** and on Docker when you raised the number, the older worker needs a saved place on each partition, or it can skip the first `/fix` on one after any restart. **This was not tried.**
  1. Let the queue and the `/fix` runs end. Stop the orchestrator, then every run worker.
  2. In the broker's pod: `rpk group seek spire-run-worker --to start --topics cs.run-commands`. Then `rpk group describe spire-run-worker` must show a place for every partition that `rpk topic describe cs.run-commands -p` names. That can be more than the 12 of the chart.
     From the start and not from the end: the claims refuse what ran, and nothing is lost.
  3. Start the older versions, with one run worker.

**Raise limits on a work item** (artyomsv/code-spire#755). No migration, and nothing changes for the run worker.
- **Update every orchestrator before the first raise.** An older one does not know the decision. Its next event of the item loses the extra builds for good, and the
  item stops again at the old limit. The same happens when you go back to v0.6.0: raise the limits again after the next update.
- **A build of an item that stopped at a limit now keeps its disk for the approval lifetime** of the item's profile, and only then the 7 days of
  `runWorker.runs.heldRetention` begin. If many items stop at a limit, look at the claims in the quota of your run namespace.
- **Items that stopped at a limit before the update** can be raised too. Their builds were ended at the stop. So a plan goes on at its next step while the kept build and its build store are there, and an item that stopped at
  verify or deliver needs **Re-admit under current policy**.

## Upgrading from v0.6.1

If you come from v0.6.0 or older, follow the sections above too. One update does both: the first deploy below is then the update of "Upgrading from v0.6.0", with its quota and with nothing running.

**Several run workers** (artyomsv/code-spire#679). The number of run workers does not change until you set `runWorker.replicas`: the default is 1, and a missing value is 1 too. Two things are new with one run worker too: the last two points below. No migration. To have two or more on Kubernetes, do two deploys:
1. **Deploy the new version with one run worker, best while nothing runs.**
   - **From v0.6.1** the old run worker drains: it finishes its work beside the new one, for up to `runWorker.drainSeconds`. With `drainSeconds: 0` in your release the deploy cuts running work, so wait until nothing runs.
   - **From v0.6.0** wait until nothing runs. That worker does not drain in a deploy.
   - **Why only one:** the workers of v0.6.0 and v0.6.1 are not made to work beside others all the time. They leave alone what another worker shows as alive. But their watchdog can report a run as lost when another worker ends it at that moment, and more than 20
     builds of others can hide work that a dead worker left. The one of v0.6.1 also still takes a delivery after its drain has ended, and its stop can cut that: the item then stops with `publication_permit_expired`, so look at the branch.
     With one new worker this lasts only until the old one has ended, and there is less to go wrong.
2. **When the old pod is gone, set `runWorker.replicas` and the larger quota together** and deploy again. deploy/README.md, "Several run workers", has the numbers. The render refuses a quota that is too small, also with `runWorker.drainSeconds: 0`. This deploy starts
   the new run workers and leaves the one that is there alone.

The two deploys ran live from v0.6.0 on a local cluster, with nothing at work. From v0.6.1 they were not tried: what is said of its worker comes from reading the code.

- **To have fewer,** first lower `replicas`. When the pods that go are gone, lower the quota.
- **Before you go back to v0.6.1 or older,** go back to one run worker, let the work end, and wait until every other pod is gone. For v0.6.0 or older then follow "Upgrading from v0.6.0", "Work goes to a run worker with a free slot". This was not tried.
- **A worker that is drained or stops makes no new delivery,** on Kubernetes and on Docker. It gives the permit back, and the delivery is made after the next start. Before, it began one, and the stop could cut it.
  Until the drain ends (on Docker, until `spire-drain` ends with 0), a delivery is still made.
- **The chart makes a `PodDisruptionBudget`** (`policy/v1`) in the release namespace when the run worker is on. If the user of your deploy has only chosen rights, give it the right to create, read, change and delete `poddisruptionbudgets`.

**A build has the name of its host** (artyomsv/code-spire#680). Only the host that made a build now removes its disk and says that it is gone. Once the disk was dropped, any Docker host can close the build. Before, a run worker on another host could record a build as removed that was still there.
- **A second Docker host is possible now,** with two new files, `deploy/compose.shared.yml` and `deploy/compose.worker.yml`. deploy/README.md, "A second Docker host", has every step, and also the way back. It needs a firewall rule on each host before the ports are opened, or the containers of the runs reach the broker. Tried with two Docker hosts on one PC and a stand-in agent, not with two machines, WireGuard or systemd (docs/factory/SEVERAL-DOCKER-HOSTS-ACCEPTANCE.md). Without a second host you have nothing to do: no new port is open.
- **Roll the orchestrator before the run workers.** A run worker can now give work back (`RunWorkHeldElsewhere`). An older orchestrator drops that message: a check then ends at its time limit, and a build stays in the line for ever. With one host nothing is given back.
- **Run workers on different hosts can all build.** A check, a plan step or a retry goes to a host that can read the build before it, and
  waits while that host is full or away. When it still reaches a wrong host, after a rebalance for example, the run worker there gives it back and it is sent again. Tried live once, with one check that a person sent to the wrong host by hand; not with a plan step, a retry or a rebalance (docs/factory/SEVERAL-DOCKER-HOSTS-ACCEPTANCE.md).
  When you had several hosts before this update, volumes of finished builds can have stayed behind: see deploy/README.md, "Several builds at a time".
- **With Podman, set `SPIRE_RUN_HOST_ID` before this update,** also with one host. Podman gives no fixed id, and without a name the run worker refuses to start. A proxy in front of the Docker socket that refuses `/info` needs the setting too.
  deploy/README.md, "The name of the host", has the two other cases: cloned machines, and two clusters with one namespace name.
- **On Docker, stop every run worker of v0.6.1 or older on a daemon before the first one of this version starts there.** Let it drain first (deploy/README.md). The restart of the one worker of Compose does it in this order.
  The old worker does not know the new lock of a removal. So a new one beside it could remove a delivery or a check that the old one has just started: the delivery then ends as `PUBLICATION_UNKNOWN`, or the check fails for good code.
- **V12 of the run worker only adds** one column (`work_run.held_on`) and one table (`run_host`, each host whose run worker has started). The first start gives the builds that are there the name of its host, when its build lane is on and no other host is known. With one host you do nothing.
- **When you already have two hosts of one runtime,** the order counts. Set `SPIRE_RUN_BUILD_LANE=off` on all but one, and update and start those first: each names the builds that it has, and the last one then knows that it is not alone. Update the host that builds last.
  If it starts first, it takes all builds, and those of the other hosts are recorded as removed while their volumes stay. Nothing in the database can tell it that another host exists. After the last start some builds can still have no host. Nobody removes them, and the log says so:
  deploy/README.md, "The name of the host", has what to do.
- **V13 of the run worker only adds** four columns (`work_verify.ran_on`, `work_run.published_on`, `work_run.given_back_on`, `run_host.seen_at`) and the table `work_guest`: which host ran a check, which one had the last permit and which one gave it back, when a host last gave a sign of life, and which ones may have containers of a build that a build store has.
  A check of an older run worker that names no host is ended by any host of its runtime, as before. A delivery that names none, and whose publisher was started, is read by the host that has its publisher. When no host has it, it ends as `PUBLICATION_UNKNOWN`: look at the branch then. When the publisher read the disk, the host of the build ends it at its next cleanup. When it read a build store, it ends after two hours.
- **V14 of the run worker only adds** a sequence (`held_place_order`), which says which of two answers about the place of a build is the later one.
- **V184 of the orchestrator only adds** four columns (`run_worker.host`, `factory_run.held_host_order`, `work_run_effect.start_run_id` and `start_known`). The queue now sends a check, a plan step or a retry only to a host that can read the build. With one host nothing changes.
  Roll the orchestrator first (above). A worker that does not name its host gets work as before.
- **A development database that already ran V184 or V185 from the branch of this change must be made new.** Both files changed before their first release, and Flyway refuses a file that changed. A released version never had them.
- **V185 of the orchestrator only adds** two columns to `work_run_effect` and to `work_verify_effect` and a third one, `dispatched_at`, to `work_run_effect`, and makes one trigger new. No state of an effect is new, so the query of "Upgrading from v0.4.0" stays as it is.
- **`SPIRE_FACTORY_HOST_WAIT` is new** (60m; chart value `factory.hostWait`). It is how long a check or a build waits for the host that has its build, while that host takes no work and another one does. After it a check ends as "could not run", a later
  plan step asks a person, and a retry starts from the base. A delivery waits without a limit, with its reason on the item. With one host that keeps its name nothing waits for this, so you have nothing to set.
- **An older orchestrator** ignores the columns and sends this work to any host. Do not have a second host when you go back.
- **All run workers of the present host must be on this version before a second host exists.** An older one writes no host. At each cleanup (each 10 minutes) a host names the builds that its runtime lists. One of which only a volume is left is not listed, so with two hosts it can need a name by hand.
- **When you change the name of a host,** the log gives one group of statements for each other host with open work. Run only the group with a name that this same host had before, and run all seven of that group (deploy/README.md, "The name of the host"). The group of another host would give its builds to this one, and they would be recorded as removed while they are still there.
- **To go back** needs nothing in the database: an older run worker ignores the columns and the tables. On Docker, stop the new run worker before the older one starts, for the same reason as above. The older one then cleans up as before, so do not have a second host at that time. It also leaves the containers alone that `work_guest` names.
  When a host had another name before, run the statements for its name first. Then this query lists the runs whose containers can go, and says for which ones you must look for the build first:

  ```sql
  SELECT g.host, g.run_id, r.released_at IS NULL AND r.handoff_dropped_at IS NULL AS look_for_the_build FROM runworker.work_guest g JOIN runworker.work_run r USING (run_id)
  WHERE (r.released_at IS NOT NULL OR r.handoff_dropped_at IS NOT NULL OR r.held_on <> g.host)
    AND r.state <> 'publishing'
    AND NOT EXISTS (SELECT 1 FROM runworker.work_verify v WHERE v.run_id = g.run_id AND v.state = 'running');
  ```

  When `look_for_the_build` is true, run `docker volume ls --filter label=dev.codespire.runId=<run_id>` on that host first. When it lists a volume whose name ends with `-handoff`, this host made the build under another name, and the build is still on its disk: remove nothing of that run.
  Remove only containers of these runs, and only on the host that the row names: `docker ps -a --filter label=dev.codespire.runId=<run_id>`. The containers of every other run may be a build or a delivery that somebody still needs.

**A stuck work item tries again by itself** (artyomsv/code-spire#754). No migration, and nothing changes for the run worker.
- **Stop every old orchestrator before the new one starts.** An older one still refuses a new conflict with the false reason "already tried", and can write it on an item that the new one would repair.
- **Items that wait now can start a repair within minutes,** without a click: each one that was handed over after a failed repair, whose pull request has a conflict that was never merged.
  Several builds can start together. The slots of the run workers and the limits of each item hold them back. To keep an item from it, stop it before the update.
- **A land approval can appear by itself,** when a review passed or a land is clear again. It expires as every approval does, and the item then stops.
- **An item with no repairs left,** or with its time, cost or calls used up, is handed over once more, and its page offers **Raise limits**.
- **To go back to v0.6.1,** nothing is needed. The rounds and the history stay, and stuck items wait for a person again. This was not tried.

**Repairs have a count of their own** (artyomsv/code-spire#767). No migration, and nothing changes for the run worker.
- **Stop every old orchestrator before the new one starts.** An older one drops the count of the repairs and the repairs that an admin gave, and counts a repair as a build again.
- **"Maximum runs per item" in a profile now counts the builds of the plan only,** and its name on the page is "Maximum builds of the plan". Each item can start 15 repairs of its pull request beside them, so an item can start more builds than before. Its time, cost and calls
  still limit both together. If you raised the number only to leave room for repairs, you can lower it in a new version of the profile. 0 still stops every build.
- **Items that are under way** keep the builds that they used, their earlier repairs included, and get 15 repairs in addition.
- **An item that waits for another reason,** for example for checks that a repair left, may start one repair by itself when its pull request gets a new conflict (see the note above on stuck items), also when its builds were used up before the update.
- **An item that stopped at a limit does not go on by itself.** When a review or a land waits because the builds were used up, choose **Raise limits**: the panel says that the limits already allow the item to go on, and
  you confirm it. **Recheck** (at review) or **Retry land** (at land) works too. When a repair had started and then stopped at the limit, the item is at no limit any more, so only Recheck or Retry land is there.
- **Reload the dashboard after the update.** A page that was open before it does not know the repairs, and its raise is refused with `limits_changed`.
- **To go back to v0.6.1** loses the count and the granted repairs in the same way, so an item can stop earlier than you expect. Nothing runs without a limit. This was not tried.

## Upgrading from v0.7.0

If you come from an older version, follow the sections above too.

- **Stop every old orchestrator before the new one starts.** The chart does not do this by itself. An old one does not know the new marks of a send, a Stop and a restart. Let the factory work end first, with the query of "Upgrading from v0.4.0", and make a backup of the database.
- **V186 to V193 of the orchestrator** add columns, one table, indexes and triggers. V186 also marks a land in the state `checking` or `waiting_checks` when a merge was already sent for it. A land in any other state gets no mark. V192 allows one more state of an attempt. The run worker has no migration.
- **`SPIRE_REVIEW_CLOSED_CHECK_INTERVAL` is new** (1h; `off` stops it). You have nothing to set.
- **A check starts by itself** about 3 minutes after the start and then each hour. It reads the list of open pull requests of each GitHub repository. A stored review ends only when that list was read completely and GitHub then says that its pull request is merged or closed. A repository with more than 3,000 open pull requests is left out. The first passes can end many old reviews.
- **Reload the dashboard after the update.** Resume of a suspended item now needs a choice, and an old page does not send one.
- **A build that was suspended before the update, and has no pull request yet,** can be continued only when its step can start from the prepared base. A step that needs an earlier checkpoint is refused with `checkpoint_unconfirmed`. An item with a delivered pull request, at review or at land, does not have this limit.
- **An item that was suspended while its build was checked** (`verify`) cannot be continued. With a generated plan it can go back to the plan or start over. During delivery no choice is possible.
- **To go back to v0.7.0,** let the work end, and finish each restart that has begun: `work_restart_close` may have only rows with the state `applied`. Then set `QUARKUS_FLYWAY_IGNORE_FUTURE_MIGRATIONS=true` on the old orchestrator (chart: `orchestrator.extraEnv`).
  Without it that version refuses to start on the newer database: Quarkus turns off the rule of Flyway that lets newer migrations pass. Never use the repair setting of Flyway. An item that you stopped before its preparation can start again there, so remove its factory label first. This comes from reading the code and was not tried.
- **The same setting is needed for each older way back in this file that crosses a migration,** on the service that owns the migration, also where a section says that nothing is needed in the database.

## Upgrading from v0.8.1

If you come from an older version, follow the sections above too. For the database, one update does all.

- **Let the factory work end first,** with the query of "Upgrading from v0.4.0", and make a backup of the database. This matters for a delivery: when the permit of a review repair was made by the old version and no run worker took it, the new orchestrator neither sends it again nor ends it. The item then stays in delivery until you stop it.
- **This must print 0 before the update,** or V196 refuses and the orchestrator does not start. No normal way to such a row is known. If it prints more, do not change the rows; ask first.

  ```sql
  SELECT count(*) FROM orchestrator.work_review_fix
   WHERE superseded AND (state <> 'handed' OR fixed_head IS NOT NULL);
  ```

- **Stop every old orchestrator and every old run worker before the new ones start.** Then update the orchestrator, the run worker and the publisher image together. An old publisher does not know the new read of the branch, so after a lost answer a delivery would stay open.
- **Migrations:** V194 to V198 of the orchestrator add columns, one table, an index, triggers and rules. V15 of the run worker adds columns, an index and the state `parked`. There is no new setting.
- **A build that was held before the update** can still be used. It pushes with the publisher image of its own time, so its push is not tried again after an internal error of the forge.
- **Reload the dashboard after the update.** An old tab counts All wrong on the Work items page, and an open resume dialog is refused once.
- **To go back to v0.8.1,** let the work end. Clear each kept repair with Push again, Recheck or Stop, and wait for the run worker. Each of these must print 0:

  ```sql
  SELECT count(*) FROM runworker.work_run WHERE state = 'parked';
  SELECT count(*) FROM orchestrator.work_delivery_effect WHERE parked_available;
  SELECT count(*) FROM orchestrator.work_delivery_effect e
    JOIN orchestrator.work_item i ON i.id = e.work_item_id
   WHERE e.state IN ('pending', 'publishing', 'pushed')
      OR (e.state = 'proposing' AND i.workflow_status NOT IN ('suspended', 'retired'));
  SELECT count(*) FROM orchestrator.work_item
   WHERE reason IN ('review_fix_forge_refused', 'review_fix_publication_failed', 'review_fix_push_again')
     AND workflow_status NOT IN ('completed', 'stopped', 'retired');
  ```

  Then stop both new services and set `QUARKUS_FLYWAY_IGNORE_FUTURE_MIGRATIONS=true` on the old orchestrator **and** on the old run worker (chart: `orchestrator.extraEnv` and `runWorker.extraEnv`), because both databases are newer. v0.8.1 does not know a kept repair: it would never push or remove it. This comes from reading the code and was not tried.

## Upgrading from v0.9.0

If you come from an older version, follow the sections above too.

- **Stop every old orchestrator and update the review worker together with the orchestrator.** An old review worker sends a large review as before, so the restarts below would be paid and refused again. The gateway, the run worker and the publisher have no change that needs an order. Make a backup of the database first.
- **Migrations:** V199 and V200 of the orchestrator add three columns and one table. The run worker has no migration.
- **Stuck large reviews are reviewed again, and each new review costs money.** At each start the orchestrator schedules one restart for a review that used up its tries on a refusal of GitHub for its limits in the last 7 days, when that round has no restart yet, also no cancelled one. If GitHub refuses again, more restarts can follow within the limits of the setting. This query counts the reviews that can get a first restart. It can count too many, because the cause is encrypted. A closed or archived pull request is dropped only when its restart is due. To prevent the restarts, switch off automatic restart of failed reviews before the update.

  ```sql
  SELECT count(*) FROM orchestrator.review_status s
   WHERE s.status = 'failed' AND s.error_detail IS NOT NULL AND s.run_round > 0
     AND s.note LIKE 'Failed at post-comments after %'
     AND EXISTS (SELECT 1 FROM orchestrator.event_log e WHERE e.stream_id = s.review_id
       AND e.event_type = 'ReviewFailedTerminally' AND e.recorded_at > now() - interval '7 days')
     AND NOT EXISTS (SELECT 1 FROM orchestrator.review_restart r
       WHERE r.review_id = s.review_id AND r.round >= s.run_round);
  ```

- **Give the token of each factory account on GitHub the permission Actions: Read and write,** if failed checks are to run again by themselves. Without it a person is asked, as before.
- **There is no new setting.** A `SPIRE_KAFKA_ACK_MAX_AGE_MS` of the review worker that you set yourself must be above 1020000, or that service refuses to start.
- **The pull requests of completed work items are read from GitHub after the update,** at most 5 in a pass for each orchestrator, with a pass every 2 minutes by default (`spire.work-pr-state-interval`). The reads of an item end when its pull request is merged and its title is stored.
- **To go back to v0.9.0,** let the work end. Each of these must print 0:

  ```sql
  SELECT count(*) FROM orchestrator.work_item WHERE workflow_status = 'awaiting_input'
    AND reason IN ('review_fix_checks_rerun_refused', 'review_fix_checks_not_restarted');
  SELECT count(*) FROM orchestrator.review_restart r JOIN orchestrator.review_status s USING (review_id)
   WHERE r.state IN ('scheduled', 'starting') AND (s.note LIKE 'Failed at post-refused%' OR s.note LIKE 'Failed at post-comments after %');
  SELECT count(*) FROM orchestrator.review_post_pending p JOIN orchestrator.review_status s USING (review_id)
   WHERE s.status = 'reviewing';
  ```

  Then stop the new orchestrator and the new review worker, and set `QUARKUS_FLYWAY_IGNORE_FUTURE_MIGRATIONS=true` on the old orchestrator (chart: `orchestrator.extraEnv`). The run worker does not need it. This comes from reading the code and was not tried.

## Upgrading from v0.9.1

If you come from an older version, follow the sections above too.

- **There is no migration and no new setting.** Update the orchestrator first, then the review worker. The gateway and the run worker have no change that needs an order.
- **It is better to let running reviews end before the update.** A message of v0.9.1 does not name its round, so it is taken as the current one.
- **Scripts that read `GET /api/work-items` or the search:** `events`, `people` and `operators` of a row are empty now, and `land`, `pullRequest`, `refusalDecision` and `pushes` are null. Read them from the item itself.
- **Reload an open dashboard once.** A browser that kept the page before this update can need it too.
- **To go back to v0.9.1,** let running reviews end, then update the review worker first and the orchestrator after it. No setting and no query is needed. This comes from reading the code and was not tried.

## Upgrading from v0.9.2

If you come from an older version, follow the sections above too.

- **Stop the old orchestrator and the old review worker before a new one starts.** A plain rolling update runs an old and a new orchestrator side by side for a moment. A post that the old one holds then is unknown to the new one, and its review can stay at "reviewing" until a person asks for a paid Re-run. An old orchestrator also drops the report of a posted part, so a large review stops after its first part.
- **Let running reviews end first.** This must print 0. A review that waits for its checks may stay.

  ```sql
  SELECT count(*) FROM orchestrator.review_status WHERE lower(status) IN ('received', 'reviewing') AND archived_at IS NULL;
  ```

  A row of `review_post_pending` may stay when this is 0: it belongs to a review that ended. The new version removes it for a cancelled or superseded review and for a closed pull request. Other rows can stay.
  Then scale the orchestrator and the review worker to 0, and start both in the new version. The gateway may stay up: its messages wait in the broker. The gateway and the run worker have no change that needs an order.
- **Migrations:** V201 to V204 of the orchestrator and V7 of the review worker. The run worker has none. Make a backup of the database first. There is no new setting.
- **A post that was still open gets its next try after 2 minutes.** It never pays for a new review. A review that already failed stays failed and has no **Retry posting**, because v0.9.2 did not keep it.
- **A review that GitHub refuses for its limits is not restarted by itself any more.** It ends as failed, keeps its text and waits for **Retry posting**.
- **The new agent images are part of the update.** If you name the agent images yourself (`SPIRE_FACTORY_AGENT_IMAGE_CLAUDE_CODE`, the chart's `factory.agentImages`), name the new version there too. The model catalog reaches an install before the images do: until then choose a thinking level for Claude Opus 5.6 and Claude Sonnet 5.6 on Claude Code, or the review runs at `high` while the screen shows `medium`.
- **To go back to v0.9.2,** let running reviews end, until the query above prints 0. The kept reviews of failed posts stay in `review_post_pending`; v0.9.2 has no **Retry posting** for them. Stop the orchestrator and the review worker, put the agent images back, and start both in v0.9.2 with `QUARKUS_FLYWAY_IGNORE_FUTURE_MIGRATIONS=true` (chart: `orchestrator.extraEnv` and `worker.extraEnv`). v0.9.2 cannot read a review on which somebody used **Retry posting**, so its pull request is not reviewed any more. This query counts them:

  ```sql
  SELECT count(DISTINCT stream_id) FROM orchestrator.event_log WHERE event_type = 'ReviewPostingResumed';
  ```

  The way back comes from reading the code and was not tried.

## Upgrading from v0.9.3

If you come from an older version, follow the sections above too.

- **Stop the old orchestrator before a new one starts,** then update the run worker and the review worker. The gateway has no change that needs an order. An old orchestrator beside a new one can still store a failed message in plain text, and its repairs of a conflict fail.
- **Migrations:** V205 to V217 of the orchestrator. The other services have none. Make a backup of the database first. There is no new setting that you must set.
- **Keep the encryption keyset.** The first start encrypts the stored failed messages before it takes work. If that fails, the orchestrator does not start; correct the cause and start it again. Then this must print 0:

  ```sql
  SELECT count(*) FROM orchestrator.dlq_entry WHERE payload_encrypted IS FALSE;
  ```

- **Old work items can end by themselves.** The first new scan is a full one. It ends an idle item whose ticket is closed, when nothing runs for it and each of its pull requests was closed without a merge. An item can need a later scan, for example when it has many pull requests or when GitHub does not answer. Its open decisions go, and a build that waited is removed after `SPIRE_RUN_HELD_RETENTION` (0 keeps it). This query lists the items it can look at. To keep one, open its ticket again first:

  ```sql
  SELECT id, phase, workflow_status, reason FROM orchestrator.work_item
   WHERE workflow_status IN ('awaiting_input', 'waiting_approval', 'suspended', 'stopped', 'failed', 'capability_unavailable');
  ```

- **A failed commit status with a description can start a paid repair** in a repository with automatic review, also a coverage report. Where that is not wanted, choose "Wait for required checks" and make sure that the branch has required checks on GitHub: without any, all checks count.
- **To go back to v0.9.3,** let the work end and replay or discard each pending failed message first: v0.9.3 would send the encrypted text. While the new version still runs, this query must list nothing. Let such an item end or stop it: v0.9.3 can open its land approval without a look at the checks.

  ```sql
  SELECT id FROM orchestrator.work_item WHERE workflow_status = 'active' AND reason = 'review_waiting_for_checks';
  ```

  Then stop the orchestrator, set `QUARKUS_FLYWAY_IGNORE_FUTURE_MIGRATIONS=true` on it (chart: `orchestrator.extraEnv`), and run this before v0.9.3 starts, or its repairs of a conflict fail:

  ```sql
  ALTER TABLE orchestrator.work_review_fix DROP CONSTRAINT work_review_fix_conflict_target;
  ```

  v0.9.3 does not act on these items; a person must continue them:

  ```sql
  SELECT id, phase, reason FROM orchestrator.work_item WHERE reason IN ('draft_retry_pending', 'review_fix_checks_external');
  ```

  Write down the answer of `SELECT now();` in this database just before v0.9.3 starts. Before the next update from there, stop v0.9.3, set the column that it does not write for each
  repair it made with a merge of the base, and put the constraint back. Put the time that you wrote down in place of the example:

  ```sql
  UPDATE orchestrator.work_review_fix SET repairs_conflict = TRUE
   WHERE base_tip IS NOT NULL AND created_at >= '1970-01-01 00:00:00+00';
  ALTER TABLE orchestrator.work_review_fix ADD CONSTRAINT work_review_fix_conflict_target CHECK (
    (NOT repairs_conflict OR base_tip IS NOT NULL) AND (target_kind <> 'conflict' OR repairs_conflict));
  ```

  The way back comes from reading the code and was not tried.

## Upgrading from v0.9.4

If you come from an older version, follow the sections above too.

- **Stop the old orchestrator, start the new one, then update the run worker** together with the model proxy image. The gateway and the review worker have no change that needs an order. An old run worker never restarts a review after a refusal of the safety filter.
- **Migrations:** V218 to V224 of the orchestrator and V16 of the run worker. Make a backup of the database first. There is no new setting that you must set.
- **If you saved a CI log limit (Settings → General), clear it.** It counted from the end of a log and now counts from the start, so a small one can miss the error. This shows it:

  ```sql
  SELECT value FROM orchestrator.app_setting WHERE key = 'factory.check-log-limit-kib';
  ```

- **Some work items can complete by themselves:** a scan completes an idle item when its ticket is closed, each of its pull requests was merged or closed, and no work of it is open. This lists the items that a scan looks at again:

  ```sql
  SELECT w.id, w.phase, w.workflow_status, w.reason
    FROM orchestrator.work_closure_recheck r
    JOIN orchestrator.work_item w ON w.id = r.work_item_id AND w.generation = r.generation
   WHERE w.workflow_status NOT IN ('completed', 'retired', 'not_eligible', 'ignored');
  ```

- **Pick tools for a check only when every service is new.** "Tools of each check in the build setup" below has the order and the hosts that the run worker must reach.
- **To go back to v0.9.4,** follow "Before a rollback" in that section first, if somebody ever saved a tool. An item whose newest event has the result `check_image_unavailable` can break the whole list of work items in v0.9.4. Without tools there is nothing to change in the database. Let the work end, stop the orchestrator and the run worker, and start both in v0.9.4 with `QUARKUS_FLYWAY_IGNORE_FUTURE_MIGRATIONS=true` (chart: `orchestrator.extraEnv` and `runWorker.extraEnv`). A CI log limit counts from the end again then, and one above 4096 is not used. The way back comes from reading the code and was not tried.

## `/fix` as a repository setting (artyomsv/code-spire#625)

Until now two variables of the orchestrator named the harness and the model of every `/fix`, and only an API key could pay. A repository
that built on a subscription seat could not use `/fix` on that seat, and nothing on a screen said whether `/fix` was configured.
`/fix` is now on or off for each repository (V169) and runs on its build setup. `FixRunDispatcher` asks `RunFunding`, the rules a build, a draft
and a harness review ask, so there is no second list of refusals for money.
- The order of the refusals changed: the switch and the build setup, then the pull request, then caps and keys. Before, a reached
  cap was said for a pull request that was merged already.
- `FixReadiness` answers whether a `/fix` could run without picking a key, because a pick uses a key's turn. It leaves out what
  passes by itself: resting seats and keys, spent budgets and caps.
- The review found that the switch and the build setup were two reads, so a dispatch could join two moments, and that a missing reviewer
  account and Observe mode were not said although each refuses every command. `FixSetups` reads all of it in one statement now, and the
  tab, the bell and the dispatch use that one read.
- A save of the switch is answered also when the check of what is missing fails (`checked` is false). Before, a committed save gave a 500.
- Not live-proven (docs/UNVERIFIED.md, "`/fix` as a repository setting").

## 2026-12-24 — A Re-run gets every try, and the worker looks for a review whose post was not confirmed

See artyomsv/code-spire#727, seen on artyomsv/code-spire#720. A review used its 10 tries, and a person's Re-run took that count
over. The post of the Re-run's review lasted longer than the 10 seconds that every GitHub request had. GitHub had
saved the review with its 56 inline comments, but the answer was lost, no try was left, and the round failed.

- A Re-run sets `review_status.attempt` to 1. Charges are keyed by the commit and the run number, never by the
  attempt, so the first run's charges and the Re-run's stay apart.
- After a post that the forge did not confirm, the worker looks for the review by its run marker in the same command
  (`UncertainPost`). A review it finds completes the round (one exception is below), and no second one is
  posted. A look that fails is never read as "no review". For that reason a look-up of the bot's login that may work later, or that answers without a login,
  fails the look too. When GitHub refuses it for good (401, 403 without a rate limit, 404), the login stays unknown, no
  review can be found, and the next try posts another one, as before.
- A review that GitHub shows only after the last look still fails the round when no try is left.
- A review that GitHub confirmed, or that the worker's own mark names, is kept when its comments cannot be read or are not
  listed yet, after the same looks. Its findings are then listed in its body as not posted inline. When that update of the
  body fails too, the round still completes. The try fails only when the worker does not know that the review was sent with
  its comments, because then a finding may be nowhere on the pull request.
- The reads that look for a review accept an answer from the configured GitHub address only, never from another host that it
  redirects to.
- The failure that is reported after a look holds the kind of the fault and its HTTP status, never a part of GitHub's answer.
- The worker keeps whether a review was sent with its comments or as a body only (`ReviewForm`). Before, a review
  without visible comments was always read as body-only, and its comments were posted again one by one.
- The post of a review may take 60 seconds, and all pages of one look at the reviews together 60 seconds. The ack budget
  of the review worker counts the longer of its two kinds of command: the one with model calls, or the post of a review,
  for which it allows 780 seconds.

This is recovery for a review that is posted in one request. The parts of a large review, a smaller post after a
refusal and "Retry posting" are artyomsv/code-spire#721.

**Upgrading.** No migration, and any order of the services is safe. Stop the old review worker before the new one starts: it does
not know the slot `REVIEW_FORM`, and when it takes over a half-finished post it reports that slot as a comment thread. With the default settings there is nothing to set. The review worker
now refuses to start when `SPIRE_KAFKA_ACK_MAX_AGE_MS` is 780000 or less. Before, a `SPIRE_LLM_TIMEOUT_SECONDS` below 240
allowed such a value.

## 2026-12-23 — Review repair publication refusals

The publisher classifies a refused push before discarding forge diagnostics. The reported internal
error is a possible temporary fault. Its cause remains unconfirmed.
Held publication preserves the cause and paid usage. Delivery hands a refused review repair to the
operator on the reviewed execution. The item and round explain the refusal without recording a stop.

Review-fix permits now identify the repair explicitly. The publisher can retry the same gated
commit twice within that permit and checks the reviewed head again in the Git update. A refused
write may already have landed. The worker keeps uncertain claims for read-only recovery, and
delivery accepts confirmed pushes after expiry. Kubernetes distinguishes explicit revocation
from the watchdog sweep that preserves a publisher for observation.

A confirmed internal refusal now ends the review delivery attempt while keeping the paid build.
The worker persists its notification with the parked state and rechecks storage on recovery.
The orchestrator hands the item over once and keeps Stop available. Lost storage withdraws the
publication opportunity even when an older notification arrives afterward.

Administrators can now choose Push again for a retained review repair. The command binds the
item revision, generation, round and spent permit. It issues a new delivery on the same run
and resumes review on success. The dashboard follows availability through work-item changes.

Explicit Recheck can now replace a parked review repair or one refused by the push gate.
V162 preserves the old rounds and charges while allowing one current round per reviewed head. V194 and V195 record
whether a kept repair is available and notify the screens. V196 requires that a replaced round was handed over with nothing
pushed. V15 of the run worker adds the state `parked`. The build itself stays with the runtime or in the build store.
The new attempt can repair a newly detected conflict even if the earlier run targeted findings.

Recheck recognizes both the reported `fatal error in commit_refs_rules` and the internal-error
variant in stored 0.3.6 failures that left a repair marked
as stopped. It checks the historical run, permit and rejection against the branch before
superseding the round. The original item keeps its history and charges.
The coordinator repeats a delivery until the worker confirms its claim. V197 records which
attempt the worker proved unpublished, including a permit that expired before acceptance. Run details hide
the remote diagnostic. Live verification on artyomsv/code-spire#648 remains pending.

## 2026-12-23 — Resume suspended work or restart from the configured base

Added an administrator read for suspended items after the four-step delivery of artyomsv/code-spire#645.
It separates the prepared and configured bases from the delivered head, checks current evidence and
estimates build costs from cumulative usage and the step cursor. Recheck and resume now requires a
deliberate choice and a note bound to that preview. Continue at delivered review keeps the generation,
drafts, completed steps, pull request and build count while asking for a fresh round on the verified
branch head. When the policy asks for approval of a review, a new review decision opens first. Before publication, Continue can also retry the interrupted build from its validated
checkpoint or prepared base. A superseded build can still report usage once without completing the step.
Continue during a delivered review or land fix now reuses the original request and targets. It queues
one retry at the observed branch tip and requires the same tip for publication on the existing pull
request. Continue at land opens a new decision on the current head even under automatic policy.
A changed head goes through fresh review and needs passing forge checks. Approval and dispatch
both recheck the head. Neither continuation path spends a build to request review or approval.
Before publication, an administrator can now confirm a return to plan approval during a generated
build. The new generation keeps the approved texts and cumulative usage, releases the old checkpoints
and waits for a mandatory decision on the configured base. Start over can instead discard the old
drafts and approvals and write a new specification and plan from the current ticket. Drafting uses
no build runs. The new plan must fit the remaining budget.

V191 records the restart choice, operator, encrypted note, old pull request, branches, observed head
and closure outcome. A suspended generated item at review or land can now restart after confirmed
closure. Recovery reads that same pull request. It never sends a second close or deletes a branch.

The regression behind this change followed delivery of artyomsv/code-spire#652. Returning
to plan approval would have repeated four completed builds. The automated matrix covers
three choices at review, a delivered fix build and land, each with the original head and a
human push. Four cases preserve the suspension because a fix holds the pull request.
The [live review check](factory/AUTONOMY.md#live-verification-of-continue-at-review) remains pending.

### Draining restart requests after V191

On V191 or later, stop submitting restart commands and run this additional check alongside the
v0.4.0 drain query. Earlier schemas have no closure table. Wait for active requests to return.
A crash can leave a sending row. Check the original pull request and reconcile in **Recheck and
resume** before the upgrade. Uncertain and closed rows wait for an administrator and survive
an upgrade. Retain the reservation table when restoring the database.

```sql
SET search_path TO orchestrator;
SELECT 'restart closes' AS what, count(*) FROM work_restart_close WHERE state = 'sending';
```

## Work-item subscription prices

Both work-item GETs return a display-only `costs` object. Its `costMillicents` is the known API subtotal,
`seatCost` carries the Reviews payer counts, missing-price counts and subscription subtotal, and `runs`
lists each associated run by start time and ID with its kind, cost and list price. The orchestrator reads
one page of run charges together, including specification, plan and retry runs across generations.
Archived and review charges are excluded. Workflow progress and limits still use recorded usage.
If a terminal run or a build awaiting delivery has no charge, the item counts one unpriced call
for the recorded payer. Pending dispatches, review runs and failures known to precede the agent
do not add a missing call.
V164 queues run and charge changes durably. After commit, the publisher locks the affected runs to
identify their current owners and notifies the existing change feed. Reassignments queue both owners.
If publication fails, the changes stay queued for retry and the recorded spend remains committed.

The list and detail share the Reviews cost formatting. Each shows real API spend above the blue
subscription price when both apply. Each payer has its own missing-price count and tooltip. The
workflow warning for unknown usage remains visible even when a subscription price is known.

Run history on the detail page links each run ID and shows its kind and individual price using the
Runs display rules. It includes earlier attempts while the Build step keeps its current dispatches.
A work-item notice refreshes the run rows and totals together from the same detail response.

- **Review posting recovery (V201, 2026-12-24).** The saga saves the credential-free command before
  dispatch, and tracks posting independently of the ciphertext. A terminal posting failure retains
  the encrypted result. The scheduler claims the original run, checks the decrypted destination and
  stops with an explanation if recovery is impossible. A same-head replacement retires its predecessor.
  Historical failures stay stopped. Live verification remains pending.

- **Native review recovery (review worker V7, 2026-12-24).** The worker checkpoints the intended
  review before submission and reconciles uncertain writes against the forge. Missing threads used to
  trigger a second copy of a finding. They now delay completion. The orchestrator commits thread
  references, the review snapshot, the aggregate append and hold retirement in one transaction.
  A delayed completion cannot finish the next run. Live verification remains pending.

- **Paced GitHub reviews (V202, 2026-12-24).** Each request carries at most 50 anchor groups,
  highest severity first. The worker saves the remaining parts and a one-minute deadline.
  The scheduler resumes with current credentials after a restart. The round stays open until
  every part settles, then records the primary verdict and all inline threads together.
  Verification on a live pull request with more than 80 findings remains pending.

- **Smaller retries after content refusals (2026-12-24).** Repeating the same review after a
  content creation limit could exhaust every attempt. The worker now records a smaller plan
  before reporting the refusal. The scheduler honors provider delays beyond the backoff cap
  and retains the deadline when automatic retries stop. The cause and exact threshold of the
  refusals on artyomsv/code-spire#720 remain unverified.

- **Review posting on work items (V203, 2026-12-24).** The Review step distinguishes a pause
  between parts, a content creation limit and a retry after another error. A changed deadline
  refreshes the page even when the workflow revision stays the same. Failed posts report whether
  the saved review is readable and hide the internal minimum retry time.

- **Manual posting recovery (2026-12-24).** Administrators can retry a failed post from the
  review page. The failure revision fences concurrent clicks. The original round retains
  accepted parts, reduced submissions and provider waits, including after harness reviews.
  A missing or unreadable saved post explains why recovery is unavailable. Re-run still
  starts a new paid review. Live large-review and recovery evidence remains pending.

### 2026-12-24 — Java failures in long CI logs

The default check repair scan grew from 256 to 4096 KiB per failed job. The smaller tail missed Java failures
420 KiB from the end of a 792 KiB log and more than 1 MiB from the end of a 3261 KiB log. Saved limits still
apply. Clearing the field in Settings → General restores the new default on the next read. The 16 MiB download
ceiling and failed-step filtering are unchanged.

### 2026-12-24 — Verify related Actions jobs

Added a read-only reviewer capability to identify current failed jobs in the same workflow run.
It keeps the check-run, job and workflow run IDs separate and rejects a stale original after a rerun.
The gate, landing decisions and repair dispatch are unchanged.

### 2026-12-24 — Use related failures in required-check repairs

A required summary that reports only an exit code can now start one repair with safe diagnostics from
verified failed jobs in the same run. The gate still owns the blocking numbers. Direct and related
reads share the same deadline, job budget and log size notice.

### 2026-12-24 — Group verified summaries in all-checks repairs

GitHub Actions repairs can omit a result-only job when all its failing dependencies already have
actionable blocking targets. The adapter checks the workflow at the reviewed head and the current
run's failed step and job results. Uncertain mappings keep the summary. Gate counts and landing
rules stay unchanged. Repair reports use the retained targets' numbers.

### Explicit Recheck after an unresolved check

A completed checks-left build now permits one new decision on the same reviewed head when a person
selects Recheck and resume. The existing V162 index keeps the old round current until fresh evidence
supports a new batch. The review start records the consumed revision, round and a digest of the review
run token. The decision checks the encrypted readiness report against the saved LEFT numbers and locks
the worker run and hold again after the provider reads. The original checkpoint never gets a delivery
permit. Both rounds remain in history and share the item's allowance. No migration is required.
A `/fix` that never started in 30 minutes does not use the Recheck up: the new batch takes its place. A `/fix` that runs
is waited for first (artyomsv/code-spire#678).

## 2026-12-24 — Commands on the ticket

The ticket channel stopped the work of the people who used it (artyomsv/code-spire#621, artyomsv/code-spire#614). It accepted only the
complete command, which stood on the dashboard alone. Everything else was a takeover: `/approve` without its values, a command
with an old digest, `/fix`, and a question. A comment even suspended an item that the factory had never started.

Now a comment on a ticket changes nothing unless it is a command that answers the open decision. The word alone answers the one open
decision when the comment is more than 30 seconds newer than it. The comments with a specification, a plan and a preparation end with the complete
commands. A refused command gets one reply with the reason and the right command, unless only some people can read its comment. On the pull request, a command of
a person with push access is no takeover either (the `/fix` list decides `/fix` only), and `/approve` there gets its reply on the ticket when the ticket is in the same GitHub repository. V175 adds the `reply` class to
the tracker outbox and the id of the answered comment. The tracker is asked about that comment just before the reply is posted, and a
comment that is restricted or deleted by then gets none. A specification, plan, reply or post-merge comment, or a ticket close on GitHub or GitLab, is tried again when the reads before the write
failed or took too long: earlier it stayed uncertain and was never sent. A preparation comment is refused when the ticket still cannot be read at the
next try, and a Jira transition stays uncertain. Nothing was tried live ([UNVERIFIED.md](UNVERIFIED.md), "Commands on the ticket").

## 2026-12-23 — Factory activity sender attribution

The review on artyomsv/code-spire#652 exposed a gap in factory activity delivery. A submitted review,
an inline comment and a conversation comment could all arrive as `comment` with only a numeric sender id.
Verified GitHub deliveries now carry the root sender's bot classification, optional login and a controlled
action description alongside that id.

A scanning app can now review or comment on a linked factory pull request without suspending the
item. The same rule covers branch pushes and pull request edits and updates. After special routes,
the locked takeover decision records an ignored bot delivery once and leaves gates and reservations
intact unless a live check after an external bot push confirms that the active review branch
moved. In that case the factory keeps the reviewed commit and hands the item to the operator.
People still trigger takeover and require operator resume. Authorization, live approval checks,
merge attribution and close handling remain separate. External comments supply no fix targets and
check reporting is unchanged. Live verification is pending in [UNVERIFIED.md](UNVERIFIED.md).

The takeover decision now saves the sender login and action alongside the stable actor ID and
observed head. Later SCM deliveries during the suspension get receipts without replacing the cause.
The dashboard shows that cause and the publication warning beside **Recheck and resume**, including
after reload. Older decisions keep their recorded ID and note.

## 2026-12-24 — Items the factory prepares by itself

"Needs you" on Work items counted every item at `awaiting_input`, also one whose next step the factory takes by itself, so its
banner came and went with no decision to make (artyomsv/code-spire#613). `GET /api/work-items` now has a status that is no workflow
status: `preparing`. It holds a ticket to copy, a specification to write, and a plan to write after the profile approved the
specification. **For a caller of the API:** `status=awaiting_input` no longer returns these items, and `counts` has them under
`preparing`. `workflowStatus` did not change; each row and the detail say the same in `preparing`.

A recorded failure of the present generation puts the item back under `awaiting_input`, with the reason in `preparationHealth`. A
wait for a tracker's rate limit is no failure: the item stays `preparing` and `preparationHealth` has `attempts` 0. Both
come from one database snapshot. The draft sweep now records an unexpected fault too, as the copy sweep did; without that row a
broken item would read as prepared for ever. An open gate is never `preparing`, also under `auto`.

The banner lists each ticket with its number, repository and quoted title, and the action as a button of its own. It names every
item that waits for input, with **View item** where the list has no better action.

Not live-proven: [UNVERIFIED.md](UNVERIFIED.md), "Items the factory prepares by itself".

## 2026-12-24 — The review on the work item page

A person who followed a work item had to leave it to learn what its review said (artyomsv/code-spire#624). The item page
now opens the pull request of the current attempt, and its Review step shows the newest review: the verdict, the round, what
blocks approval, and each finding with its state. `GET /api/work-items/{id}/review` reads this from the review at each request,
in one database snapshot. No finding is copied into the item's events, because it may quote source. The work-item feed and
the reviews feed both re-read it, and a posted commit and a posted verdict now notify the reviews feed.

The review of the pull request found an older defect that the new list made visible. The shared reader of the reconciliation
asked an immutable empty set whether it contains a null thread, which throws, and the fault was read as an empty list. So one
judged finding without a thread hid every carried open finding from the list, the verdict and the land gate. The reader now checks for
the thread first. The same review showed that damaged findings read as "no open findings": `ReviewEvidence`, taken from the
factory's own check, now makes the page say that they cannot be read. Live verification is pending in [UNVERIFIED.md](UNVERIFIED.md).

## 2026-12-24 — A run's failure in words and in parts

A failed run showed its cause code and one joined line with the vendor's message, the session and the request in it
(artyomsv/code-spire#626). The harness modules now hand over those parts on their own, the run worker removes credentials
from each and adds whether anything was pushed, and `RunFailed.facts` carries them to `factory_run.failure_facts` (V178).
The run page and the review page share one body: a title, the vendor's words with a safe link, identifiers to copy, and a
line on what was pushed and charged. Failure texts of a review or a reply on a harness use the same titles. Traps: a
publisher beside its agent said nothing when there was no commit, so silence had to be told apart from a lost log; and a
push whose connection failed may have arrived, so it is "not known". A publisher that failed on its second bundle had
pushed the first, so its `failed` line now says `pushedBefore`. A vendor's message holds more than the run's own
credentials, so its shapes are looked for too, before any cut. A seat with a line that has no amount is "not known" and
not "no tokens were billed". Twenty replies in a review once hid its run, so the runs list now takes several kinds. Open
points are in [UNVERIFIED.md](UNVERIFIED.md).

## 2026-12-24 — A search on the Work items list

An item among hundreds could be found only by going through the pages (artyomsv/code-spire#644). The list now has a search field. The server looks in the
ticket number, the stored title and the names of the ticket's labels, of every item that the status and repository filters select, not only on the page.
The words are in the dashboard's address (`?q=`), as on Reviews, and the filter counts ignore them there and here.

Titles and labels are encrypted, so the orchestrator decrypts them in memory for each search.
They come through the reader that the screens use, so a title that is hidden because the tracker refuses access cannot be guessed word by word.
The cost at 600 and at 10,000 items is in [DATA-MODEL.md](DATA-MODEL.md).

What the first review changed:

- **The labels came from the item's newest event,** which has only those that a policy maps, and a damaged event could stop the search. V180 now keeps the names of all labels,
  encrypted, with the title and by its rules.
- **The words were in the query of a request.** The access log can leave a query out, but the error log of nginx cannot. They are now in the body of
  `POST /api/work-items/search`, so no log on the way has them.
- **One item with a damaged history stopped a search** that brought it onto the page. It is now shown by its row, with that reason. The second review
  found that an event which can be read and lacks a field still stopped it, so the row now also stands in when the view cannot be made.
- **A slow read could show again what a newer refusal had hidden** (second review). A read counts by when it began now, and so does a refusal.
- **Two flags and one time could not say who may see a title** (third review). A repository that came back showed the stored labels of a ticket that the account could no longer read; a refusal that was noted
  during a newer good read hid what that read saw; and opening an item's page could discard new labels. One rule replaces them: a title and its labels are shown when the account has seen the ticket after every
  refusal (ADR-043). The stored values have times of their own.
- **A search holds a connection while it decrypts,** and a change notice repeats it for every open screen. Four run at a time; one more waits without a connection, then gets a 503.
- **The search box lost words** that were typed back right after a button had dropped them, and the pager could turn a page of the earlier words.

**Upgrading** (orchestrator V180 runs at start, nothing to set): an existing item is found by its labels after the next full scan of its source. That is the first scan when V179
arrives with the same update, and otherwise at most about six hours later. The labels of closed GitHub tickets come later ([UNVERIFIED.md](UNVERIFIED.md)). After the tracker refused a
repository, a ticket shows its number until a list names it, which is the next full scan for an open one that did not change, or until its turn comes, 3 in each round.

**Merge order.** V175, V178 and V179 are on master. V180 comes after them, and Flyway runs without out-of-order: a change that merges after this one takes a number above V180.
No migration on master has the number V176 or V177.

Not live-proven: [UNVERIFIED.md](UNVERIFIED.md), "Search on the Work items list".

## 2026-12-24 — The live proof of the build store (artyomsv/code-spire#676)

Finished builds in an S3 store ran live on a local kind cluster and on Docker, with a local MinIO and a stand-in agent: 34 test tickets, with the store
switched off, slowed down, moved and given new keys while builds waited (docs/factory/S3-STORAGE-ACCEPTANCE.md). No cloud store was tested.

Two faults were found and repaired:

- **The item page did not name a silent store.** `WorkItemSnapshot` now reads the reason from `work_delivery_effect`, and `V182` makes a change of it send a
  notice, so an open page follows it.
- **A corrected store rule did not reach a waiting delivery.** `LatePod` kept a network policy that was already there. For a publisher that reads the store, a policy that differs is now deleted and
  made again (`LatePolicy`). It is not patched, because the chart's Role has no such right. An equal one stays, and so does that of a publisher that reads the disk: its permit
  may live for 30 seconds only. A plugin can hold the old one with a finalizer, so the create is tried for 20 seconds, requests and pauses included. After that nothing is started: the
  permit is given back (`PUBLISHER_NOT_READY`), and the orchestrator sends another. This happens before the permit is marked: a worker that stops in the wait must not leave a mark
  with no pod. The worker asks after the wait whether the build may still be published. A second gate keeps the policy of the first.

The first form of the second repair ran live. The code review found that it started a publisher with a policy that was being removed: the policy can go during the
push, and then nobody knows the end. It also found that it made the policy again for each publisher. The form above came after that run.
It ran live on 2026-12-25 on the local kind cluster: a corrected rule reached a waiting delivery, an old policy with a finalizer gave each permit back, and no other item was refused.

The second review round found three more. The permit went back as for a silent store, so other items waited for a store that answered: the message now has a cause (run worker V11), and
the item and the bell name the publisher and no store. A publisher that reads the disk could lose 20 seconds of a permit of 30: its whole step now ends after 5 seconds. And the
delete of the old policy went by name, so a repeated one could remove a policy that somebody had corrected: it now names the version that was compared.

The trap: an object that is "already there" was taken for the same object. That holds while one worker with one configuration makes it, and an upgrade
between two tries breaks it.

**Upgrade:** roll the run worker for the second repair. `V182` and the run worker's `V11` run by themselves.

**Merge order.** V181 is on master with artyomsv/code-spire#744. V182 comes after it, and Flyway runs without out-of-order: a change that merges after this one takes a number above V182.

## Profile versions that move repositories (2026-12-25, artyomsv/code-spire#758)

Every new version of a profile made three screens longer, and the operator then changed each repository by hand. Now the panel that creates a version can move the
repositories that use the profile, after a list of them (`WorkProfileVersions`, one transaction, no migration), and "Move to vN" does it later. The Profiles page and the
Factory tab show each profile once, at its newest version. A repository still never follows a version by itself. Not live-proven (docs/UNVERIFIED.md).

The review found these faults worth remembering:

- **A folded list is not a shown list.** Repositories behind "Show all" were moved too. The confirm button now waits until all are on screen, and again when a re-read changes the list.
- **A late answer is not a newer one.** The answer to a move replaced a policy that was read after it. The revisions are compared, and every policy is read again.
- **A path does not name a repository.** Two forges can hold the same `team/service`; the list then shows the forge address, and the kind of forge when the address is the same too.
- **React Query pauses a read when the browser is offline.** A paused read is neither fetching nor failed. Test `fetchStatus !== 'idle'` before a list counts as complete.
- **A choice that is only masked comes back.** The box looked off while a policy could not be read, and was on again after the next good read. A failed read now clears it.

## 2026-12-27 — A run moves when its first node is full (artyomsv/code-spire#763)

On Kubernetes the pod of the agent must be on the node of its small proxy pod. When that node had no room for it, the run waited 11 minutes and failed, also when another node was free. Now the pods are made again on another node after 60 seconds without room, at most two times.
Then they go back to any node and wait there (`PairStart`, `NodeSearch`, `PairRemoval`). The whole wait does not grow. A run does not move when a disk of its own already has this node, and it leaves out no node when less than 80 seconds are left. When the disk has another node, the pods go to that node. One start makes 8 new pairs of pods at most. docs/factory/RUN-TOPOLOGY.md §6B.3 has the rules, and docs/UNVERIFIED.md has what did not run live.

No setting, no migration and no new right in the cluster: at an update there is nothing to do.

The checks found these faults worth remembering:

- **A pod's version does not protect its disk.** The scheduler writes the node on the claim first, and the pod does not change. A delete with the version of the pod still succeeds. So the claim is read before the delete and again after it.
- **The last try must not leave out a node.** The third pair avoided the first two nodes, so room that came free there did not help. A pair that goes back may go to every node.
- **Check the time when you act, not when you begin to wait.** A refusal that began late was ripe with one second left, and the move then hid the words of the scheduler.
- **Do not settle a time before you know what happened.** A move that removed nothing had already changed the time of the proxies.
- **A second look only makes the gap smaller.** The scheduler can write the node of the disk after it. "The disk has a node" was read as "stay", also when that was another node, and the run then waited for nothing. Compare the two nodes.
- **Keep time for the way back.** A pair that leaves out a node can find no other one, and it needs time to see that and to go back.
- **A wait that is asked for again must not begin again.** A web pod without room started the 120 seconds for a missing proxy image from zero each time, so the run held its slot for 12 minutes.
- **A rule for a node must be checked as long as it holds.** Three reviews found a rule that nobody looked at again: a node left out, pods bound to the node of the disk, an ended search. One table now has all states (`NodeRule`), and a test walks through every one.
- **Read the clock after the slow step.** The time for a new pair was read before the old pods were removed, and the removal can take a minute.
- **Start a clock where the old code started it.** The time of the proxies began before their pods were made, so a slow API server took a part of it.

## 2026-12-27 — A lost close webhook no longer keeps a review open (artyomsv/code-spire#777)

GitHub does not send a failed webhook again. When the "closed" one was lost, the review stayed open for ever, and each automatic restart failed on a branch that was gone. Now the
orchestrator reads the open pull requests of each GitHub repository. By default it does this once an hour. For a review whose pull request is merged or closed it sends the event that the webhook would have sent. A review that waits for checks sees it in the read
that it makes anyway, and sends the same event. docs/CONTRACT.md, "A close that no webhook reported", has the rules, and docs/UNVERIFIED.md has what did not run live.

The bell no longer shows a review of a merged or closed pull request that failed or gave no usable result: its Re-run is refused, so nobody could act on the row. The second one also came back after it was dismissed, because the close changed its time.

Nothing to do at an update: V193 only adds `review_checks_wait.ended_read_at`, which can be null. `SPIRE_REVIEW_CLOSED_CHECK_INTERVAL` changes the interval, and `off` stops the check. Each pass reads at most 100 missing pull requests for each account, so many old reviews can end in the first passes after an update.
While an old orchestrator still runs beside a new one, the old one reads the new event but not its guard against a late answer. A pull request that is opened again in that short time could then be closed. The next push opens it.
The old one also does not look at the new column. Until it is gone, it can start a waiting round whose pull request ended, as before, and it does not clear the column for a new round. The next read that finds the pull request open clears it.

Worth remembering:

- **Send the event, do not copy its effect.** The first two versions ended the review from the read itself, beside the ordered line of the webhook events. Each repair (a lock, a transaction, a round check) left another gap between two writes. As an event in that line, a found close needs one comparison and no lock against the reports.
- **A list of what is open is no proof of what is closed.** A pull request can move between two pages while they are read. The one that is missing is asked for alone.
- **An answer is older than the act on it.** A pull request can be opened again between the question and the act. So the last report is noted before the question, and compared before the first step.
- **"Done" and "half done" need a mark.** The history line is written last. With it, a repeat does nothing. Without it, a repeat does every step again.
- **A read can know the answer and still fail.** GitHub said "merged", and then the read of the deleted base branch, or an error of the checks, took that answer with it.
- **A mark in memory is a mark in one process.** That a waiting pull request had ended was first kept in the resolver. A second orchestrator, a restart or an older read that ended later went past it. Now it is on the row, and the statement that claims a start looks at it.
- **One slow account must not hold the others.** Each account has its own place in the list and its own limit.

## 2026-12-27 — Resume keeps its promises at review, verify and land (artyomsv/code-spire#774)

The review of artyomsv/code-spire#720 left a list of open faults in Resume. Two of them (a restart that dropped the builds and repairs an administrator had granted, and Start over with no build left) were
repaired and tested in that pull request already. These were real, and are repaired:

- A commit of a person that Continue took over at review could be merged in a repository without checks, and a land after a takeover counted a skipped check as a success. One rule
  now decides both: the factory verified the commit, or a check of the forge succeeded on it. It is asked at the approval and again at the merge.
- When the forge refused to request the reviewer, the item waited for a review for ever and said nothing. It now names the refusal, and the factory asks again every 10 minutes
  until the reviewer posted. The request starts no review, and the texts say so: the webhook of the pull request does.
  GitHub also says yes (201) to a login that it does not know, and lists nobody. The live test found that, so the list in the answer is read now.
- A review that was approved long after Continue started at the head that was saved then, also when the branch had moved. Now the branch is read again, and a moved one goes to the operator.
  The read is made before the round lock, at most once a minute while no round starts, and again before a refused request is repeated.
- `/approve` alone on the ticket could approve a merge after a takeover, and a merge of a commit that a person pushed. Both now need the complete command.
- An item with a generated plan that was taken over while its build was checked had no choice in Resume. It can now go back to the plan or start over.

One point was not real: a takeover right after an empty step does not drop the checkpoint. A test now shows it. docs/CONTRACT.md, "Suspended work preview" and "Land", has the rules, and
docs/UNVERIFIED.md has what did not run live.

At an update there is nothing to do: no migration and no setting. A refusal that an older version stored is asked again too. A repository without checks can no longer land a person's commit through the
factory: merge it by hand, and the factory notices it.

Worth remembering:

- **"Passed" is not "succeeded".** GitHub lets a skipped check through, and an empty list of checks has no failure. Both are fine for a commit that was verified elsewhere, and neither says anything about one that was not.
- **A lock holds only those who take it.** The webhook of an immediate review takes no round lock. So the condition belongs to the append itself, where the event store refuses a stale history.
- **Look after you have the claim, not before.** A check that was made before the claim can be old when the claim succeeds.
- **Clean up after the decision, not before it.** Continue removed the stored work of the old round before its own round was accepted. When a push won, that work was the push's. Now it removes after the append, and only at its own commit.
- **Each forge call takes time, and the attempt can end in it.** Look at the attempt again after the call and before the next effect.
- **A 201 is not a yes.** GitHub drops an unknown reviewer without a word. Read what the forge did, not only its status. The fakes answered `{}`, a form that GitHub never sends, so no test could see it.
- **A refusal is an answer of today.** A person can repair its cause, so store its time with it and ask again.
- **An item's control names the last run, not the one that is delivered.** The dispatch of a fix replaces it, and a failed fix leaves it there. A check of the ownership then refused every later merge.
- **A value that waits for a person gets old.** Read it again when the person has answered, not only when the question was made.
- **A restart keeps the id of the attempt it ended.** A result that came later looked current and was thrown away with its time. Ask for the state of the attempt, not only for its id.

## 2026-12-27 — The resume dialog compares its options (artyomsv/code-spire#785)

**Recheck and resume** showed every fact as the same line of text in a narrow box. From 900 px it now shows the three options side by side: specification and plan, finished steps, pull request, what comes
next, and builds needed. Below that it shows a list whose selected option opens, and on a phone it fills the screen. The preview gives each option four short facts (`effects`) and the repair count
(`repairs`), so the dashboard does not take the long sentence apart. What each option does, and when it is available, did not change. docs/CONTRACT.md, "Suspended work preview", has the fields.

At an update there is no migration and no setting. A dialog that is open during the update asks for one refresh, because the facts are part of what its binding covers. A new dashboard with an old
orchestrator shows the list with the old sentence.

Worth remembering:

- **A summary can lose a warning.** The first version dropped that a fix keeps its original targets, that a restart opens a new pull request, and that a fix is a build. Compare each short text with the long one it replaces.
- **A recorded pull request is not an open one.** Say "stays open" only when nothing says that it is closed or merged.
- **A radio that is disabled cannot open its card.** What a blocked option would do needs its own way in.

## 2026-12-27 — Reviews opens on open pull requests (artyomsv/code-spire#786)

The Reviews page held every pull request, so the ones that need work were hard to find. It now holds live reviews of open pull requests, drafts included, until "Show merged and closed" is ticked.
An archived review follows "Show archived" alone, whatever the state of its pull request. `GET /api/reviews` takes `openOnly`, false when absent, so other callers get every state as before. No migration.
The back link of a review page returns to the list with its filters, the search boxes have a clear button, and the "Closed" filter is named "Stopped". Not tried in a running stack (docs/UNVERIFIED.md).

Worth remembering:

- **"No result" is a degraded review's outcome.** It was the first new name of that filter, and such a review counts under Needs attention. Look for the words on the other screens before you name a filter.
- **Rows on screen can be of the query before.** While the next page is read, a link made from the address leads to a list that does not hold the row.

## The work item page, one step at a time (2026-12-28)

The first of three pull requests that rework the page after the operator could not follow a long item: every step was open at
once, the specification was raw Markdown in a small scroll box and the plan was a wall of text. The operator chose each part
from three mockups (docs/superpowers/specs/2026-12-28-work-item-page-design.md). The eight steps are a row and one is open, named by
`?step=`. The reason, the cost and the workflow actions are outside the steps. Dashboard only.

Drawing the texts as Markdown was the dangerous part, because a person approves them and Markdown hides words. What the reviews
found: link definitions, unused footnotes and table cells past the header are never drawn; a link can name another address than it
opens, also through a distant definition; two spaces in a code span become one; a text of thousands of `>` ends the browser's
stack. `everyWord` and `FactoryDocument` hold the answers, each with a test. Not live-proven (docs/UNVERIFIED.md).

It was still not enough: `src/**/*.ts` lost its stars and `__init__` its underscores, found before the release. Each repaired mark
leaves the next one, so a decision now opens on the stored text and draws it on request.

### The page did not look as designed

The three pull requests delivered the content of the mockups and not their look, and nobody put the two beside each other before a merge. The operator did, after the release of 0.9.0, and
saw it at once. PR artyomsv/code-spire#796 makes the frame and the steps from Picked up to Verify and Review look as designed; the Deliver step follows in its own pull request.
The mockups are kept as pictures in `docs/superpowers/specs/work-item-page/`, and each difference that stays has a row with its reason in the plan
(docs/superpowers/plans/2026-12-28-work-item-page-as-designed.md).

- **Compare pictures, not lists.** Each part was present, so a check of the content passed. Put a picture of the mockup and one of the page with the same real data side by side before a merge.

### The runs, the findings and the repair rounds

The second pull request. The Build step has one table for every run of the item (`BuildRuns`, grouped by `groupRuns`), and Run history is gone. The findings are lines
in groups, and the repair rounds are a table with the newest first.

Worth remembering:

- **The run row knows its plan step.** `factory_run.step_index` names it for each try, so the page needs no link from the step to its last run.
- **`factory_run.work_item_generation` is never written.** The attempt of a run is `work_phase_attempt.generation`, through `work_phase_attempt_id`. The first version read the empty column, and its
  test passed because the fixture filled it. A fixture must write what the dispatchers write.
- **A finished build keeps `awaiting_delivery`.** Only the last run of a chain is delivered. The words of the Runs page, "publication held", are wrong for it here.
- **Two files must not differ by a capital letter alone.** `BuildRuns.tsx` and `buildRuns.ts` are two files in CI, but Windows took one for the other and the page was blank.

### The pull request and its pushes

The third pull request. The page called a pull request a draft for ever, because the only stored draft state was that of the first delivery. The watch read the true state every
2 minutes and dropped it. It is now kept in `work_pull_request_state` (V198), and the Deliver step shows it with the pushes. `WorkPushes` reads those from the item's history.
There is no new GitHub request.

- **A read time is no change.** With `read_at` in the notice, each open page would read again every 2 minutes.
- **An execution with a pull request is no push.** A repair keeps the pull request while it builds and verifies. The first list was made in the browser from the rounds and the newest
  build, and it called held work pushed. Only a completed or observed delivery says that a push arrived.
- **A last read can be older than the item.** After a merge or a close the watch reads no more, so what the item recorded wins.

**Upgrading.** V198 only adds a table, and you have nothing to do. A row appears at the first successful periodic read of a GitHub pull
request whose item delivers, waits for review or lands. An item that ends before such a read has no row: its page shows the number, the link and what the item recorded.

### The Deliver step as designed

The step now shows the state, the title, the branches, four facts, a bar of the checks and one row for each push, as `docs/superpowers/specs/work-item-page/deliver.png` does.
`WorkFinishedPullRequests` reads the pull request of a completed item once, because the watch stops at the merge and its last answer can still say open.

- **An encrypted value that did not change must keep its bytes.** A new ciphertext of the same title is a change of the row, and each open page would read again every 2 minutes.
- **"There is a row" is not "there is a final answer".** A completed item can have a row from before its merge, so `is_final` says that the read is over. Only a merge
  is final: a closed pull request can be opened again and merged.
- **A list that always starts at the newest never reaches its end.** Items that cannot be read filled each pass. One that was never asked for goes first now.

**Upgrading.** V199 adds three columns to `work_pull_request_state`, and you have nothing to do. After the upgrade the orchestrator reads the pull request of each completed item once,
the newest first, at most 5 in a pass, with a pass every 2 minutes by default (`spire.work-pr-state-interval`). A read that is refused is tried again after 6 hours.

## 2026-12-28 — A large review is posted, and a refused one starts again (artyomsv/code-spire#721)

GitHub refused a review with 101 comments ten times in 45 minutes ("secondary rate limit ... content creation") and took one with 69. The review ended as failed, nothing started
it again, and its work item stayed at `review_failed`. One review now takes at most 50 comments (`CommentLimit`), the most severe first. The others follow one by one
(`SingleComments`), so each finding keeps its own thread. After 4 minutes no more comments start, and the body names what is left.

A review that the forge still refuses for a limit on the last try ends with the phase `post-refused`, and the automatic restart covers it, not before the time the forge asked for.
Every other posting failure keeps `post-comments` and waits for a person, because the review may be on the forge. A restart is a new round and pays for a new review.

Worth remembering:

- **The pull request that repairs the reviewer is reviewed by the old one.** The larger repair was in a pull request whose own review was refused.
- **More tries do not help against a request that is too large.** All ten sent the same one.
- **A list in the body is not a delivery.** The first version named the findings over the limit there. They had no thread, the dashboard called them not posted, and a long list would be cut.
- **A migration cannot read an encrypted error.** The first version restarted each failed post, also one that may be on the forge. The check at the start of the orchestrator reads the error first.
- **A new round on the same commit needs more than the commit to be told apart.** `ReviewFailed` now carries the run token, as `CommentsPosted` does.

**Upgrading.** Update the review worker together with the orchestrator; an old worker sends the same large review again. At each start the orchestrator schedules one restart for each review that
used up its tries on such a refusal in the last 7 days and has no restart yet. It follows Settings → General, "Automatic restart", and the sweep drops a closed pull request, a newer commit and an
archived review. Each restart is a paid review. If you set `SPIRE_KAFKA_ACK_MAX_AGE_MS` of the review worker yourself, it must be above 1020000 now (780000 before), or the review worker refuses
to start. That is new only when `SPIRE_LLM_TIMEOUT_SECONDS` is below 360; the defaults are fine. `RefusedPostUpgrade` is for one release.

Changed after 0.9.2: a refused post is kept and posted again, and the automatic restart no longer covers it (see "Recovery after an interrupted review post").

## Migrations in order (2026-12-28)

A pull request could add a migration with a free number below master's highest; CI was green and Flyway stopped the next release
(artyomsv/code-spire#732). `tools/migrations/order.mjs` refuses it in the required job `fast tests`, and `migration-order.yml` marks the
open pull requests that a later master makes wrong. The first design ran the old job again; the review showed that this uses the
old workflow, cannot run beside a running one and depends on lists with a limit. The prompt of a conflict repair has the same
rule. A land fix now makes its merge instructions new each time it is read: a stored text of an older version kept the old head.

## Failed checks run again by themselves (2026-12-28)

A schema download failed in CI, the check was red, no line named a place in the code, and the work item waited for a person
(artyomsv/code-spire#788). The factory now runs such checks again, at most twice for each review attempt, before it asks one (V200, `WorkCheckReruns`). Review must be `auto`, the checks must be GitHub Actions jobs, and automatic restart of skipped reviews must be on. A workflow run with a cancelled job or with more than 100 jobs is not run again. The CI
job keeps its schemas between runs and tries a failed download again.

**Upgrading.** Give the token of each factory account on GitHub the permission **Actions: Read and write** (a classic token with
`repo` has it). Without it nothing breaks: the item goes to a person as before, and the page names the permission.

Changed after 0.9.3: once for each commit, not twice for each review attempt (see "One automatic rerun round per pull request head").

## Continue gives a new review after a restart (2026-12-29)

The orchestrator could stop between the round of a Continue and its wait for the checks. A webhook of the same commit then recorded
the wait and left the old answer of the worker and the old run token, so the old review could come again (artyomsv/code-spire#783).
The claims now go before the wait is stored, and a recovered wait gives the header its round and a new token. The first version
removed the claims of every recovered round; the review showed that a push back to an older commit would then pay twice.

One path is left, found by reading the code. When Continue starts while the older round of the same commit still posts, or waits for a
quick try, and the orchestrator stops after it stored the new round and before `markRerunStarted`, the header still has the old run
token. A late `CommentsPosted` of the older round then completes the new one. So wait for the end of a running review before Continue.

## The work items list reads one event for each row (2026-12-29)

On the production site the list took 1.2 seconds on the server and 1 MB, and the open of the live connection asked for it a second time. With 17 items it was as
slow as with 51, because the time went into the histories: about 1,900 encrypted events, up to 241 for one item, and no row shows them.
A row is now made from the newest event (`WorkItemSnapshot.ofRow`, `WorkItemRows.row`). A review handed over at a limit names that limit, and the newest event is enough for it too.
The second read stays: it catches what changed before the live connection opened.

- **A new field of a row must come from the newest event or from the item's row.** What needs the history belongs to the item's page.
- **Items of a source that is switched off are not cleaned up.** `WorkIdleItems` runs in a scan. Production kept 573 items of such a source, and 34 more that
  an old rule had suspended for a comment. The operator had all 627 removed by hand (20 were left out already); none had a label, a run, a cost or a gate.

The Approvals entry left the menu until the operator decides what such a page must do.

**Items without a title or a profile.** 8 of the 17 items showed a number only. They ended before titles were kept (V172), so no list names their closed tickets on GitHub,
and `WorkTitleRecheck` read only items that had a title already. Now such an item has its turn too, 3 in each round: first the ones never checked, then the ones checked longest ago. Three items showed no profile, because
their label was removed later. The screens now show the profile that the item was admitted with when no label selects one (`WorkItemRows.profileOf`).

## Late steps of an older round no longer end or start a new one (2026-12-29)

This is the path that was left above. An older round could end a new one with its late post or its late failure, send its old post again
from a planned retry, or start the new round before its checks ended with a late diff or context. The cause is one: the round is stored
before the header, only the header has the run token, and the first messages of a round had no round at all. `FetchDiff`, `GatherContext`,
`DiffFetched`, `ContextAssembled` and the `ReviewFailed` of a diff or a model call now carry it (`run`). Such a result, a post and a due
retry are compared with the round of the history under the round lock, and each header write of a new round removes a planned retry
(artyomsv/code-spire#783). The first version compared the posts and retries only; the review found the late diff and that a failed read let an old post through. A second
review found that a late post still replaced the shown verdict of the new round, that one failed database call could lose the planned retries of
other reviews, and that a lock that failed to end made a stored result count twice. A third found that the thread of a late post could be given
to the finding of the new round on the same line (`EarlierPostThreads`).

**One path is left in the review worker** (closed after 0.9.2, see the next section), found by reading the code. Its claims of a model call (`LLM`, `LLM:reconcile`) and of the native review
(`REVIEW`) name the commit and not the round. A Continue or a Re-run removes the claims once. A command of the older round that takes its claim after that
stores its answer or its post under the new round, and the new round then uses it. No stop is needed. So wait for the end of a running review
before Continue or Re-run. After a Stop, wait too: it does not end a worker command that already runs.

**Upgrading.** No setting and no migration. Roll the orchestrator, then the review worker. A message of an older version has no `run` and is
taken as before, so the protection starts when both are new and the messages of the older version are done.

## A late command of an older round leaves nothing for a new one (2026-12-29)

This is the path that was left in the review worker (artyomsv/code-spire#783). The orchestrator removed the claims of a commit once, and a command
of the older round could claim again after that. Now a round that starts afresh on a commit has claims of its own: `GenerateReview`,
`MergeFindings` and `PostComments` name the round (`claimRound`, folded by the aggregate from the triggers), and the worker keeps the claims under
the commit and that round (`ClaimSpace`). A native review with a run token keeps its receipts by that token (V7). A push back to a commit still finds the answer that was paid for. The removal stays for the shared claims only, for a worker of
an older version. A post of an older round that is sent again after a newer one posted writes nothing (`PostingRound`). The token and the claim
round are read before a result is applied. A token that cannot be read stops the post; before, it went out with no token and counted as the
current round's. Such a result is in the dead-letter queue: restore the database connection and replay it there.

**Upgrading.** No setting and no migration. Use the order of the next section: drain, all orchestrators, then the review worker. A round that was
requested before the upgrade keeps the shared claims (`ReviewRequested.ownClaims`), so its paid answer is found. An old worker ignores the round:
without the drain, a round that it starts for a new orchestrator can pay once more. Roll both back together: an old orchestrator names no round,
and a new worker then takes its Re-run of a commit that a later round posted on for an older one, and posts nothing.

## Recovery after an interrupted review post (2026-12-29)

The scheduler keeps a lease until the worker result arrives. Terminal failure and the round transition
commit together. V204 preserves the original outcome note across retries. Workers reconcile interrupted
writes against the saved plan, respect read and write throttles, and recognize earlier posting receipts.
Drain old traffic and upgrade all orchestrators before enabling multipart workers.

A post that is refused for a limit (`post-refused`) goes to this recovery and is not restarted as a new round any more
(`ResultSaga.onReviewFailed`). `RefusedPostUpgrade` does nothing since then: `scheduleEndedRound` refuses the only phase it selects. Remove it.

**Continue and Re-run need no wait any more.** The two notes above that say to wait for the end of a running review hold for v0.9.2 and older,
and for a review that was asked for before the update.

## The browser asks for the dashboard page again (2026-12-29)

After 0.9.1 went live, a browser showed the dashboard of 0.9.0 with the version 0.9.1 in its footer. nginx sent `index.html` with
no `Cache-Control`, so the browser could decide by itself how long to keep the page, and that page names the hashed files of the
old release. `location /` now sends `no-cache`: the browser keeps its copy and asks first, and an unchanged file answers 304.
`render.sh` checks the line, and `deploy/e2e.sh` checks the answer. A copy that was kept before the upgrade can need one last reload.

## External ticket closure (2026-12-29)

Work-source adapters now report a confirmed ticket state alongside the tracker's status text.
Jira uses the status category, so a status named Done can still describe work in progress.
The workflow can now record external closure and supersede outstanding decisions in one
transaction. A stale ticket read cannot overwrite a newer decision. Active work and uncertain
delivery or merge outcomes block completion. Fresh forge reads cover pull requests in earlier
executions and late proposals after Stop. Land retains its result and ticket actions.
An administrator can re-admit a reopened ticket under current policy. Both ordinary
readmission and draft regeneration check the ticket and previous deliveries again.
Passive observations leave the completed generation intact.
Authenticated issue notifications and staged scan candidates now check the current ticket
against the item revision captured before the read. Closed tickets bypass label admission
and scan recovery. Open tickets still need two matching reads around the label audit.
Incremental scans now discover closed tickets on all three trackers, including known
tickets that lost their factory labels. GitHub still lists only open issues on full passes.
Recovery reuses an open ticket read only if no other decision intervened.
Full passes now check unfinished tickets omitted from discovery. Migration V205 records
coverage across pages and restarts. The updated scan basis schedules a full pass after
upgrade. A ticket checked only for closure needs one read, including when it remains open.
Migration V206 keeps blocked closures in the incremental scan until a fresh read confirms
reopening or the item finishes, leaves scope or changes generation. Listed and recovery
checks share the read. A stopped review can now finish after its pull request closes
without another ticket notification. Each retry starts from the
beginning: it reads a short list of pull requests one by one and a long one in batches, and it stops at the first one that blocks. The two columns of V209 are not used: a saved count could miss a pull request that reopened meanwhile.

Work items now explains external completion under **Finished** and keeps the interrupted
phase visible. A notice during the first read of **Past decisions** triggers a fresh
read before the panel displays the result. Synthetic scan and dashboard fixtures cover
invalid plans, plan takeover, expired plan decisions and stopped reviews with a pull
request closed without merging. The deployment checks remain in [UNVERIFIED.md](UNVERIFIED.md).

## A decision is answered where its text is (2026-12-30)

Three places opened one side panel for an open decision, also on the item page, where the plan was already on screen. The panel drew the
plan in a second form, narrow and long. Now the item page has the answers in the status box and the texts in their step, and the list offers
two ways: a dialog over the list, or the item page on that step. A window up to 900 px gets the page only.

- **`useDecision` checks the gate and the binding of its texts.** `DecisionBox` checks which step is open, and `DecisionAnswers` asks for the
  notes that are required. A new screen that answers a decision needs all three, or it can offer Approve for a text it does not show.
- **A failed read of a draft is not a lost draft.** The page says that it could not be read and reads it again on request.
- **One request at a time.** "Prepare again from the ticket" and Stop wait for an answer that is on its way, and the answers wait for them.
- **Approve needs the bound text on screen.** With another step open, the box shows a button to that step in its place. Reject stays.
- **The plan is no longer shown in full at once.** It shows every title and one step, each text as it is stored. The warnings, the protected
  paths and what a person must do are always on screen. The operator chose this on 2026-12-30.
- **On the page the form outlives its decision.** An answered gate is locked until the item is read again, and the next decision opens by
  itself. One that is replaced while a person reads it still asks for a separate review.

An address with `?decide=1` on the item page opens the step that waits. No setting, no migration, and no change of the server.

## A short outage of the tracker costs only time (2026-12-30)

On 2026-12-30 GitHub could not be read for about three minutes. At that moment a finished repair waited for its push, and the delivery took the
missing answer as a refusal: `review_fix_publication_failed`, a person needed, the build not pushed. The start of a build had the same
fault. A draft and a land waited already. Now all four wait (`WorkUnreadTicket`, artyomsv/code-spire#825).

After 0.9.3 (artyomsv/code-spire#829): review of artyomsv/code-spire#826 identified a risk when a hold or an unavailable host or build store interrupts reads.
A build or delivery could be refused on its first failed read after the interruption. Each attempt now tracks both
the first failure of the outage and the latest actual failure reading the ticket or its bound texts. A failed read
at least three hours after the previous one starts a fresh two hours. Checks that reuse a cached failure advance
neither time. Continuous retries still expire two hours after the first failure even when the reason changes.

The wait is in memory and not in the row. A restart reads at once and counts the 2 hours again, which costs a read and never the work, and
no migration is needed.

**Upgrading.** No setting and no migration. An item that stopped before the upgrade does not go on by itself.

## Codex 0.180.0 and Claude Code 2.1.358 in the agent images (2026-12-30)

The catalog gained Claude Opus 5.6, Claude Sonnet 5.6 and Gemini Helium. Claude Code went from 2.1.345 to 2.1.358, because the older
one does not know the two Claude models. Codex went from 0.177.4 to 0.180.0 for its bug fixes. Both were compared with the old
version against a local fake API, with no paid call (docs/UNVERIFIED.md).

- **A Codex seat run sends one more switch, `features.statsig_gates=false`.** 0.180.0 added a call to
  `/backend-api/wham/statsig/bootstrap`, under a path that the model proxy lets through. `CodexExtraCalls` holds the switches, and
  `tools/review-eval/lib.mjs` sets the same ones: change both together.
- **A CLI upgrade can add a call on a host that is already allowed.** The egress record does not show it. Compare the paths of the
  old and the new version for each payment kind.

**Upgrading.** No setting and no migration. The run worker and the agent images can go in any order: the older Codex versions accept the switch.
The catalog reaches an install before the new image does. Until then the Claude Code default for the two new models shows as `medium`,
and the CLI sends `high`: choose a thinking level for them, or update the image first.

## Dead-letter storage during an outage and on redelivery (2026-12-30)

An outage could prevent both processing a review result and saving its dead letter. The
orchestrator used to acknowledge the failed insert, leaving nothing to replay. It now retries
the same insert after a five-second wait for as long as storage fails without a confirmed
content rejection. An interrupted wait leaves the delivery unacknowledged. Once PostgreSQL
recovers, the operator can inspect and replay the pending result under Settings → Dead-letter.

A restart between committing a dead letter and acknowledging Kafka could create another pending
dashboard entry. The orchestrator now derives the V15 primary key from the incoming Kafka topic,
partition, offset and record timestamp so a recreated topic can reuse offsets at a later time.
A duplicate insert leaves the entire row untouched, including a replay or
discard decision. Deduplication needs no additional migration beyond V210. Older rows have
random IDs and cannot be matched to redeliveries across the upgrade.

PostgreSQL can include the rejected row in an error message. The dead-letter consumer now logs
the Kafka coordinates, exception class and SQLSTATE without the error message or stack trace.
It checks wrapped JDBC causes and chained errors
for data exceptions and null payload violations. It acknowledges a rejected record once and
continues with the next record. Connection failures and acquisition timeouts have a separate
storage failure diagnostic.

A dead letter waiting for PostgreSQL can exceed SmallRye's 60-second health threshold.
The orchestrator disables that age check only on `dlq-in`. Throttled offset tracking,
Kafka connectivity checks and datasource readiness remain active. Automated tests simulate
connection loss, pool timeout, interruption and a lost commit response. The multi-minute
outage and probe check remains outstanding in `docs/UNVERIFIED.md`.

## Encrypt new and retained dead letters (V210)

The orchestrator now encrypts the original Kafka value with Tink before inserting it. A UUID binding
prevents swapping ciphertext between rows. Separate follow-up identifiers keep the V112 conversation
root lookup possible without searching message bodies. V15 and V112 are unchanged.

**Upgrade procedure**

1. Stop every old orchestrator before upgrading. During rolling overlap V210 accepts old inserts
   with `payload_encrypted` defaulting to false for this release. These rows remain plaintext until
   the next successful sweep. Keep inspection and replay off old pods because they cannot read ciphertext.
2. Start the upgraded orchestrator with the existing Tink keyset. Let Flyway run in order. On upgrades
   crossing V112, it reads pending plaintext `FollowUpPosted` messages to file conversation-root receipts
   and skips invalid JSON. V210 then marks all retained rows as legacy. Flyway alone leaves them in plaintext.
3. Allow startup to finish before serving traffic. Before scheduling and messaging start, the sweep
   encrypts pending, replayed and discarded values in batches of up to 100 and checks for zero legacy rows.
   A failed batch rolls back and stops startup. Errors identify the exception type, SQLState for
   database failures and UUID for row failures. After a failure or interruption, check the database and
   Tink configuration, correct the cause and restart with the same keyset. Committed batches are skipped.
4. The orchestrator repeats the sweep every minute to catch late inserts. Once all old writers have
   stopped, wait for a successful sweep and verify completion without displaying payloads. The following count must be zero.

```sql
SELECT count(*) FROM dlq_entry WHERE payload_encrypted IS FALSE;
```

Only an operator may authorize disposal of legacy messages instead of migration. Disposal must remove
the plaintext rows. Marking them `discarded` leaves the payload intact. Historical backups are unchanged.

In a controlled environment, use a safe synthetic message for the
[administrator inspection and replay checks](UNVERIFIED.md#dead-letter-encryption-v210).
Replay waits for Kafka confirmation before marking a pending row replayed. While holding the row lock,
the producer allows 5 seconds for metadata or buffer space and 10 seconds for delivery (5 seconds per
request). Failures identify the row, topic and exception type. If confirmation is lost
or the database commit fails, check downstream delivery before retrying to avoid duplicates.

## Model proxy image diagnostics (2026-12-30)

A failed preflight used to suggest building the proxy image even when the registry was
unreachable. The run worker now reports the fault category and any HTTP status in the
`IMAGE_UNAVAILABLE` detail and one WARN with the run ID. Only a direct 404 for the requested
manifest reports a missing image. The worker omits the image address and exception text.

A brief registry fault could end a run before the unit started. The Kubernetes worker now
retries the affected request up to twice for a timeout, lost connection, 429 or 5xx.
The factory slot stays occupied for the lookup, bounded at 90 seconds with at most 30
seconds per attempt including the body. Waits default to 250 ms then 750 ms and total at
most two seconds across the lookup. A longer `Retry-After` than the remaining allowance
ends the check. Recovery keeps the original manifest pin and leaves no failure warning.

Generated specifications and plans now record the same terminal run classification used
by review restart. A registry 404 ends the request immediately, while the resulting
`IMAGE_UNAVAILABLE` run cause still qualifies as transient. V211 adds nullable
`failure_cause` and `failure_transient` to `work_prepare_effect` without backfilling past rows.
The draft decision, usage and inbox acknowledgement now commit together. Recovery recognizes
an earlier committed decision even if the inbox still shows it as pending.

V212 lets generated specifications and plans recover from transient failures without
holding a factory slot. Each phase can start two retries per generation, after one minute
and then five minutes, on the next available draft sweep. A restart keeps the wait and a
changed item cancels it. Permanent failures, exhausted retries and older parked items
still need manual recovery. Invalid output retains its separate retry.

The work-item page now shows the current generation’s specification and plan runs in
attempt order. Each phase has a transient retry count, links to dispatched runs and the
earliest pending start. Operators can distinguish a validation retry from a transient
failure and see when to re-admit or stop. V213 sends change notices for dispatch and
attempt state so an open page follows the same snapshot without polling. Older results
keep their recorded outcome even when the cause was never stored.

A run worker now drops the publication credentials from its log filter when it releases
a retired build (artyomsv/code-spire#677). Retirement, publication and the retention
sweep share the same cleanup for the build credentials, store link and data key, and
publication credentials. Handing back a permit still drops only its publication credentials.
On each heartbeat, even with no leases, the worker checks its locally registered run IDs
in one database read. It drops the log filter entries for committed releases only. A
failed read leaves every entry in place for the next tick and does not affect liveness.
Tests cover the release marker, retries and heartbeat writes. `TwoWorkersSecretsTest`
covers an idle worker dropping all three entries on the first heartbeat that sees
another worker's committed release while a second held build stays protected.
Dropping references does not guarantee immediate erasure from JVM memory. This
cleanup has not been verified live.

## One automatic rerun round per pull request head (2026-12-30)

V215 keeps an item's automatic rerun limit across review attempts, including Recheck. V200 rows survive the upgrade.
Only a recorded attempt that identifies a different pull request excludes an old try on the same item and SHA.
The winning sweep commits the claim with the wait, checks the live gate and locked state again, then sends.
A crash in that gap can cost the item its round. Replaying the request could run the same jobs twice.

## Rerun the failed review gate before repair (2026-12-30)

Automatic review now offers the whole settled red gate a rerun before reading repair logs, even when a test failure
is already located. Summaries count for reruns even when a repair could omit them. The factory checks the requested
and effective scopes again before dispatch. Conflicts still go straight to the existing merge and repair decision.

## Decide automatic review from settled reruns (2026-12-30)

V216 saves the workflow IDs in each new rerun claim. A sweep can now wait for those workflows after a restart,
even if the required checks have passed. It rejects failures from older job attempts and checks the gate again
after reading diagnostics. A recovered job drops out of the repair. Green still uses the skipped review's claim
and restart path, including the hand-off when the review cannot start.

## Classify failed review checks before repair (2026-12-30)

Automatic review now keeps a cause with each numbered check in the encrypted batch. The reader can
recognize a dependency transfer failure, a disconnected runner or a job time limit. Only located code
work starts a checks repair. Confirmed external evidence can establish a summary dependency directly.
A reported outstanding check still blocks publication.

## Hand infrastructure failures to a person (2026-12-30)

Automatic review now distinguishes confirmed infrastructure failures from checks whose cause is
unknown. V217 stores safe check identities and causes encrypted with the hand-off attempt, even
when a recovered test leaves no work to repair. The previous push keeps its failed CI outcome.
Recheck preserves the rerun limit and the hold on an unpublished build.

## Publish code corrections with confirmed CI failures outstanding (2026-12-30)

Automatic review now validates the whole checks report before allowing a changed checkpoint through
verification with an external check outstanding. The encrypted round retains that check. A resumed
build on a different commit cannot use the earlier diagnosis. The push still requires the expected
branch head and the new commit gets its own CI decision.

## Explain outstanding review checks on the item page (2026-12-30)

The page now identifies checks awaiting human input even when no repair started. Each repair
keeps its outstanding checks on the reviewed commit and shows when a push awaits fresh CI and review.
The page matches live waits to the item's event sequence. Withheld names and older records keep
numbered identifiers. Check reports and raw diagnostics stay private.

## Automatic review repairs migration collisions reported by commit status (2026-12-30)

The GitHub review rollup used to discard the explanation that REST returned for a failed commit status.
Both reads now mark the status explicitly and retain its bounded description. This lets a reader distinguish
the migration check from a job even when both use the name `fast tests`. The reads now also identify the live base for these
failures. A clean check batch can merge that exact commit before the fixer starts. V214 distinguishes
conflict targets from clean merges and preserves existing mixed conflict and check batches.
When failed checks skip an automatic review, a counted status description can now start the repair
without a job log or rerun. The fixer receives scrubbed text in a separate data fence. A concurrent
conflict and failing jobs share the same repair.

Clean and conflicting merges now give the fixer the same migration instructions. A temporary Git
fixture reproduces a stale V43 suggestion. A deterministic stand-in uses the check against the pinned
base to move two branch migrations to V44 and V45 and update their references.

The periodic watch can now withdraw an unanswered land gate when a counted status fails after review.
It verifies the head, base and failure again and starts the same pinned repair in the transaction that
supersedes the gate. The item page explains what can trigger this repair.
A missing live base waits for another read without spending an attempt. Repeated observations of
the same head and generation share one decision. The targets are encrypted and bounded. Raw status
text stays out of events, logs and hand-off reasons.

For either trigger the publisher updates the existing branch only under its expected-head guard.
The repaired commit goes through checks and review on the same pull request. A clear review can
arrive before checks finish, so a worker checks the live head and counted results again before
opening a fresh land gate. A late failure returns to repair or hand-off. The old gate cannot approve that commit. Live verification is pending
under “The order of database migrations” in `UNVERIFIED.md`.

### Review prompt safety refusals (2026-12-30)

The run contract and V218 give a refusal by the vendor's safety filter its own cause,
`PROMPT_SAFETY_REFUSED`. A run can now explain the refusal while retaining the retry and
spend rules of `AGENT_FAILED`.

On 2026-12-31 the Codex harness learned to identify the refusal from the last error confirmed by the model proxy,
even after the agent had answered. The worker reports it for review and reconciliation runs,
including fork reviews. Builds, `/fix`, thread replies and generated drafts keep their earlier
failure causes and retry decisions.

The review page now explains how to retry a rejected prompt with `/review` or **Re-run**.
The review stores the explanation with its error so it survives an unavailable run link.
Only the current round's restart record can announce a pending restart.

V219 records one automatic restart per review and commit for a safety refusal. Review and
reconciliation share the allowance. The usual restart settings apply and manual attempts
remain available after the allowance is spent. Historical failures stay unchanged.

The existing sweep starts the new round at the first eligible pass after the interval.
It checks the stored lease under the round lock so a delayed claimant cannot resend a
start another sweep recovered. The new round has its own charge identity. A replay of
the failed call keeps its original identity.

## GitHub job-log body deadline (2026-12-30)

A response that stalled after headers could use
the shared 20 seconds for check repair evidence. The adapter now allows five elapsed seconds
for the body, even when bytes keep arriving. An earlier deadline or cancellation still wins.
A body timeout discards the partial log and warns once with HTTP version, response status,
bytes consumed and declared length or `unknown`. If time remains, the same read can recover
with one fresh GET from the API. Only the successful download contributes evidence. Two body
timeouts return 408. The loopback tests simulate stalls. Live recovery and the historical
cause remain unverified, including the HTTP/2 upgrade hypothesis.

## A publisher image that must be downloaded again (artyomsv/code-spire#741)

The existing optional cause on `RunWorkStoreUnavailable` now names `publisher_image_pull`.
The orchestrator already treats this as a publisher readiness delay. Only an absent or
null cause reports a store outage. The wire record and permit checks are unchanged.

`BuildStoreMessagesTest` covers the exact permit identity and older messages.
`WorkPublisherImagePullIT` exercises the saga and delivery scheduler with a simulated
worker and store, including a second item's build retry, stale reports, the one-minute
delay and recovery from a genuine outage report. These tests do not exercise Docker
image pruning or a live store.

Docker now exposes local publisher image inspection and a separate fetch through
`PublisherImages`. Both use the publication host's Docker client. The fetch shares
the unit image pull timeout and registry matching, then verifies the exact reference.
`DockerPublisherImagesTest` uses a fake client and controls completion without waiting.

Run worker V16 keeps one pull deadline per delivery and held image. A Docker worker with only the
stored build now returns the permit before it fetches a missing image. Other permits can proceed while
the pull runs. The same delivery can retry after one minute without a rebuild or a new charge. Only a
fresh claim can start publication, and a second prune before creation can return an unstarted claim.
One failed pull is enough. If the image is still absent, the next successful claimant reports the failure
with a safe reason. A lost fetch result times out eleven minutes after reservation.

A lost claim reply can leave a committed publication for recovery. The new owner now reads the
saved pull outcome for that delivery. It checks the local image again before recording a failure.
A start mark still takes precedence because a publisher might have pushed.

Automated coverage in `StoredPublisherImageTest` and `FailedPublisherPullTest` uses the worker database with a simulated daemon and
store. Cases include six minutes of waiting, denial, a ten-minute timeout, refused and ambiguous claims,
lease and permit changes, cancellation, revocation, image restoration and recovery after a possible push.
The tests check sanitized reporting, usage and payer, broker retry, retention and eventual object deletion.
`WorkPublisherImagePullIT` checks that duplicate terminal reports leave the original charge and one hold
request. `DockerStoredPublicationGuardsIT` covers local creation with a missing image. A live prune between
upload and approval still needs an isolated Docker host and test store.

## External ticket closure after a manual merge (2026-12-31)

For artyomsv/code-spire#850, direct reconciliation and scans now accept a
confirmed merge alongside pull requests closed without merging. Each check reads
distinct deliveries from the full history, including those hidden by later builds.
On GitHub, GitLab and Bitbucket Cloud, large histories use one request per group
of up to 50 deliveries. A paused scan rechecks earlier groups on retry.
The closure event saves their numbers, URLs and outcomes without crediting the factory
with a landing. Re-admission still requires every delivery to have closed without a merge.

The dashboard moves the item to **Finished** as **Completed** without **Resume**.
After reload, the detail page distinguishes earlier external merges from deliveries
closed without merging. Older completions keep their original explanation.

## Recheck after a checks-only repair made no checkpoint (2026-12-31)

A repair could report unresolved checks and complete its build attempt even though the worker
observed no checkpoint. Recheck required a ready result and refused that hand-off. The hand-off
now skips the redundant hold for that ended run. Admission and replacement verify the processed
failure and encrypted report against the original dispatch, check targets and unresolved entries.
Historical holds stay intact. A run with a hold still needs the matching ready checkpoint.

On the unchanged open head, an explicit Recheck resumes automatic review in the same generation
and execution. For a skipped review it uses any remaining rerun round first, waits for settlement
and reads fresh results. Passing checks follow ordinary review. External failures alone or missing
diagnostics leave the decision with the operator. Even identical actionable failures can justify
one replacement within the item limits. The locked decision supersedes the prior round only when
the replacement starts, preserving the reason, LEFT entries and charges.

The dashboard points to unresolved checks under **Review** and explains both the held checkpoint
and the repair that finished without one. Live verification remains in `docs/UNVERIFIED.md`.

The dashboard now explains ordinary **Recheck and resume** refusals with the shared work-item
wording. If the response has no recognized reason code, the alert gives the HTTP status and
keeps the response body private. Readmission and suspended resume keep their existing handling.

## Unchanged repository policies keep open decisions (2026-12-30)

Saving identical ceiling and label pins used to advance the revision and make an
open decision stale. The registry now checks the expected revision and validates
the pins under the repository lock, then skips both writes when the full policy
matches. Tests that need a new revision add an unused label so the ticket keeps
the same selection.

## Fresh consent for stale land decisions (2026-12-30)

A change to policy, decision authority or applied labels used to stop land when an
operator approved the old decision. For an eligible initial or Retry decision, the
factory now checks the open pull request and review, records the conflict and opens
a replacement in one transaction. The generation and execution stay in place.
A review of the same commit can arrive late, so replacement and subsequent Retry
approvals on that head must identify the decision.
Before a merge or repair, the factory checks the prepared base branch again.
A changed target hands land back without spending a repair attempt.

When the current selection rules out an explicit decision, the same checks now
lead to a land hand-off. History keeps the original conflict on the superseded
gate and records the current selection on the hand-off. Retry checks the open
pull request and permission again. Stop leaves the pull request alone.

## Decision warnings before an answer (2026-12-31)

The item and dialog now read the same gate-bound comparison. An unavailable
tracker leaves confirmed policy and account changes visible. A policy save
notifies open views through the work-item feed. A land refresh checks for a
conflict under lock so that reverting a label cannot turn the request into
approval. A replacement requires another review and a separate submission.

## Recovery of historical land stops (2026-12-31)

Administrators can recover a decision superseded by a freshness change before
replacement was available. The detail page and command check the old opening
and stopped event, including Retry openings and intervening scans. Recovery
rechecks the reviewed head and records the operator on a fresh decision or
hand-off. The original generation, execution, limits and history stay intact.

## Plan and review decision boundaries (2026-12-31)

The [gate assessment](factory/AUTONOMY.md#why-plan-and-review-decisions-still-stop)
records which plan decisions bind written text or a preparation and why review
permission alone cannot establish the pull request's current head. Stale plan
and review approvals retain their stop and repair hand-off rules. Extending
replacement to either phase remains a separate scope decision.

## An image store and saved image registries (2026-12-31)

The new module `spire-image-store` puts published tool layers on a base image without a build, and saves
the result in a registry by its digest, or writes it as an archive for a Docker daemon.
Administrators save the logins of registries under **Settings → Image registries**, test them
and select the one that gets the images (V221). A secret is encrypted and never shown again. An edit and a
delete need the revision that was shown, so nobody overwrites or deletes a login that was saved meanwhile.
No log level in the settings makes Apache HttpClient print a login, a token or a signed link in the orchestrator. In
`quarkusDev` the dev console can lower a level after the start, and then it does. The packaged app has no such console.
No saved login was tried against a real registry through the page.

## Tools of each check in the build setup (2027-01-01)

A build setup keeps the tools of each check command (V222), and a preparation binds the images by digest (docs/CONTRACT.md,
"Tools of a check", says when). A run worker says how it makes such an image (V223). An approval from before keeps its hash. The catalog of this release names
12 tools, by the digest of their images on GHCR: JDK 17, 21 and 25, GraalVM 21, Maven 3.9, Gradle 8 and 9, the Kotlin compiler 2.5, Node 22 and 24, Yarn 4 and pnpm 12
(deploy/tools/README.md has the full versions). The form offers them for each check, and the plan decision and the verify step name them beside each command.
So with this release a person can really pick tools, and the order under "Upgrading" below counts.

The run worker makes the image of a check with tools before the attempt has a container or a pod (docs/factory/RUN-TOPOLOGY.md, "The image of a check").
It saves the image in the selected registry, or loads it into its Docker daemon when no registry is selected. On Kubernetes a registry is necessary.
A pull from that registry comes later, just before the check, so earlier checks may have run. When an image cannot be made or pulled, the check does not run: the result is `UNVERIFIED` with the new reason `check_image_unavailable`, and an
administrator may accept it. When the time limit of the verify ends first, the reason is `timed_out`. A run worker of an older version never runs a check with tools: it gets none, and it refuses one that reaches it after all.

**Live-proven on 2027-01-01** with a stand-in agent on local kind and on Docker (docs/factory/CHECK-TOOLS-ACCEPTANCE.md): Maven on JDK 21 and Yarn 4 on Node 22 passed and failed for the right
reason, a second repository with the same tools uploaded nothing, and a registry that was off gave `check_image_unavailable`. Those tool images were made on the PC. The
published ones came later that day (run 53147551312 of the workflow `tools`), and then Maven and Yarn passed and failed for the right reason with them too, on both. The other eight tools ran once each, on kind, on good code. The proof found that Maven 3.9 and Yarn 4 ignored the proxy of a check, and an agent had the same gap; both
get it in their own way now (`CheckProxyEnvironment`).

**Upgrading.** No setup has tools after the update, and without tools this feature needs no order of the services. It matters from the first tool that somebody saves. So do this in this order:

1. Stop every old orchestrator, then start the new one.
2. Update every run worker, and wait until the old ones are gone. An old one that drains can need a long time.
3. When a run worker on Kubernetes takes builds, select a registry under **Settings → Image registries**. While such an updated worker is at work, the form refuses tools without one. The run worker must reach `ghcr.io` and `pkg-containers.githubusercontent.com`, where the tools are, over HTTPS and without an HTTP proxy.
4. Only then pick tools in a build setup.

**An old orchestrator beside a new one** does not know the column. It prepares a ticket of such a setup without the images, and then **the checks run in the agent image** and nothing says so. When it changes the order of
the commands, a tool can move to another command, and when it changes their number, the save fails.

**An old run worker beside a new one** does not run a check with tools. It does not say that it can make the images, so it gets no check with tools. Beside a newer one the check waits for that one (V224);
with older ones only, the result is `check_image_unavailable`. A partition can still go to an old worker after the check was sent, in a rolling update or after a rollback. That worker refuses the
check before it makes a container, and the result is `verify_could_not_run`. Retry build is the way on for both.

**Before a rollback**, do this in the new version, in this order:

1. Clear the tools of every build setup, so that no new item gets them.
2. Find the items that were prepared with tools. They keep the images in their encrypted events, and SQL cannot read those. This query lists
   every item that may have some. `GET /api/work-items/{id}` shows them in `preparation.checkImages`; an empty list needs nothing.

   ```sql
   SELECT id, phase, workflow_status FROM orchestrator.work_item
    WHERE workflow_status NOT IN ('completed', 'retired')
    ORDER BY id;
   ```

   An item whose history has the result `check_image_unavailable` cannot be loaded by an older orchestrator at all, also after it is finished. While that is its newest event, the page of the list that holds it fails too.
   No column keeps that reason. This query lists every item that may have it, and also items with tools that were not verified for another reason:

   ```sql
   SELECT DISTINCT work_item_id FROM orchestrator.work_verify_effect
    WHERE needs_images AND outcome = 'UNVERIFIED'
    ORDER BY work_item_id;
   ```

   Open each item in the new version. When its history shows `check_image_unavailable`, the old version cannot load it, so stay on the new version or go back with a backup.

3. Let each item with images finish, or stop it. An old orchestrator drops the images when it reads the item, and sends its checks to the
   agent image.

**After the rollback** do not go on with a stopped or suspended one of these items: no Resume, Retry, Raise limits or Re-admit. The same is true for a completed item with
images whose ticket is opened again. The first query does not list it, because it was finished. The events that the old version writes
have no images, so this also holds after the next upgrade. Prepare such a ticket again.

<<<<<<< HEAD
## A failed refresh of an agent image (2027-01-01)

On 2026-12-31 a failed read at 16:36 UTC erased a verified model list. Three reviews and at least
twelve replies were refused before the next read succeeded at 16:46. The orchestrator now keeps
the verified list, thinking levels and pin together while the same configured image is unreachable.
A new tag starts without that list. A readable image with a missing or invalid catalogue replaces it.

Reviews, replies, builds, drafts and `/fix` use the retained pin with or without a thinking level.
A build or `/fix` that selects a toolchain uses that toolchain's own catalogue. Switching its tag
leaves the harness's catalogue intact, and a late answer for the old tag is ignored. The worker
still reports `IMAGE_UNAVAILABLE` if it cannot obtain the selected image at execution time.

V225 moves the timestamps of existing unavailable images to the failure column. An upgrade cannot
restore a list already overwritten. Those images need a fresh read. Older orchestrators expect
every row to have an observation time, so avoid running both versions together. Before rolling
back, stop the orchestrators and clear the catalogue cache so the old version can repopulate it.

V226 schedules up to three extra reads per failing image. The orchestrator checks every 15 seconds,
waiting one minute after the latest failure and at least one minute between extra requests.
A restart or another failed regular read preserves the count. A successful read, a missing or
unreadable catalogue, or a change of image reference resets it. Startup and regular reads continue
even after all three attempts. The regular interval defaults to ten minutes. Setting
`spire.harness-catalogue-interval` to `off` disables startup, regular reads and retries.

GET `/api/repositories/{repository}/factory/build/options` now reports `observedAt` and
`failedAt` separately for each harness and named toolchain. Clients can show a failed refresh
while a verified list remains `OK` with its usual offers and API key pricing. A failed first
read leaves `observedAt` null. The next authoritative read clears `failedAt`.

The shared model picker shows the latest failed image read and, when available, the last
good model list read in UTC. Retained choices keep their usual pricing and thinking level
rules. Generated setups report failures for the build and preparation images separately.
The warning clears when refreshed options show recovery. Previously refused runs do not
restart automatically.
=======
## Concurrent timeline updates during review posting (2027-01-01)

A competing writer could take the next timeline position while the orchestrator recorded a posted
review. PostgreSQL then aborted the completion transaction. Borrowing another connection rejoined
that same transaction. The shared timeline insert now handles a conflict on `uq_review_event_seq`
by recomputing the next position on the same connection, up to 50 attempts. This also covers thread
outcomes and the transaction that clears an answering mark. Standalone writers still retry a unique
violation on a fresh connection.

`PostTimelineContentionIT` holds either the next position or the one after it until PostgreSQL
identifies the blocked insert. The later collision leaves room for `CommentsPosted` and forces
`ThreadResolved` or `ThreadReplied` to retry. The test checks the exact order, thread detail and
resolution, finding links, verdict, lifecycle and pending post after delivery and redelivery.
A separate case checks that a late post attaches its thread to the earlier round's finding on
the same line and leaves the current post pending until its own result arrives.

The rollback case raises a PostgreSQL error after the lifecycle insert sees the retried
`ThreadResolved` line, before publication to Kafka. It compares the stored run, pending payload,
threads, findings and lifecycle history with their pre-delivery values. Only the competitor's
line should survive. Replay starts above that line and redelivery must leave the result unchanged.

`TransactionalAppendEventTest` supplies 50 zero update counts or an unrelated constraint error
on an enlisted connection. It checks that exhaustion and SQL errors reach the caller without
borrowing another connection. `StandaloneAppendEventTest` covers the separate auto-commit retry
limit and error handling. Live impact remains unverified.

## Forward reads of failed job logs (2027-01-01)

The SCM port can now stream a GitHub job log from byte zero. The adapter shares the tail reader's
redirect checks, clocks and expiry warnings. It bounds each chunk and gives each download attempt
its own consumer so a retry cannot duplicate earlier output. The review worker still reads tails.
Check repairs now stream each shared handle once from the start. They keep confirmed failures
at the size limit and warn beside each affected job. Related jobs use repository verification
before selection. The default and maximum rose from 4096 to 16384 KiB per job. Existing limits,
including 256 and 4096 KiB, remain in effect until an administrator changes or clears them, and
now count from the start of a log. A small one can miss an error that it found before: clear it.
When the body or shared deadline expires, the prompt identifies each affected job and keeps
confirmed failures. A successful retry replaces the earlier attempt. A timed-out read without
a location follows the existing retry and hand-off rules.
Each job now lists its first 16 distinct failing tests before up to four source diagnostics.
Repeated failures across steps count once per job. Annotations can add positions without
replacing a failing test file or the log's detail at a matching position.
Above 16 tests the prompt reports how many additional distinct names it omitted for each job.
Related jobs count verified identities. A cutoff warning can appear alongside the count.

## A second build of the base of check images (2027-01-01)

Build 2 of the base (`debian13-2`) holds Debian's `libatomic1`. A repository can pin pnpm 11 in its `package.json`. The tool pnpm 12 then
downloads that version, and it stopped with `libatomic.so.1: cannot open shared object file`, because build 1 has no such library. The `smoke` command of the base
looks for the file, so a base without it is not published.

It was published alone (run 53211912648 of the workflow `tools`), and `check-tools.yaml` names its digest. The images of the 12 tools did not change. A project that pins pnpm 11.23.0 failed on build 1 and passed
its 119 tests on build 2, on Docker and not through the app (docs/UNVERIFIED.md, "Check tool images").

**Upgrading.** There is nothing to do. No release had build 1, so only an installation from `master` can have used it. There the run worker makes each image of a check once more on the new base, so the first check with the same tools takes longer. A ticket that was prepared with
build 1 keeps it, and that image stays on GHCR. When such a ticket needs the library, prepare it again (deploy/tools/README.md, "A fresh base").

## Check tools and image preparation (artyomsv/code-spire#854, 2027-01-01)

The plan decision box and dialog used to promise exact tools even while a factory-written plan still showed
the current build setup. Both now explain that registration fixes the tool versions for that plan. Prepared
tickets keep the exact-tools promise. The rules for binding images and detecting a changed setup are unchanged.

When image preparation times out or leaves too little time to start checks, the run worker now logs one
warning with the run ID and the seconds spent preparing images. The verify still shares one deadline and
returns `timed_out` with no checks.

Docker check durations now run from the container start request through exit or timeout. Image fetches,
container creation and timeout cleanup used to inflate those durations. The verify still has one deadline
across preparation and all checks.

Waiting checks with tools used to count every open run again for each attempt. Both checks left in the
queue and those passed over now share the pass’s worker counts when they can wait. Settlement confirms
a missing image maker with a fresh count. Claims still recheck capacity and order under the queue lock.

Older installations could store both `docker.io/x` and `docker.io:443/x`. Editing either login used to
send the operator to edit the other one, which failed for the same reason. The page now marks Address
and explains that the operator can delete the other row before retrying. The refusal leaves both intact.
>>>>>>> spire-base-bf4b111919180ba4d1411e91c76465a1fd9b860e
