# Seat Costs Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Show what seat-paid work would cost on an API key, colour real costs, and fill the Spend card of a review run.

**Architecture:** A seat's charge lines keep real cost 0 and gain a separate list cost, priced when they are written. Reads return the seat figures beside the real ones. One UI component draws every cost.

**Tech Stack:** Java 25, Quarkus, plain JDBC, Flyway, React, TypeScript, vitest.

**Spec:** `docs/superpowers/specs/2026-12-02-seat-costs-design.md`

## Global Constraints

- No builds or tests on this host. Commit each task; CI on the pull request is the check. Read every result from the CI log. Test-first means: write the test before the code in the same task. Do not claim a red run that nobody saw.
- A seat's list cost never enters `cost_millicents`, a cap, an attention row, or a work item's budget. Do not edit `SpendWindow` (PR #482 owns it).
- Seat lines stay `pricing_mode = 'UNMETERED'` with their `credential_ref`: PR #482 recognises a seat by both.
- Thresholds: over $5 yellow, over $20 orange, over $50 red; exactly 500,000 / 2,000,000 / 5,000,000 millicents keeps the lower colour. Seat is blue.
- A missing price is `—`, never 0. Rates are never sent to the browser.
- Money in millicents. Java 4 spaces and explicit types; everything else 2 spaces; `interface` for object shapes.
- Commit messages: imperative, at most 72 characters, no issue-closing keyword, no AI attribution.
- Test data is self-labelled (`TEST-`, `CANARY-`).

## Review Focus

1. A seat call with no reported usage (the `— (unpriced)` row in the screenshot): shows `—`, not a blue `$0.000`. Task 4.
2. A review that used a seat and later an API key: real cost and real colour, seat part in the tooltip. Tasks 2 and 4.
3. A model with no catalog price on a seat: list cost unknown, no exception, the charge is still recorded. Task 1.
4. A review run's charge lands after its final status push: the open run page must update without a reload. Task 3.
5. A catalog that cannot be read at startup: the orchestrator still starts, and the next start fills the rows. Task 1.

---

### Task 1: Record a seat's list cost

**Files:**
- Create: `spire-orchestrator/src/main/resources/db/migration/V124__llm_charge_list_cost.sql` (take the next free number if master moved)
- Create: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/llm/SeatListCostBackfill.java`
- Modify: `llm/ChargeLine.java`, `llm/LlmModelPricer.java`, `factory/RunCharges.java`, `review/run/ReviewRunCharges.java`, `readmodel/ReviewProjection.java` (`recordCharges`, `bindChargeLine`)
- Test: `llm/SeatPricingTest.java`, `llm/SeatListCostBackfillIT.java` (both new), `factory/RunChargesTest.java`, `review/run/ReviewRunChargesTest.java`

**Interfaces produced:**
- `ChargeLine(TokenType tokenType, int tokens, Long rateMillicentsPerMillion, Long costMillicents, PricingMode mode, PayWith paidBy, Long listCostMillicents)`; `metered`, `unmetered`, `unknown` pass `null, null`
- `static ChargeLine seat(TokenType type, int tokens, Long listCostMillicents)`: UNMETERED, rate 0, cost 0, `SUBSCRIPTION`
- `static ChargeLine seatUnreported()`: UNKNOWN, `TOTAL`, 0 tokens, null rate, cost and list cost, `SUBSCRIPTION`
- `List<ChargeLine> LlmModelPricer.priceSeat(String model, ModelUsage usage)` replaces `priceUnmetered(ModelUsage)`
- `Long LlmModelPricer.listCost(String model, TokenType type, int tokens)`: null when unknown
- Columns `llm_charge.paid_by`, `llm_charge.list_cost_millicents`

- [ ] **Step 1: Write the pricing tests** in `SeatPricingTest`, with a stub `LlmModelCatalog` as in `LlmModelPricerFailureTest`:
  - `aSeatLineCostsNothingAndCarriesItsListPrice`: 1,000,000 INPUT at rate 125,000 → cost 0, mode UNMETERED, list cost 125,000
  - `aMissingRateIsAnUnknownListCost`: list cost null, cost 0
  - `aTypeMarkedNotBilledListsAtZero`, `anUnmeteredModelListsAtZero`
  - `anUnsplitTotalHasNoListCost`: one `TOTAL` line, list cost null
  - `unreportedUsageStaysUnknown`: equals `List.of(ChargeLine.seatUnreported())`
  - `aCatalogReadFailureStillPricesTheLineAtNullListCost`
  - `anOverflowingRateIsAnUnknownListCost`
- [ ] **Step 2: Implement the pricer and `ChargeLine`.** `listCost` derives from the existing private `line(Pricing, TokenCount)`, so both prices share one rule; resolve the model's pricing once per call.
- [ ] **Step 3: Write V124.**

```sql
ALTER TABLE llm_charge ADD COLUMN paid_by VARCHAR(16);
ALTER TABLE llm_charge ADD COLUMN list_cost_millicents BIGINT;
ALTER TABLE llm_charge ADD CONSTRAINT llm_charge_paid_by_known CHECK (paid_by IS NULL OR paid_by = 'SUBSCRIPTION');
ALTER TABLE llm_charge ADD CONSTRAINT llm_charge_list_cost_is_a_seats
    CHECK (list_cost_millicents IS NULL OR (paid_by IS NOT NULL AND list_cost_millicents >= 0));

UPDATE llm_charge c SET paid_by = 'SUBSCRIPTION'
  FROM factory_run r
 WHERE r.paid_by = 'SUBSCRIPTION' AND c.subject_kind = 'RUN' AND c.subject_id = r.run_id;
UPDATE llm_charge c SET paid_by = 'SUBSCRIPTION'
  FROM factory_run r
 WHERE r.paid_by = 'SUBSCRIPTION' AND r.review_call_slot IS NOT NULL AND c.subject_kind = 'REVIEW'
   AND c.call_ref = r.review_id || '|' || r.review_call_slot || '|' || r.kind;
```

- [ ] **Step 4: Write both columns in `recordCharges`** (parameters 14 and 15, null stays null), and call `priceSeat(model, usage)` from both charge writers. Update the pricer stubs in `RunChargesTest` and `ReviewRunChargesTest` to override `priceSeat`, and assert that the recorded lines carry `SUBSCRIPTION`.
- [ ] **Step 5: Write `SeatListCostBackfillIT`:** a marked INPUT line with a priced model is filled; a second run after a rate change leaves it; a `TOTAL` line and an unmetered API line stay null; a pricer that throws does not escape `fill()`.
- [ ] **Step 6: Implement `SeatListCostBackfill`:** `void onStart(@Observes StartupEvent e)` calls `int fill()`. It reads lines with `paid_by = 'SUBSCRIPTION' AND list_cost_millicents IS NULL AND pricing_mode = 'UNMETERED' AND token_type <> 'TOTAL'`, then updates each by id with `AND list_cost_millicents IS NULL`. Any `SQLException` or `RuntimeException` is logged and swallowed. Log the filled count when above 0.
- [ ] **Step 7: Commit** `Record what a seat's tokens would cost on an API key`

### Task 2: Send seat figures with a review

**Files:**
- Create: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/readmodel/SeatCost.java`
- Modify: `readmodel/ReviewProjection.java`, `readmodel/ReviewSummary.java`, `readmodel/ReviewDetail.java`
- Test: `readmodel/SeatCostProjectionIT.java` (new)

**Interfaces:**
- Consumes: Task 1's columns and `ChargeLine.seat`
- Produces: `record SeatCost(int seatCalls, int apiCalls, long listCostMillicents, int unlistedSeatCalls)`. Calls are distinct `call_ref`; `unlistedSeatCalls` counts seat calls with any null list cost.
- `ReviewSummary` gains the last component `SeatCost seatCost`. `ReviewDetail.ChargeLineView` gains the last components `boolean seat, Long listCostMillicents`.

- [ ] **Step 1: Write `SeatCostProjectionIT`:** record one seat call (INPUT list 300, OUTPUT list 200) and one metered call (cost 700) on one review. Assert `new SeatCost(1, 1, 500, 0)`, `costMillicents == 700`, and the same figures from `listSummaries(false)` and the broadcast frame (capture as `CountedReviewFeed` does). A seat call with a null list line gives `unlistedSeatCalls == 1`. A purged charge (`archived_at` set) counts nowhere. A review with no charge gives `SeatCost(0, 0, 0, 0)`.
- [ ] **Step 2: Implement.** Keep one SQL fragment for the four aggregates and use it in the list query (one `LEFT JOIN LATERAL`) and in the broadcast read. Carry it in `LedgerSummary`, `withLlmType` included. `chargeLines` selects the two columns; read the list cost with `getObject(..., Long.class)`.
- [ ] **Step 3: Commit** `Send a review's seat cost beside its real cost`

### Task 3: Show a review run's own spend

**Files:**
- Modify: `factory/RunSpendReader.java`, `factory/RunSpend.java`, `factory/FactoryRunProjection.java`, `review/run/ReviewRunCharges.java`
- Test: `factory/RunDetailReadTest.java`, `factory/FactoryRunListTest.java`, `review/run/ReviewRunChargesTest.java`

**Interfaces:**
- Consumes: Task 1's columns
- Produces: `RunSpend(long priced, int unpricedLines, Map<String, Long> tokensByType, RunCost listCost)`. `listCost` is null when no seat paid, and `RunCost.unknown()` when any seat line has no list cost.
- `RunListEntry` gains the last component `RunCost listCost` with the same meaning.
- `public void FactoryRunProjection.pushAfterCharge(String runId)` calls `push(runId)`. `push` stays protected, because existing fakes override it as protected.

- [ ] **Step 1: Write the tests.**
  - `RunDetailReadTest.aReviewRunReadsTheChargeOfItsOwnCall`: two review runs of one review with different call slots, each charged; each run reads only its own tokens.
  - `RunDetailReadTest.aSeatRunReadsItsListCost` and `oneLineWithNoListCostMakesTheListCostUnknown`
  - `FactoryRunListTest.aReviewRunRowCarriesItsCallsCost`, and the list cost on a seat BUILD run
  - `ReviewRunChargesTest.theRunIsPushedAfterItsCharge`: the push comes after `recordCharges`; a redelivery does not throw
  - Update existing `new RunSpend(...)` and `new RunListEntry(...)` sites with a null list cost
- [ ] **Step 2: Implement.** Both reads use one shared predicate constant in `RunSpendReader` against alias `r` of `factory_run`. The list uses it in a `LEFT JOIN LATERAL`:

```sql
c.archived_at IS NULL AND (
     (r.review_call_slot IS NULL AND c.subject_kind = 'RUN' AND c.subject_id = r.run_id)
  OR (r.review_call_slot IS NOT NULL AND c.subject_kind = 'REVIEW' AND c.subject_id = r.review_id
      AND c.call_ref = r.review_id || '|' || r.review_call_slot || '|' || r.kind))
```

  A `LATERAL` aggregate always returns a row, so `costOf` must treat `line_count = 0` as unknown (it does today; update its comment).
- [ ] **Step 3: Check the budget readers.** `WorkDraftResults` and `WorkItemRunBridge` read `cost()`, which stays the real cost. They must not read `listCost`.
- [ ] **Step 4: Commit** `Read a review run's spend from its review's charge`

### Task 4: Draw the costs

**Files:**
- Create: `spire-ui/src/costDisplay.ts`, `spire-ui/src/components/CostText.tsx`, `spire-ui/src/costDisplay.test.ts`
- Modify: `spire-ui/src/api.ts`, `spire-ui/src/index.css`, `spire-ui/docs/WIDGETS.md`, and in `spire-ui/src/components/`: `ReviewsList.tsx`, `ReviewCostCard.tsx`, `RunSpendCard.tsx`, `Runs.tsx`
- Test: `ReviewsList.test.ts`, `ReviewCostCard.test.tsx`, `RunDetail.test.tsx`, `Runs.test.tsx`

**Interfaces:**
- Consumes the JSON of Tasks 2 and 3: `ReviewSummary.seatCost?: SeatCost | null` (add it to `ReviewDetail`'s `Omit` list), `ChargeLineView.seat?: boolean` and `listCostMillicents?: number | null`, `RunListEntry.listCost?: RunCost | null`, `RunSpend.listCost?: RunCost | null`. Optional, so an older server still renders.
- Produces:

```ts
export type CostTone = 'plain' | 'seat' | 'yellow' | 'orange' | 'red';
export interface CostDisplay { text: string; title: string; tone: CostTone }
export function apiTone(millicents: number): CostTone;
export function reviewCost(r: ReviewSummary): CostDisplay; // replaces costCell
export function runCost(cost: RunCost, listCost?: RunCost | null): CostDisplay;
export default function CostText(props: { cost: CostDisplay }): JSX.Element; // <span class="cost cost-<tone>" title>
```

- [ ] **Step 1: Write `costDisplay.test.ts`** (move the `costCell` cases here):
  - `apiTone`: 500_000 plain, 500_001 yellow, 2_000_000 yellow, 2_000_001 orange, 5_000_000 orange, 5_000_001 red
  - seat only, list 600_000: text `$6.000`, tone `seat`, title `Included in subscription. API price: $6.000`
  - seat and API, cost 700_000, list 600_000: text `$7.000`, tone `yellow`, title contains `$6.000` and `subscription`
  - seat only with `unlistedSeatCalls: 1`: `—` at list 0, `$6.000*` at list 600_000
  - every charge unpriced: text is exactly `—`, title `1 call(s) could not be priced`
  - no `seatCost` (older server): the existing cases unchanged
  - `runCost({ millicents: 0 }, { millicents: null })`: `—`; with no `listCost`: the real cost
- [ ] **Step 2: Implement `costDisplay.ts`, `CostText`, and the colours.** CSS variables `--cost-yellow` and `--cost-orange` in all four theme blocks: light `#8a6d00` and `#b8500a`, dark `#f2cc3d` and `#f0883e`. Seat uses `--blue`, red uses `--crit`. Use `CostText` in the reviews list and the runs list; drop the `isChargedUnderItsReview` test from the runs list's Cost cell.
- [ ] **Step 3: Model usage.** Tests, then code:
  - `shows the newest call first and the total last`: two calls given oldest first render in reverse. Sort a copy of the calls by `pricedAt` descending.
  - `shows a seat call's API price`: cost text is the list price with class `cost-seat`, each token line shows its list price, and `Included in subscription` appears once in the call
  - `keeps the seat price out of the total`: one API call 700_000 and one seat call 600_000 give Total `$7.000` and a separate line `Included in subscription: $6.000`
  - a seat-only review shows the subscription line and no `$0.000` total
  - a self-hosted call (not a seat) still says `unmetered`; the existing unmetered tests stay
- [ ] **Step 4: Spend card.** Replace the test `run detail says a review run is charged under its review`. A seat review run shows `Charged under its review`, its token counts, the list price in `cost-seat`, and the visible text `Included in subscription, not billed per token`. An API review run shows its real cost and no subscription text. With no charge: `—`.
- [ ] **Step 5: Add a "Cost" row to `WIDGETS.md`:** use `CostText`; never format a total by hand; colour is never the only sign.
- [ ] **Step 6: Commit** `Colour costs and show the API price of seat work`

### Task 5: Docs, pull request, CI

**Files:** Modify `docs/DECISIONS.md` (ADR-023, dated amendment), `docs/DATA-MODEL.md` (the two columns), `docs/HISTORY.md` (Upgrading: V124 runs at orchestrator start, then the fill), `docs/UNVERIFIED.md` (not live-proven), `CLAUDE.md` (one short status bullet).

- [ ] **Step 1: Write the docs** and commit `Document seat list costs`
- [ ] **Step 2: With the operator's word, push and open a normal (not draft) pull request**, then run `request-review` as the review-label rule says.
- [ ] **Step 3: Run `gh pr checks <n> --watch`.** On red, read `gh run view <run-id> --log-failed`, fix, push, and repeat until every check is green.
- [ ] **Step 4: In the pull request, list the proof still open:** a seat review and an API review on the dev stack, and the old rows filled.
