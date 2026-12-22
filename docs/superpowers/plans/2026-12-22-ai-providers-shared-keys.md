# AI Providers: Shared Keys, Budgets and Seat Usage Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** One pool of API keys per AI provider, used by reviews, harness reviews and builds; each key can be updated and
can have a budget; one settings page shows keys, budgets and seat usage.

**Architecture:** `harness_credential` stays the one key table and gets a `provider_id`; `llm_provider` becomes the
connection only. API reviews take their key from the same selector the factory uses, one key for each review round. A
budget is a clause of that selector over the `llm_charge` ledger. Before a key is shared, the Docker arm keeps every API
key out of the agent.

**Tech Stack:** Java 25, Quarkus 3.38, plain JDBC, Flyway, PostgreSQL, Tink; React, TypeScript, React Query, vitest.

**Spec:** `docs/superpowers/specs/2026-12-22-ai-providers-shared-keys-design.md`

## Global Constraints

- **No builds, tests or linters on this host.** "Verify" means: push, then read the named test in the CI log over REST
  check-runs. Commit the failing test and its code together; prove a guard by a mutation in CI before the last review.
- Two pull requests, one at a time: **PR 1** is tasks 1 and 2, **PR 2** is tasks 3 to 11. Not drafts. No AI attribution
  in a commit or a PR. Issue references are `owner/repo#N`; no closing keywords.
- Each PR adds one fragment in `changelog.d/`. Never edit `CHANGELOG.md` or `releases.json`.
- Next free orchestrator migration on `41686c486` is **V159**. Check again before each push.
- Money is millicents. Times are UTC. No response, log line or exception carries a key.
- A key belongs to one provider. The base URL is the provider's.
- `budget_reset_day` is 1 to 31, default 1; in a shorter month the reset is the month's last day, at midnight UTC.
- Codes, exactly: `credential_proxy_required`, `key_budget_reached`, `provider_key_unavailable`,
  `provider_has_active_keys`, `KEY_BUDGET_REACHED`, `PROVIDER_KEYS_UNAVAILABLE`.
- Copy: "Spent through Code Spire" is a new use of the working name, which CLAUDE.md forbids. Write "Spent by this app".
- An API key's 429 does not rest the key. A seat has no budget.
- A saga fake that does not override a new method opens a real database: override each one a new path reaches.

## Review Focus

1. **A provider with one key, rejected or at budget, in the middle of a review round:** the next call of the round is
   refused with the reason; the review does not stay `reviewing`. (Task 6)
2. **A reset day of 31 in February, and a charge at exactly midnight UTC of the reset:** the reset is 28 or 29 February;
   the charge counts in the new period. (Task 7)
3. **Two orchestrators start together after the upgrade:** each provider key is moved once. (Task 4)
4. **An operator edits the label only, on a rejected key:** the rejection stays; only a new secret or a passing check
   clears it. (Task 5)
5. **A build on Docker with no internet setting, after the default changes to `ALL`:** it still downloads packages.
   (Task 1)

---

## PR 1: no agent holds an API key

### Task 1: A web proxy beside the model proxy on Docker

**Files:**
- Modify: `spire-runtime-docker/src/main/java/dev/codespire/runtime/docker/DockerRunNetworks.java`, `DockerRunRuntime.java`
- Modify: `spire-run-worker/src/main/java/dev/codespire/runworker/AgentInternetAccess.java`, `RunUnitBuilder.java`
- Modify: `spire-ui/src/components/runRefusals.ts`, `runRefusals.test.ts` (remove `agent_internet_needs_unproxied_docker`)
- Test: `DockerModelProxyIT.java`, `spire-run-worker/.../RunUnitBuilderInternetTest.java`

**Interfaces:**
- Consumes: `RunUnitSpec.web()`, `RunUnitSpec.WEB_PROXY_ADDRESS`, `Placement.BEHIND_WEB` (`NO_PROXY` already names
  `spire-model`), as the Kubernetes arm uses them.
- Produces: `AgentInternetAccess.attachWeb(RunUnitSpec unit, boolean keepsInstalledInternet)`; in `RunUnitBuilder` the
  second argument is true when `spire.run.runtime` is `docker` and the topology is `CONTINUOUS` or `HELD`.

- [ ] **Step 1: Write the tests.** In `DockerModelProxyIT` replace `aWebProxyIsRefusedByName` with:
  - `aWebProxyOpensItsListedHostAndNoOther`: a proxied unit with a web policy `ENFORCE` of one host; the agent's `curl`
    reaches that host and gets a refusal for another; a model call still goes to `spire-model`.
  - `theWebProxyHoldsNoCredential`: inspect the web container; its environment has no model credential value.
  - `aDestroyedUnitLeavesNoWebProxy`: after `destroy`, no container or network has the run's label.

  In `RunUnitBuilderInternetTest`:

```java
// keepsInstalledInternet: Docker, a unit that writes code, model proxy on, setting null
assertEquals(EgressPolicy.Mode.REPORT, dockerBuild(EgressPolicy.Mode.REPORT, null).web().mode());
assertNull(dockerBuild(EgressPolicy.Mode.ENFORCE, null).web());
assertNull(kubernetesBuild(EgressPolicy.Mode.REPORT, null).web());
assertNull(dockerReview(EgressPolicy.Mode.REPORT).web());
assertNull(dockerBuild(EgressPolicy.Mode.REPORT, AgentInternet.off()).web());
```

- [ ] **Step 2: Implement in the Docker arm.** `DockerRunNetworks.open` starts a third proxy when `spec.web() != null`:
  an `EgressProxyContainer` named `volumeName(runId, "web")`, role label `web`, on the agent network only, alias
  `spire-web`, listening where `WEB_PROXY_ADDRESS` says. Place the agent `BEHIND_WEB`. Delete `refuseAWebProxy` and
  `WEB_REFUSED`. `egressOf` adds its log lines with source `web`, as the Kubernetes arm does.
- [ ] **Step 3: Implement `attachWeb`** as the assertions above say. A setting that is not null behaves as today.
- [ ] **Step 4: Verify in CI:** `spire-runtime-docker` and `spire-run-worker` tests pass; the `spire-ui` job passes.
- [ ] **Step 5: Commit:** `Let a Docker build behind the model proxy open the web`.

### Task 2: `ALL` by default, and no API key in an agent

**Files:**
- Modify: `spire-run-worker/src/main/resources/application.yml`, `deploy/compose.yml`, `deploy/compose.ghcr.yml`,
  `deploy/.env.example`, `.env.example` (default `ALL`), `CredentialProxyMode.java` (javadoc), `RunUnitBuilder.java`
- Modify: `spire-ui/src/components/runRefusals.ts`, `docs/factory/RUN-TOPOLOGY.md` (§6B.1 and the web paragraph),
  `docs/SECURITY.md`, `docs/SMOKE-TEST.md`, `docs/HISTORY.md` (Upgrading), `docs/UNVERIFIED.md`
- Create: `changelog.d/security-model-key-out-of-builds.md`
- Test: `RunUnitBuilderModelProxyTest.java`

**Interfaces:**
- Produces: `RunUnitBuilder.PROXY_REQUIRED = "credential_proxy_required"`, thrown as `IllegalStateException` like
  `FORK_PROXY_REQUIRED`, before a container exists.

- [ ] **Step 1: Write the tests** in `RunUnitBuilderModelProxyTest`: an API key's build is refused with
  `credential_proxy_required` under `OFF`, under `REVIEWS`, with egress `OFF`, and on a harness with no route; an API
  key's review is refused under `OFF`; a seat's build (`command.harnessSignIn()`) under `REVIEWS` is built and has no
  model proxy; an API key's build under `ALL` has one. A fork keeps its own code, `fork_requires_credential_proxy`.
- [ ] **Step 2: Implement** the refusal at both `AgentCredential.direct(...)` returns in `agentCredential`.
- [ ] **Step 3: Fix the fixtures** that build an API-key run with the field default `OFF`. `M0WalkingSkeletonTest` and
  other tests with a stand-in agent use the model proxy fixture (`ModelProxyUnitFixture`), not a new way round the rule.
- [ ] **Step 4: Write the docs.** HISTORY, Upgrading: the run worker host needs the `spire-model-proxy` image, and a
  deployment that set `REVIEWS` or `OFF` by hand must remove it. UNVERIFIED: a real build on an API key under `ALL` on
  Docker has not run live.
- [ ] **Step 5: Verify in CI,** then commit: `Keep every API key out of the agent by default`.
- [ ] **Step 6: Live check on the dev stack** before merge: one Docker build on an API key that downloads a package.
  The dev stack's OpenAI key is refused for Codex, so this needs a working key from the operator. If there is none,
  say so in UNVERIFIED and in the PR.

---

## PR 2: one pool, one page

### Task 3: Schema

**Files:**
- Create: `spire-orchestrator/src/main/resources/db/migration/V159__provider_keys.sql`
- Test: `spire-orchestrator/src/test/java/dev/codespire/orchestrator/llm/ProviderKeysMigrationTest.java` (pattern:
  `LlmProviderDropModelMigrationTest`)

**Interfaces:**
- Produces: on `harness_credential`: `provider_id UUID REFERENCES llm_provider(id) ON DELETE SET NULL`,
  `budget_millicents BIGINT CHECK (> 0)`, `budget_reset_day INT NOT NULL DEFAULT 1 CHECK (BETWEEN 1 AND 31)`,
  `key_changed_at TIMESTAMPTZ`; CHECK `harness_credential_key_has_provider`: a row is a seat, or erased, or has a provider.
- Produces: `llm_provider.api_key` nullable; `review_key_use(review_id TEXT, slot TEXT, credential_id UUID REFERENCES
  harness_credential(id) ON DELETE CASCADE, chosen_at TIMESTAMPTZ, PRIMARY KEY (review_id, slot))`; index
  `llm_charge_credential_idx ON llm_charge (credential_ref, priced_at) WHERE credential_ref IS NOT NULL`.
- Produces: SQL functions `key_budget_start(reset_day INT, at TIMESTAMPTZ)` and `key_budget_next(...)`, both returning
  `TIMESTAMPTZ`:

```sql
CREATE FUNCTION key_budget_start(reset_day INT, at TIMESTAMPTZ) RETURNS TIMESTAMPTZ LANGUAGE sql IMMUTABLE AS $$
    SELECT max(reset) FROM (
        SELECT (m + (least(reset_day, extract(day FROM m + interval '1 month' - interval '1 day')::int) - 1)
                    * interval '1 day') AT TIME ZONE 'UTC' AS reset
          FROM (VALUES (date_trunc('month', at AT TIME ZONE 'UTC')),
                       (date_trunc('month', at AT TIME ZONE 'UTC') - interval '1 month')) months(m)) resets
     WHERE reset <= at
$$;
-- key_budget_next: the same rows for this month and the next, min(reset) WHERE reset > at.
```

- [ ] **Step 1: Write the test.** Migrate to V157, insert rows labelled `TEST-…`, migrate to V159, and assert: a key
  with the default provider's type and URL plus a trailing `/` is linked to it; a key whose only match is switched off
  gets a new provider, switched on and not default; two keys with one unknown URL share one new provider; a seat and an
  erased row keep `provider_id` null; every id is unchanged.
- [ ] **Step 2: Write the migration** in this order: columns, link, create providers, link again, constraint, the rest.
- [ ] **Step 3: Verify in CI** and commit: `Give each harness key a provider`.

### Task 4: Move the reviewer's keys into the pool

**Files:**
- Create: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/ProviderKeyMove.java`
- Test: `spire-orchestrator/src/test/java/dev/codespire/orchestrator/factory/ProviderKeyMoveTest.java`

**Interfaces:**
- Produces: `int moveAll()`, run on `StartupEvent`, one transaction under its own `pg_advisory_xact_lock` constant. It
  decrypts with `LlmProviderRows.aad(id)` (make it public) and encrypts with the pool's `aad(newId)`.

- [ ] **Step 1: Write the tests:** the moved key decrypts under its new id and the provider's column is null; a second
  call moves 0; a provider that already holds the same secret gets no second key; the label is the provider's name, or
  `<name> (2)` when a live key has it; a provider that is switched off keeps its key switched on, because the provider's
  own state blocks it; an undecryptable secret stays, the log names the provider and not the secret, and the others
  move; two concurrent calls leave one key.
- [ ] **Step 2: Implement.** Compare secrets after decryption, never by ciphertext.
- [ ] **Step 3: Verify in CI** and commit: `Move each provider's key into the pool at startup`.

### Task 5: Keys API: add, update, check, delete

**Files:**
- Create: `.../orchestrator/factory/ProviderKeys.java` (store), `ProviderKeyResource.java`
- Modify: `HarnessCredentialPool.java` (selector scope and base URL), `HarnessCredentialResource.java` (remove `POST /`),
  `LlmProviderRegistry.java`, `LlmProviderRows.java`, `LlmProviderResource.java`, `LlmProviderConfig.java`,
  `LlmProviderView.java`, `PoolHealth.java`, `RunResource.java` and `HarnessKeys.java` (texts name Settings → AI providers)
- Test: `ProviderKeyResourceTest.java`, `HarnessCredentialPoolTest.java`, `HarnessCredentialPoolKindTest.java`,
  `LlmProviderResourceTest.java`

**Interfaces:**
- Produces, admin only, under `/api/llm-providers/{providerId}/keys`: `GET`, `POST`, `PUT /{keyId}`,
  `POST /{keyId}/check`. Switch on, switch off, delete and clear-rejection stay on `/api/harness-credentials/{id}`.

```java
public record KeyInput(String label, String apiKey, Long budgetMillicents, Integer budgetResetDay) {}
public record KeyView(UUID id, UUID providerId, String label, boolean enabled, Instant rejectedAt,
                      Instant rateLimitedUntil, Instant lastUsedAt, Instant keyChangedAt, KeyBudget budget) {}
/** spent is never null: a ledger that cannot be read fails the request. unpricedCalls: calls the budget cannot see. */
public record KeyBudget(Long limitMillicents, int resetDay, long spentMillicents, int unpricedCalls,
                        Instant periodStart, Instant resetsAt, boolean reached) {}
```

- Produces: `HarnessCredentialPool.selectForProvider(UUID providerId)` returning `Selection`, and
  `Optional<PoolMember> reselect(UUID keyId)`: that key when it is usable now, else empty. `select(Optional<String> kind)`
  keeps its signature. All three share one `USABLE` SQL fragment, which now also requires the provider switched on.
- Changes: `LlmProviderConfig` and `LlmProviderView` lose the key; `LlmProviderView` gains `usableKeys`.
  `POST /api/llm-providers` with `apiKey` still makes the provider and its first key (the e2e driver uses it).
  `PUT /api/llm-providers/{id}` with a non-blank `apiKey` is 400: "Update the key itself: PUT …/keys/{keyId}".

- [ ] **Step 1: Write the tests.** A blank `apiKey` keeps the secret and the rejection; a new `apiKey` is pinged first,
  a refused ping stores nothing (400); a good one keeps the id, clears `rejected_at` and `rate_limited_until`, sets
  `key_changed_at`, and the next selection returns it; reset day 0 and 32, and budget 0, are 400; a key id under another
  provider is 404; no response body holds the secret; a check the vendor refuses sets `rejected_at`, a passing one
  clears it, an unreachable vendor changes nothing; deleting a provider with a switched-on key is 409
  `provider_has_active_keys`, with switched-off keys it deletes or erases each; a factory run never gets a key of a
  provider that is switched off, and its base URL is the provider's.
- [ ] **Step 2: Implement.** Keep `HarnessCredentialPool` free of the new CRUD: it is over 700 lines already.
- [ ] **Step 3: Replace the `llm_provider.last_check_ok` attention query** (`AttentionQueries`, line 251 on) by one over
  rejected, switched-on keys of switched-on providers; same code and severity, subject = the key's label.
- [ ] **Step 4: Verify in CI** and commit: `Update a key in place, and keep keys under their provider`.

### Task 6: Reviews take their key from the pool

**Files:**
- Create: `.../orchestrator/llm/ReviewKeyUse.java` (store), `.../orchestrator/pipeline/ReviewKeyFeedback.java`
- Modify: `WorkerLlmCredentials.java`, `DefaultLlm.java`, `ResultSaga.java`, `AgentResults.java`, `ConversationSaga.java`
- Test: `WorkerLlmCredentialsTest.java`, `ReviewKeyUseTest.java`, `ReviewKeyFeedbackTest.java`, the three sagas' tests

**Interfaces:**
- Consumes: `selectForProvider`, `reselect` (Task 5).
- Produces: `DefaultLlm resolveForReview(String reviewId, String keySlot)`. `keySlot` is
  `CallRefs.reviewSlot(commit, run)` for a review, reconcile, verify or lens call, and `CallRefs.followUpSlot(...)` for a
  reply; never the `@agent` slot, so a round has one key.
- Produces: `ReviewKeyUse`: `Optional<UUID> keyOf(String reviewId, String slot)`, `void record(String reviewId, String
  slot, UUID keyId)` (upsert).
- Produces: `DefaultLlm.Refusal.NO_USABLE_KEY` (detail `provider_key_unavailable`), with the provider's name. Task 7
  adds the budget's.
- Produces: `ReviewKeyFeedback.generateFailed(String reviewId, String slot)`.

- [ ] **Step 1: Write the tests.** Two calls of one round pack the same key; a round whose key became rejected packs
  another and records it; a new round may take another key; priceability is still refused before a key is selected, so a
  refused call does not move `last_used_at`; REVIEW, RECONCILE, VERIFY, lens and FOLLOWUP charges carry the key's id;
  a harness review's charge keeps its run's key; `NO_USABLE_KEY` at `GenerateReview` **and at verify** ends the review
  `refused` with a note; a reply gets `skipUnspendable`'s note.
- [ ] **Step 2: Implement the resolve and the charges.** Charge through `ChargeCall.forReview(ReviewSpend, …)`, with
  `keyOf(reviewId, keySlot)` as `credentialRef`; keep the full slot in the `call_ref`.
- [ ] **Step 3: Refuse, not skip.** `skipUnspendable` leaves a review `reviewing`. Send the two key refusals through the
  steps of `refuse(...)`; the older causes keep their path.
- [ ] **Step 4: Implement the feedback.** On `ReviewFailed` with phase `generate`, off the consumer thread, run
  `LlmKeyValidator.check` on the recorded key and `markRejected` only when `outcome.isRejected()`. Tests: a 401 marks, an
  unreachable vendor and a 500 do not, a review with no recorded key does nothing, a failure of the check never fails
  the consumer.
- [ ] **Step 5: Verify in CI** and commit: `Pay reviews from the shared pool, one key for each round`.

### Task 7: Budgets

**Files:**
- Create: `.../orchestrator/factory/KeyBudgets.java`, `KeyBudgetReachedException.java`
- Modify: `HarnessCredentialPool.java`, `PoolHealth.java`, `ProviderKeys.java`, `RunFunding.java`, `FixRunDispatcher.java`,
  `RunResource.java`, `DefaultLlm.java`, `ReviewRunDispatch.java`, `WorkRunAssemblyRefusals.java`,
  `attention/RunAttentionRows.java`, `attention/LlmProviderAttentionRows.java`
- Modify: `spire-ui/src/components/work-items/workReasons.ts`, `runRefusals.ts`
- Test: `KeyBudgetsTest.java`, `HarnessCredentialPoolTest.java`, `RunFundingCapsTest.java`, the attention tests

**Interfaces:**
- Produces: a clause in the shared `USABLE` fragment:

```sql
AND (k.budget_millicents IS NULL OR k.budget_millicents > (
        SELECT COALESCE(SUM(c.cost_millicents), 0) FROM llm_charge c
         WHERE c.credential_ref = k.id::text AND c.priced_at >= key_budget_start(k.budget_reset_day, now())))
```

- Produces: `Selection.OverBudget(Instant resetsAt)`: nothing is usable, and at least one key is only over budget. It
  wins over `Resting` when its key returns first, else `Resting` stays. `PoolHealth` gains `overBudget` and `resetsAt`,
  and `exhausted()` counts it.
- Produces: `DefaultLlm.Refusal.KEY_BUDGET_REACHED`; `KeyBudgetReachedException(String vendor, Instant resetsAt)` with the
  message `key_budget_reached`, thrown by `RunFunding.pickKey`; `runRefusal()` gives the sentence:
  "Every <vendor> key has reached its budget. The first budget starts again on <date>. Raise a budget to continue."

- [ ] **Step 1: Test the period** against PostgreSQL: day 31 at `2027-02-28T00:00Z` starts at `2027-02-28T00:00Z`, one
  second before it starts at `2027-01-31T00:00Z`; day 1 at `2027-01-01T00:00Z` starts there; day 29 in February 2028 is
  the 29th; `key_budget_next` is always after `at`.
- [ ] **Step 2: Test the rule:** spent equal to the budget skips the key, one millicent less does not; a charge at
  exactly the reset counts in the new period, one before it does not; a charge of an archived review counts; a null cost
  adds 0 and `unpricedCalls` 1; raising the budget returns the key with no other write; another key's charges do not
  count.
- [ ] **Step 3: Test the refusals:** a review, a reply, a `/fix`, a manual run, a harness review and a work-item build
  each show the budget reason and the date, and none uses another provider or a seat.
- [ ] **Step 4: Attention.** `KEY_BUDGET_REACHED`, WARNING, one row for each provider whose switched-on keys are all
  unusable with at least one over budget; `PROVIDER_KEYS_UNAVAILABLE`, BLOCKING, for the default provider or one a
  repository names, with no usable key for another reason. The text holds no spent figure and no countdown: the bell
  pushes on every change of the list. Link `/settings/ai-providers`.
- [ ] **Step 5: Implement, verify in CI,** and commit: `Stop using a key when its budget is reached`.

### Task 8: The page: data and providers

The layout is **A, provider cards** (the operator's choice, 2026-12-22), on the canvas "AI providers settings page
options" (https://claude.ai/artifact/XKuo5Uo3ijWkB3GSuNdY4E): one card for each provider with its keys in a table; tabs
"Providers and keys", "Models" and "Harnesses"; seats on the Harnesses tab. The amounts on the canvas are samples.

**Files:**
- Create: `spire-ui/src/components/ai-providers/AiProviders.tsx`, `ProviderCard.tsx`, `ProviderKeysTable.tsx`,
  `KeyBudgetMeter.tsx`, `aiProvidersApi.ts`, and a `.test.tsx` beside each component
- Modify: `spire-ui/src/App.tsx`, `routeTitles.ts`, `App.routes.test.tsx`, `components/harnessCredentialState.ts`
- Move: the models card of `SettingsLlmProviders.tsx` to `ai-providers/ModelsTab.tsx`, behaviour unchanged; then delete
  `SettingsLlmProviders.tsx`

**Interfaces:**
- Consumes: `KeyView`, `KeyBudget` (Task 5).
- Produces: `providerKeysKey(providerId)`, `fetchProviderKeys`, `addProviderKey`, `updateProviderKey`,
  `checkProviderKey`; route `/settings/ai-providers` with `?tab=keys|models|harnesses` and `?edit=<providerId>`.

- [ ] **Step 1: Write the tests.** `/settings/llm` and `/settings/harness-credentials` redirect and keep the query; the
  rail has one entry, "AI providers"; a key at budget shows "Budget reached" and its reset date; a key with no budget
  shows what it spent and no meter; `unpricedCalls` above 0 shows "n calls without a price are not counted"; the amount's
  label is "Spent by this app"; a failed keys read shows an error, never 0; Edit is disabled until this visit's read.
- [ ] **Step 2: Implement.** `useQuery` and `liveCache.ts` as in the other settings pages; lucide icons, no emoji.
  `memberState` gains `budgetReached`, after Rejected and Resting and before Available.
- [ ] **Step 3: Verify in CI** and commit: `Show providers and their keys on one page`.

### Task 9: The key panel

**Files:**
- Create: `spire-ui/src/components/ai-providers/KeyForm.tsx`, `KeyForm.test.tsx`

**Interfaces:**
- Produces: `KeyForm({ providerId, initial, onClose, onSaved })`; `initial` null adds a key.

- [ ] **Step 1: Write the tests.** An edit with an empty key field sends `apiKey: null`; "25.00" sends `2500000`
  millicents; an empty budget sends null; reset day 0 or 32 disables Save; a vendor refusal is shown and the panel stays
  open with what was typed; the button says "Test and save" when a key is typed, else "Save"; the page never fills the key
  field.
- [ ] **Step 2: Implement** with `SidePanel` and `SettingField`. A save invalidates `providerKeysKey`,
  `harnessCredentialsKey`, `llmProvidersKey` and `usageKey`.
- [ ] **Step 3: Verify in CI** and commit: `Edit a key, its budget and its reset day in place`.

### Task 10: Seats with their usage

**Files:**
- Create: `spire-ui/src/components/ai-providers/HarnessesTab.tsx`, `SeatRow.tsx`, tests beside them
- Modify: `components/dashboard/DashboardLimits.tsx` (its link), `spire-ui/docs/WIDGETS.md`
- Delete: `components/SettingsHarnessCredentials.tsx` and its test, once its seat cases are in the new tests

**Interfaces:**
- Consumes: `fetchUsage` (`UsageSeat`), `seatWindows`, `resetsIn`, `useClockTick`, `HarnessSubscriptionSignIn`.

- [ ] **Step 1: Write the tests.** A seat with two windows shows both percentages, both resets and "As of <time>"; a seat
  that reported nothing says "No limits reported yet"; a window whose reset is past shows "reset passed" and not its old
  percentage as current; a usage read that fails leaves the seat's actions usable; "Sign in again", switch off and delete
  work as before.
- [ ] **Step 2: Implement, verify in CI,** and commit: `Show each seat's usage and reset beside its sign-in`.

### Task 11: Links, documents and the live proof

**Files:**
- Modify: every place that names the old pages. Find them with
  `grep -rln "settings/llm\|settings/harness-credentials\|Settings → LLM\|Harness keys"`, without `docs/superpowers` and
  history; `SettingsLinksNameRealScreensTest` holds the Java ones
- Modify: `docs/DECISIONS.md` (amend ADR-018, ADR-023 and ADR-031, with the reason sharing is safe now),
  `docs/DATA-MODEL.md`, `docs/SECURITY.md`, `docs/SMOKE-TEST.md`, `docs/HISTORY.md` (Upgrading), `docs/UNVERIFIED.md`,
  `CLAUDE.md` (Status), `deploy/README.md`
- Create: `changelog.d/added-shared-provider-keys.md`

- [ ] **Step 1: Write the documents.** Upgrading: back up, stop every orchestrator, start the new one, then the run
  workers; no rollback without the backup; a key of a provider that is switched off no longer pays builds; the script
  that called `POST /api/harness-credentials` uses `POST /api/llm-providers/{id}/keys`.
- [ ] **Step 2: Mutation-check** in CI, before the last review round: the provider-on clause, the budget clause, the
  `>=` at the reset, the refused ping, `isRejected()` in the feedback, `credential_proxy_required`.
- [ ] **Step 3: Live proof** on the local dev stack, from the branch: the upgrade of a copy of the dev database; one
  API review and one harness review paid by the same key; that key updated in place; a small budget that refuses the
  next review, then raised and re-run; a seat's windows on the page. Record the runs, or say what was not proven.
- [ ] **Step 4: Commit:** `Document shared provider keys`.
