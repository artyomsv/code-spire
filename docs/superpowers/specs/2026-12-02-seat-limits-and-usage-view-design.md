# Seat limits and the "Usage and limits" view — design

Date: 2026-12-02. Status: design, not built. One PR. It follows PR #482 (`fix/seat-caps`, commit `e129971f`).
Line numbers are from `origin/master` at `f0650ebd`, unless a line says "#482".

## 1. Operator decisions (binding, 2026-12-02)

1. Deployment caps limit API-paid work only. A seat is never limited by them (PR #482).
2. A seat that hits its vendor limit rests until the vendor's reset. The next review takes another seat.
   If no seat is free, the review is refused and the refusal names the reset time. Nothing falls back to an API key.
3. The dashboard shows the current usage limits and the spending.

## 2. What exists today

- The model proxy writes one line for each request: `spire-model <METHOD> <route> -> <status>`
  (`spire-model-proxy/.../RequestLine.java:44`). The route is a declared path, never the agent's path.
- The proxy **forwards** `retry-after`, `retry-after-ms` and every `x-codex-*` header to the agent
  (`ResponseHeaders.java:37-41`, `ResponseRelay.java:52`). It does **not** record them. This design adds the record.
- Both arms read the same log with the same parser: Docker (`spire-runtime-docker/.../ModelProxyContainer.java:133`)
  and Kubernetes (`spire-runtime-k8s/.../ProxyRecords.java:51`). The parser counts only 401 answers
  (`spire-runtime/.../ModelProxyLogParser.java:58`) and ignores every line that does not match (`:54`).
- A 401 on a model call path fails the run `CREDENTIAL_REJECTED`, but only if the agent failed
  (`spire-run-worker/.../ModelProxyResults.java:69-75`, `RunOutcomes.java:141-148`). The orchestrator then marks
  the member (`spire-orchestrator/.../factory/RunCredentialFeedback.java:59-75`).
- The seat's model call path is `/backend-api/codex/responses` (`spire-harness-codex/.../CodexModelProxy.java:33`).
- The pool has `rate_limited_until` and `markRateLimited(id, until)`. A null `until` rests the member for
  `spire.run.credential-rate-limit-default-seconds`, default 900 (`HarnessCredentialPool.java:69`, `:322-333`).
  Only the operator's Rest button calls it (`HarnessCredentialResource.java:192`).
- Seat selection skips a resting seat (`HarnessCredentialPool.java:241`). When no seat is free the refusal is
  `subscription_unavailable`, with no time (`RunFunding.java:82-84`).
- `PoolHealth` counts API keys only (`PoolHealth.java:49`).
- A review run that fails makes the review `failed` with "Harness review run failed: <cause>"
  (`review/run/HarnessReviewResults.java:216-221`). One failure is already turned into a refusal there (`:184-186`).
- A refused harness review gets status `refused`, a note, and a `REVIEW_HARNESS_REFUSED` attention row
  (`pipeline/ResultSaga.java:695-703`, `attention/HarnessRefusalAttentionRows.java:24-45`).
- #482 gives a pattern for a refusal that carries a figure: `CapReachedException` and
  `ReviewRunDispatch` catching it (#482 `caps/CapReachedException.java`, `review/run/ReviewRunDispatch.java`).
- The debt this closes: `techdebt/spire-orchestrator/4-2-no-harness-reports-a-rate-limit-so-the-pool-only-heals-by-hand.md`.

## 3. Part 1 — detect a seat limit and rest the seat

### 3.1 The proxy records a limit line

New class `LimitLine` in `spire-model-proxy`. `ResponseRelay.relay` (`ResponseRelay.java:44`) calls it for each
vendor response, before the body is sent. It writes one more line kind:

```
spire-limit <route> <status> at=<epochSeconds> [<name>=<number> ...]
```

- `<route>` is the same token the request line uses. `at` is the proxy's clock.
- A pair is written for `retry-after`, `retry-after-ms` and each `x-codex-*` header, and only if:
  the name matches `[a-z0-9-]{1,64}`, the value matches `[0-9]{1,12}(\.[0-9]{1,4})?`, and
  `Credential.appearsIn(value)` is false (`Credential.java:46`). At most 16 pairs. Names are sorted.
- A value that is not a plain number is dropped. A token (a JWT) or an account id (letters and dashes) is never a
  plain number. So the line cannot hold a token or an account id. No body is read and no body is logged.
- The line is written for **every 429**. For another status it is written only when it has an `x-codex-*` pair
  and the pairs differ from the last line written. This keeps the log small (the bound is 8 MiB,
  `ProxyLogParser.java:30`).
- An old run worker ignores the new line (`ModelProxyLogParser.java:54`). No version order is needed.

### 3.2 The report

`ModelProxyLogParser` reads `spire-limit` lines with a second strict pattern. `ModelProxyReport` gets two parts:

- `rateLimited`: `Map<String,Integer>`, the count of 429 answers for each route, bounded by `MAX_ROUTES`.
- `lastLimits`: the last `spire-limit` line as `ModelLimits(Instant observedAt, Map<String,Double> numbers)`, or null.
- New method `rateLimitedOn(Set<String> modelCallPaths)`, the twin of `rejectedOn` (`ModelProxyReport.java:41`).

### 3.3 The run worker

- `ModelProxyResults.explain` (`ModelProxyResults.java:69`) gets a second rule, after the 401 rule and before the
  refused-path rule: `rateLimitedOn(modelCallPaths) > 0` gives cause `CREDENTIAL_RATE_LIMITED` and the detail
  "the model vendor limited the run's credential (N model call(s) answered 429); then: <agent detail>".
- As for a 401, the rule applies only to a run whose agent failed (`RunOutcomes.java:141`). Codex may get a 429,
  wait, and succeed. That run is a success and marks nothing.
- New `RunFailureCause.CREDENTIAL_RATE_LIMITED(false, true)` in the credentials group
  (`spire-contract/.../RunFailureCause.java:50-56`). Not retryable by the worker: the same command has the same seat.
- New result type `RunResult.RunCredentialObserved(runId, observedAt, numbers)`. The worker publishes it once,
  before the terminal result, when `lastLimits` is not null. One publish site, where `SidecarRecords` is read
  (`SidecarRecords.java:18`). A new type is chosen over a new component on three records: a missed rebuild site
  drops a component with no compile error (CLAUDE.md, Gotchas), and a missed `switch` on a sealed type does not compile.
- An old orchestrator drops an unknown type as a null record (`RunResultSaga.java:54-59`) and reads an unknown
  cause as `UNCLASSIFIED` (`RunFailureCause.java:26-30`). So every upgrade order is safe.

### 3.4 The orchestrator marks the seat

`RunCredentialFeedback.reactTo` (`RunCredentialFeedback.java:55`) gets two more cases. Both find the member with
`projection.harnessCredentialOf(runId)` (`:63`) and both never throw.

1. `RunCredentialObserved`: store the numbers on the member (section 4.4). Seats and keys alike.
2. `RunFailed` with `CREDENTIAL_RATE_LIMITED`: if the member is a seat (`authModeOf`, `HarnessCredentialPool.java:264`),
   call `markRateLimited(member, until)`. A key is not rested in this PR (section 5).

`until` comes from new pure class `SeatLimitReset.of(numbers, observedAt, now)`. It takes the first source that
gives a time later than `now` and not later than `now` + 8 days:

1. An `x-codex` window that is used up: `x-codex-<primary|secondary>-used-percent` >= 100, with
   `...-reset-after-seconds` (added to `observedAt`) or `...-reset-at` (epoch seconds). If both windows are used
   up, the later reset.
2. `retry-after-ms`, then `retry-after` (seconds), added to `observedAt`.
3. Null. The pool then uses the default, 900 s, on the database clock (`HarnessCredentialPool.java:325`).

Both messages have the run id as key, so the observation arrives first. If it is lost, source 3 applies.

### 3.5 What the review becomes

- **The review whose run hit the limit.** `HarnessReviewResults.act` (`HarnessReviewResults.java:184`) gets one more
  case: a `RunFailed` with `CREDENTIAL_RATE_LIMITED` on a seat-paid run becomes
  `saga.acceptHarnessRefusal(..., Refused(harness, <sentence>))`. Status `refused`, attention row
  `REVIEW_HARNESS_REFUSED`. The operator uses Re-run, or the next push starts a review. A reply run that hits the
  limit writes `FollowUpRefused` with the same sentence. See operator decision A.
- **A later review, some seat free.** `selectSubscription` gives another seat. No change.
- **A later review, no seat free.** Refuse with the time. Do not wait. A weekly limit can last days, and a review
  that starts days later reviews an old head. `RunFunding.pickSeat` (`RunFunding.java:82`) reads new
  `PoolHealth.readSeats(connection, harness)` (the seat twin of `PoolHealth.java:39-52`: `SUBSCRIPTION`, the type,
  `account_ref IS NOT NULL`). If a seat rests, it throws `SeatsRestingException(returnsAt)`, message
  `subscription_resting`. If none rests, `subscription_unavailable` stays.
- `ReviewRunDispatch.fundAndAdmit` catches it beside `CapReachedException` (#482) and returns the sentence.
- A work item stores the token `subscription_resting` (add to `work/WorkRunAssemblyRefusals.java:23-26` and to
  `spire-ui/src/components/work-items/workReasons.ts:44`).

Tokens and sentences:

| Where | Text |
|---|---|
| Run cause | `CREDENTIAL_RATE_LIMITED` |
| Funding refusal token | `subscription_resting` |
| Review note, run hit the limit | "Harness review refused: the Codex seat <label> reached its usage limit. It rests until 2026-12-03 10:00 UTC. Re-run the review then, or sign in another seat." |
| Review note, no seat free | "Harness review refused: every Codex seat rests after its usage limit. The first is back at 2026-12-03 10:00 UTC. No API key is used in its place." |
| Attention, per review | `REVIEW_HARNESS_REFUSED`, "<harness>: <the same sentence>" (existing row) |
| Attention, per harness (new) | `SEATS_RESTING`, WARNING, "Every Codex seat rests until <time>. Reviews on a seat are refused until then.", link `/usage`. Added in `attention/RunAttentionRows.java` beside the key row (`:98-125`). It clears itself. |
| Work item | "Every signed-in subscription rests after its usage limit. The run was not started. Look at Usage and limits for the time." |

### 3.6 The Docker arm

No arm code changes. Docker runs the same proxy image and the same parser (`ModelProxyContainer.java:133`,
`DockerRunNetworks.java:212`). A unit with no model proxy (mode `OFF`, or a build under `REVIEWS`) has no record,
as for a 401 today. A cancelled unit on Kubernetes has no log, so it marks nothing.

### 3.7 Unknown until a live 429 is seen

- The header names. `x-codex-primary-used-percent`, `-window-minutes`, `-reset-after-seconds`, `-reset-at`, the
  `secondary` set and `x-codex-credits-*` are **recalled from the codex-cli source, not measured here**.
- Whether a seat limit is a 429 at all, whether it has `retry-after`, and whether Codex then exits with a failure.
  The reset time may be only in the response body, which the proxy does not read.
- Whether a normal 200 has `x-codex-*` headers (the view's usage bars need them).

The design is safe if the shape differs. The proxy records any numeric `x-codex-*` pair, whatever its name.
`SeatLimitReset` falls back to `retry-after`, then to 900 s. An unknown name is stored and shown raw (section 4.2).
If the limit is not a 429, nothing changes from today. After the first live 429, fix the names in `SeatLimitReset`.

## 4. Part 2 — the "Usage and limits" view

### 4.1 Where

A new page `/usage`, rail entry "Usage" with a 16 px lucide `Gauge` icon (`WIDGETS.md:29`), for viewers and admins
like Analytics (`analytics/AnalyticsResource.java:24`). Route beside `spire-ui/src/App.tsx:414`. New file
`spire-ui/src/components/UsageAndLimits.tsx`. It is not in Settings: it changes nothing.

### 4.2 What it shows

Three `card`s. Reuse `Stat` (export it from `Analytics.tsx:52`), `prov-scroll`/`prov-table`, `chip`, `Tooltip`,
`wh-empty` (`WIDGETS.md:10,15,18,19,40`). A member row follows "A pool whose members can be exhausted" (`WIDGETS.md:15`).

1. **Deployment caps (API keys only).** "Calls: N of M" and "Spend: X of Y" in the last W minutes. "No cap" when
   a cap is not set. "The ledger could not be read" when the read failed (never 0). When a cap is reached, the
   earliest time capacity can return, worded as a bound. A link "Change the caps" to `/settings/general`
   (`CapSettings.tsx`) for admins.
2. **Spending in the window.** Two `Stat`s: API keys (money and calls) and seats (calls, "not billed per call").
   Calls with unknown cost are a third number, not a zero.
3. **Seats.** One row for each seat: label, harness, a chip (OK / Resting until T / Refused / Off / Sign in again;
   reuse the rule in `SettingsHarnessCredentials.tsx:34`), last used, and the last reported usage: for each known
   window "N % used, resets <time>", with "reported <time>". Unknown names are listed raw in a `Tooltip`.
   No report: "—". No seat: a `wh-empty` with a link to `/settings/harness-credentials`.

### 4.3 The endpoint

`GET /api/usage`, roles `spire-viewer` and `spire-admin`, new `usage/UsageResource.java`. One read, one JSON:

```
{ asOf, caps: { windowMinutes, ledgerReadable, calls:{used,cap}, spendMillicents:{used,cap}, returnsNotBefore },
  spend: { api:{millicents,calls,unknownCostCalls}, seats:{calls} },
  seats: [ { id, label, harness, state, restingUntil, lastUsedAt, usage:{observedAt,numbers}|null } ] }
```

| Field | Source |
|---|---|
| `caps.cap`, `windowMinutes` | `caps/CapPolicy.java:63-72` |
| `caps.used`, `spend.api` | `SpendWindow.since` (#482 `caps/SpendWindow.java:96`), the same read the gate uses |
| `returnsNotBefore` | `SpendWindow.oldestChargeAt` + window (#482 `SpendWindow.java:125`) |
| `spend.seats.calls` | new `SpendWindow.seatCallsSince`: the inverse of `NOT_A_SEAT` (#482 `SpendWindow.java:53-57`) |
| `seats[]` | `HarnessCredentialPool.list()` (`:376`), seats only, plus the two new columns |

No key, no sign-in file, no `account_ref` is in the answer. `MemberView` has no field for them (`:371`).

### 4.4 Storage

`V126__harness_credential_usage.sql` (the next free number at merge; master ends at V123):

```sql
ALTER TABLE harness_credential ADD COLUMN usage_observed_at TIMESTAMPTZ, ADD COLUMN usage_numbers JSONB;
```

Both nullable. `usage_numbers` is the bounded name-to-number map of section 3.1, last report only, no history.
It is plain text: it holds percentages and times, no source and no secret. A write is refused when its
`observedAt` is older than the stored one. `delete` (`HarnessCredentialPool.java:739`) also sets both to null.

### 4.5 Live data

Read once, with a Refresh control. No socket and no poll. The reason: the numbers change with each charge, and no
change feed covers `llm_charge`; a feed for one page is not worth its cost now.

- `useQuery({ queryKey: usageKey, queryFn: fetchUsage })`, key and fetch in `api.ts`. Each visit re-reads.
- The page shows "As of <time>" and a Refresh button that calls `invalidateLive(usageKey)`.
- A caps save and each harness-credential action also call `invalidateLive(usageKey)` (`liveCache.ts`).
- Tests render through `renderWithQuery`.

## 5. Non-goals

- An API key that answers 429 is not rested (operator decision B). Its run still gets the cause `CREDENTIAL_RATE_LIMITED`.
- No wait queue, and no automatic re-run at the reset time.
- No detection for an unproxied unit. No reading of a response body. No usage history or chart.
- No change to the caps themselves (PR #482).

## 6. Risks

- A 429 that is short (a burst limit) rests a seat for 900 s when no header gives a time. With one seat, reviews
  are refused for 15 minutes. The operator can end the rest by hand (`SettingsHarnessCredentials.tsx:186`).
- The proxy's clock gives `at`. A wrong node clock moves the reset. The 8-day clamp and the default bound the error.
- A seat is shared by runs. One run's 429 rests the seat for all. That is the intent.
- Viewers see seat labels on `/usage`. A label is a name the operator typed, not a secret.

## 7. Tests (mutation-check each guard: break the line, one test fails)

| Guard | Test |
|---|---|
| A non-numeric value never reaches the line | `LimitLineTest.aValueThatIsNotAPlainNumberIsNotWritten` |
| The token and the account id never reach the line | `LimitLineTest.neitherTheTokenNorTheAccountIdIsWritten` |
| Every 429 is written; equal non-429 lines are not repeated | `LimitLineTest.everyLimitedAnswerIsWritten`, `.anUnchangedUsageIsWrittenOnce` |
| The parser counts 429 by route and keeps the last numbers | `ModelProxyLogParserTest.countsLimitedAnswersByRoute`, `.keepsTheLastLimitLine` |
| A forged or long limit line is ignored | `ModelProxyLogParserTest.ignoresALimitLineThatDoesNotMatchWhole` |
| Only a 429 on a model call path counts | `ModelProxyResultsTest.aLimitOffTheModelCallPathExplainsNothing` |
| A 401 wins over a 429 | `ModelProxyResultsTest.aRefusedCredentialIsNamedBeforeALimit` |
| A run that succeeded marks nothing | `RunOutcomesTest.aRunThatSucceededAfterALimitIsFinished` |
| Reset order: window, retry-after, default | `SeatLimitResetTest` (one case for each source, the clamp, a past time) |
| A limited seat rests until the time | `RunResultSagaTest.aLimitedSeatRestsUntilTheVendorsReset` |
| A limited API key is not rested | `RunCredentialFeedbackTest.aLimitedKeyIsNotRested` |
| No member on the row marks nothing | `RunCredentialFeedbackTest.aLimitWithNoMemberMarksNothing` |
| An older report does not replace a newer one | `HarnessCredentialUsageIT.anOlderReportIsNotStored` |
| No seat free names the time, and no key is used | `RunFundingSeatsTest.restingSeatsRefuseWithTheTime`, `.aRestingSeatNeverFallsBackToAKey` |
| A second seat is taken | `HarnessCredentialPoolIT.aRestingSeatIsSkippedForTheNextSeat` |
| The review is refused, not failed | `HarnessReviewResultsTest.aLimitedSeatRefusesTheReviewWithTheTime` |
| The attention row appears and clears | `RunAttentionRowsIT.everySeatRestingRaisesOneRow` |
| The endpoint counts API work only in the caps | `UsageResourceIT.capsCountApiWorkOnly`, `.aSeatChargeIsInTheSeatCount` |
| An unreadable ledger is not shown as zero | `UsageResourceIT.anUnreadableLedgerIsReported`, `UsageAndLimits.test.tsx` |
| The page reads once and Refresh re-reads | `UsageAndLimits.test.tsx` |
| The rail entry has an icon and the wire schema is approved | `App.routes.test.tsx`, `ContractSchemaSnapshotTest` |

## 8. Live checks after release

1. Run one seat review. Read the model proxy log. Write down the real `spire-limit` pairs on a 200.
2. Open `/usage`. The seat shows the reported window, or "—" if the vendor sends none.
3. Use the Rest button on the only seat. Start a review. It is refused and names the time; `SEATS_RESTING` shows.
4. With two seats, rest one. A review runs on the other.
5. When a real 429 occurs: record the status, the pairs and Codex's exit in `docs/UNVERIFIED.md`; fix the names.
6. Until step 5, `docs/UNVERIFIED.md` says: seat limit detection is proven against fakes only.

## 9. Operator decisions (answered 2026-12-02)

- **A. The review whose run hit the limit:** refuse it with the reset time; the operator re-runs it.
- **B. An API key that answers 429:** seats only in this PR; a key's 429 is not rested.
- **C. Where the view lives:** its own page `/usage` in the rail, for viewers and admins.

> Note 2026-12-02: master took V124 in PR #483 (seat costs: llm_charge.paid_by, list_cost_millicents). This design uses V126, and its spend split should read llm_charge.paid_by from #483.
