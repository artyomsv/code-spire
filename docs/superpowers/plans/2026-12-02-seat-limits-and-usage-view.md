# Seat limits and the "Usage and limits" view Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When a vendor limits a Codex seat (a 429 on its model call path), rest that seat until the vendor's reset, refuse reviews with the reset time when no seat is free (never fall back to a key), and show caps, spending and seat usage on a new `/usage` page.

**Architecture:** The model proxy writes a `spire-limit` line with the vendor's numeric limit headers. Both arms already read the proxy log through `ModelProxyLogParser`, which now also counts 429s and keeps the last limit line. The run worker turns a failed run with a 429 on a model call path into `CREDENTIAL_RATE_LIMITED` and publishes a new `RunCredentialObserved` result before the terminal one. The orchestrator stores the numbers on the pool member (V126), rests a seat until `SeatLimitReset` says, and refuses with a sentence that names the time. `GET /api/usage` serves one read-once page.

**Tech Stack:** Java 25, Quarkus 3.38.3, PostgreSQL (Flyway), Kafka (SmallRye), React + React Query + vitest, lucide-react.

**Spec:** `docs/superpowers/specs/2026-12-02-seat-limits-and-usage-view-design.md` (binding; read it with this plan).

## Global Constraints

- **No local builds, tests or linters on this host** (no `gradlew`, `npm test`, `npx vitest`, `npx tsc`). Each task names its test selector so a CI log can be matched; verification is "push and read CI": `gh pr checks <n> --watch`, and on red `gh run view <run-id> --log-failed`. The PR is opened (normal, not draft) with the first pushed commit.
- Java: 4-space indent, explicit types (no `var`). TypeScript: 2-space indent, `interface` over `type` for object shapes. Icons: lucide-react only, never emoji.
- Commits: subject <= 72 chars, imperative; body ends with `Part of #391`; no closing keyword before an issue number; no AI attribution and no `Co-Authored-By` lines.
- Test data: `TEST-` placeholders only (labels `TEST-seat-1`, routes `/TEST/model`, runs `TEST-run-1`). No plausible invented figures. Header values in tests are obviously synthetic (`100`, `0`, `60`).
- Migration is **V126** (master ends at V125, PR #484).
- Every guard is mutation-checked (spec §7). Done as **one final task** (Task 13): one `MUTATION:` commit per guard, pushed, CI read, reverted.
- CLAUDE.md Gotchas that apply here: (1) a saga test fake must override every method a new path reaches — every new collaborator call below names the fakes to update; (2) a component added to a wire record is silently dropped at rebuild sites — so this plan adds a **new** `RunResult` type rather than a component; (3) `ContractSchemaSnapshotTest` does not recurse into nested types — the new record holds only JDK types; (4) a new backend status/code must be added to the UI's unions and maps in the same commit.
- Header names `x-codex-primary-*` / `x-codex-secondary-*` are recalled, not measured (spec §3.7). Code must store unknown names raw and fall back as §3.4 says.
- Time in sentences: `yyyy-MM-dd HH:mm 'UTC'`, `ZoneOffset.UTC`, `Locale.ROOT` (e.g. `2026-12-03 10:00 UTC` is the spec's example of the format only).

## Review Focus

1. **A seat 429 whose run Codex survives** (wait-and-retry, exit 0): the run is a success, nothing is rested, but the observation is still stored. Pinned in Task 4 (`aRunThatSucceededAfterALimitIsFinished`) and Task 6 (`anObservationAloneRestsNothing`).
2. **`RunCredentialObserved` reaching a consumer written for terminal results** (projection, charges, work-item bridge, review port): it must stop in `RunResultSaga` before any of them. Pinned in Task 3 (`anObservationIsNeitherProjectedNorCharged`).
3. **The new cause rejected by the database CHECK** (`factory_run_failure_cause_closed`): the first rate-limited run would fail its projection. Pinned in Task 3 by the existing `RunFailureCauseTest` once V126 replaces the CHECK.
4. **A header value that is a vendor-side oddity** (`retry-after: Wed, 21 Oct …` HTTP date, negative, `NaN`, 13+ digits): dropped, never parsed into a wrong time. Pinned in Task 1 and Task 6 (`aPastOrFarTimeFallsBack`).
5. **Two runs reporting out of order** (an older observation arriving after a newer one): the newer stays. Pinned in Task 5 (`anOlderReportIsNotStored`).

---

## File map

| File | Responsibility |
|---|---|
| `spire-model-proxy/.../LimitLine.java` (new) | Writes `spire-limit` lines; shared per proxy, thread-safe, remembers the pairs of the last line written |
| `spire-model-proxy/.../ResponseRelay.java`, `ModelProxy.java`, `RequestLine.java` | Call it; expose the route |
| `spire-runtime/.../ModelLimits.java` (new), `ModelProxyReport.java`, `ModelProxyLogParser.java` | Report the 429 counts and the last limit line |
| `spire-contract/.../RunFailureCause.java`, `RunResult.java` | `CREDENTIAL_RATE_LIMITED`; `RunCredentialObserved` |
| `spire-orchestrator/.../db/migration/V126__seat_limits.sql` (new) | CHECK with the new cause; `usage_observed_at`, `usage_numbers` |
| `spire-run-worker/.../ModelProxyResults.java`, `RunObserver.java`, `RunLeaseKeeper.java`, `WorkRunWorker.java`, `RunLauncher.java`, `SidecarRecords.java` | Explain the 429; publish the observation |
| `spire-orchestrator/.../factory/SeatLimitReset.java` (new, pure) | Reset time from the numbers |
| `spire-orchestrator/.../factory/HarnessCredentialPool.java`, `PoolHealth.java` | Usage storage, seat reads, seat health |
| `spire-orchestrator/.../factory/RunCredentialFeedback.java`, `RunResultSaga.java` | Store numbers, rest a seat |
| `spire-orchestrator/.../factory/SeatsRestingException.java`, `SeatSentences.java` (new) | Refusal and its sentences, one vocabulary |
| `spire-orchestrator/.../factory/RunFunding.java`, `review/run/ReviewRunDispatch.java`, `work/WorkRunAssemblyRefusals.java` | Refuse with the time |
| `spire-orchestrator/.../review/run/SeatLimitRefusals.java` (new), `HarnessReviewResults.java`, `HarnessReplyResults.java` | The limited run's review/reply is refused |
| `spire-orchestrator/.../attention/RunAttentionRows.java` | `SEATS_RESTING` |
| `spire-orchestrator/.../caps/SpendWindow.java`, `usage/UsageResource.java` (new) | `GET /api/usage` |
| `spire-ui/src/api.ts`, `components/UsageAndLimits.tsx` (new), `components/harnessCredentialState.ts` (new), `Analytics.tsx`, `SettingsHarnessCredentials.tsx`, `SettingsGeneral.tsx`, `App.tsx`, `work-items/workReasons.ts` | The page, the rail, the shared state rule, invalidation |
| docs (Task 12) | UNVERIFIED, techdebt 4-2, CONTRACT, DATA-MODEL, WIDGETS, DECISIONS amendment line, HISTORY |

---

### Task 1: The model proxy writes a limit line

**Files:**
- Create: `spire-model-proxy/src/main/java/dev/codespire/modelproxy/LimitLine.java`
- Modify: `spire-model-proxy/src/main/java/dev/codespire/modelproxy/ResponseRelay.java:38-56` (constructor takes a `LimitLine`; `relay` calls it first, for every status including 401/403)
- Modify: `spire-model-proxy/src/main/java/dev/codespire/modelproxy/ModelProxy.java:68` (one `LimitLine` per proxy, on `start.log()`)
- Modify: `spire-model-proxy/src/main/java/dev/codespire/modelproxy/RequestLine.java` (add package-private `String route()` returning the printable route, reusing `printable(route, MAX_ROUTE_CHARACTERS)`)
- Test: `spire-model-proxy/src/test/java/dev/codespire/modelproxy/LimitLineTest.java` (new); `ModelProxyLogTest` gets one end-to-end case

**Interfaces:**
- Produces: line format `spire-limit <route> <status> at=<epochSeconds>[ <name>=<number>]*` — names sorted, lower-case, `[a-z0-9-]{1,64}`; values `[0-9]{1,12}(\.[0-9]{1,4})?`; at most 16 pairs. Consumed by Task 2's parser.
- Produces: `final class LimitLine { LimitLine(PrintStream log, Credential credential, Clock clock); void record(String route, int status, Map<String, List<String>> headers); }`

- [ ] **Step 1: Write the failing tests** (`LimitLineTest`, a `ByteArrayOutputStream` log, a fixed `Clock` at epoch second `1000`, a `Credential` with secret `TEST-secret` and account `TEST-account`)

```java
@Test void everyLimitedAnswerIsWritten()            // two 429s with identical headers -> two lines
    // assertEquals(List.of("spire-limit /TEST/model 429 at=1000 retry-after=60", same), lines())
@Test void anUnchangedUsageIsWrittenOnce()          // two 200s with x-codex-primary-used-percent=40 -> one line;
                                                    // a third 200 with =41 -> a second line
@Test void aSuccessWithNoCodexPairIsNotWritten()    // 200 with only retry-after=5 -> no line
@Test void aValueThatIsNotAPlainNumberIsNotWritten()// retry-after="Wed, 21 Oct 2015 07:28:00 GMT", x-codex-a="-1",
                                                    // x-codex-b="1e5", x-codex-c="1234567890123" -> 429 line with no pairs
@Test void neitherTheTokenNorTheAccountIdIsWritten()// x-codex-x="TEST-secret", x-codex-y="TEST-account" -> absent;
                                                    // and a credential whose secret is "60" drops retry-after=60
@Test void namesAreSortedLowerCasedAndBoundedToSixteen() // 20 x-codex-nNN pairs, mixed case -> 16 pairs, sorted
@Test void aHeaderOutsideTheThreeKindsIsIgnored()   // x-ratelimit-remaining-requests=5 on a 429 -> not written
```

- [ ] **Step 2: Push and read CI.** Selector: `:spire-model-proxy:test --tests '*LimitLineTest'`. Expected: FAIL (class missing).

- [ ] **Step 3: Implement `LimitLine`.** Kept names: exactly `retry-after`, `retry-after-ms`, and the prefix `x-codex-` (lower-cased). First value of each header only. A pair is dropped when its name or value fails the pattern or `credential.appearsIn(value)`. A 429 is always written; any other status only when at least one `x-codex-` pair survives and the joined pairs differ from the pairs of the last line written, a 429 included, so 200, 429, 200 with one usage writes three lines (`synchronized` on the instance; the proxy serves concurrent requests). Use `clock.instant().getEpochSecond()`. `ResponseRelay.relay` calls `limits.record(line.route(), status, response.headers().map())` before any branch. No body is read.

- [ ] **Step 4: Push and read CI.** Same selector plus `--tests '*ModelProxyLogTest'`. Expected: PASS.

- [ ] **Step 5: Commit** `Record a seat's limit headers in the model proxy log`

---

### Task 2: The proxy report counts 429s and keeps the last limit line

**Files:**
- Create: `spire-runtime/src/main/java/dev/codespire/runtime/ModelLimits.java`
- Modify: `spire-runtime/src/main/java/dev/codespire/runtime/ModelProxyReport.java`, `ModelProxyLogParser.java`
- Test: `spire-runtime/src/test/java/dev/codespire/runtime/ModelProxyLogParserTest.java`, `ModelProxyReportTest.java`

**Interfaces:**
- Produces: `public record ModelLimits(Instant observedAt, Map<String, Double> numbers)` — compact ctor: non-null, `Map.copyOf`, `numbers.size() <= 16`.
- Produces: `public record ModelProxyReport(int requests, Map<String, Integer> unauthorized, List<String> refusedPaths, Map<String, Integer> rateLimited, ModelLimits lastLimits)` — `lastLimits` nullable; same count invariants for `rateLimited` as for `unauthorized` (each >= 1; `unauthorized + rateLimited <= requests`). Keep a 3-argument constructor delegating with `Map.of()` and `null` (only `NONE` and tests use it; the parser uses the 5-argument one). `NONE` unchanged in meaning.
- Produces: `public int rateLimitedOn(Set<String> modelCallPaths)` (twin of `rejectedOn`).
- Decision: the 429 count is read from the **`spire-limit` line's status** (written for every 429 at header time, before the body, so an aborted or 502 reply still counts); the request line's `-> 429` is a request and is not counted again. A limit line with no matching request line is clamped so that 401s plus 429s never exceed `requests`. `lastLimits` is the last limit line.

- [ ] **Step 1: Write the failing tests**

```java
@Test void countsLimitedAnswersByRoute()      // 3 limit lines "429" (each with its request line) on /TEST/model, 1 on /TEST/other
    // assertEquals(Map.of("/TEST/model", 3, "/TEST/other", 1), report.rateLimited())
@Test void keepsTheLastLimitLine()            // two spire-limit lines; second "at=2000 x-codex-primary-used-percent=100"
    // assertEquals(new ModelLimits(Instant.ofEpochSecond(2000), Map.of("x-codex-primary-used-percent", 100.0)), report.lastLimits())
@Test void ignoresALimitLineThatDoesNotMatchWhole() // trailing text, 17 pairs, a value "1e5", name "X-Codex", line > MAX_LINE_CHARS
    // assertNull(report.lastLimits())
@Test void aLimitLineIsNotARequest()          // requests count unchanged by spire-limit lines
@Test void rateLimitedOnCountsOnlyModelCallPaths()  // ModelProxyReportTest
```

- [ ] **Step 2: Push and read CI.** Selector: `:spire-runtime:test --tests '*ModelProxyLogParserTest' --tests '*ModelProxyReportTest'`. Expected: FAIL.

- [ ] **Step 3: Implement.** Second strict pattern `^spire-limit (\S{1,256}) (\d{3}) at=(\d{1,12})((?: [a-z0-9-]{1,64}=\d{1,12}(?:\.\d{1,4})?){0,16})$`; the same `MAX_LOG_CHARS`/`MAX_LINE_CHARS` bounds; `rateLimited` bounded by `MAX_ROUTES` like `countUnauthorized` (extract one `count(Map, route)` helper).

- [ ] **Step 4: Push and read CI.** Same selector, plus `:spire-runtime-docker:test --tests '*DockerModelProxyTrafficIT'` and `:spire-runtime-k8s:test` still green (they compare whole reports). Expected: PASS.

- [ ] **Step 5: Commit** `Report a model proxy's 429s and its last limit line`

---

### Task 3: Contract — the new cause, the observation result, V126

**Files:**
- Modify: `spire-contract/src/main/java/dev/codespire/contract/event/RunFailureCause.java:50-56` — add `CREDENTIAL_RATE_LIMITED(false, true)` after `CREDENTIAL_REJECTED`, javadoc: "The model vendor limited the run's credential (a 429 on a model call). A seat rests until the vendor's reset; a key is not rested."
- Modify: `spire-contract/src/main/java/dev/codespire/contract/event/RunResult.java` — add `@JsonSubTypes.Type(value = RunResult.RunCredentialObserved.class, name = "RunCredentialObserved")`, add to `permits`
- Modify: `spire-contract/src/test/resources/contract-schema.txt` (regenerated line for the new type)
- Create: `spire-orchestrator/src/main/resources/db/migration/V126__seat_limits.sql`
- Modify (compile only, exhaustive switches): `spire-orchestrator/.../factory/FactoryRunProjection.java:983,1010`, `.../factory/RunTokenUsage.java:198`, `spire-run-worker/.../EgressResults.java:78`, `.../HeldCancellation.java:33`
- Modify: `spire-orchestrator/.../factory/RunResultSaga.java:53` — early return for the new type (wired to feedback in Task 6)
- Test: `RunFailureCauseTest` (existing, reads the newest CHECK), `ContractSchemaSnapshotTest`, new `RunCredentialObservedTest` (contract), `RunResultSagaTest`

**Interfaces:**
- Produces: `record RunCredentialObserved(String runId, Instant observedAt, Map<String, Double> numbers) implements RunResult` — compact ctor: `runId`, `observedAt` non-null; `numbers` `Map.copyOf`, size <= 16, every key matches `[a-z0-9-]{1,64}`, every value finite and >= 0, else `IllegalArgumentException`.
- Produces: V126 SQL:

```sql
-- CREDENTIAL_RATE_LIMITED joins V103's closed set; RunFailureCauseTest reads the newest CHECK.
ALTER TABLE factory_run DROP CONSTRAINT IF EXISTS factory_run_failure_cause_closed;
ALTER TABLE factory_run ADD CONSTRAINT factory_run_failure_cause_closed CHECK (failure_cause IS NULL OR failure_cause IN (
    <V103's 28 values verbatim>, 'CREDENTIAL_RATE_LIMITED'));
-- A pool member's last reported vendor usage: numbers only, no source, no secret (design §4.4).
ALTER TABLE harness_credential ADD COLUMN usage_observed_at TIMESTAMPTZ, ADD COLUMN usage_numbers JSONB;
```

- [ ] **Step 1: Write the failing tests**

```java
// RunCredentialObservedTest
@Test void refusesAnUnboundedOrMalformedReport()  // 17 entries; key "X"; value NaN; value -1 -> IllegalArgumentException
@Test void roundTripsThroughTheWireFormat()       // serialise via the contract's ObjectMapper setup, read back equal
// RunResultSagaTest
@Test void anObservationIsNeitherProjectedNorCharged() // saga.on(new RunCredentialObserved("TEST-run-1", ..))
    // the projection, charges, workItems, drafts and reviewRuns fakes record zero calls
```

- [ ] **Step 2: Push and read CI.** Selectors: `:spire-contract:test`, `:spire-orchestrator:test --tests '*RunResultSagaTest'`. Expected: FAIL (`RunFailureCauseTest` fails on the enum without the CHECK until V126 is in; snapshot fails until regenerated).

- [ ] **Step 3: Implement.** The new switch cases are no-ops (`case RunResult.RunCredentialObserved ignored -> {}` / `List.of()` / `null`). In `RunResultSaga.on`, directly after the null check: `if (result instanceof RunResult.RunCredentialObserved) { LOG.debugf(...); return; }` — Task 6 replaces the body with `credentials.observed(...)`. Regenerate the snapshot line by hand to the format the test prints (see its failure message in CI).

- [ ] **Step 4: Push and read CI.** Same selectors plus `:spire-run-worker:compileJava` via `testServices`. Expected: PASS.

- [ ] **Step 5: Commit** `Add the rate-limited cause and the credential observation result`

---

### Task 4: The run worker explains a 429 and publishes the observation

**Files:**
- Modify: `spire-run-worker/.../ModelProxyResults.java:69-84` — second rule after the 401 rule
- Modify: `spire-run-worker/.../RunObserver.java` — new abstract method; `IGNORING` implements it as a no-op
- Modify: `spire-run-worker/.../RunLeaseKeeper.java` (emit via `results.emit`), `.../WorkRunWorker.java:302` `HeldObserver` (emit via `results.report`)
- Modify: `spire-run-worker/.../SidecarRecords.java` — `Optional<RunResult.RunCredentialObserved> observation(String runId)`
- Modify: `spire-run-worker/.../RunLauncher.java:245` and `:303` — after `SidecarRecords.read`, `sidecars.observation(runId).ifPresent(live.watchers().observer()::credentialObserved)`
- Test: new `spire-run-worker/src/test/java/dev/codespire/runworker/ModelProxyResultsTest.java`; `RunLauncherModelProxyTest` (spec's `RunOutcomesTest` cases live here: it already drives `agentFailure` through the launcher); test observers in `RunLauncherTest:812`, `ReadOnlyRunLauncherTest:55` get the new method

**Interfaces:**
- Consumes: `ModelProxyReport.rateLimitedOn`, `lastLimits()` (Task 2); `RunFailureCause.CREDENTIAL_RATE_LIMITED`, `RunCredentialObserved` (Task 3).
- Produces: `void credentialObserved(RunResult.RunCredentialObserved observed)` on `RunObserver`. Abstract, so every observer must decide (compile-enforced).
- Produces: detail text `"the model vendor limited the run's credential (" + n + " model call(s) answered 429); then: " + agentDetail`.

- [ ] **Step 1: Write the failing tests**

```java
// ModelProxyResultsTest (MODEL = "/TEST/model")
@Test void aLimitOnTheModelCallPathIsRateLimited()      // rateLimited {MODEL:2} -> CREDENTIAL_RATE_LIMITED, detail contains "2 model call(s) answered 429"
@Test void aLimitOffTheModelCallPathExplainsNothing()   // rateLimited {"/TEST/other":1} -> Optional.empty()
@Test void aRefusedCredentialIsNamedBeforeALimit()      // unauthorized {MODEL:1} + rateLimited {MODEL:1} -> CREDENTIAL_REJECTED
@Test void aLimitIsNamedBeforeARefusedPath()            // rateLimited {MODEL:1} + refusedPaths ["<refused>"] -> CREDENTIAL_RATE_LIMITED
// RunLauncherModelProxyTest
@Test void aRunThatSucceededAfterALimitIsFinished()     // agent exit 0, rateLimited {MODEL:1} -> RunFinished, observer saw one observation
@Test void aFailedRunAfterALimitIsRateLimited()         // agent exit 1 -> RunFailed cause CREDENTIAL_RATE_LIMITED
@Test void theObservationIsPublishedBeforeTheResult()   // lastLimits set -> observer.credentialObserved called once, before launch() returns
@Test void noLimitLineNoObservation()                   // lastLimits null -> never called
```

- [ ] **Step 2: Push and read CI.** Selector: `:spire-run-worker:test --tests '*ModelProxyResultsTest' --tests '*RunLauncherModelProxyTest'` (testServices tier). Expected: FAIL.

- [ ] **Step 3: Implement** as in Interfaces. `RunLeaseKeeper.credentialObserved` must never throw (LaneResults already never throws).

- [ ] **Step 4: Push and read CI.** Same selector, plus the whole `:spire-run-worker:test`. Expected: PASS.

- [ ] **Step 5: Commit** `Name a vendor limit as the run's cause and report it`

---

### Task 5: The pool stores usage and answers seat questions

**Files:**
- Modify: `spire-orchestrator/.../factory/HarnessCredentialPool.java` — four methods; `delete` erase branch (`:732`) also sets `usage_observed_at = NULL, usage_numbers = NULL`
- Modify: `spire-orchestrator/.../factory/PoolHealth.java` — `readSeats`
- Test: new `spire-orchestrator/src/test/java/dev/codespire/orchestrator/factory/HarnessCredentialUsageTest.java` (`@QuarkusTest`; spec's `HarnessCredentialUsageIT`); `HarnessCredentialPoolTest` (spec's `HarnessCredentialPoolIT`); `HarnessCredentialDeleteTest`

**Interfaces:**
- Produces in `HarnessCredentialPool`:
  - `public boolean recordUsage(UUID id, Instant observedAt, Map<String, Double> numbers)` — `UPDATE … SET usage_observed_at = ?, usage_numbers = CAST(? AS JSONB) WHERE id = ? AND erased_at IS NULL AND (usage_observed_at IS NULL OR usage_observed_at <= ?)`; true when one row changed.
  - `public record StoredUsage(Instant observedAt, Map<String, Double> numbers)`; `public Optional<StoredUsage> usageOf(UUID id)` — empty when no report.
  - `public record SeatRest(String label, String type, Instant restingUntil)`; `public Optional<SeatRest> seatRest(UUID id)` — only for `auth_mode = 'SUBSCRIPTION'`; `restingUntil` null when not resting now.
  - `public PoolHealth seatHealth(String harness)` — wraps `PoolHealth.readSeats`.
  - `public record SeatUsage(UUID id, String label, String type, boolean enabled, boolean identified, Instant rateLimitedUntil, Instant rejectedAt, Instant lastUsedAt, Instant usageObservedAt, Map<String, Double> usageNumbers)`; `public List<SeatUsage> seatUsage()` — subscription rows, `erased_at IS NULL`, ordered by label. Never selects `api_key` or `account_ref`.
- Produces in `PoolHealth`: `public static PoolHealth readSeats(Connection c, String harness)` — the same `FILTER` columns, `WHERE auth_mode = 'SUBSCRIPTION' AND type = ? AND account_ref IS NOT NULL` (the selector's boundary, `HarnessCredentialPool.java:238-243`). Share the `SELECT … FILTER` text with `SQL` (one constant, two `WHERE` tails), so the predicate cannot drift.
- Decision: `MemberView` (settings endpoint) is **not** changed; the usage read is its own record, so no existing rebuild site drops a component.

- [ ] **Step 1: Write the failing tests** (rows labelled `TEST-seat-1`, `TEST-seat-2`, `TEST-key-1`)

```java
@Test void aReportIsStoredAndRead()        // recordUsage(seat, t2, {"x-codex-primary-used-percent":40.0}) -> seatUsage() row and usageOf(seat) carry both
@Test void anOlderReportIsNotStored()      // recordUsage t2 then t1 -> false; row keeps t2's numbers
@Test void anErasedSeatForgetsItsUsage()   // HarnessCredentialDeleteTest: used seat erased -> both columns null
@Test void seatUsageListsSeatsOnly()       // TEST-key-1 absent
@Test void seatRestNamesTheLabelAndTime()  // markRateLimited(seat, t) -> seatRest = (TEST-seat-1, codex, t); a key -> empty
@Test void seatHealthCountsRestingSeats()  // one resting of two -> members 2, resting 1, returnsAt = t
@Test void aRestingSeatIsSkippedForTheNextSeat() // HarnessCredentialPoolTest: rest seat 1 -> selectSubscription returns seat 2
```

- [ ] **Step 2: Push and read CI.** Selector: `:spire-orchestrator:test --tests '*HarnessCredentialUsageTest' --tests '*HarnessCredentialPoolTest' --tests '*HarnessCredentialDeleteTest'`. Expected: FAIL.

- [ ] **Step 3: Implement** as in Interfaces (JSONB via the module's existing Jackson `ObjectMapper`).

- [ ] **Step 4: Push and read CI.** Same selector. Expected: PASS.

- [ ] **Step 5: Commit** `Store a seat's reported usage and read seat health`

---

### Task 6: The orchestrator rests a limited seat

**Files:**
- Create: `spire-orchestrator/.../factory/SeatLimitReset.java` (pure, no framework import)
- Modify: `spire-orchestrator/.../factory/RunCredentialFeedback.java` — `observed(RunCredentialObserved)`; `reactTo` gets the `CREDENTIAL_RATE_LIMITED` branch; javadoc and the techdebt pointer updated
- Modify: `spire-orchestrator/.../factory/RunResultSaga.java` — the Task 3 early return calls `credentials.observed(observed)` then returns
- Test: new `SeatLimitResetTest`; `RunCredentialFeedbackTest`; `RunResultSagaTest`

**Interfaces:**
- Produces: `static Instant SeatLimitReset.of(Map<String, Double> numbers, Instant observedAt, Instant now)` — nullable result. Constants: `MAX_AHEAD = Duration.ofDays(8)`. A candidate is accepted only when `now < t <= now + 8 days`. Order: (1) each window `w` in `primary`, `secondary` with `x-codex-<w>-used-percent >= 100`: `x-codex-<w>-reset-after-seconds` + `observedAt`, else `x-codex-<w>-reset-at` (epoch seconds); both used up -> the later accepted one; (2) `retry-after-ms` / 1000 + `observedAt`, then `retry-after` seconds + `observedAt`; (3) null.
- Produces: `public void RunCredentialFeedback.observed(RunResult.RunCredentialObserved observed)` — member via `projection.harnessCredentialOf(runId)`, then `pool.recordUsage(member, observedAt, numbers)`. No in-memory state: the stored report is what the next step reads, so a restart between the two messages loses nothing.
- `reactTo` for `RunFailed` with `CREDENTIAL_RATE_LIMITED`: member present and `pool.authModeOf(member)` is `SUBSCRIPTION` -> `pool.markRateLimited(member, until)` with `until = pool.usageOf(member).map(u -> SeatLimitReset.of(u.numbers(), u.observedAt(), Instant.now())).orElse(null)` (null -> pool default 900 s). The stored report is the member's newest (Task 5 refuses older), which is this run's or a later one on the same seat — either is the seat's current limit. A key: log at INFO "not rested (operator decision B)". Never throws.
- Fakes: `RunResultSagaTest`'s `RunCredentialFeedback` fake and any `HarnessCredentialPool` fake reached by `RunCredentialFeedbackTest` must override `observed`, `recordUsage`, `usageOf`, `authModeOf`, `markRateLimited` (CLAUDE.md gotcha: a missed override opens a real database).

- [ ] **Step 1: Write the failing tests**

```java
// SeatLimitResetTest  (observedAt = now = Instant.ofEpochSecond(1000))
@Test void aUsedUpWindowGivesItsReset()          // primary-used-percent=100, primary-reset-after-seconds=60 -> 1060
@Test void resetAtIsEpochSeconds()               // secondary-used-percent=100, secondary-reset-at=5000 -> 5000
@Test void bothWindowsUsedUpTakesTheLater()      // primary -> 1060, secondary -> 5000 -> 5000
@Test void aWindowNotUsedUpIsNotASource()        // primary-used-percent=99, reset-after=60, retry-after=30 -> 1030
@Test void retryAfterMsBeforeRetryAfter()        // retry-after-ms=2000, retry-after=30 -> 1002
@Test void aPastOrFarTimeFallsBack()             // reset-at=500 -> next source; reset-after=8 days + 1 s -> next; none -> null
// RunCredentialFeedbackTest
@Test void aLimitedSeatRestsUntilTheVendorsReset()  // observed{retry-after=60} then RunFailed RATE_LIMITED -> markRateLimited(seat, 1060)
@Test void aLimitWithNoObservationRestsByDefault()  // markRateLimited(seat, null)
@Test void aLimitedKeyIsNotRested()                 // authMode API_KEY -> markRateLimited never called
@Test void aLimitWithNoMemberMarksNothing()         // harnessCredentialOf empty -> nothing
@Test void anObservationAloneRestsNothing()         // observed only -> recordUsage once, markRateLimited never
@Test void aPoolFaultIsSwallowed()                  // recordUsage throws -> no throw out of observed()
// RunResultSagaTest
@Test void aLimitedSeatRestsUntilTheVendorsReset()  // end to end through on(): observation then failure
```

- [ ] **Step 2: Push and read CI.** Selector: `:spire-orchestrator:test --tests '*SeatLimitResetTest' --tests '*RunCredentialFeedbackTest' --tests '*RunResultSagaTest'`. Expected: FAIL.

- [ ] **Step 3: Implement** as in Interfaces.

- [ ] **Step 4: Push and read CI.** Same selector. Expected: PASS.

- [ ] **Step 5: Commit** `Rest a seat until its vendor's reset after a 429`

---

### Task 7: No seat free — refuse with the time, never a key

**Files:**
- Create: `spire-orchestrator/.../factory/SeatSentences.java` — the one vocabulary for seat-limit sentences (§3.5 table)
- Create: `spire-orchestrator/.../factory/SeatsRestingException.java`
- Modify: `spire-orchestrator/.../factory/RunFunding.java:93-95` (`pickSeat`)
- Modify: `spire-orchestrator/.../review/run/ReviewRunDispatch.java:106-116` — catch beside `CapReachedException`
- Modify: `spire-orchestrator/.../work/WorkRunAssemblyRefusals.java:28` — add `"subscription_resting"` to `NAMED`
- Modify: `spire-ui/src/components/work-items/workReasons.ts:44` — add `subscription_resting`
- Test: new `RunFundingSeatsTest` (plain unit, fakes from `RunFundingFixtures` / `RunFundingCapsTest`'s pattern); `ReviewRunDispatchTest`; `WorkRunAssemblyRefusalsTest`; `workReasons` test if present (else `WorkItemDetail` test that renders a reason)

**Interfaces:**
- Produces: `final class SeatSentences` with `static String utc(Instant at)` (`yyyy-MM-dd HH:mm 'UTC'`), `static String harnessName(String harness)` (`codex` -> `Codex`, `claude-code` -> `Claude Code`, otherwise the id), and:
  - `static String allResting(String harness, Instant returnsAt)` -> `"every " + name + " seat rests after its usage limit. The first is back at " + utc + ". No API key is used in its place."`
  - `static String seatLimited(String harness, String label, Instant restingUntil)` -> `"the " + name + " seat " + label + " reached its usage limit. It rests until " + utc + ". Re-run the review then, or sign in another seat."`; when `restingUntil` is null: `"... reached its usage limit. Re-run the review later, or sign in another seat."`
  - `static String seatsRestingAttention(String harness, Instant until)` -> `"Every " + name + " seat rests until " + utc + ". Reviews on a seat are refused until then."`
- Produces: `public final class SeatsRestingException extends IllegalStateException` — message `"subscription_resting"`; `Instant returnsAt()`; `String runRefusal()` = `SeatSentences.allResting(harness, returnsAt)`.
- `pickSeat`: on empty selection, `PoolHealth seats = pool.seatHealth(harness)`; `seats.returnsAt() != null` -> throw `SeatsRestingException(harness, seats.returnsAt())`; else `"subscription_unavailable"` as today. `pickKey` is never called on the seat path (unchanged structure; the test pins it).
- Note: the reason text becomes the review note `"Harness review refused: " + reason` through the existing `HarnessReviewLaunch:155` -> `HarnessReviewStart.Refused.note()`, and the reply path through `HarnessReplyLaunch:108`; no change there.
- Fakes: every `HarnessCredentialPool` fake in `RunFundingCapsTest`, `RunFundingKeyKindTest`, `RunFundingFixtures` that can reach `pickSeat` overrides `seatHealth`.

- [ ] **Step 1: Write the failing tests**

```java
// RunFundingSeatsTest
@Test void restingSeatsRefuseWithTheTime()        // selectSubscription empty, seatHealth(returnsAt=t) -> SeatsRestingException,
    // getMessage()=="subscription_resting", runRefusal() contains SeatSentences.utc(t)
@Test void aRestingSeatNeverFallsBackToAKey()     // same; the pool fake's select(...) records zero calls
@Test void noRestingSeatStaysUnavailable()        // seatHealth returnsAt null -> IllegalStateException("subscription_unavailable")
// ReviewRunDispatchTest
@Test void restingSeatsRefuseTheDispatchWithTheSentence() // Refused.reason() == exception.runRefusal(); no row admitted
// WorkRunAssemblyRefusalsTest
@Test void subscriptionRestingIsNamed()           // reasonOf(new IllegalStateException("subscription_resting")) == "subscription_resting"
// SeatSentencesTest
@Test void sentencesMatchTheDesign()              // allResting("codex", 2026-12-03T10:00Z) equals the §3.5 text exactly
```

UI: `workReasons.ts` entry, text verbatim from spec §3.5: `subscription_resting: 'Every signed-in subscription rests after its usage limit. The run was not started. Look at Usage and limits for the time.'`

- [ ] **Step 2: Push and read CI.** Selectors: `:spire-orchestrator:test --tests '*RunFunding*' --tests '*ReviewRunDispatchTest' --tests '*WorkRunAssemblyRefusalsTest' --tests '*SeatSentencesTest'`; UI `vitest run src/components/work-items`. Expected: FAIL.

- [ ] **Step 3: Implement** as in Interfaces.

- [ ] **Step 4: Push and read CI.** Same selectors. Expected: PASS.

- [ ] **Step 5: Commit** `Refuse a seat run with the reset time when every seat rests`

---

### Task 8: The review or reply whose run hit the limit is refused

**Files:**
- Create: `spire-orchestrator/.../review/run/SeatLimitRefusals.java` (`@ApplicationScoped`)
- Modify: `spire-orchestrator/.../review/run/HarnessReviewResults.java:181-190` — new `case` before the generic `RunFailed`
- Modify: `spire-orchestrator/.../review/run/HarnessReplyResults.java:70-81` — new `case` before the generic `RunFailed`
- Test: `HarnessReviewResultsTest`, `HarnessReplyResultsTest`, new `SeatLimitRefusalsTest`

**Interfaces:**
- Consumes: `FactoryRunProjection.harnessCredentialOf`, `harnessOf`; `HarnessCredentialPool.seatRest` (Task 5); `SeatSentences.seatLimited` (Task 7).
- Produces: `public Optional<String> SeatLimitRefusals.reasonFor(RunResult.RunFailed failed)` — present only when the cause is `CREDENTIAL_RATE_LIMITED` and the run's member is a seat; the reason is `SeatSentences.seatLimited(harness, rest.label(), rest.restingUntil())`. Any read fault -> empty (the generic failure stands). Never throws.
- Review: `case RunResult.RunFailed failed when seatLimits.reasonFor(failed).isPresent() -> saga.acceptHarnessRefusal(binding.reviewId(), binding.commit(), new HarnessReviewStart.Refused(harness, reason))` (compute the reason once: a guard method that returns the Optional and a local, not two reads).
- Reply: `refuse(binding, call, harness + ": " + reason)` -> `FollowUpRefused`.
- Ordering is already right: `RunResultSaga` calls `credentials.reactTo` (Task 6 rests the seat) before `toReview`, so `seatRest` reads the stored time.
- Fakes: the `HarnessReviewResults`/`HarnessReplyResults` unit tests set the new `seatLimits` field in their setup for **every** test (a null field NPEs the generic failure path), with a fake returning empty by default.

- [ ] **Step 1: Write the failing tests**

```java
// HarnessReviewResultsTest
@Test void aLimitedSeatRefusesTheReviewWithTheTime()  // reasonFor -> "the Codex seat TEST-seat-1 reached ... 2026-..."
    // saga fake recorded acceptHarnessRefusal with Refused("codex", that reason); acceptHarnessOutcome never called
@Test void aLimitedKeyStillFailsTheReview()           // reasonFor empty -> ReviewFailed "Harness review run failed: CREDENTIAL_RATE_LIMITED"
// HarnessReplyResultsTest
@Test void aLimitedSeatRefusesTheReply()              // appendEvent(..., "FollowUpRefused", "harness reply refused: codex: the Codex seat ...")
// SeatLimitRefusalsTest
@Test void onlyASeatRateLimitHasAReason()             // CREDENTIAL_REJECTED -> empty; API key -> empty; seat -> present
@Test void aReadFaultGivesNoReason()                  // seatRest throws -> empty
```

- [ ] **Step 2: Push and read CI.** Selector: `:spire-orchestrator:test --tests '*HarnessReviewResultsTest' --tests '*HarnessReplyResultsTest' --tests '*SeatLimitRefusalsTest'`. Expected: FAIL.

- [ ] **Step 3: Implement** as in Interfaces.

- [ ] **Step 4: Push and read CI.** Same selector. Expected: PASS.

- [ ] **Step 5: Commit** `Refuse the review a limited seat was running`

---

### Task 9: `SEATS_RESTING` attention row

**Files:**
- Modify: `spire-orchestrator/.../attention/RunAttentionRows.java:70-75` — `collectRestingSeats(c, rows)` beside `collectPoolExhaustion`; `static final String SEATS_CODE = "SEATS_RESTING"`
- Modify: `PoolHealth.java` — `public static List<String> seatHarnesses(Connection c)` (`SELECT DISTINCT type … WHERE enabled AND auth_mode = 'SUBSCRIPTION' AND account_ref IS NOT NULL`)
- Modify (UI, if the code is listed anywhere): `spire-ui/src/api.ts` attention code union / label map — check with a grep for `HARNESS_POOL_EXHAUSTED` in `spire-ui/src`; today only `attentionOrder.ts` comments name codes, so no union change is expected; say so in the commit body
- Test: `spire-orchestrator/src/test/java/dev/codespire/orchestrator/factory/RunAttentionTest.java` (spec's `RunAttentionRowsIT`)

**Interfaces:**
- Row: `new AttentionView("SEATS_RESTING", Severity.WARNING, harness, SeatSentences.seatsRestingAttention(harness, health.returnsAt()), "/usage")` for each seat harness whose `PoolHealth.readSeats` is `exhausted()` **and** `returnsAt() != null` (all rejected is not "resting"; that is the per-row "Sign in again" state, not this row). It clears itself: computed on read.

- [ ] **Step 1: Write the failing tests**

```java
@Test void everySeatRestingRaisesOneRow()   // two TEST- seats, both markRateLimited -> exactly one SEATS_RESTING row, link "/usage",
                                           // message contains the earlier of the two times
@Test void oneSeatFreeRaisesNothing()      // one resting, one free -> no row
@Test void theRowClearsWhenTheRestEnds()   // clearRejection/rest cleared (UPDATE rate_limited_until = now() - 1s) -> no row
```

- [ ] **Step 2: Push and read CI.** Selector: `:spire-orchestrator:test --tests '*RunAttentionTest'`. Expected: FAIL.

- [ ] **Step 3: Implement** as in Interfaces.

- [ ] **Step 4: Push and read CI.** Same selector, plus `--tests '*AttentionQueriesTest'`. Expected: PASS.

- [ ] **Step 5: Commit** `Raise one attention row while every seat rests`

---

### Task 10: `GET /api/usage`

**Files:**
- Modify: `spire-orchestrator/.../caps/SpendWindow.java` — `apiSpendSince` and `seatCallsSince`
- Create: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/usage/UsageResource.java`
- Test: new `spire-orchestrator/src/test/java/dev/codespire/orchestrator/usage/UsageResourceTest.java` (`@QuarkusTest`; spec's `UsageResourceIT`); `SpendWindowIT`

**Interfaces:**
- Produces in `SpendWindow`:
  - `public Optional<Integer> seatCallsSince(Instant from)` — `COUNT(DISTINCT c.call_ref) FROM llm_charge c WHERE c.priced_at >= ? AND EXISTS (SELECT 1 FROM harness_credential h WHERE h.id::text = c.credential_ref AND h.auth_mode = 'SUBSCRIPTION')`: the exact inverse of `NOT_A_SEAT`, so `seats + api` partitions the window the gate reads. Empty on a failed read.
  - `public Optional<Integer> unknownCostApiCallsSince(Instant from)` — the gate's rows (`USAGE_SINCE … + NOT_A_SEAT`) with `c.pricing_mode = 'UNKNOWN'`.
- Produces: `@Path("/api/usage") @RolesAllowed({"spire-viewer","spire-admin"})`, `@GET Usage read()`; records (all nested in `UsageResource`):
  - `Usage(Instant asOf, Caps caps, Spend spend, List<Seat> seats)`
  - `Caps(long windowMinutes, boolean ledgerReadable, Axis<Integer> calls, Axis<Long> spendMillicents, Instant returnsNotBefore)`, `Axis<T>(T used, T cap)` — `used` null when unreadable; `cap` null when unset (CapPolicy `callCap()`, `spendCapMillicents()`, `window()`); `returnsNotBefore` = `oldestChargeAt(from) + window` only when a cap is reached, else null.
  - `Spend(Api api, Seats seats)`, `Api(Long millicents, Integer calls, Integer unknownCostCalls)`, `Seats(Integer calls)` — null means unreadable, never 0.
  - `Seat(UUID id, String label, String harness, boolean enabled, boolean identified, Instant restingUntil, Instant rejectedAt, Instant lastUsedAt, Report usage)`, `Report(Instant observedAt, Map<String, Double> numbers)` — `usage` null with no report. From `pool.seatUsage()`.
- Decision (differs from spec §4.3): no server-side `state` string; the UI derives it with the one shared rule (Task 11) from `enabled`, `identified`, `restingUntil`, `rejectedAt`, so the rule exists once.
- Note `SpendWindowIT`'s warning: the module shares one database, so assertions are **deltas** around a charge the test writes, never absolute values.

- [ ] **Step 1: Write the failing tests**

```java
@Test void capsCountApiWorkOnly()           // write one API charge and one seat charge (credential_ref = a TEST- seat id) -> caps.calls.used delta +1
@Test void aSeatChargeIsInTheSeatCount()    // spend.seats.calls delta +1, spend.api.calls delta +1 (the API one)
@Test void anUnreadableLedgerIsReported()   // SpendWindow mocked (@InjectMock) to Optional.empty() -> ledgerReadable false, used null
@Test void noCapIsNull()                    // settings without caps -> calls.cap null
@Test void theAnswerHoldsNoSecret()         // response body has no "api_key", "apiKey", "account", and not the seat's stored secret TEST-secret
@Test @TestSecurity(roles = "spire-viewer") void aViewerMayRead()   // 200
@Test void anonymousIsRefused()             // 401
```

- [ ] **Step 2: Push and read CI.** Selector: `:spire-orchestrator:test --tests '*UsageResourceTest' --tests '*SpendWindowIT'`. Expected: FAIL.

- [ ] **Step 3: Implement** as in Interfaces.

- [ ] **Step 4: Push and read CI.** Same selector. Expected: PASS.

- [ ] **Step 5: Commit** `Serve caps, spending and seat usage in one read`

---

### Task 11: The "Usage and limits" page

**Files:**
- Modify: `spire-ui/src/api.ts` — interfaces, `usageKey`, `fetchUsage`
- Create: `spire-ui/src/components/harnessCredentialState.ts` — move `state()` from `SettingsHarnessCredentials.tsx:34-44` and export it as `memberState(member: MemberStateInput): MemberState`
- Modify: `spire-ui/src/components/SettingsHarnessCredentials.tsx` — import `memberState`; after each action (`reload`, `:74`) also `invalidateLive(client, usageKey)`
- Modify: `spire-ui/src/components/SettingsGeneral.tsx` — after a caps save, `invalidateLive(client, usageKey)`
- Modify: `spire-ui/src/components/Analytics.tsx:52` — `export function Stat`
- Create: `spire-ui/src/components/UsageAndLimits.tsx`
- Modify: `spire-ui/src/App.tsx` — import `Gauge`; title map entry `['/usage', 'Usage and limits']`; rail entry after Analytics (`:224-227`), `href="#/usage"`, `<Gauge className="ic" size={16} />`, text `Usage`; `<Route path="/usage" element={<UsageAndLimits />} />` beside `:414`
- Test: new `spire-ui/src/components/UsageAndLimits.test.tsx`; `App.routes.test.tsx` (route stub `/\/api\/usage$/`, rail icon case already iterates every entry); `SettingsHarnessCredentials` test unchanged in behaviour

**Interfaces:**
- Consumes: the JSON of Task 10.
- Produces in `api.ts`: `export interface UsageView { asOf: string; caps: UsageCaps; spend: UsageSpend; seats: UsageSeat[] }` and the nested interfaces mirroring Task 10 (nullable numbers as `number | null`); `export const usageKey = ['usage'] as const`; `export async function fetchUsage(): Promise<UsageView>`.
- Produces in `harnessCredentialState.ts`: `export interface MemberStateInput { authMode: string; enabled: boolean; identified?: boolean; rateLimitedUntil: string | null; rejectedAt: string | null }`, `export interface MemberState { label: string; tone: string }`, `export function memberState(member: MemberStateInput): MemberState` — body moved unchanged. On `/usage` the chip reads "Resting until <local time>" when resting (the page appends the time; the rule stays one).
- Page: `useQuery({ queryKey: usageKey, queryFn: fetchUsage })`; header "Usage and limits", "As of <time>", a Refresh button (lucide `RefreshCw`) calling `invalidateLive(client, usageKey)`. Three `card`s per spec §4.2 with these exact strings: "Deployment caps (API keys only)", "Calls: N of M", "Spend: X of Y", "No cap", "The ledger could not be read", "Capacity returns no earlier than <time>", link "Change the caps" (admins, `#/settings/general`); "Spending in the window" with two `Stat`s ("API keys", "Seats" with sub-label "not billed per call") and "Calls with unknown cost: N" when > 0; "Seats" table (`prov-scroll`/`prov-table`): label, harness, chip, last used, usage cell. Usage cell: for each window `primary`/`secondary` present, "N % used, resets <time>" (reset from `reset-at`, or `observedAt + reset-after-seconds`), then "reported <time>"; other names listed raw in a `Tooltip`; no report: "—". No seats: `wh-empty` with a link to `#/settings/harness-credentials`. Money with the existing money formatter used by Analytics (millicents in, display only).
- Live data: read once; no socket, no poll (spec §4.5).

- [ ] **Step 1: Write the failing tests** (`renderWithQuery`, `vi.spyOn(api, 'fetchUsage')`, values `0`, `1`, labels `TEST-seat-1`)

```tsx
it('reads once and Refresh reads again')            // fetchUsage called 1x; click Refresh -> 2x
it('says the ledger could not be read, never zero') // ledgerReadable false, used null -> text present, no "Calls: 0"
it('shows No cap when a cap is unset')
it('names a resting seat with its time')            // restingUntil future -> chip text starts "Resting until"
it('shows a dash for a seat with no report')
it('lists an unknown usage name raw')               // numbers {"x-codex-TEST-other": 1} -> tooltip contains the name
it('offers sign-in when there is no seat')          // seats [] -> link to #/settings/harness-credentials
// App.routes.test.tsx
it('opens Usage and limits from the rail')          // header "Usage and limits"; rail entry has an svg icon
```

- [ ] **Step 2: Push and read CI.** Selector: `vitest run src/components/UsageAndLimits.test.tsx src/App.routes.test.tsx src/components/SettingsHarnessCredentials` (UI job). Expected: FAIL.

- [ ] **Step 3: Implement** as in Interfaces. If the page adds a widget pattern not in `WIDGETS.md` (the per-window usage cell), Task 12 records it.

- [ ] **Step 4: Push and read CI.** Full UI job (tests, TypeScript, build). Expected: PASS.

- [ ] **Step 5: Commit** `Show caps, spending and seat usage on a Usage page`

---

### Task 12: Docs

**Files:**
- Modify: `docs/UNVERIFIED.md` — new entry under "B. Works in tests, never proven on a live deployment": "Seat limit detection (2026-12-02)": proven against fakes only; header names recalled from codex-cli, not measured; whether a seat limit is a 429, carries `retry-after`, or makes Codex exit non-zero is unknown; whether a 200 carries `x-codex-*` is unknown; the reset may be only in the body, which the proxy does not read. Live checks = spec §8 steps 1–5.
- Modify: `techdebt/spire-orchestrator/4-2-no-harness-reports-a-rate-limit-so-the-pool-only-heals-by-hand.md` — **narrow, not close**: the rate-limit half now has a producer for proxied seat units; still open: an API key's 429 is not rested (decision B), unproxied units have no producer, detection is unproven live. Update the title only if its claim is now false ("…heals by hand for keys and unproxied units").
- Modify: `docs/CONTRACT.md` — `cs.run-results` row (`:646`) adds `RunCredentialObserved`; a paragraph near the harness-review run results (`:123-131`): the new type, its bounds, "an old orchestrator drops it", `CREDENTIAL_RATE_LIMITED` and what each side does; the `subscription_resting` funding token.
- Modify: `docs/DATA-MODEL.md` — V126: the CHECK replacement and `harness_credential.usage_observed_at`/`usage_numbers` (plain text, numbers only, last report, newer wins, erased with the secret).
- Modify: `docs/DECISIONS.md` — an "amended 2026-12-02" line on the ADR that owns the credential pool (FR-F12 / ADR-050 step 3): seats rest on a vendor limit; keys do not.
- Modify: `spire-ui/docs/WIDGETS.md` — the `/usage` page as a read-once page with Refresh; the per-window usage cell, if new.
- Modify: `docs/HISTORY.md` — milestone entry; `CLAUDE.md` Status — one bullet "Seat limits and Usage (built, not live-proven)".
- Modify: `deploy/README.md` only if it lists model proxy log line kinds (grep `spire-model ` first).

- [ ] **Step 1: Write the doc changes.**
- [ ] **Step 2: Push and read CI** (docs-only; the link/lint job if any). Expected: PASS.
- [ ] **Step 3: Commit** `Document seat limits and the Usage page`

---

### Task 13: Mutation-check every guard

One commit per row, subject `MUTATION: <guard>` (never merged), pushed together on the branch; read CI; each must fail **exactly** the named test; then `git revert` each (or reset the branch to the pre-mutation commit and force-push only with the operator's word). Record results in the PR description.

| Mutation (production line) | Must fail |
|---|---|
| `LimitLine`: skip the value pattern | `LimitLineTest.aValueThatIsNotAPlainNumberIsNotWritten` |
| `LimitLine`: skip `credential.appearsIn` | `LimitLineTest.neitherTheTokenNorTheAccountIdIsWritten` |
| `LimitLine`: write non-429 lines always | `LimitLineTest.anUnchangedUsageIsWrittenOnce` |
| `LimitLine`: write a 429 only when changed | `LimitLineTest.everyLimitedAnswerIsWritten` |
| Parser: drop the `$` anchor of the limit pattern | `ModelProxyLogParserTest.ignoresALimitLineThatDoesNotMatchWhole` |
| Parser: count 429 under every route as `/TEST/model` (ignore route) | `ModelProxyLogParserTest.countsLimitedAnswersByRoute` |
| `ModelProxyResults`: use `rateLimited.size()` regardless of paths | `ModelProxyResultsTest.aLimitOffTheModelCallPathExplainsNothing` |
| `ModelProxyResults`: swap the 401 and 429 rules | `ModelProxyResultsTest.aRefusedCredentialIsNamedBeforeALimit` |
| `RunOutcomes`: apply `explain` to a finished run | `RunLauncherModelProxyTest.aRunThatSucceededAfterALimitIsFinished` |
| `SeatLimitReset`: drop the `> now` check | `SeatLimitResetTest.aPastOrFarTimeFallsBack` |
| `SeatLimitReset`: drop the used-percent >= 100 check | `SeatLimitResetTest.aWindowNotUsedUpIsNotASource` |
| `RunCredentialFeedback`: skip the seat check | `RunCredentialFeedbackTest.aLimitedKeyIsNotRested` |
| `RunCredentialFeedback`: pass `null` instead of the reset | `RunCredentialFeedbackTest.aLimitedSeatRestsUntilTheVendorsReset` |
| `recordUsage`: drop the `usage_observed_at <= ?` clause | `HarnessCredentialUsageTest.anOlderReportIsNotStored` |
| `RunFunding.pickSeat`: never read `seatHealth` | `RunFundingSeatsTest.restingSeatsRefuseWithTheTime` |
| `RunResultSaga`: remove the observation early return | `RunResultSagaTest.anObservationIsNeitherProjectedNorCharged` |
| `HarnessReviewResults`: remove the seat-limit case | `HarnessReviewResultsTest.aLimitedSeatRefusesTheReviewWithTheTime` |
| `RunAttentionRows`: drop `exhausted()` | `RunAttentionTest.oneSeatFreeRaisesNothing` |
| `SpendWindow.seatCallsSince`: drop the `EXISTS` | `UsageResourceTest.aSeatChargeIsInTheSeatCount` |
| `UsageResource`: map an empty read to 0 | `UsageResourceTest.anUnreadableLedgerIsReported` |
| `UsageAndLimits.tsx`: render `used ?? 0` | `UsageAndLimits.test.tsx` "says the ledger could not be read, never zero" |

A mutant that does not compile is INVALID, not SURVIVED; a survivor gets a discriminating test in its owning task's file, then the row is re-run.

- [ ] **Step 1: Push the mutation commits.** - [ ] **Step 2: Read CI per mutant.** - [ ] **Step 3: Revert; push; read CI green.** - [ ] **Step 4: Record the table with results in the PR body.**
