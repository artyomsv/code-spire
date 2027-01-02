# Code Spire — project context

> **"Code Spire" is a working name, not the final product name.** Treat it as provisional: don't
> register trademarks, buy domains, or design brand assets around it, and don't add new user-visible
> occurrences of it. The user-facing name lives in **six production literals across four files**:
> `PromptCatalog.REVIEW_PERSONA` and `.FOLLOWUP_PERSONA` ("You are Code Spire…"), `ReviewWorker`'s
> summary header (`"### Code Spire review"`, also asserted in `FindingConversation.test.ts`), the bot
> display name in `FindingConversation.tsx` and `render.tsx`, and copy in `PromptsSettings.tsx`.
> Renaming means all six — it spans backend *and* UI. Centralising them into one constant is the
> obvious cheap win if a rename looks likely. The internal surface (`dev.codespire` package group,
> `spire-*` modules, `SPIRE_*` env vars, docker volumes) is private and need not follow a product
> rename.

Self-hosted, event-driven, plugin-first AI code reviewer. One bot account reviews every PR in a
workspace via webhooks (no per-seat licensing); SCM platform, LLM provider, context sources, and
storage are pluggable. Bitbucket Cloud first. **Source-available, split per module** (ADR-021):
Apache-2.0 for the plugin SPI, libraries and reference adapters; FSL-1.1-ALv2 for the runnable
services — see `LICENSING.md`. Never call the project "open source" in docs or UI.

## Read first

Before writing a new dashboard widget, check [spire-ui/docs/WIDGETS.md](spire-ui/docs/WIDGETS.md)
for the existing components, vocabulary and account/person helpers.

The design is fully specified in `docs/` — **treat those files as the source of truth**:

| Doc | Contents |
|---|---|
| `docs/PRD.md` | Problem, users, goals, FR-1..13 / NFR-1..9, scope, success criteria |
| `docs/ARCHITECTURE.md` | Event-driven plugin-first core; module layout; build sequencing |
| `docs/EVENT-MODEL.md` (+ `docs/diagrams/event-model.html`) | Slices S1–S11 in Event Modeling notation |
| `docs/CONTRACT.md` | Event/command catalog, `ReviewLifecycle` decide table, SPI ports, topics, Bitbucket mapping |
| `docs/DATA-MODEL.md` | Value types, event store, object store, read models, encryption boundaries |
| `docs/SCM-MAPPING.md` | Provider-neutral SCM model verified against Bitbucket/GitHub/GitLab/DC APIs |
| `docs/SECURITY.md` | Trust boundaries, OIDC/RBAC, Tink encryption, LLM threat model, cost gaps |
| `docs/TLS.md` | The five requirements a TLS terminator must satisfy, the identity-provider leg included, three worked topologies, and a symptom table. Code Spire terminates no TLS by design |
| `docs/REPO-RULES.md` | The `.codespire` file: format, the target-branch rule and why, writing effective rules |
| `docs/DECISIONS.md` | Architecture decisions and their rationale. ADR-029..040, ADR-042..049 cover the software factory, ADR-050..052 harness reviews, the model catalog and the Kubernetes unit, ADR-053 the build storage; `docs/factory/` explains them in context |
| `docs/UNVERIFIED.md` | **Read before claiming something works.** The register of claims the code or the docs make that no test establishes — known-broken-and-guarded, fixed-but-never-run-live, paths no test reaches, and claims needing a corpus or spend. Three milestones in a row shipped a feature that was green, documented, and did not work |
| `docs/RESEARCH.md` | Market landscape + the PR-Agent code evaluation that justified greenfield |
| `docs/ROADMAP.md` | Phases P0–P4 with exit criteria |
| `docs/HISTORY.md` | The per-milestone delivery log: what shipped, what each review round found, the traps each one paid for. **Append new milestones there**, then rewrite the Status snapshot below |
| `docs/factory/` | **M0–M3.5 implemented (PRs #95/#96/#119, M3 on master 2026-09-16, M3.5 accepted 2026-10-07 in `M35-ACCEPTANCE.md`, M4 slice 1 verify accepted 2026-10-08 in `M4-VERIFY-ACCEPTANCE.md`, GitHub reviews accepted 2026-10-18 in `GITHUB-REVIEWS-ACCEPTANCE.md`, M4 slice 2 land accepted 2026-10-25 in `LAND-ACCEPTANCE.md`, M4 slice 3 specification, plan and steps accepted 2026-10-27 in `M4-SPEC-PLAN-ACCEPTANCE.md`, which meets M4's exit criterion); M5 slice 1 built on PR #461 (design `docs/superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md`, ADR-052, CI-proven on kind, live-proven 2026-11-29 on a local kind cluster with a host-run worker in `M5-SLICE1-ACCEPTANCE.md`; M5 slice 2 merged with PR #462, released in v0.2.0 and live-proven 2026-12-01 on the homelab and `spired.dev` in `M5-SLICE2-ACCEPTANCE.md`, not on DOKS; M5 slice 5 seat sign-in live-proven 2026-12-15/17 on a local kind cluster in `M5-SLICE5-ACCEPTANCE.md`, not on `spired.dev`); M6 designed.** The software factory: work item → spec → plan → sandboxed agent runs → branch → PR reviewed by the existing reviewer. PRD (FR-F1..F32), architecture, module reference, execution layer (harness terms quoted with retrieval dates), run topology, autonomy model, product packaging, prior art, M0–M6 build order, and `AGENT-IMAGE-CONTRACT.md` — the published contract any agent image may satisfy, checked by `spire-agent-image verify`. Decisions are ADR-029..040 and ADR-042..052. ROADMAP's M0 section records what the build taught that the design had wrong |
| `docs/CICD-AND-PACKAGING.md` | **Parked plan.** No CI exists today; analysis of GitHub Actions + GHCR images + Helm/kustomize/ArgoCD, why Terraform is declined, and why it waits for D10 |
| `docs/D10-AUTH-PLAN.md` | **Planned, not started.** The auth gate: hybrid OIDC, per-service URL prefixes so cookie scoping is real, the spike that must precede code, and the two designs review falsified |

## Status (a snapshot — rewrite it, never append to it)

Measured on **2026-10-27**; the M5 bullets below were rewritten 2026-12-01 and not re-measured. Delivery history is in docs/HISTORY.md; the
[M3 acceptance record](docs/factory/M3-ACCEPTANCE.md) maps M3's seven verified criteria to their
proving slices and reviews, the [M3.5 acceptance record](docs/factory/M35-ACCEPTANCE.md) holds
the live proof of "one ticket to a build", the [M4 verify acceptance record](docs/factory/M4-VERIFY-ACCEPTANCE.md)
the live proof of verify, the [GitHub reviews acceptance record](docs/factory/GITHUB-REVIEWS-ACCEPTANCE.md)
the live proof of forge-native reviews, the [land acceptance record](docs/factory/LAND-ACCEPTANCE.md)
the live proof of land, and the [specification, plan and steps acceptance record](docs/factory/M4-SPEC-PLAN-ACCEPTANCE.md)
the live proof of M4's exit criterion. **M3, M3.5, M4 and GitHub reviews are on master.** On GitHub a
one-line ticket now becomes a specification and a plan, builds step by step with each step verified,
delivers one PR, gets a review with a verdict, and on an approved land is merged, its branch deleted and
its ticket told. Harness reviews (Codex on a key or a seat, Claude Code on a key) are on master and live-proven on the dev stack on Docker. M5 puts that review lane on Kubernetes so production can run it; slices 1 and 2 are on master, released in v0.2.0 and deployed on `spired.dev`, where one harness review on an API key ran as two pods and posted its review.

- **The reviewer (P0–P4) is delivered.** Gateway, orchestrator and review worker communicate over
  Kafka, with the React dashboard. Bitbucket Cloud, GitHub and GitLab have measured live reviewer
  parity. Jira, Confluence, GitHub/GitLab Issues, repository rules and rung-2 code knowledge supply
  context. Repository prompts, /finding and learned memory remain.
  An LLM provider is a connection (name, type, base URL) with no model; its keys are in the shared key pool
  (V159); the review model is chosen where it is used: the default review model (app setting `llm.default-model`) beside the default
  provider, changed with it in one request, or a repository's provider and `review_llm_model` together
  (Settings → Repositories → Settings → Review with). A named provider that is switched off refuses
  rather than falls back. Chat models, their capabilities and prices come from the public catalog file
  `ai-catalog/v1/catalog.yaml` (module `spire-llm-catalog`, ADR-051), read from `SPIRE_LLM_CATALOG_URL`
  every `SPIRE_LLM_CATALOG_REFRESH_INTERVAL` (default 6 h) and kept in `llm_catalog_state` (V117);
  manual models in Settings → AI providers → Models override it by name.
- **Operations are delivered.** Hybrid OIDC uses separate service prefixes and session cookies;
  stored sensitive content is encrypted with Tink. The charge ledger, fleet caps, refused status,
  archive policy, attention, circuit breakers, provider-neutral boundaries and split licensing
  remain. CI, Compose, Helm/kustomize and the separate GitLab e2e tier are present.
- **M0–M2 execution and standalone /fix are delivered.** The Docker run unit, trusted publisher,
  durable transcript/control, salvage and orphan watchdog, harness pool, corporate environment
  and image contract remain. Per-finding and per-review fix caps still apply. The live chain was
  proved on 2026-09-12 by runs 3987682681:1 and 3987682176:1, then re-proved on TEST PR #32 by
  run 4003204361:1 on 2026-09-14: automatic push, next review, resolved thread and persisted
  verdict, with the other six prior findings UNCHANGED. The TEST PR was closed and its exact
  branch deleted; review/run history was retained.
- **M3 owns repositories, people and work-item policy.** Explicit repository-role bindings replace
  account workspace lookup. People resolve to stable provider IDs and render observed handles;
  source actor allowlists remain independent. /fix measures effective push access through the
  selected reviewer, with explicit ALLOW/DENY overrides. V72 now drops only the unused account
  workspace column after a fresh validated backup. IDs, ciphertext/AAD, context references,
  bindings, immutable legacy mapping evidence and live history are preserved.
- **M3 intake and approvals are durable.** GitHub/GitLab/Jira source parity is derived from adapters
  and test sources. Unknown label attribution selects nothing. Current labels, pinned admission
  bounds and the current ceiling restrict each next action. Scanner pages and uncertain tracker
  writes survive real process death. Humans register actual specification and single-step plan
  references; bodies stay transient. Suggest stops before BUILD, assisted requires PLAN approval,
  and autonomous admits one prepared build. UI proofs compare phases, gates, decisions and runs.
- **M3 item publication and takeover preserve authority through restart.** Item builds checkpoint
  without pushing and retain their workspace. An exact current permit resumes only the publisher.
  Dashboard answers, bound tracker commands and supported native PR reviews share ResolveGate.
  Ordinary approving prose cannot approve; stale/dismissed reviews cannot resolve a gate.
  Takeover uses recorded stable machine IDs across rename/rotation, supersedes gates, invalidates
  pending effects and persists publication revocation before stopping compute. Actual JVM death
  without an M1 cancel claim cannot restore publication authority. In-flight PR recovery records
  the observed outcome once and keeps the item suspended. Resume requires a verified operator,
  expected revision, note and fresh evidence; retired items cannot resume.
- **The operator's first live item test shaped the work-item screens.** Item #36 stopped at
  `verify / awaiting_input / run_usage_unknown`, and the ten findings, the operator's decisions and
  the chosen mockups are in docs/superpowers/specs/2026-09-15-factory-operator-experience-design.md.
  Work items is one triage list with filter counts; an open decision opens beside it, and Approve
  waits until the texts on screen match the binding the gate stores. The detail page shows eight
  journey steps with their proof, and `/approvals` redirects to the Needs-you filter. Refusals name
  their rule, harness and model are selects, the branch head comes from the forge, and run detail
  names the key that paid.
- **M3.5: one ticket to a build is delivered** (accepted 2026-10-07). Build defaults per repository,
  pricing completeness with "not billed" per token type, system-composed preparation (no spec or
  plan tickets, no plan JSON), the models and thinking levels a harness offers with the run pinned
  to that image, and paying with a Codex subscription seat (refresh tokens emptied, seats shared,
  one seat per account, run secrets scrubbed from run-worker logs). The live proof on `spire-test`
  built one change three times: #37 on a seat at cost 0, #39 on an API key at 51,690 millicents,
  same model and the same file. #38 found that Codex cache writes were billed twice as input;
  PR #182 counts them as part of input. Human steps: write, label, approve.
- **Measured final validation (2026-09-14):** 4076 Java tests across 452 suites and 30 modules,
  zero failures/errors and 1 existing Windows symlink privilege skip. Forced testFast,
  testServices and packaging passed sequentially. The full UI passed 742 tests across 93 files,
  TypeScript and production build. Slice 10 adds four verified production mutations (the real
  migration and separate read/INSERT/UPDATE guards); slice 9 has 78 distinct production mutations.
  Earlier per-slice counts and selectors remain in the acceptance record, without claiming a
  globally deduplicated total. Pinned Semgrep reports zero findings across 5 changed code files.
  The final scan and rollout evidence are in
  .claude/reviews/global/factory-m3-slice10.md.
- **Re-measured on 2026-09-16,** after the operator-experience work and master's dependency updates:
  the full UI passed 847 tests across 98 files, TypeScript and production build; spire-orchestrator
  passed 1764 tests in 202 suites; testFast passed. The other testServices modules and packaging
  were not re-run.

- **M4 slice 1: verify is delivered** (accepted 2026-10-08). Check commands in the build setup run
  on a clean copy of the checkpoint with no credentials; PASSED delivers, FAILED and UNVERIFIED open a
  gate with Retry build (from the checkpoint) or Stop. Live on `spire-test`: #43 passed and reached
  land with no human step, #45 failed and passed on retry, #47 was unverified (`tool_missing`). The
  proof also fixed seat renewal, a seat's unknown spending, draft PRs that the reviewer skipped, the
  reviewer allowlist for factory PRs, review reasons, and rules given to the reviewer twice.

- **GitHub reviews are delivered** (accepted 2026-10-18, PR #196). On GitHub the reviewer posts a pull
  request review: Approve, Request changes, or Comment when the repository's "Reviewer may approve"
  setting is off, with the verdict in words in the body and every inline finding inside that review
  (ADR-047). The orchestrator decides and stores the verdict, the worker posts it, and the forge
  reports the link. The factory requests the bot as a reviewer on its PRs; the bot's own review cannot
  answer a gate. Every run carries a token on the review header, so a re-run posts a new review and a
  Comment review dismisses the bot's own standing hold. Live on `spire-test`: #50 approved, #54 held
  with 3 inline comments, #56 commented with the merge box untouched, and the re-run on PR 55
  dismissed its hold. The proof fixed the inline read-back endpoint and the re-run review reuse.

- **M4 slice 2: land is delivered** (accepted 2026-10-25, PR #243 merged as `1e237631`, ADR-048). On
  GitHub an approved land merges the pull request at the approved head through a durable
  `work_land_effect` row, deletes the item branch and comments on the ticket (closing it is a
  per-repository rule). A code refusal loops through a land fix to a new land gate; anything else is
  handed to the operator (Retry land or Stop land). A merge or close by hand completes or stops the item,
  noticed by the factory webhook, the reviewer's close or a 2-minute pull request read. Live on
  `spire-test`: #58 merged with its ticket left open, #60 merged and closed, #62's conflict fixed and
  merged on a new gate, #64 and #68 merged by hand and completed, #66 blocked by a ruleset and handed
  over. The proof fixed hand merges unseen without a FACTORY webhook, and four dashboard defects.

- **M4 slice 3: specification, plan and steps are delivered** (accepted 2026-10-27, PR #287 merged as
  `6583d915`, ADR-049). A repository whose build setup says `generated` has the factory write the
  specification and the plan with read-only harness runs on the build's harness, model and payment (no
  write credential), post them to the ticket as a Markdown blockquote and gate them as results, with
  Revise from the dashboard. The approved plan builds step by step on one chain of held checkpoints: each
  step verifies, a step that commits nothing is empty, a lost checkpoint opens the verify gate, every
  step's summary reaches the later steps' prompts, and the last change is delivered as one pull request.
  Readmit reuses the approved draft; Regenerate rewrites it. `composed`, the M3.5 copy, stays the default.
  Live on `spire-test`: #70 ran the whole chain, #71 proved Regenerate, Revise and an empty step, #75 met
  M4's exit criterion (three verified steps on one chain, step 1's decision in step 3's prompt), and #77
  showed the two fixes the proof made: a readable specification comment and a plan that splits on its own.

- **Harness reviews, steps 3 to 7: review runs, first reviews, re-reviews, replies and the credential proxy** (steps 4
  to 7 on master with PRs #367, #368, #370 and #371, live-proven 2026-11-01 to 2026-11-03 in
  docs/factory/HARNESS-REVIEWS-5-ACCEPTANCE.md, docs/factory/HARNESS-REVIEWS-6-ACCEPTANCE.md and
  docs/factory/HARNESS-REVIEWS-7-ACCEPTANCE.md; step 3 merged with PR #394 on 2026-11-10, live-proven 2026-11-09 in docs/factory/HARNESS-REVIEWS-3-ACCEPTANCE.md; ADR-050, design
  docs/superpowers/specs/2026-10-30-harness-reviews-design.md). A review
  may run as a read-only factory run of kind `REVIEW`, `RECONCILE` or `FOLLOWUP` (V107) on the run-worker's own lane,
  `cs.review-runs` (offset `earliest`, its own pool, `SPIRE_RUN_REVIEW_CONCURRENCY` per instance), so it never waits
  behind a build. Its answer, `RunReviewArtifact`, is up to 256 KiB in 8 KiB parts; one over the cap is a charged,
  degraded review. It is charged once under the review's call slot with the run's kind, never as a run; a supersede
  cancels its round's runs and a closed pull request all of them, a dispatch in flight included (V108). A repository's
  "Review with" names an API provider or a harness, never both (V109); on a harness every review of a same-repository
  pull request runs on it, with no API fallback: a re-review with open prior findings is one `RECONCILE` run, any
  other a `REVIEW` run. A missing reviewer credential or a refused dispatch is `refused` with a
  `REVIEW_HARNESS_REFUSED` attention row (forks: step 8, below). Step 6 splits each review in three: the review worker
  prepares (`PrepareHarnessReview` → `HarnessReviewPrepared`: the context, and on a re-review the prior findings
  numbered once and stored under `harness:prepare#<round>`), the orchestrator launches the run, and the worker
  finishes (`FinishHarnessReview` → `HarnessReviewGenerated`) with the API path's parsers and `ReconcileSteps`
  backstops; the outcome is applied on the review's ordered `cs.results` consumer under the round lock, a run failure
  still from `cs.run-results`. The agent reads `/inputs/context.md` (the PR's title and description, linked issues and
  documents, rules, symbol definitions) and `/inputs/prior-findings.md`, copied by the Docker runtime as a tar into
  init, mounted read-only by the agent and not at all by the publisher. The prompt is the REVIEW system text (plus
  RECONCILE on a re-review), a preamble and the locked suffix; the agent diffs against `refs/spire-base/<target>` and
  reads the rules from it. A transient finish fault dead-letters the paid answer for a replay; a harness re-review
  records one `RECONCILE` charge and no `REVIEW` one (no server read counts by call kind). Live on `spire-test` (Codex
  `gpt-6-astra`): step 5's #93 on a seat was held with 4 inline findings citing the target branch's `.codespire`, at
  cost 0, calling `chatgpt.com` only; #94 on an API key was approved at 69,110 millicents, calling `api.openai.com`
  only; #95 with the seat off was refused. Step 6's #97 on a seat: the first review cited a requirement found only in
  linked issue #96; a re-review was one `RECONCILE` run that resolved the fixed thread with a reply, kept two open and
  reported one new bug, charged once under `…#run2|RECONCILE` at cost 0; a rename kept the three open findings at the
  new path with no duplicate; `chatgpt.com` only. Open: an unreachable prior head, a replayed finish fault, a stale
  round's late message, an API key or a refused seat on a re-review, an over-cap answer are proven
  against fakes only. Redelivery funds twice, and a stuck `reviewing` review is left with Stop, then Re-run
  (docs/UNVERIFIED.md, the step 5 and step 6 entries). Harness reviews and replies carry sensitive text inline
  on Kafka. The orchestrator encrypts new and retained `dlq_entry.payload` values with Tink (V210 and startup
  sweep). Replay and discard retain the ciphertext. See docs/HISTORY.md for the upgrade order.
  Step 7 answers a reply on a harness repository with one `FOLLOWUP` run per turn, after every
  conversation policy check: the worker prepares `/inputs/thread.md` and claims `followup:<commentId>`
  (`PrepareHarnessReply` → `HarnessReplyPrepared`), the run is charged once under the API reply's own identity, and
  the worker posts the answer (`PostHarnessReply` → `FollowUpGenerated` with no usage, `FollowUpPosted`). A push never
  cancels a reply run, a close does; a refused or failed reply writes `FollowUpRefused` or `FollowUpFailed` under its
  thread. Every reply, API and harness, opens with the forge's own mention of the person it answers. Live on
  `spire-test` #97: two replies in one thread were each one `FOLLOWUP` run on a seat, charged once per turn at cost 0,
  `chatgpt.com` only. The lane is docs/factory/RUN-TOPOLOGY.md §6B. Step 3 (as of 2026-11-09) takes the credential out of a review
  run's agent: under `SPIRE_RUN_CREDENTIAL_PROXY_MODE` `ALL` (default since 2026-12-22; `REVIEWS` refuses a build or a draft paid with an API key, `OFF` refuses an API-key review too, `credential_proxy_required`) the agent gets
  placeholders, no proxy variables and one reachable host, `spire-model:8080`, a per-run model proxy
  (`spire-model-proxy`) on its own internal network. The model proxy injects the API key, or only a seat's access
  token and account id, lets through only the harness's declared model paths, and reaches the vendor over a second
  internal network through an egress proxy that always enforces. A 401 on a model call fails the run as
  `CREDENTIAL_REJECTED` (its first producer) and marks the pool member; a 403 does not; a refused path is
  `BLOCKED_EGRESS`; a missing image fails only proxied runs, as `IMAGE_UNAVAILABLE`. Codex and Claude Code declare a
  route; any other harness runs unproxied on a seat and is refused on an API key. Tested in CI, seven guards mutation-checked (#395 to #401). Live on `spire-test` (Codex `gpt-6-astra`,
  2026-11-09): #98 on a seat and #99 on an API key were reviewed with no credential in the agent and only the declared
  host in the egress record. The model proxy log was read for #99 and #100 and named only declared paths; #98's was
  not captured. #100 (40 files) on a seat did not compact (compaction is proven by the spike only); a key OpenAI
  refused failed `CREDENTIAL_REJECTED` and marked its pool member. One model proxy start was not seen listening within
  30 s (cause unknown); the wait is now 120 s and a timeout reports the container's state and log tail
  (docs/UNVERIFIED.md, the step 3 entry; docs/factory/RUN-TOPOLOGY.md §6B.1).

- **Harness reviews 3b: Claude Code reviews on an API key** (PR #404, live-proven 2026-11-12 in
  docs/factory/HARNESS-REVIEWS-3B-ACCEPTANCE.md; ADR-050, "Step 3b"). The module `spire-harness-claude-code` drives
  `claude -p` for review runs only, behind the model proxy (`api.anthropic.com`, `x-api-key`, `/v1/messages` only),
  paid with an `anthropic` key. Its image is opt-in: `SPIRE_FACTORY_AGENT_IMAGE_CLAUDE_CODE` (default `none`, which
  leaves Claude Code unconfigured), built with `./deploy/agent/build-claude-code.sh`. Builds, fixes and factory runs
  on it are refused `harness_reviews_only`, an unproxied run `credential_proxy_required`, and a Claude subscription
  `subscription_not_allowed` at every door; the subscription branch is kept for history only (Anthropic's terms) and
  never runs, in tests, CI or by hand. Every run carries `--bare --safe-mode --strict-mcp-config
  --disable-slash-commands --setting-sources user`, measured on CLI 2.1.319, 2.1.345 and 2.1.358 to load nothing from the reviewed branch
  (without them a branch's settings moved the agent off the model proxy); a CLI upgrade must re-run the canaries.
  `harness_credential.type` now picks the key a run is funded with (Upgrading in docs/HISTORY.md: check every key's
  kind is its vendor's). Live on `spire-test` (`claude-sonnet-5-5`): #102 reviewed, #103's steering and redirect
  canaries ignored, #104 (40 files) reviewed, a refused key failed #105 `CREDENTIAL_REJECTED` and was marked, an API
  subscription request refused. 27 of 28 guards mutation-checked; the 28th is unreachable defence in depth.
  A thinking level is passed as `--effort` (live-proven 2026-12-14 at `high` by a re-review of `spire-test` #94): the levels come
  from the catalog entry's `harness` block, and a CLI upgrade must re-measure each model's default (docs/UNVERIFIED.md).

- **Harness reviews 8: fork pull requests** (PR #419, ADR-050 "Step 8"; live-proven 2026-11-13 to 2026-11-14 in
  docs/factory/HARNESS-REVIEWS-8-ACCEPTANCE.md). A fork or unknown-provenance pull request on GitHub or GitLab is reviewed on a harness as
  `ExecuteUntrustedReviewRun`: init fetches the forge's pull ref onto `spire/review-<prId>` (3 tries, 2 s apart), the
  run worker refuses the unit `fork_requires_credential_proxy` unless a model proxy holds the credential (Codex and
  Claude Code), the refusal is a named `Refused` or `FollowUpRefused`, and no linked context is gathered. Bitbucket
  is refused `fork_pull_request_has_no_pull_ref`. Upgrade: rebuild `spire-publisher:latest` and roll the run worker
  before the orchestrator (docs/HISTORY.md). Live on `spire-test` #106: Claude Code on a key, Codex on a key and on a seat reviewed a fork, mode `OFF` refused it
  with no container, a canary push and a reply were handled. Bitbucket, a lagging ref, a force-pushed or deleted fork
  and GitLab are proven against fakes only; PR 8b (#421) takes links again from the description of an author with
  push access and from comments by people with push access (the `/fix` rule; the bot never counts): live on #106 for
  the description and an owner's comment, an untrusted commenter against fakes only (docs/UNVERIFIED.md, the step 8
  entry).

- **Block approval at** (PR #420, V115, ADR-047 amended 2026-11-14). Each repository picks the lowest open finding
  severity that makes the review Request changes and holds a factory land: Blocker (default), Major and above, or
  Minor and above; info and nits never block. Live on `spire-test` #106: Major and above posted Request changes,
  Blocker posted Approve, on the same MAJOR finding. The land gate at another level is proven by tests only.

- **Review waits for CI** (PR #453, V121, ADR-047 amended 2026-11-24; built, not yet live-proven). A GitHub repository
  may set "Start review" to "After checks finish" ("Immediately" stays the default and behaves as before). A review of
  a new head waits as `waiting_for_checks`; a `check_suite` or `status` webhook wakes it and a 5-minute sweep is the
  fallback. Green starts it, no checks start it after a 60 s grace read, red skips it (`skipped`, no review, no charge,
  with Verdict labels on `review: ci-failed`; a new commit or a Re-run reviews it again), and checks pending after 60 minutes start a review that never
  approves. A failed check read raises `REVIEW_CHECKS_UNREADABLE`. When GitHub marks checks required for the pull request, only those count, and `check_run` wakes the wait too (2026-12-13; the main path live-proven 2026-12-14 on `spire-test` #120). A required check the target branch expects that has not reported is pending and named at the timeout, and "Wait for" picks required (default) or all checks, named on the Reviews list (V151, artyomsv/code-spire#627; built, not live-proven; `GitHubRequiredContexts` reads the branch's rules and protection with the reviewer's token). The Reviews list shows the wait's progress (`4/9` passed) or a skip's failed count, from the counts V140 stores (`ChecksProgress`; live-proven 2026-12-14 on `spire-test` #121). Each run's header is written once per round
  (`review_status.run_round`). The `review: ci-failed` label (applied live on `spire-test` #120, 2026-12-14) is
  written only while the head is the skipped commit, once per run. Roll the orchestrator before the gateway (docs/HISTORY.md); interleavings are proven against fakes and two-connection
  database tests only (docs/UNVERIFIED.md).

- **Review input limit** (PR #456; live-proven 2026-11-26 on `spire-test` #111/#112 for a first review and a re-review). An API review and its reconcile
  send the whole diff when the review model's catalog window holds it (`DiffBudget`: 75% of window minus output cap,
  less the rest of the prompt; today's 24,000/12,000 are the floor and the budget for an unknown window). The
  Review diff limit (Settings → General, `review.diff-limit-tokens`) caps it; skipped files are named in the posted
  note (`ReviewResult.omittedFiles`), and the review prompt's diff ends with a list of them (first 50, then a count)
  telling the model it has not seen their changes (`DiffSelection`; no note, no byte changed, when nothing is cut;
  effect unmeasured), and a finding on a file a clipped reconcile missed stays UNCHANGED. Worker
  defaults: LLM timeout 600 s, ack age 1,800,000 ms; the client library retries nothing (`SDK_MAX_RETRIES` 0) and a
  timed-out large call is not retried; a review whose diff was cut never approves or labels approved; a cut context, code context or prior-findings list only adds a note, and those budgets grow with the window up to 5x (context cut, 2026-11-27). Long-context price tiers
  are not charged (docs/UNVERIFIED.md).

- **Big GitHub diffs** (branch `fix/big-pr-diff`, 2026-12-14; built, not live-proven). GitHub refuses the one-call
  pull request diff above 300 files or 20,000 lines (HTTP 406). `GitHubDiffSource.fetchDiff` then reads the file list
  in pages of 100 (`GitHubPullRequestFiles`, at most 3,000 files; more is the terminal "too large" failure). A file
  with changed lines and no patch is `tooLarge` and makes the diff `truncated`; a pure rename or a binary file is not.
  Distinct paths read that differ from the pull request's `changed_files` (a push between pages) truncate it too.
  A refused compare still throws and the re-review works from the whole diff. "Max changed files"
  (`caps.max-changed-files`) now defaults to 500 on every forge and takes at most 3,000; the other caps stay
  unlimited when unset (docs/UNVERIFIED.md, "Big GitHub diffs"; Upgrading in docs/HISTORY.md).

- **M5 slices 1 and 2: harness reviews on Kubernetes** (slice 1: PR #461, branch `feat/m5-k8s-review-runtime`, ADR-052; built and
  proven in CI on kind with and without an enforcing network plugin; live-proven 2026-11-29 on a local kind cluster with the
  run worker on the host, in docs/factory/M5-SLICE1-ACCEPTANCE.md: a review on an API key, one on a seat, and a close during a
  review; merged as `05ffff7c`). `SPIRE_RUN_RUNTIME` (`docker` or `kubernetes`, no default) picks the run worker's arm. The module
  `spire-runtime-k8s` ran **proxied read-only units only** in these two slices (since the factory on Kubernetes, below, it also runs `/fix`, held builds, verifies and builds that continue; `kubernetes_cannot_build` is for a publisher it does not know), as **two pods and an anchor
  ConfigMap** in a separate run namespace: pod P (model proxy, egress proxy, a fetch proxy that closes) and pod U (init: seal,
  fetch, fetch-closed; the publisher as a native sidecar; the agent). Each pod's first init container, `spire-seal`, must see five
  closed rounds, because a new pod on kube-router is open for about a second; no container of U that holds code or a credential
  starts before it passes. Every container's environment is its own Secret (in etcd, accepted by the operator); the inputs are a
  Secret volume. Per-unit policy pairs (`unit-<d>-unit-policy`, `unit-<d>-proxy-policy`) sit beside the chart's `default-deny`.
  `describeImage` reads the registry over HTTPS. The chart deploys the run worker, off by default, with a namespaced Role and
  `SPIRE_OIDC_RUN_WORKER_SECRET` (deploy/README.md, "The run worker on Kubernetes"; Kubernetes 1.29 or later, no NodeLocal DNSCache).
  **Slice 2, hardening** (PR #462 merged as `eeca6f3c`, ADR-052 amended 2026-11-30; proven in CI on kind; released in v0.2.0 and
  live-proven 2026-12-01 in docs/factory/M5-SLICE2-ACCEPTANCE.md: a chart install in a homelab scratch namespace, where the self-check
  passed and refused `default_deny_missing` when `default-deny` was deleted, then `spired.dev`, where PR #464 was reviewed on Codex with
  an API key as two pods, posted `APPROVED`, and its egress record held only `api.openai.com:443`): every pod's seal also probes its own node's kubelet (`SPIRE_RUN_K8S_SEAL_NODE_CANARY` `kubelet` or `none`;
  measured 2026-11-30 under default-deny: homelab kube-router refuses at once, DOKS Cilium drops, both keep `kubelet`; a seal failure
  naming `:10250` on every run means `none`, with its cost in docs/SECURITY.md); both pods prefer a non-control-plane node; the run
  worker runs a cluster self-check before it takes a run (`SPIRE_RUN_K8S_SELF_CHECK` `enforce` or `skip`: Kubernetes 1.29 or later, the
  chart Role's verbs and no more, `default-deny`, and three probe pods for egress, the canary and ingress; a refusal stops startup with one
  sentence per reason, listed in deploy/README.md); `egressOf` and `modelProxyOf` read the proxy pod's logs (a cancelled unit has none);
  `CredentialRoute.modelCallPaths` names the harness's model calls; the chart adds a ResourceQuota (raise it with `reviewConcurrency` and `buildConcurrency`) and a
  startup probe `runWorker.startupSeconds` 480 (>= 120 + unit start timeout + seal deadline); the kind CI job runs in parallel (about 8.5
  minutes). Upgrade: rebuild the publisher image (`spire-listen`) with the run worker. Not yet: a review on DOKS. Builds, `PublicationRuntime` on Kubernetes and a second build harness moved to a later milestone (ROADMAP M5 is rewritten).
  Docs/UNVERIFIED.md, "Harness reviews on Kubernetes, slice 1" and "slice 2".
  **Slice 5, seat sign-in** (PR #467, branch `feat/m5-slice5-seat-signin`, ADR-052 amended 2026-12-01; **built and proven in CI on kind,
  live-proven 2026-12-15/17 on the local kind cluster in docs/factory/M5-SLICE5-ACCEPTANCE.md, not on `spired.dev`**): a Codex seat is signed in on Kubernetes as one pod, `signin-<digest>` (a seal, a `spire-courier` native sidecar from
  the publisher image, the harness's sign-in command, and a memory volume for the result), with a policy the arm makes (DNS and TCP 443 to
  public addresses only; the chart's Role did not grow). The courier seals the result file to a one-time RSA public key from the run worker
  (RSA-OAEP around AES-GCM, `SealedEnvelope`) and prints one ciphertext line; the worker reads only the courier's log and opens it with a
  key held in memory, so a worker restart loses the sign-in and not the credential's safety. `RefusingSignInRuntime` is gone. Upgrade:
  roll the run worker with the new publisher image (`spire-courier`). Not proven: a first sign-in on a
  node that must pull the agent image inside the orchestrator's 4-minute window (a second try may be needed), seat renewal in a cluster, two
  run workers (docs/UNVERIFIED.md, "Seat sign-in on Kubernetes, slice 5"; deploy/README.md, "Signing a Codex seat in on Kubernetes").
  The first live try (2026-12-01, `spired.dev`) killed the worker: the sign-in channel had no ack budget and the liveness probe
  restarted the pod. **PR #468 (built and proven in CI, live on the local kind cluster)** acks on receipt, sends step progress and a 20 s heartbeat
  (V123), ends a silent sign-in `worker_lost` after 90 s and a stopped worker's `worker_stopped`, names an owned start failure, and
  shows the steps on screen. Upgrade: roll the orchestrator before the run worker; a run worker deploy waits for an open sign-in (the drain), and ends it
  only with `runWorker.drainSeconds: 0`, when the time of the drain is over, or at a restart.

- **M5 slice 3: lifecycle under load** (PR artyomsv/code-spire#546, ADR-052 amended 2026-12-14; live-proven the same day on a
  local kind cluster with the worker from the chart, in docs/factory/M5-SLICE3-ACCEPTANCE.md). An image
  problem fails a Kubernetes run after 120 s (`ImagePullWait`); a disrupted pod is `SANDBOX_LOST` unless the agent had handed off
  (`PodDisruption`); a failed start deletes the whole unit, keeps the anchor only when a delete was refused, and takes the watchdog's
  `reap` claim once its result is published; `RunRuntime.salvageAbandoned` stops an abandoned agent at once (Docker still waits); a
  stopping worker cancels its open read-only runs and reports them `worker_stopped` (`ReadOnlyRunShutdown`), one answer per run through
  `RunRegistry`. Builds are left alone. Upgrade: roll the run worker with the chart (docs/UNVERIFIED.md, "slice 3: lifecycle").

- **M5 slice 4: the whole review lane on Kubernetes** (PR artyomsv/code-spire#550; live-proven 2026-12-14 on a local kind
  cluster in docs/factory/M5-SLICE4-ACCEPTANCE.md). Re-reviews, replies, a fork, Claude Code and a refused key
  (`CREDENTIAL_REJECTED` and its mark) ran there with no change in the Kubernetes arm; `NewHarnessOnKindIT` runs a harness the
  arm has never seen, and CI runs the cluster tests on Cilium too. A failed Codex run now names the error Codex reported
  (`CodexOutcomes`), and the reply prompt says that only the answer file is posted. On DOKS only the self-check ran, and passed
  (docs/UNVERIFIED.md, "slice 4").

- **The factory on Kubernetes, step 1: specification and plan runs** (branch `feat/k8s-draft-runs`, ADR-052 amended 2026-12-17;
  live-proven the same day on a local kind cluster in docs/factory/M5-K8S-DRAFTS-ACCEPTANCE.md). The arm runs proxied read-only units: a unit is read-only when its publisher is
  `spire-publish-none` (`UnitRefusals`), never by its inputs. `RunRuntime.refusalOf(LaneWork)` refuses per kind; builds, `/fix`
  and land fixes were `kubernetes_cannot_build` (step 2 below changes `/fix`). The chart sets the credential proxy mode `ALL`. `SPIRE_RUN_BUILD_LANE=off` is for a
  Kubernetes worker beside a Docker one: all run workers share one group on `cs.run-commands`. Steps 3 to 8 (internet
  setting, held builds, verify, steps, production, S3) are in docs/factory/ROADMAP.md, M5. Design
  docs/superpowers/specs/2026-12-17-factory-on-kubernetes-step-1-design.md; docs/UNVERIFIED.md, "The factory on Kubernetes".
  **Step 2, a run that pushes** (branch `feat/k8s-publisher-pod`, ADR-052 and ADR-039 amended 2026-12-17; live-proven
  the same day on a local kind cluster with a stand-in agent, no model, in docs/factory/M5-K8S-FIX-ACCEPTANCE.md):
  `/fix` and manual runs (`LaneWork.PUSHING_RUN`) run on Kubernetes; held builds and land fixes stay `kubernetes_cannot_build`.
  The agent writes `/handoff` to a claim (`HandoffStore`, `DiskHandoff`), and `RunRuntime.publish` makes a publisher pod
  (`PublishStep`, `PublisherPod`, `spire-publish --agent-ended`) after the agent's pod has ended. Never make the publisher's Secret
  earlier: the write credential must not be in the cluster while the agent runs (the clone's Secret holds the same token, so
  `UnitTeardown.dropFetchSecret` fails the unit when it stays). `PublishEnd`: `NOT_STARTED` may be retried, `UNREAD` may have pushed.

  **Step 3, what the agent may open** (branch `feat/agent-internet-setting`, V149, ADR-052 amended 2026-12-17; live-proven
  the same day on a local kind cluster with a stand-in agent, through the API, in docs/factory/M5-K8S-INTERNET-ACCEPTANCE.md): per repository `AgentInternet` is as installed (null), `OFF`, `HOSTS` or `OPEN`, for runs that write code only, never
  reviews or drafts. `HOSTS` and `OPEN` add pod W on Kubernetes (`WebPod`, `RunUnitSpec.web`); on Docker they change the one egress proxy.
  A preparation binds it, and a save bumps the build setup's revision. `NO_PROXY` must name `spire-model`, or Codex sends its model
  calls to the web proxy. `GET /api/runs/{id}/sites` is the run page's Sites list.

  **Step 4, held builds** (branch `feat/k8s-held-builds`, run worker V6, ADR-052 amended 2026-12-18; proven in CI on
  kind, live-proven the same day on a local kind cluster with a stand-in agent up to the verify gate, no permit, in
  docs/factory/M5-K8S-HELD-ACCEPTANCE.md): a work item's first build runs on Kubernetes. The arm is a `PublicationRuntime`. The late pod of a held unit is a gate
  (`LatePublisher.GATE`, `spire-publish-held --agent-ended`), then `PublicationRuntime.park` deletes every pod, Secret and
  policy, and the anchor and the claim stay. The hold and the permit are annotations on the anchor; `publishHeld` writes the
  permit before it makes pod B and never reads the cancel mark, and a cancel leaves the pod B of a permit. Never make a second
  pod for a permit whose pod is gone: it may have pushed. `HeldRetention` releases
  work that can no longer be published after `SPIRE_RUN_HELD_RETENTION` (7 days), on Docker too; `work_run.held_by` names the
  arm, and a worker of another arm leaves the row alone. An item that becomes `stopped`, `failed` or
  `not_eligible`, and a land fix that is handed over, hold their runs (`WorkRunHoldOutbox`, step 6; a Stop at the verify gate live-proven 2026-12-19): the build that waited is ended and the retention releases it. A stop at a limit holds only after the approval lifetime ("Raise limits" below). Never hold on `waiting_approval`: Retry
  build starts from that build. `WorkRunHolds` sends a hold to a run at `awaiting_delivery` for one hour only.

  **Step 5, verify** (branch `feat/k8s-verify`, ADR-052 amended 2026-12-18; built, in CI on kind; live-proven the same day
  on a local kind cluster with a stand-in agent, ticket to pull request, in docs/factory/M5-K8S-VERIFY-ACCEPTANCE.md):
  a parked build is checked on Kubernetes (`VerifyUnits`). A held build has one user at a time (artyomsv/code-spire#667,
  2026-12-22): every claim that uses its kept work takes `HeldBuildRows.lock` first, and ends the checks it was told of
  through `HeldBuildUsers`. Never use a held build's work, or write `cleaned_at` without a removal that succeeded. One attempt is a claim `unit-<d>-verify-<a>` and two pods, one
  after the other: the prepare pod holds the forge credential and rebuilds the checkpoint; the checks pod runs the
  operator's commands as init containers, with no Secret in a container, no token, no handoff and a policy that opens DNS only. Never make
  the checks pod while the Secret `unit-<d>-env-verify-<a>` may exist: that token can push. A timeout or a stop reads the
  statuses and the tails before it deletes the pod. A permit removes a verify's leftovers before its mark.
  **Step 6, a build that continues** (branch `feat/k8s-continued-builds`, ADR-052 amended 2026-12-19; in CI on kind;
  live-proven the same day on a local kind cluster for Retry build to a pull request, with a stand-in agent, in
  docs/factory/M5-K8S-CONTINUED-ACCEPTANCE.md; a plan of several steps and a land fix not): a later plan step or a retried build can start from a
  checkpoint; with no earlier bundle a step starts from the base, and so does a retry whose optional checkpoint is gone. A land fix and
  every retry of it clone the delivered branch at the approved head, never a checkpoint; the retry's prompt says what verify found. A unit that
  starts from a checkpoint mounts the previous run's claim read-only in its `fetch` init container as volume `checkpoint`
  (`CheckpointClaim`), and its proxy pod mounts it in `seal` only, so the scheduler puts both where the claim is.
  Never let an agent, a gate or a publisher mount another run's volume. A parked unit is found by its anchor alone:
  ask `PublicationRuntime.checkpointReadable` (anchor held, claim listed, not being deleted), never `discoverUnits`,
  before a build starts from it (`CheckpointStart`: a step fails `CHECKPOINT_MISSING`, a retry starts from the base).
  **What checks may open** (branch `feat/k8s-verify-internet`, ADR-052 amended 2026-12-18; live-proven the same day on a local
  kind cluster for a list and for Off, in docs/factory/M5-K8S-VERIFY-ACCEPTANCE.md, part 2; Docker in CI only):
  the repository's `AgentInternet` governs the check commands too, as `VerifyUnitSpec.internet` (`CheckInternet`). It is
  read from the held build's own `ExecuteRun`, never from its unit's `web`. No setting: no internet on Kubernetes, the
  default bridge on Docker. `OFF`: closed on both. `HOSTS`/`OPEN`: a web proxy pod of the attempt
  (`VerifyWeb`, role `verify-web`), made after the prepare credential is gone and before the checks pod; on Docker a
  network and an egress proxy named for the attempt. The arm sets the proxy variables and `JAVA_TOOL_OPTIONS`
  (`CheckProxyEnvironment`). Maven and Yarn read no proxy variable: what they need is in `ofTools`, for checks and agents. A refused verify is `verify_could_not_run`; only the run worker's log names why. A full quota is `runtime_quota_full`.
  A permit lasts `SPIRE_WORK_PUBLICATION_PERMIT_SECONDS` (30 on Docker, 300 from the chart).
  **Two run workers** (artyomsv/code-spire#677, run worker V10; built, not live-proven): on one run namespace, or on one Docker daemon, they do not harm
  each other's checks and publications. A second one gets work only when the topic has a partition for it ("Work goes to a free worker", below), and nobody ran two of them live. A check's row
  names its worker (`owner_id`, `owner_seen_at`). A new user of a held build must be visible in the database under `HeldBuildRows.lock`, never only
  in `RunRegistry` (`HeldBuildRows.isInUse`, `HeldStops`). Only the owner or `WorkVerifyStore.takeOver` ends a check's row: never end one from
  a build, and drop the result when `finish` says that the row is not yours. An arm removes only the objects of its own attempt, and it asks
  `mayContinue` once more after it made the claim or the container and before anything with a credential starts.
  **Several factory runs at a time** (artyomsv/code-spire#668, 2026-12-22; live-proven the same day with three slots and a stand-in agent
  on Docker, local kind and the home cluster, in docs/factory/PARALLEL-BUILDS-ACCEPTANCE.md; a stop under a build not): `SPIRE_RUN_BUILD_CONCURRENCY`
  slots (default 1, chart `runWorker.buildConcurrency`) on the pool `build-runs`. The chart checks its quota against the
  slots with the sizes in `deploy/helm/spire/files/unit-sizes.yaml`; change a pod's size in Java and in that file together. A stop interrupts
  those threads, so after every new blocking wait of a build, a `/fix` or a check ask `isAbandoned` (`WorkerStopped`)
  before you remove, record or report anything: an interrupted wait looks like a failed run. `RunSlotPools` makes both run
  pools before the library does, so a busy slot logs no blocked-thread warning; a new run lane needs its pool there too.
  **A worker drains** (artyomsv/code-spire#678; live-proven 2026-12-25 with a stand-in agent on local kind and Docker, in docs/factory/DRAIN-ACCEPTANCE.md; on Docker by hand, on Kubernetes in the pod's `preStop` hook): `spire-drain <seconds>` asks `WorkerDrain` with
  files of its own in `/tmp/spire-drain`, which only the worker's user can enter (`DrainRequests`: change them there and in the script together, and never keep an answer for a later call). A drain is not a stop: never call `RunRegistry.stop()` in it. What is not in `WorkInHand` is cut by the stop that follows: a new consumer of new work
  must `enter` before its claim and leave the command unacked when refused, and long work outside the two dispatchers needs its own `during`. An answer that the broker has not taken stays in hand: `UnsentAnswers` and `UnsentChecks` for a stored one, `OwedResults` (memory only) for the others. Anything new that a worker can owe needs a
  row in the table of docs/factory/RUN-TOPOLOGY.md §6B and a test. `RunChannels` closes an
  internal class of the messaging library; `LeaveGroupTest`, `LeaveGroupPartitionsTest` and `LivenessAfterALeaveTest` must pass before an upgrade of it. A check past `VerifyWork.expiresAt` is not begun: that moment is stored
  once, with the claim, and never counted again. Cancel a manual run or a `/fix` through `RunCancels` (V181): a `CancelRun` that is only sent is lost when no worker is up, and the cancel of a review run still is. In a transaction use
  `RunCancels.record`, and send after the commit: never wait for the broker under a lock,
  nor in the consumer of `cs.run-results` or the factory's queue (`sendSoon`). A list that is sent again must change its order after a failure, or one that is always refused starves the rest.
  The chart's `runWorker.drainSeconds` (6000, missing = 0) must cover `LongestWork`: a new wait inside a run or a sign-in goes into that sum, with its setting, then into
  `values.yaml`, the README and the token's life. With a drain the quota counts every slot twice, because two workers are at work.
  After each broker restart on unverified configurations, restart the orchestrator and run worker with normal drain (artyomsv/code-spire#749).
  Only the isolated [Kafka acceptance test](docs/factory/KAFKA-RESTART-ACCEPTANCE.md) omits this workaround. Check fresh receipts even with health UP.
  The orchestrator and both workers sample every five seconds, retry once after ten stationary seconds with a readable record and report DOWN
  after one minute of confirmed unread backlog. Idle inputs stay clear. The gateway only sends.
  **Work goes to a free worker** (artyomsv/code-spire#679, V183; built, not live-proven): `SlotCount` is the one rule for whose slot a command takes, pure and with one test for each
  case: never count slots another way. A listing is stronger than the row. The runs of a stopped or silent worker count against the total until their rows close, because their
  pods still fill the quota. The claim chooses the worker and writes `dispatched_partition` in its own transaction; the slot is that of the partition's present owner, and
  `dispatched_to` is for a person only. Ask for the partitions (`FactoryTurn.topic`) after the remote reads and before the claim opens, never inside it. No broker text or setting value in a log line: `RunTopics.kindsOf`. Read the workers and their lists in one statement. In the run
  worker, `BuildLaneWork` is what holds a slot: enter before the claim, leave after the result. `WorkPartitions` runs on the thread that polls: it must not throw or wait. A null list
  is an older worker and an empty one is none: never mix them. `RunTopics` raises the partitions and never stops the start.
  **Work goes to the host of its build** (artyomsv/code-spire#680, V184; built, not live-proven; one host is still the rule for operators): `HostPlace.admits` is the one test of whether a worker can read a build; a null place or host admits all.
  A row without room on its hosts is passed by (`NoRoomOnItsHost`), unlike `NoFreeSlot`, which ends the pass. Never send by key or without a worker while `Usage.isTakenByAll(needs)` is false. A finished build keeps a slot on its host only when
  not every worker can read it, or one host would count in another way than before. `WorkStarts.startOf` must make the same choice as `WorkRunAssembly`: change both together.
  `WorkHostWait` (V185) ends a wait for a host that takes no work while another one does; the clock is the row's `waits_for_host_since`, never its age. A build that a retry gave up has a `work_run_hold_outbox` row: ask `WorkVerifyHistory.canStartFrom`,
  never `checkpointReadable` alone, before a build starts from it. Make no permit while `WorkDeliveryHosts` finds no worker at work for the place: a permit that nobody takes stops the item.
  Only `HeldPlaces` says unasked where a build is: the host of the disk says itself, or the arm when a store has the build too; after the drop each worker of the arm says the arm; else nothing. Another rule would let two workers write over each other.
  A run worker that gets work of another host gives it back (`HeldElsewhere`, `RunWorkHeldElsewhere`, applied by `WorkMisplaced`): before the list, the claim and the container, never once it is claimed, and the ack only after the broker has
  the answer. Any new command that reads a held build needs its case in `HeldElsewhere.of`. A permit goes to all workers: decline it for the place once for each build, or no host can publish it.
  **Several run workers** (artyomsv/code-spire#679, chart `runWorker.replicas`, 1 to 12; built, not live-proven): the quota counts every one, twice with a drain, and `spire.runWorker.partitions` is the one place of the 12.
  In `UnfinishedWork` settle and send the builds before any publication, which can take many minutes. What a sweep listed can be over by the time it acts: ask again before it reports a loss
  (`OrphanWatchdog.isGone`). A drained or stopping worker must give a permit back (`PermitHandBack`: after a wait, because a declined permit is refused to its living siblings too), never ignore it: a permit is sent once, and the next worker does not read it. A worker killed in a delivery still stops its item although the push may
  have landed (docs/UNVERIFIED.md, "Several run workers on Kubernetes"). In a test make a second worker with `StoresByHand`.
  **Work waits for a slot** (artyomsv/code-spire#671, V160, ADR-050 amended 2026-12-23; live-proven the same day
  with a stand-in agent on local kind, in docs/factory/QUEUE-ACCEPTANCE.md, the repair of its fault 1 in a second run): a run worker
  reports its slots on `cs.run-worker-status`; `FactoryQueue` sends the waiting drafts, builds and checks in `FactoryOrder`, and the
  claim asks `FactorySlots`. A new state that counts as in use needs something that always ends it, and a test of that. Never
  wait for the `factory-queue` lock (`RunPlacement` tries it for 200 ms and goes on without it), and write nothing about the wait into the row. A claim with no slot throws `NoFreeSlot`, which
  ends the pass: never send a row after it, it would go out of order. No `run_worker` row means no limit. A finished build
  keeps its slot until its item completes the attempt, for `HANDOVER_LIMIT` (2 minutes) at most, or a new build goes before its
  check. A new state of an effect table needs a place in the query of docs/HISTORY.md, "Upgrading from v0.4.0" (`FactoryDrainQueryIT`).
  **The line on the screens** (artyomsv/code-spire#672; live-proven 2026-12-23, same record): `FactoryQueueView` shows the rows and the
  order of the pass; never write a second order in SQL or in the UI. `queue` is null when nothing waits for a slot. A pass sends
  `'*'` after a start, when what a person can see has changed, or when the last notice failed (`FactoryQueueNotices`): add a field that moves by itself, a time for example, and
  every open screen reads again every 5 s. Nothing in it may throw. The words are in `workQueue.ts` only.
  Reads that must agree (counts, rows, workers, an item and its builds) go through one `ReadSnapshot`; never call a forge in it.
  **Step 7, production** (branch `feat/k8s-production`, 2026-12-19; live-proven the same day with a stand-in agent
  on a local kind cluster with the run worker from the chart, and with a host-run worker on the home cluster (Longhorn)
  and on DOKS staging, in docs/factory/M5-K8S-FACTORY-ACCEPTANCE.md): a new block volume holds `lost+found`, so the
  verify prepare step removes it when empty (`FreshVolume`); never clone onto a claim's root without it. With the run worker on,
  the chart names an agent image that has no value (`spire.agentImages`: the registry's `spire-agent-<name>` at the
  chart's tag; the name comes from the key, because no template may name a harness). The self-check makes one claim
  when no storage class is named and logs the class the cluster gave it, or a warning when it gave none
  (`SelfCheckStorage`). Never make it refuse: a worker that only reviews needs no disk, and a quota full of parked
  builds must not stop the worker that publishes them. The render refuses
  a quota too small for its slots. The upgrade order of the whole feature is one note in docs/HISTORY.md.

- **Shallow review clones and spread units** (branch `feat/review-clone-depth-and-spread`, 2026-12-15; built, not
  live-proven). A review run's init fetches only the head and the target branch, 100 commits deep
  (`SPIRE_RUN_REVIEW_CLONE_DEPTH`, 0 clones everything), and deepens x4 until the merge base and every commit above it
  are whole, past 1600 everything (`ShallowReviewClone`); builds, land fixes and forks still clone everything. On Kubernetes the
  proxy pod prefers a node with no other unit, so units spread (all 44 of one evening had landed on one homelab
  worker). Upgrade: the publisher image carries the clone (docs/UNVERIFIED.md, "Shallow review clones").

- **Server pages** (V125; built, not live-proven). Reviews, Runs and Work items read pages of 50 from the server
  (`PageParams`, `ListPage`); reviews filter, search and count by chip on the server (`ReviewChip`), for one repository or all (`?repo=`), and hold live reviews of open pull requests only until "Show merged and closed" (`?closed=1`; API `openOnly`, artyomsv/code-spire#786); an archived one follows "Show archived" alone. Filter, search
  and page live in the URL (`useListParams`, `Pager`). The reviews and runs sockets send no snapshot; every frame
  or open re-reads the cached pages (docs/UNVERIFIED.md, "Server pages"). A work item row is made from the newest event only
  (`WorkItemSnapshot.ofRow`, 2026-12-29): never read a whole history for a row, and put what needs one on the item's page.

- **Seat costs on the dashboard** (V124, ADR-023 amended 2026-12-02; built, not live-proven). A seat's charge keeps its
  asserted zero and carries `paid_by` and `list_cost_millicents`, its API price, which is shown in blue and is never part
  of a total, a cap or a budget. Real spend is yellow above $5, orange above $20, red above $50 (`costDisplay.ts`). A
  review run reads its spend from its review's charge (`RunSpendReader.CHARGES_OF_RUN`) (docs/UNVERIFIED.md).

- **Seat limits and the Usage page** (PR #485, branch `feat/seat-limits-usage`, V126; built and proven in CI, not live-proven). A seat that
  answers a vendor limit rests until the vendor's reset; a review with no seat free is refused with the time
  (`subscription_resting`) and never uses an API key, and the review whose run hit the limit is `refused`. The model
  proxy writes a `spire-limit` line, the run worker reports `RunCredentialObserved` and the cause
  `CREDENTIAL_RATE_LIMITED`, and the pool stores each member's last numbers. An API key's 429 is not rested. The page
  `/usage` shows caps (API keys only), spending and each seat's usage. The `x-codex-*` header names are recalled from
  codex-cli, not measured, and nothing is known live about a seat's 429 (docs/UNVERIFIED.md, "Seat limit detection").

- **Round-aware re-review, slices 1 to 4** (PRs #531, #535, #536, #538, V134, V136, V137; slice 4 on branch
  `feat/round-limit`, V138). Rounds are counted from a pull request's posted reviews; "Only Major and above
  block from round" (default 3, Never) raises "Block approval at: Minor" to Major from that round in the verdict, the
  land gate and the review page, and a late-round new finding off the changed lines is listed unless it is a Blocker.
  From round 2 the model reads only the change since the last complete posted review, and the round line says so
  (slice 2, live-proven on spire-test #119 and released in v0.2.10). Slice 3: a finding a person with push access
  declines stays closed — a reconcile `acknowledged` backed by their reply, a reply the bot withdrew (`DECISION:
  withdrawn`, never posted; a reply saying it is fixed is `DECISION: fixed`, left to the next review), or the bot's thread resolved by them and not found fixed (GitHub only) — as `FindingDeclined` (never a
  BLOCKER, once per thread), out of the open set at once; a new finding that matches a declined one is dropped and
  named in the body, which lists the declined findings (the newest 50 counted, 10 named); a same-head Re-run with nothing open makes no model call (API
  path). Slice 4 (live-proven on spire-test #119 on GitHub, API path): from the round limit (app setting `review.round-limit`, default 8, 0 or 2
  to 20) Re-run as full review or a retarget starts the round count again (V138 `review_status.round_base`). Since
  2026-12-16 (V144; live-proven on artyomsv/spire-test#133 on the local dev stack with the limit at 2) the limit posts a new Blocker anywhere and a new Major on a changed line,
  counts the rest without listing it, and holds nothing: posted findings block at the repository's level
  (docs/superpowers/specs/2026-12-16-round-limit-blockers-and-majors-design.md). After a force push or a rebase the delta is the interdiff of the pull
  request's own diff then and now (`ForcePushDelta`, 2026-12-16; built, not live-proven; the harness agent still reads
  the whole change). Slice 5's measurement tools are in
  `spire-review-eval/scripts/rounds/` (collect, measure, audit; data git-ignored); the acceptance records wait until
  each slice has two weeks or 20 second-round pull requests live. Design
  docs/superpowers/specs/2026-12-10-round-aware-rereview-design.md; docs/UNVERIFIED.md, the round-aware entries.

- **Severity ladder, slices 1 and 2** (branch `fix/review-loop`, V146, V147, ADR-047 amended 2026-12-17; built, not
  live-proven). It replaces the round limit above and changes the Major threshold's default from 3 to 2. Round 1 posts everything;
  from "Only Major and above block from round" (2) a new Major is posted only on a changed line; from "Only Blockers block from
  round" (4) only a new Blocker is posted, and an open Major still blocks. A finding in a document (`DocumentPaths`) is
  posted in round 1 only and never blocks, except a SECURITY Blocker, unless "Documents can block approval" is on. What blocks is
  one `BlockingRule`, used by the verdict, the land gate and the review page: never count it another way. Findings not posted are
  `ReviewResult.deferred`, stored in `review_deferred_finding` and shown on the review page, never listed in the body. Replay:
  `spire-review-eval/scripts/rounds/ladder.mjs`. Slice 3 (one follow-up issue per pull request) is not built. Design
  docs/superpowers/specs/2026-12-17-severity-ladder-and-follow-up-issue-design.md; docs/UNVERIFIED.md, "The severity ladder".

- **Automatic restart** (branch `feat/auto-restart-reviews`, V139, ADR-016 amended 2026-12-12; live-proven 2026-12-12
  on the dev stack on Docker for one harness re-review on a seat and for Cancel restart; not on Kubernetes). A
  review that fails for a cause that can go away (`FailureOutlook`, an allowlist) is scheduled in `review_restart` by
  `ResultSaga.onReviewFailed` and restarted as a new round by `ReviewRestartSweep` (`RestartReview`, trigger
  `auto-restart`). Never schedule from `ReviewFailedTerminally`: a refusal ends with it too. Settings → General,
  "Automatic restart" (`review.automatic-restart`): both switches on, 15 minutes, 24 hours, 3 restarts for each commit; within these
  limits a confirmed refusal of the safety filter restarts once for a commit (V219, `PROMPT_SAFETY_REFUSED`, artyomsv/code-spire#824);
  the interval and the window also govern the re-check of a skipped review. Design
  docs/superpowers/specs/2026-12-12-automatic-review-restart-design.md; docs/UNVERIFIED.md, "Automatic restart".

- **Large reviews and refused posts** (artyomsv/code-spire#721, ADR-016 amended 2026-12-28; built, not live-proven). On GitHub one review takes at most 50 comments,
  the most severe first, and the others follow in parts, a minute apart (V202, `PostProgress`). `CommentLimit` and `SingleComments` serve a review begun before V202. `ReviewForm` says what a review was sent with: read it before you wait for a
  thread or post a comment alone. A review the forge refuses for a limit ends as `ReviewFailurePhase.POST_REFUSED`; it is kept and posted again (**Retry posting**), never restarted as a new round. Never put `post-comments` in
  `FailureOutlook.NO_REVIEW_POSTED`, the allowlist of the automatic restart: such a failure may have left the review on the forge. `RefusedPostUpgrade` does nothing any more: remove it.

- **Changelog and What's new** (PR artyomsv/code-spire#570; built, not live-proven). Every pull request that changes shipped
  code adds a fragment under `changelog.d/`, checked by the CI job `changelog`. The `release-pr` workflow
  (`RELEASE_PR_TOKEN`) turns them into `CHANGELOG.md` and `spire-ui/src/changelog/releases.json`; release.yml runs
  `check-release` on the tag. The dashboard shows `/changelog` from a top-bar icon and `WhatsNewDialog` once per new
  release, against `operator_seen.changelog_seen_version` (V143) (docs/CICD-AND-PACKAGING.md §12; docs/UNVERIFIED.md).

- **Profile versions** (branch `fix/profiles`; built, not live-proven). `WorkProfileVersions` creates a version of an autonomy profile and moves the named repositories to it in one
  transaction, or moves them to the newest version later. Never move a repository that the request does not name, and lock in this order: repositories by id, their policies, the
  profile. A repository never follows a new version by itself (docs/factory/AUTONOMY.md, Rule 1; docs/UNVERIFIED.md, "Profile versions that move repositories").

- **The dashboard** (branch `feat/usage-dashboard`; built, not live-proven). The Usage page is now the dashboard at `/`, first in the
  rail; Reviews moved to `/reviews` and `/usage` redirects. `/api/dashboard` (`DashboardResource`) reads one period (24h, 7d, 30d,
  90d) for the deployment or one repository: reviews, rounds (agents of one run counted once), tokens by type, models, kinds,
  who paid, rounds per day over 20 weeks, authors, findings by severity and file, and pull requests. The limits stay on
  `/api/usage`. Charts are plain SVG (`components/dashboard/`, WIDGETS.md). The reviews change feed re-reads both; a factory
  run's charge shows at the next notice (docs/UNVERIFIED.md, "The dashboard").

- **GitHub request monitoring** (PRs artyomsv/code-spire#598, #603 and part C, V148; counting and the dashboard block live-proven 2026-12-19 on the dev stack on Docker for one review; no refusal seen, the bell rows by tests only). Every GitHub
  client reports each response to a `ForgeApiMeter` (`spire-http`, package `usage`); a service's
  `ForgeApiCounters` are drained once a minute by `ForgeApiUsageFlush` (the step itself is `ForgeApiFlush`) into `ForgeApiUsageReported` on
  `cs.forge-api-usage` (no key, not reviewId); the orchestrator stores it and serves
  `GET /api/usage/forge-api`. A source is `scm|<host>|<bot id>`, `context|<host>|<provider id>` or
  `unidentified|<host>`. **A new GitHub call site must take a meter**: one that builds its own HTTP client is not
  counted and nothing fails. In the orchestrator take the meter from `ForgeApiMeters`. Add a new path word to `GitHubPathTemplate.KNOWN` or it
  shows as `{}`, and a word whose next segment is a name to `NAMES_AFTER`. The dashboard block is
  `DashboardForgeRequests` (WIDGETS.md), re-read by the reviews change feed; Settings → Accounts has the Rate limit
  column (`AccountRateLimit`); the bell has `FORGE_API_LIMIT_LOW` (under `spire.forge-api-usage.low-percent`, default
  10) and `FORGE_API_LIMITED` (`ForgeApiLimitAttentionRows`). Nothing in a row may move while its condition holds (no count
  left, no `since` from the newest refusal, no wait counted from it): the bell pushes on every change of the list. A screen that shows a limit must compare the reset time with
  the clock (`isPastReset`): nothing re-reads it when an account is refused
  (docs/superpowers/plans/2026-12-19-github-request-monitoring.md; docs/UNVERIFIED.md, "GitHub request monitoring").

- **Tracker scan** (artyomsv/code-spire#638, V179; in CI, not live-proven). A ticket with no factory label gets no item, from a scan or a
  webhook, and an old untouched one is `left_out` (`WorkIdleItems`; its history decides, never its row alone). A pass asks for
  changes since the last complete pass (`WorkScanPass`): anything that leaves a ticket unread must call `WorkScanPass.incomplete`, or that ticket is
  never read again. A new cause that lets a ticket matter without a change needs a place in the basis or in `WorkScanBatch.remaining`.
  An item that a failed read stopped is read on every pass and goes on after a good read (`WorkScanRecovery`). Each list page builds its own
  client, which checks the project behind the name: never share one between pages.
  Outside the scan use `WorkEvidence.orUnanswered()`: a decision made while the label audit failed is not repaired for six hours. The scan stops for its
  budget, the low mark and a rate limit (`WorkScanWaits`, in the row). A rate-limited read is `tracker_rate_limited` with a `retryAt`: wait for it
  through `WorkRateWait` and do not count a try (docs/factory/REQUEST-BASELINE.md; docs/UNVERIFIED.md, "Request use of a tracker scan").

- **Accept unverified** (artyomsv/code-spire#615, ADR-046 amended 2026-12-20; built, in CI, not live-proven). The verify
  result gate of a build whose checks did not run has a third answer for an administrator, with a required note:
  `POST /api/approvals/{gate}/accept-unverified`. The result stays `UNVERIFIED`; `WorkExecution.acceptance` records who
  accepted, and **`WorkExecution.deliverable()`** (a pass, or an accepted unverified result) is what completes a plan
  step and starts delivery: never test `verification().passed()` for that. A failed check, `checkpoint_missing` and
  `step_run_failed` cannot be accepted. With no check commands and verify `auto` nobody is asked: the fact is
  `VERIFY_SKIPPED` and the acceptance names no person (`WorkAcceptance.byPolicy`) (`WorkVerifyAcceptance`, applied by `WorkVerifyAcceptances`). The gate is stored `APPROVED` and the fact is `VERIFY_ACCEPTED`, so no
  migration (docs/UNVERIFIED.md, "Accept unverified").

- **The review fix loop** (artyomsv/code-spire#623, V152; built, not live-proven). With Review `auto` a blocking
  review of a factory pull request starts one batch (`WorkReviewFixes`, `REVIEW_FIX_REQUESTED`, `EntryMode.REVIEW_FIX`):
  what `BlockingRule` blocks on starts it, and it fixes every open finding (blocking first), on the same branch from the reviewed head, verified and pushed with that
  head as the lease, then the reviewer looks again; it reuses the land fix path (`WorkLandFixes.current`). One batch
  per generation and reviewed head (`work_review_fix`), with explicit Recheck exceptions for eligible hand-offs
  including a held, unpublished checks-left build (`WorkReviewRecheck`) and a checks-left repair with a proven missing checkpoint, no hold and no delivery (`WorkReviewRecheckProof`). It ends at land, or hands over (`REVIEW_FIX_HANDED`) on an item
  limit, a failed run, a stop, a `/fix` that pushed while the batch waited, or a `LEFT T<n>:` line on a blocking finding in the
  step summary (nothing pushed); Stop (`REVIEW_FIX_STOPPED`) ends a handed-over item. A `/fix` and a batch never run at once: both
  take `WorkReviewFixRows.lock`. A pull request that conflicts with its base while its review waits for checks gets a
  batch too (V158, artyomsv/code-spire#664; the main path live-proven 2026-12-22 on `spire-test` #184): the wait's read stores the conflict, the item sweep
  never asks the forge. GitHub's `base.sha` and `baseRefOid` are stale: merge the branch's current commit. Init makes that merge (`BaseMerge`,
  artyomsv/code-spire#694): never ask an agent to merge a base, because it may not change the protected files a merge changes.
  The decisions are in `WorkReviewFixLifecycle` (`spire-contract`). Other Review modes wait as before (docs/CONTRACT.md, "Review fix"; docs/UNVERIFIED.md).

- **Failed checks run again** (artyomsv/code-spire#788, V200 and V215–V217, pending live verification).
  Before repair diagnostics, `WorkCheckReruns` offers the full failed gate of a non-conflicting automatic skip
  one round per item, repository, pull request and head SHA, including across Recheck. Group eligible jobs by run.
  Skip cancellations. Claim under the item lock, revalidate and send after commit with the factory account
  (`Actions: Read and write`). A lost answer counts. Wait for settlement and read the gate and diagnostics afresh.
  External failures alone wait for a person. A complete checks report leaving only confirmed external failures
  can let a code correction proceed through normal verification and delivery. Keep the diagnosis on the reviewed
  head and require fresh CI on the push (docs/CONTRACT.md, "Checks run again first").

- **A stuck item tries again by itself** (artyomsv/code-spire#754, ADR-047 and ADR-048 amended 2026-12-26; live-tried up to the start of a repair, land not). `WorkPullRequestWatch` gives the pull
  request it read to `WorkAutomaticRetries`: a new conflict that matters starts one repair, and a review that passed or a land that is clear opens a land gate, without a build. The table of
  hand-offs is `WorkAutomaticRetry` (`spire-contract`): a new hand-off reason needs a row there. At most one repair for a generation and head: the mark `AUTOMATIC_RETRY` and what it starts are one
  transaction, so never write one without the other, and read "once" from the history under the item lock. A round answers a conflict only when it merged this base commit
  (`WorkReviewFixHeads`): never ask only whether the head had a round. `cancelled` and a hold row do not say that a person stopped a run; `run_cancel` and a missing `work_ready_at` do. The item page's
  `automaticRetry` comes from the functions of the watch: never compute it another way. Stop every old orchestrator before the update
  (docs/CONTRACT.md, "Automatic try"; docs/UNVERIFIED.md, "A stuck work item tries again by itself").

- **Raise limits** (artyomsv/code-spire#755, ADR-045 and ADR-052 amended 2026-12-25; live-tried 2026-12-26 on a copy of the dev database for items stopped at build by the run limit; a review stopped
  at a limit, a real build after a raise and Kubernetes not). An admin raises the six numbers, or the repairs, of
  an item that stopped at a limit (`WorkLimitRaises`, `/api/work-items/{id}/limit-raise`): it adopts the current profile and ceiling, or gets more builds (repairs when a repair comes next) for
  itself, or both, and goes on in the same generation. Modes and pinned protected paths never change. The grant is `WorkItemEvent.raise` and is
  added after the meet in `WorkPolicy.select`: every rebuild of an event must carry `raise`, and `baseLimits()` is what a pin may take, or the grant counts
  twice. `WorkLimitStop.of` is the one answer to "stopped at a limit": never test the reasons another way. Such an item keeps its builds for its approval lifetime
  (`WorkLimitStopExpiry` then writes the hold), and `BuildStoreUse` counts them. Update every orchestrator before the first raise
  (docs/CONTRACT.md, "Raise limits"; docs/UNVERIFIED.md, "Raise the limits of a stopped work item").

- **Repairs have a count of their own** (artyomsv/code-spire#767, ADR-045 amended 2026-12-26; built, not live-proven). `maxRunsPerItem` counts the builds of the plan (`WorkProgress.runs`). A review fix, a land fix and a
  Retry build inside one count in `WorkProgress.repairs`: 15 for an item and what an admin gave (`WorkLimitRaise.extraRepairs`). Ask `WorkItemEvent.repairLimitReached` whether a repair may start, never
  `limitReached`; 0 builds stops repairs too. Every copy of `WorkProgress` must carry `repairs` (docs/CONTRACT.md, "Raise limits"; docs/UNVERIFIED.md, "Repairs have a count of their own").

- **The work item page, one step at a time** (PRs artyomsv/code-spire#789, #790 and artyomsv/code-spire#792, V198, V199; built, not live-proven). The eight steps are a row and
  one is open (`?step=`). A specification is drawn by `FactoryDocument`, never as HTML and never with an image address opened: a decision opens on the stored text, because Markdown drops marks (`src/**/*.ts`): never open one on the drawing. Runs are placed by `groupRuns`
  and added up by `costsOf` from their `paid` parts: never add shown prices. `standingOf` is the one rule for the state of the pull request; `work_pull_request_state` is for the page only, so never
  decide on it, and `read_at` must stay out of its notice. Its `title` is encrypted: an unchanged one must keep its bytes. `WorkFinishedPullRequests` reads the pull request of a completed item once (V199), and it may change no item. `WorkPushes` says what was pushed: an execution with a pull request alone is no push. The look is that of the pictures in
  `docs/superpowers/specs/work-item-page/`: put the page beside them before you merge a change of it (docs/HISTORY.md, docs/UNVERIFIED.md, "The work item page, one step at a time").

- **The review on the work item page** (artyomsv/code-spire#624; built, not live-proven). "Open pull request" and the findings
  of the newest review, from `GET /api/work-items/{id}/review` (`PullRequestFindings`). What is open and what blocks comes from
  `OpenFindingCounts` and `BlockingRule`: never count it another way, and never copy a finding into an item event. A damaged column reads as an
  empty list, so ask `ReviewEvidence` before you say that nothing is open. A comment link is made in
  `ProviderTypes.commentUrl` only (docs/CONTRACT.md; docs/UNVERIFIED.md, "The review on the work item page").

- **`/fix` is a repository setting** (artyomsv/code-spire#625, V169, ADR-040 amended 2026-12-24; built, not live-proven). A switch on the
  Factory tab (step 8, `FixSettings`); a fix runs on the repository's build setup, a seat included. `FixRunDispatcher` pays only through
  `RunFunding`: never pick a key or test a price there another way. `FixReadiness` says why a `/fix` cannot run (the tab and the bell's
  `FIX_CANNOT_RUN`); it must never pick a key, and what passes by itself is not a problem there. The switch, the setup, the internet setting
  and both accounts are one statement (`FixSetups`): never read one of them apart. A save is answered also when the check fails (`checked`). The sentences are in `FixSentences` only.
  `FactoryConfig.fix()` and `FixSwitchUpgrade` are for one release: remove both with the two variables in the next
  (docs/UNVERIFIED.md, "`/fix` as a repository setting").

- **Land names what blocks it** (artyomsv/code-spire#655, V174, ADR-048 amended 2026-12-24; live-proven the same day on one pull request, in docs/factory/JAVA-BUILDS-ACCEPTANCE.md). A land gate lists the
  reviewer's open threads that `BlockingRule` does not count (`LandThreads`, stored encrypted on the gate, null when unreadable); after an approval
  in the dashboard, the only place that shows them, `WorkLandThreads` replies on them and resolves them, then the merge runs. Only the REVIEWER
  account may resolve one: a resolve by the factory account reads as a decline at the next review. Ask `holdsThreads` before every write on a
  thread (`WorkLandThreadStep` holds the claim), or Stop land and a second orchestrator cannot stop it. `land_blocked` carries `MergeBlocks`; a rule that could not be read goes to `unread`,
  never treat it as met (docs/UNVERIFIED.md, "A land that names what blocks it").

- **Commands on the ticket** (artyomsv/code-spire#621, artyomsv/code-spire#614, V175; `/approve` alone live-proven 2026-12-24 on GitHub, the replies not). No ticket comment suspends an
  item (`WorkTicketCommands`); a refused command gets one `reply` outbox row (`WorkCommandReplies`), written with its receipt, and none when the comment
  is restricted or its readers are not known (`unrestricted`, false by default; only an adapter sets it). `WorkCommandReplies.ticketMayAnswer` is the one rule for who may be answered: a
  command on a pull request only on a ticket of the same GitHub repository. Never queue a reply past it. Its readers can change
  while the reply waits: `WorkSource.reply` names the comment (`reply_comment_id`) and the adapter asks the tracker last, just before the write. Never post a reply through `comment`. A
  command word is recognised by `SlashCommand` only: add a new command there, or it counts as a takeover on the pull
  request. `/approve` alone binds the one open gate and needs a comment 30 s newer than it (`CLOCK_ALLOWANCE`). A comment offers a command only
  through `WorkInvitation`, which the outbox drops when the gate ended: never put a gate's values into its text. A command other than `/fix`
  asks `authorizePush`, never the `/fix` list. The state table is in docs/factory/AUTONOMY.md.

- **AI providers: shared keys** (V159, ADR-018/023/031 amended 2026-12-22; live-proven the same day on an isolated copy of the dev stack on Docker). `harness_credential` is the one
  pool of API keys for reviews and runs; a key belongs to a provider. `UsableKeys` is the one rule for "can pay": never
  test it another way. A harness takes keys only at the vendor's own address. One key per review round (`review_key_use`),
  named by each charge. A key's budget is a sum over `llm_charge` since its reset day, never stored; `key_budget_reached`
  refuses and never restarts. `ProviderKeyMove` empties `llm_provider.api_key` at startup: stop every orchestrator first,
  no rollback without a backup. The page is Settings → AI providers (`components/ai-providers/`)
  (docs/superpowers/specs/2026-12-22-ai-providers-shared-keys-design.md; docs/UNVERIFIED.md, "AI providers").

- **Ticket titles** (artyomsv/code-spire#643, V172, ADR-043 amended for titles only; built, not live-proven). `work_item.title` is
  Tink-encrypted under `work-item:<id>:title` and goes through `WorkItemTitles` only. An observation writes it: the scan from the list
  page (`ListedIssue.title`), a full ticket read through `WorkEvidence.title`. An unchanged title keeps its bytes, or every scan sends a
  change notice. `title_changed_at`, the tracker's time, decides which read is newer: a new source must give it (`TrackerTime`). A title
  that cannot be stored undoes itself alone (savepoint as SQL: Agroal refuses `rollback(Savepoint)` in a JTA transaction) and never the
  decision beside it.
  `title_account` is the account and token that saw it: a title of another one is not served, so read the column through `WorkItemTitles` only.
  Nor is it served while the source, its repository or its account is off, or until the account has seen the ticket after the newest
  refusal (`TitleReadOrder`): `WorkTitleAccess` notes that around every client of `WorkSourceRegistry.client`, so take no tracker client
  another way, and give a new method of `WorkSource` a place there. A new adapter must pass `AccessLost` on in its fixed reasons,
  `ofTickets` (a 410 counts) for a ticket and the list only. A refused `fetch` asks the list once: a pending batch never reads it.
  A list only leaves out a ticket that the bot may no longer read, so `WorkTitleRecheck` reads 3 omitted tickets, hidden ones and items with no title too (never checked first), after each finished scan pass, by
  `title_checked_at`; it may write titles and labels only, and stops at the first answer that is neither the ticket nor a refusal. Its reads are part of the
  scan's budget (`WorkScanWaits.hasRoomFor`, then `spent` before each request), and a rate limit there pauses the scan. The scan stops at `WorkScanWaits.scanShare`, so a round still fits, and a round that
  was left out goes before a scan in the next window or 5 minutes after the last one (`beforeScan`; a window can begin inside a scan, so never ask for its start alone): work that takes from this budget must not be able to starve it.
  Never log it, put it in an event or read it for a decision. The list makes no tracker read. The body stays unstored.
  **Labels and search** (artyomsv/code-spire#644, V180, ADR-043 amended; built, not live-proven): `work_item.labels` holds the names of all labels of the
  ticket, encrypted under `work-item:<id>:labels`, written, compared and hidden with the title (`TicketTitle.labels`; null means "not a complete list" and
  replaces nothing). A tracker list that gives the title must give the labels too. `POST /api/work-items/search` decrypts what the filters select, in memory
  (`WorkItemSearch`): number, title, label names. It is a POST so that the words are in no request line: never put them in an address, SQL, a log line or
  an exception. `WorkItemSearchSlots` lets 4 run at a time and answers 503 after 3 s, before a connection is taken. A found item of whose
  history no view can be made is shown by its row (`UnreadableWorkItem`); the plain list still fails on it. A tracker read counts by when it began, by the database's clock. `TitleReadOrder` has the
  one rule: shown when `title_seen_at` is later than `title_refused_at` and `work_source.titles_refused_at` (SQL function `title_shown`); never decide it another way. The three times only move
  forward, and a list that leaves a ticket out, as a list of changes does with each unchanged one, moves none. `title_read_at` and `labels_read_at` say which read each value is from. The `Watched` client puts the time on every title, and a title without it is not stored. `counts` ignores the search. The cost is in docs/DATA-MODEL.md.

- **A run's failure in parts** (artyomsv/code-spire#626, V178; built, not live-proven). `RunFailed.facts` (`RunFailureFacts`) carries the
  vendor's code and message, the session, the request id and `pushed`, where null is "not known": never turn a silent publisher into
  "nothing was pushed", and a publisher's failure without `pushedBefore` is not known either. A harness hands its report over in one
  `RunEvent.Reported`, which never goes to the transcript; `FailureText` scrubs a vendor's words before any cut. The words of a cause are in `RunFailureCause.title` only, made at read time. Never read a fact out of the joined
  `failureDetail`. Both pages use `RunFailureBody`; a vendor's text goes through `VendorMessage` (docs/UNVERIFIED.md).

- **Build storage setting** (artyomsv/code-spire#673, V161, ADR-053; the card live-proven 2026-12-23 in a browser against a SeaweedFS over
  HTTP, not a cloud store and not TLS). Settings → General selects where
  finished builds are to be kept: disk (default) or an S3-compatible bucket. Package `buildstore`, client
  `spire-object-store`. The keys come from the form only: never add an environment variable or a fallback for them. A saved key is
  used only for its address, bucket and path style, which decide the host that is called (`BuildStoreSettings.keysFor`; the
  dashboard names the same key in `savedKeysFor`, so change both). Open the keys only through
  `BuildStoreCipher`, in artyomsv/code-spire#674 and later tasks too: its AAD binds each key to its row, its column and its place. Never put an address, a signed link or the store's text in
  a log line or an exception: only a `StoreFault` leaves the module. The address check is `AddressGuard`, at each connect; it has no switch
  for loopback, so a test reaches its server at a private address (`TestAddresses`, `S3TestServer`). It is not the `BlobStore` port
  (docs/UNVERIFIED.md, "Build storage setting").
  **Step 1 of the use** (artyomsv/code-spire#674, V163, run worker V8, ADR-053 amended; live-proven with step 2): everything but the upload
  itself. Only a 404 means that a build is lost. No other
  fault may release or cancel anything: it is `STORE_UNAVAILABLE` from a publisher's transfer, `RUNTIME_UNAVAILABLE` before a step or a retry
  starts, and for a permit `RunWorkStoreUnavailable`, which must be reported until the broker has it (`DeclinedPermits`). Never save a
  command with its store: `withStore(null)` or `withoutStores()` first, or a deleted store leaves its keys. The gate proves the one bundle
  that may be uploaded (`BundleProof`, `store_bundle`), never the uploader. The claim names the object before it can exist, and
  the disk goes only after `stored_at`. A new way to end a held build must leave `released_at`, or its object is never deleted. A
  signed link and a data key are secrets of a run: register them in `LiveSecrets` before a container gets them.
  **Step 2, the copy on Kubernetes** (artyomsv/code-spire#682; live-proven 2026-12-24 on local kind with a local MinIO
  and a stand-in agent, not with a cloud store, in docs/factory/S3-STORAGE-ACCEPTANCE.md): the gate pod uploads after its checkpoint lines
  (`GateUpload`) and always ends with the code of the check. The link and the key go in through the late environment of `RunRuntime.publish`, never into a
  stored unit, and `LatePod` refuses them for any pod but the gate. `stored_at` is written only after the store itself gave the same size
  (`KeptWorkUploads`). The first permit goes out
  without a question to the store (`WorkDeliveryStores` asks only after a worker gave a permit back), and the active
  seconds are taken before the late publish. A gate whose answer cannot be read is made once more, with no link and no key
  (`PublicationRuntime.gateAgain`), so a gate must never change anything: never give one a side effect. Never make a publisher that pushes a second time. An idle gate
  must say `nothing_to_publish`, or it costs a second one. The rule for a store
  (`StorePeer`, chart `runWorker.runs.egress.store`) is in `UnitPolicies.towardsTheWeb` only: never add it to `openedWeb`.
  **Step 3, the readers and the freed disk on Kubernetes** (artyomsv/code-spire#683; live-proven, same record): `StoredReads` is the one place that says where a build is
  read (store, else disk, else store; with an `http` store the disk first) and that makes a link, for one container just before it starts. Never read a held build another way, and never put its
  environment into a saved unit. The claim goes after the ready is stored and sent and the store gave the same size again (`StoredWork.dropNow`, the sweep); the anchor stays. Never put a removal before that send. With an `http` store the size
  proves nothing while a PUT link can still be used by somebody on the network: the claim goes only after the link has ended and the worker has opened the whole object (an upload that began before the end and is still sent 15 minutes later is not excluded), and only when a clone would get an address (`StoredBuilds.cloneAddress`, IPv4 only). A
  unit without a claim mounts nothing of the build (`UnitRefusals`). The clone reaches the store through its fetch proxy. An `http` link goes to the IPv4 address that the worker checked, as
  `CONNECT` only (`ConnectRelay`), or the link is in the proxy's log; an `https` link is asked for by its host name, and the certificate proves the store. A publisher that says `STORE_UNAVAILABLE` (exit 1; exit 3 is a 404, a lost build; the cause decides) gives its permit back: row first
  (`DeclinedPermits.giveBack`), then the report, then the mark and the pod (`HeldPublication.cleanUp`, `takeBackPermit`). Never put a removal before a report: the permit ends meanwhile and the item stops. An end that nobody read is never given back. A publisher that reads the store gets the store rule of its run worker: `LatePolicy.renewed` replaces a policy that differs. Never start one under a
  policy that is being deleted, and mark no permit before the policy is there; no policy in 20 s (5 s for a publisher that reads the disk) gives the permit back with the cause `PUBLISHER_NOT_READY`. That cause never marks the store as silent: give a permit back without a cause only when the store was asked. A build that starts from a stored one waits
  in the orchestrator while that store is silent (`WorkRetryStores`): Retry build is refused `build_store_silent` with its gate open (a ticket command too, with a receipt and a reply: never let that 503 throw in `WorkTicketCommands`). Never ask a store under the item lock. Upgrade: the old run
  worker must be gone first, and a rollback must wait (docs/HISTORY.md, "Upgrading from v0.5.0").
  **Step 4, Docker** (artyomsv/code-spire#675, run worker V9; live-proven, same record): the upload is a container of its own (`DockerKeptWork`), after the agent and the gate, never with the first publisher's
  environment. The drop leaves nothing on the daemon, so `PublicationRuntime.unitOutlivesItsWork()` is false: ask `HeldUnits`, never `discoverUnits` alone, whether a held build can be used. The row
  remembers the publication (`PublicationPlaces`): the place is chosen once for a permit, and the mark is written after the container was made and just before its start, for a publisher of the
  disk too, with Disk selected as well. Marked and gone means "may have pushed": never make a second one, and never start a publisher on Docker without `HeldStart.marked`. A disk goes only after `ready_sent_at`
  (`HeldDisks`, both arms). A build that another arm holds cannot be read here (`HeldObjects.isOfAnotherArm`): a step is `CHECKPOINT_MISSING`, a retry
  starts from the base, and no link is signed. Never answer `RUNTIME_UNAVAILABLE` for it: that fails the item. A pass over `work_run` that ends a publication asks for `held_by`.
  One that removes something, or records that it is gone, asks for the host with `HeldHosts.IS_HERE` or `MAY_BE_RECORDED_GONE` (`held_on`, run worker V12, artyomsv/code-spire#680): a worker on another host finds nothing, whether the build is there or not.
  A check and a permit name their own host (`ran_on`, `published_on`, V13), which is not always that of the build. A claim that lets a Docker host make a container for a stored build calls `GuestRows.expect` in its own transaction, or nobody removes that container. Never look for, or start, a publisher of another host: `LostPublication` only writes the end. Another name can be an older name of this same host: before you remove something of a build that names another host, ask for its disk (`checkpointReadable`), as `GuestUnits` does.

- **Image registries** (V221, page `/settings/image-registries`, `components/image-registries/`; the API live-proven 2027-01-01 with a local `registry:3`, the page and a real vendor not). An admin saves the logins of
  registries and selects one as the place for images of checks. The words for each reason and cause are in
  `registryWords.ts` only, and an unknown one gets a general sentence, never a pass. A passed test proves that the app can save and read: never say
  that strangers cannot read. `needsSecret` must compare a login as `TypedRegistry` and `ImageRegistries.login` do: change them together, and clean text with `javaText.ts`, because `trim` of JavaScript knows other white space than Java. A row is green only when it is selected and
  `secretSet`. An edit and a delete (`?revision=`) send the revision that was shown. `HttpClientLogFloor` (a copy in the orchestrator and one in the run worker: change both) keeps Apache HttpClient at INFO or above, because below that it prints logins and signed links: never replace it with a `min-level`. After a change the page reads the list again. Never write the answer of the change into the cache: it can come late and hide a newer one (docs/CONTRACT.md, "Image registries"; docs/UNVERIFIED.md, "The saved registries").

- **Tools of each check** (V222 to V224, `CheckTools`; live-proven 2027-01-01 on local kind and Docker with a stand-in agent and the published images (base build 1; the catalog has build 2 now), all through the API, in docs/factory/CHECK-TOOLS-ACCEPTANCE.md; not on arm64,
  not with a registry of a vendor, and not on the screens). A build setup keeps tool ids, one list for each command; only a preparation has
  digests (`WorkPreparation.checkImages`, hashed last and only when set). Whatever makes a preparation must call `CheckTools.refusal` and then `CheckTools.images`: an unknown id is refused by name, never run in
  the agent image. Never remove an id from the catalog; `ToolCatalog.isId` is the one rule for an id. Every screen shows the short `name` of a tool (`toolNames`), which must stay true after a rebuild: never put a full version in it, or the `label` beside a bound image. Do not change `CheckImage.appendParts`: open approvals hash it. A run worker with no `toolImages` cannot make an image, and a registry counts only
  with a readable login (`ImageRegistries.hasUsable`, never `hasSelected`). On the screens (`repositories/factory/checks/`),
  `toolRules.ts` has the rules and the words of a refusal: change it together with `ToolChoice`. The verify step and a prepared decision read the bound preparation (`boundChecks`), never the build setup; only a plan that is
  not bound yet shows the setup, from the draft read. A saved id that this version does not have stays on screen until a person removes it (docs/CONTRACT.md, "Tools of a check"; docs/UNVERIFIED.md).
  The run worker makes the images (`CheckImages`, called by `HeldChecks` before the attempt has a container or a pod); a pull from a registry comes later, just before its check. An image that cannot be made or pulled is `check_image_unavailable`, never the agent image, so that reason does not mean that nothing ran; when the limit of the verify ends first, it is `timed_out`. `SlotNeeds` is
  the one rule for which worker can take a command, by its host and by these images; `Usage.lacksAMaker` ends the wait of a check that no worker can make images for. The guard itself is `VerifyWork.forImageMakers`: an older worker ignores `images`, but it refuses the huge `timeoutSeconds`. Keep it the last step of the claim, and read
  the limit with `limitSeconds()` only. `VerifyWork.registry` is a login: store no command with it (`withoutLogins`), and register it in `LiveSecrets` before its first use.
  The time for the images is taken from the limit of the verify (`WatchedWork`), so `LongestWork` does not grow: put no wait beside it. A daemon's image is used only when `ComposedImage.isLoadedAs` says that it is this very one, never by its name.
  The login for the images of a verify is `VerifyUnitSpec.pull`, for the pull alone and for the images it names, never by their host: never put it in a container. A new Secret of an attempt needs its name in `VerifySecrets.of`, or nothing removes it. For a kubelet a login is
  named by the host and the path of each image (`PullSecret.nameFor`), never by a host alone. For a daemon name one for Docker Hub with `RegistryCredential.DOCKER_HUB_LOGIN`, because some do not use it under `docker.io`. `VerifyRun.imageUnavailable` is only for a check that did not run (docs/factory/RUN-TOPOLOGY.md, "The image of a check").

- **Agent images with a toolchain** (artyomsv/code-spire#634, V171, ADR-032 amended 2026-12-24; live-proven the same day on Docker with this repository, in docs/factory/JAVA-BUILDS-ACCEPTANCE.md). An operator lists
  images as `harness/name=image` (`SPIRE_FACTORY_TOOLCHAIN_IMAGES`, chart `factory.toolchainImages`); a build setup picks the name, never an image
  reference. `WorkPreparation.toolchain` binds it, hashed only when set, and every build and check of the item runs in it; a `/fix` takes the
  name from the build setup (`FixReadiness.choiceOf`); drafts, reviews and manual runs keep the harness's own image. Ask `HarnessCatalogues` with a `HarnessImage` for a build, never with
  the harness name alone. A `generated` setup needs a model that both images run (`BuildSetupChecks.draftRefusal`). `spire-agent-codex-java25` is the stage `java25` of the Codex Dockerfile; the last stage must stay the plain agent. An agent
  behind the run's own proxy gets `JAVA_TOOL_OPTIONS`, the model proxy must not. The agent's limits are `AgentLimits` (chart `runWorker.runs.limits`; its thread limit, `taskLimit()`, is for Docker only), and the
  quota check counts them (deploy/README.md, "Builds that compile Java"; docs/UNVERIFIED.md, "The Java agent image").

**Limits that remain:**

- **The model catalog and the provider/model split are on branch `feat/ai-catalog` (PR #442), not on master.**
  CI is green on the branch; nothing is live-proven: no deployment has read the catalog URL, run V117–V119 on a
  real database, or reviewed on a catalog-only model (docs/UNVERIFIED.md, the two 2026-11-20 entries). Upgrading
  needs every orchestrator stopped first (V119 drops `llm_provider.model`) and has no rollback without a backup
  (docs/HISTORY.md; designs docs/superpowers/specs/2026-11-20-ai-catalog-design.md and
  2026-11-20-llm-provider-without-model-design.md).

- **Specification, plan and steps ran on one model and one harness** (Codex `gpt-6-astra` on a seat). The
  run row of a step that is not the last keeps `awaiting_delivery`; a lost checkpoint, a failed step, the
  Revise limit and a Jira or GitLab draft comment are proven against fakes only; the artifact and the
  summary pass through the run-worker host's Docker log (docs/UNVERIFIED.md, the M4 slice 3 entry).
- **Some land paths are proven against a WireMock GitHub only:** the failing-check land fix, a check
  that is not code, exhausted fix attempts, Retry land, uncertain-merge recovery, a failed branch
  delete and the Jira close skip. A hand merge records the method as `unknown`. Land `auto_if_green`
  is unwired; GitLab and Bitbucket cannot land (docs/UNVERIFIED.md, the M4 land entry).
- **Live item publication is GitHub only.** Marking a draft ready is refused on GitLab and
  Bitbucket. GitLab and Bitbucket reviews are posted as comments; GitHub gets a pull request review
  (ADR-047).
- **GitHub review fallbacks are proven against fakes only:** the self-authored refusal, a rejected
  anchor, the crash window between a post and its mark, and a non-collaborator reviewer. A legacy
  summary comment stays stale beside the new review. The dismissal and the re-run are live.
- **The Kubernetes arm has run on kind and on the homelab (k3s, kube-router) only.** One API-key review on `spired.dev`; not on DOKS
  (the self-check only), not with a seat, not with log rotation on a long run, not on arm64. A new head not cancelling the previous round's run (seen on PR #464) is fixed by #466
  (the published envelope carries its stored sequence); live cancels by a push were seen on 2026-12-14; the review detail still
  shows an older round's run line under the newest head (docs/UNVERIFIED.md, the M5 slice 1 and slice 2 entries).
- **The test counts above are from 2026-09-16.** Later PRs were checked per module; the full
  suite has not been re-measured since, and builds now run in CI rather than on the host.
- **The automated GitLab run-unit gap is still open.** RunUnitSpec has no network field, so a
  run unit cannot reach the e2e stack's GitLab. A live GitHub run does not close it.
- **The factory images are partly live-pulled.** docker.yml builds the run worker, publisher, model proxy, egress
  proxy, Codex agent and Claude Code agent as public GHCR packages (each links to this public repository by its source
  label; the Claude Code one by operator decision 2026-11-15, removed if Anthropic asks; ADR-032 amended 2026-11-14 and
  2026-11-15), and release.yml publishes them at a version, multi-arch and signed. On 2026-11-14/15 a dev-stack review
  of spire-test #106 ran on the Codex agent, publisher, model proxy and egress proxy pulled at `sha-66dd409`; the
  run worker and Claude Code images, the packaged run worker's Docker socket on Linux (uid 1001), any arm64 image and
  a real release (no tag has run release.yml with them) are not live-proven (docs/UNVERIFIED.md).
- **Claude Code ran live on one model and one CLI version** (`claude-sonnet-5-5`, 2.1.319; the image now pins 2.1.358,
  measured against a fake API only): its charge is not reconciled
  with the vendor, only the measured canaries are proven absent, and a reply and a rate limit on it have no live
  run; a re-review has one, at the same head (docs/UNVERIFIED.md, the 3b entry and "Claude Code thinking levels").
- Per-forge identity and permission limits remain separate UNVERIFIED entries. Native external
  gate answers and operator resume have no live proof. GitLab/Bitbucket native PR approvals and
  Jira Data Center comment polling remain unavailable. Publication already in progress cannot
  be recalled; no atomic ordering with a remote human push is claimed.

## Build & run

JDK 25 (SDKMAN `25.0.3-tem`) + Docker required.

```bash
cp .env.example .env                      # set POSTGRES_PASSWORD (dev-only)
docker compose up -d                      # Postgres :34432 + Redpanda :34092
./gradlew build                           # unit + per-service split tests (Testcontainers: Kafka + Postgres)
./gradlew :spire-orchestrator:quarkusDev  # dashboard at http://localhost:34080
./gradlew :spire-gateway:quarkusDev       # webhook edge :34081
./gradlew :spire-review-worker:quarkusDev # worker :34082
./gradlew :spire-run-worker:quarkusDev    # factory run worker :34083 (drives the local Docker daemon)
cd spire-ui && npm install && npm run dev # React dashboard :34000 (UI_PORT)
```

**The factory's images** are on GHCR (`ghcr.io/artyomsv/spire-{run-worker,publisher,model-proxy,egress-proxy,agent-codex,agent-codex-java25,agent-claude-code}`,
`:edge` and `:sha-<short>` from docker.yml, amd64; `:<version>` and `:latest` from release.yml on a `v*` tag, amd64 + arm64,
signed; `compose.ghcr.yml` defaults to them). The Claude Code agent is public by operator
decision and removed if Anthropic asks (its CLI's terms do not address redistribution; LICENSING.md). The run worker pulls a unit image only when its daemon
lacks it, so pin `SPIRE_VERSION` (a release version or `sha-<short>`) or pull `edge` by hand on upgrade. release.yml's
manual run is a dry run (builds both architectures, pushes and signs nothing). For the dev stack and `compose.yml` they are still
built locally (SMOKE-TEST Mode Q, Mode R §7):

```bash
./deploy/agent/build-codex.sh          # builds, then bakes in the model catalogue
./deploy/agent/build-codex-java25.sh   # opt-in: the same agent with JDK 25; list it in SPIRE_FACTORY_TOOLCHAIN_IMAGES
./deploy/agent/build-claude-code.sh    # opt-in: reviews only, API key only; set SPIRE_FACTORY_AGENT_IMAGE_CLAUDE_CODE
./gradlew :spire-publisher:installDist && docker build -t spire-publisher:latest spire-publisher
./deploy/egress/build.sh               # the agent's per-run egress proxy (spire.run.egress.mode, default report)
./gradlew :spire-model-proxy:installDist && docker build -t spire-model-proxy:latest spire-model-proxy  # model proxy
```

`M0WalkingSkeletonTest` (`spire-run-worker`, `testServices`) builds the publisher and egress proxy images
itself, plus a test agent image and a smart-HTTP git origin, so it needs Docker and nothing else; `DockerRunRuntimeIT`
builds the egress proxy image too; leftover units
from a crashed run are `docker ps -a --filter label=dev.codespire.runId`.

**Fast local verification** — the same two tiers CI runs, so this is the pre-commit loop:

```bash
./gradlew testFast                        # 19 Docker-free modules, ~1 min
./gradlew testServices                    # 6 service modules: the 4 deployables on Dev Services (Postgres +
                                          # Kafka) plus spire-runtime-docker and spire-agent-image;
                                          # those two and spire-run-worker drive a real Docker daemon
```

**The review evaluation's API replay** (`spire-review-eval`) runs only from
`.github/workflows/review-eval-api.yml`, by hand and paid; its `REVIEW_EVAL_*` variables, `REVIEW_EVAL_REASONING_EFFORT`
(`catalog`, `low`, `medium`, `high`; `openai` providers only, one effort per tag) among them, are in
`tools/review-eval/README.md`, "API replay".

**The packaged stack** (`deploy/`, host ports 347xx — distinct from dev's 34xxx and 392xx):

```bash
cp deploy/.env.example deploy/.env        # every value required, no defaults
docker compose -f deploy/compose.yml --env-file deploy/.env up -d --build   # built here
docker compose -f deploy/compose.ghcr.yml --env-file deploy/.env up -d      # from GHCR
./deploy/e2e.sh http://localhost:34700 http://localhost:34767               # 29 checks
SPIRE_E2E_CA_FILE=… ./deploy/e2e.sh https://localhost:34743 http://localhost:34767  # same, through compose.tls.yml
./deploy/helm/spire/tests/render.sh --self-test                             # chart invariants
./deploy/compose-slots.sh                                                   # both compose files pass the run worker's slots
./deploy/render-manifests.sh --check                                        # rendered-manifest drift
```

**The GitLab end-to-end suite** (`spire-e2e`, host ports 348xx — its own compose project, so it can
run alongside a packaged stack):

```bash
# Bring it up ONCE. GitLab needs ~6 minutes before it answers; poll rather than guess:
docker compose -f deploy/compose.yml -f deploy/compose.e2e.yml --env-file deploy/.env up -d --build
until curl -fsS http://localhost:34880/users/sign_in >/dev/null 2>&1; do sleep 15; done

set -a; . deploy/.env; set +a     # the suite reads POSTGRES_*, SPIRE_OIDC_*, DEV_OPERATOR_PASSWORD
./gradlew testE2e                 # re-runnable in seconds against the warm stack

# Tear it down when you are finished — this does NOT happen automatically.
docker compose -f deploy/compose.yml -f deploy/compose.e2e.yml --env-file deploy/.env down -v
```

**The stack deliberately outlives the run.** Nothing in `testE2e` starts or stops a container: GitLab
is a six-minute boot, so tearing down per run would make the iteration loop unusable and every local
failure expensive to reproduce. CI does the opposite — `.github/workflows/e2e.yml` ends with
`down -v` under `if: always()`, because a runner is thrown away and a leaked volume is nobody's
convenience. If you are wondering why `docker ps` still shows a GitLab: that is why, and the line
above is the cure.

Results land in `spire-e2e/build/reports/tests/test/index.html` locally; the nightly job uploads the
same report plus the JUnit XML as an artifact, and writes a per-suite pass/fail table into the run
summary. On a red run it additionally uploads `deploy/e2e-diagnostics.sh`'s capture — service logs,
the LLM mock's request journal, and GitLab's own webhook-delivery history.

## Conventions (enforced by design docs — do not regress)

- **Everything between components is an async event/command** — the only sync edge is webhook
  ingress returning 202. New capabilities subscribe to events; the core is never edited for them.
- **Domain events are appended ONLY by the aggregate** (single writer, ADR-010); workers emit
  integration events; sagas translate. All messages keyed by `reviewId`.
- **No hard-coded LLM/SCM provider** — config-selected, fail-fast when unset. No defaults for
  credentials anywhere; `.env.example` is the contract.
- **Diffs are never persisted** (ADR-011) — re-fetched by commit. Findings ride inline in events.
- **Sensitive fields (findings/context — may quote source) are Tink-encrypted at rest** in
  app-managed stores; the Kafka bus is covered by short retention + broker disk encryption
  (ADR-014), not app-layer crypto.
- **One way for the dashboard to get server data** ([live-data design](docs/superpowers/specs/2026-10-28-live-data-design.md)):
  React Query (`spire-ui/src/queryClient.ts`, provider in `main.tsx`) keeps it, and WebSocket push tells a screen
  that it changed; no screen polls. Sockets open only through `hooks/useLiveSocket.ts` (close order: `onClose`,
  session check, gateway sign-in, reconnect after 1.5 s), and frames reach the cache only through `liveCache.ts`,
  which cancels a REST read of the same key first so an older answer never replaces a newer frame. Tests render
  inside `test/queryWrapper.tsx`, and `vitest.setup.ts` delivers React Query notices synchronously. Every socket
  now opens through `useLiveSocket` (steps 1–3): runs list, run detail, the reviews change feed (`useReviewChanges`,
  mounted once in `App`: `{"changed":[ids]}` re-reads the list pages, and the review page and run link of each id), the attention bell (one socket-only cache entry per feed) and the run transcript, an append-only
  stream whose REST page and frames merge (`mergeLive`, no cancel). The server's `/api/ws/timeline` has no dashboard
  client. The work-item change feed exists on the server (step 4): `V104` triggers send `pg_notify('work_item_changed',
  id | '*')` on commit, `WorkItemChangeListener` (its own session, `LISTEN` committed before the `'*'` refresh) batches
  them for 250 ms, and `/api/ws/work-items` sends `{"changed":[ids]}` or `{"changed":"*"}` to viewers and admins. A
  table a work-item read starts to use needs a decision in `WorkItemChangeCoverageTest`. The work-item list, detail,
  draft and plan steps follow it (step 5): every read is keyed under `workKeys` (`work-items/workQueries.ts`),
  `useWorkItemChanges` turns each notice and every open into `noticeLive` re-reads (a read already out finishes, then
  one more follows; the forge-backed tracker read is never re-read by a notice), an open panel on the detail page
  closes the feed, and a dropped feed shows "Live updates paused". No work-item screen polls. Step 6 moves read-once
  screens to plain `useQuery` as they are touched; the work-item batch is done: the decision panel (sharing
  `workKeys.item` with the detail page, so on the list it follows the feed and Approve keeps its binding checks; it
  offers an answer only while the item and the decision name the same gate), past decisions (`workKeys.approvals`,
  re-read by every item notice), the preparation form (`preparationKeys`; only a build setup read successfully since
  the form opened fills it) and the profiles screen (`policyKeys`). `'*'` and every open skip `FORGE_READS`
  (`tracker`, `evidence`). The repository batch is done too: the repositories page, its pending mappings and its
  Factory tab read keys shared with those screens (`repositoriesKey`, `workSourcesKey`, `policyKeys`,
  `buildDefaultsKey`, `landSettingsKey`), so a Factory-tab save (the saved row, then an invalidate) reaches the list's
  setup column and the preparation form with no callback. A save writes through `liveCache.ts` (`writeLive`,
  `updateLive`: cancel a read of the key, then write), mounted or not; a repository save also re-reads the work sources,
  whose enabled state the server derives from the repository's. Settings batch A is done: Accounts, Webhooks and
  Context read `providersKey`, `webhookReposKey` and `contextProvidersKey`; their per-read connection checks run through
  `hooks/useEachRead.ts` (once per completed read, or a failed read that keeps the last good list, never for a cache
  write; a check's scope result overlays its row in component state until the next answered read, since a cache write
  would clear a failed read's error). A cached list is shown at once, but Edit, Delete and `?edit=` deep links wait for a read made on this visit
  (`isFetchedAfterMount && isSuccess`), so a save never sends back a stale field. `invalidateLive` returns the re-read,
  so an action can await it; inside a synchronous `act()` discard it (`act(() => { void invalidateLive(...); })`).
  Settings batch B is done: General, AI providers, Memory and Dead-letter read
  keys declared in `api.ts` (a `Promise.all` query function stays in the component, so tests' `vi.spyOn` on the `api`
  exports still applies). LLM models share `preparationKeys.llmModels()`. A form filled from a row (General) starts from a
  read made on this visit. The Codex
  subscription sign-in still asks every 2 s while a sign-in is open: it watches a vendor device flow with no push channel.
  The review and prompt screens are done too: the review page reads one entry per review (`reviewDetailKey`) and
  re-reads it when the live list changes that review's summary (never for the first summary seen for a review); the
  prompt editor opens from a read made on this visit and stays open after a failed re-read, and a save writes the
  prompt and its list row before re-reading the other scopes. `FindingConversation` keeps its own fetch: `render.tsx`
  draws it in static render tests that have no query provider. Tests render through `renderWithQuery`. Step 6 is
  done (PR #362): the register dialog's repositories, the people policy editor (Save and
  Remove send its revision, so both wait for this visit's read) and the serving-account lookups (one entry per
  repository) read through `useQuery` too. Still one-shot on purpose: `useMe` (the session read the app acts on
  first), the dialog's URL resolution (an answer to
  typing), the subscription sign-in poll and `FindingConversation`.
- **Money in millicents.** Host-exposed dev ports in the **34xxx** range.
- **Every pull request that changes shipped code adds a changelog fragment** (`changelog.d/README.md`);
  the CI job `changelog` refuses one that does not. Never edit `CHANGELOG.md` or
  `spire-ui/src/changelog/releases.json` by hand: the `release-pr` workflow writes them.
- **Author identity** is data (stable `providerUserId`), never a gate; `email` never logged/persisted.
- Java 25 / Quarkus 3.38.3 / Gradle Kotlin DSL; **pure domain code stays free of framework imports** —
  build-enforced for `spire-contract` and `spire-diff` by `PureModulesAreFrameworkFreeTest`
  (`spire-arch`), which permits only the JDK, those modules themselves, and one documented
  exception: **`jackson-annotations`** (annotations only, no databind) on the wire
  event/command hierarchies and repository envelope records, because those types *are* the Kafka wire
  contract and their discriminators belong with them. Per-service mix-ins were considered and
  rejected: they spread one registry across every `ObjectMapper` in three services, where a missed
  site is a runtime wire break rather than a compile error. Adding a second exception means
  amending that allowlist, on purpose.
- **Test tasks that drive the real Docker daemon hold a lock, one at a time.** `spire-runtime-docker`,
  `spire-run-worker`, `spire-e2e` and `spire-agent-image` create, inspect and destroy containers on the one daemon, and
  `org.gradle.parallel=true` used to let two of them meet there — `DockerRunRuntimeIT` failed two
  cases whose symptoms ("no such container", a destroy that removed nothing) impersonate the exact
  defects the runtime exists to prevent, while passing 15/15 run alone. They now share a build service
  with `maxParallelUsages = 1`; the other service modules stay parallel, which is why this is a
  service and not `org.gradle.parallel=false`. `DockerTestsAreSerialisedTest` **derives** the module
  list by scanning test sources rather than trusting the declaration, so a module that starts driving
  the daemon and forgets to declare itself fails the build. Two bounds are deliberate: the lock covers
  one Gradle invocation (a second `./gradlew` or a `quarkusDev` worker still contends), and it is held
  for a whole `Test` task, since Gradle schedules tasks and not suites.

## Gotchas (each one cost a milestone — details and dates in `docs/HISTORY.md`)

- **The Kubernetes seal reads "blocked" from a refusal too.** A canary that is not an IP literal, or a control that never answers,
  would read as sealed. `spire-seal` reports Unproven for those and the arm fails the run; do not turn it back into a pass.
- **A native sidecar that exits is restarted, and `TERM` reaches it when the agent exits.** The publisher in Kubernetes mode
  (`--stay-until-term`) prints once and waits. A change that lets it return early prints the artifact twice.
- **The host's AppArmor profile attaches to a binary by path.** The stock `/usr/bin/tinyproxy` failed in a pod under the host's
  profile; the egress image runs `/usr/local/bin/spire-tinyproxy`. A tool added to a pod may need the same.
- **A new pod's network is open for about a second on kube-router** although its policy existed first. Never start a container that
  holds a credential or code before the pod's seal has passed.
- **`LogWatch.close` does not end a read that is blocked.** `attach` ends on close without waiting for the read; do not add a
  `join` after a close.

- **Dev images bake their source.** `docker compose up -d` without `--build` runs the previous tree;
  a startup check once passed against code that did not contain the guard under test. A hash-route
  navigation does not reload the SPA, so a screenshot after a redeploy can show the old bundle.
- **A `RUN` with no changing input is cached forever, so a "build-time upgrade" runs once.**
  `apk --no-cache upgrade` sat in three images keyed only on the base image — i.e. it refreshed
  exactly when the base retagged, the wait it exists to skip — and 102 Trivy alerts stood open on
  packages Alpine had already fixed. `docker.yml` now passes `APK_UPGRADE_BUST=${{ github.run_id }}`,
  and the `RUN` **echoes** it: BuildKit keys a `RUN` on the args it actually references, so a
  declared-but-unmentioned `ARG` looks exactly like a fix. `ApkUpgradeIsNotCachedTest` holds both
  halves.
- **Scanning a floating tag locally measures your last pull, not the tag.** `docker run` and
  `docker build` resolve `:1.30-alpine` from the local store before the registry, so a Trivy result
  can be six weeks stale — which is how `spire-ui`'s base was reported as carrying four HIGH CVEs it
  did not have. `docker pull` first, then scan, and say which digest was measured.
- **A saga test fake with an un-overridden method opens a real database** from a plain unit test.
  Seven instances so far (`setNote`, `recordCharges`, `roundOrUnknown`, `markSuppressed`, …); six
  failed loudly with an NPE, the seventh sat under a `catch (RuntimeException)` and was **silent**.
  Override every method a new path reaches, with a comment saying why.
- **Adding a component to a wire record silently drops it at every rebuild site** — the shorter
  convenience constructors stay valid, so everything compiles. Use withers that enumerate the
  components once, next to the record (`withTruncated`/`withFindings`). And `ContractSchemaSnapshotTest`
  never recurses into a nested wire type (`techdebt/spire-contract/3-2-…`), so a change inside
  `ReviewResult`, `ModelUsage` or `Finding` is approved by nothing.
- **A new backend status is invisible to the UI's type system.** `ReviewStatus` in `api.ts` is a
  compile-time union and the status arrives as runtime JSON, so an unlisted value falls into the
  *success* branch — `refused` once rendered as five green segments, a degraded run as "✓ clean".
  Add the union member, `STATUS_LABEL`, the `miniPipeline` branch and the `needsAttention` predicate
  together. The TS `ReviewDetail` derives from `ReviewSummary`; the Java side is two independent
  records, so a field added to one arrives `undefined`.
- **Under vitest, Vite's `?raw` import returns an EMPTY string for a stylesheet** — a guard reading
  CSS must first assert it read something (`styles.contract.test.ts` uses `node:fs`). `vi.spyOn`
  re-wraps the same module function, so call history leaks between tests in a file;
  `vitest.setup.ts` restores all mocks.
- **A posted comment is escaped once, whole, outside Markdown code** (`MarkdownHtmlEscape`, review worker). Raw HTML in
  model text must not become markup (SECURITY.md), but an escaped `<` inside code reads as `&lt;` on the forge. Which
  characters are code is decided by commonmark-java with its GFM tables extension (GitHub splits a table cell at a
  pipe even inside backticks), on the FINISHED comment: the severity label and a shared anchor's other findings change
  what a message's own Markdown means. Code inside a table cell is escaped anyway, because escaped pipes shift the
  parser's positions there. Hand-written rules were tried first and lost to mismatched runs, escaped openers, blank
  lines and headings (PR 364).
- **Mutation-verify every guard**: break the production line, confirm exactly one test fails.
  Tests here have passed with their guard deleted because the list they iterated was empty, because
  a second guard covered the same case, or because the round chosen let a bound alone exclude the
  row. Write the discriminating case, not the obvious one.
- **A Quarkus `${VAR}` with no default does not enforce presence when the target is `Optional`** —
  `trusted-proxies` was silently empty with `proxy-address-forwarding` on. Pair it with a startup
  refusal.
- **nginx: a `location` that sets any `proxy_set_header` discards every header from the server
  block.** Keep all six on the server block and let no location set one; `render.sh` asserts both
  and `--self-test` proves the assertions bite.
- **Context providers fail soft**, so a provider resolving nothing looks exactly like a PR with no
  context. The only tell is `Context resolution for <KIND>: extracted=N resolved=0` in the worker
  log (`techdebt/global/3-3-…`).
- **The Kafka ack budget must exceed one command's worst case** — two LLM calls plus a 180s posting
  backoff. `LlmTimeoutBudget` refuses to start otherwise. A record that ages out is redelivered on
  every restart and stalls the consumer again (a poison pill cleared only by `rpk group seek`).
- **A dependency `force` in the root build pins DOWN once the platform catches up** — check the
  jackson/lz4 forces whenever Quarkus is bumped.
- **Agents agreeing is not evidence.** A wrong diagnosis of the e2e code-context failure reached
  five documents before anyone read the guard it blamed, and a four-lens review split on it. Verify a
  review's proposed *fix* as independently as its claim.
