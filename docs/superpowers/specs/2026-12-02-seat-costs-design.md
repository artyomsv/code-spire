# Seat costs, cost colours and the run's spend

Status: approved 2026-12-02. PR 1 of 2 (PR 2: `2026-12-02-server-pagination-design.md`).

## Why

A review paid with a subscription seat shows `$0.000`, so the operator cannot see what the same work costs on an API
key. A review run's page shows no tokens at all, and `— (unpriced)` breaks the Cost column.

## Goals

1. A seat charge shows its API price in blue, with the tooltip "Included in subscription. API price: …".
2. API-key totals are coloured: over $5 yellow, over $20 orange, over $50 red. Exactly $5, $20 or $50 keeps the
   lower colour. A seat's price is always blue.
3. A cost with no price is `—` and nothing else; the reason is in the tooltip. A partial total keeps its `*`.
4. Model usage lists the newest call first. The total stays last.
5. A run's Spend card, and its Cost in the runs list, show tokens and price for review runs too.

## Non-goals and anti-goals

- **A seat's API price is never spend.** It must not enter `cost_millicents`, a spend cap, the attention rows, a work
  item's budget, or any real total.
- No configurable thresholds. No change to what an API-key charge records.

## Approaches

- **Store the API price beside the charge (chosen).** A later price change cannot rewrite history, as for real
  charges (ADR-023). Costs one migration.
- **Compute it on every read.** No migration, but old figures move with each catalog refresh.
- **Put it in `cost_millicents`.** Smallest, but the caps would count money nobody pays.

## Design

- **Ledger (next migration).** `llm_charge` gains `paid_by` (nullable; `SUBSCRIPTION` on a seat's lines) and
  `list_cost_millicents` (nullable, not negative, only when `paid_by = 'SUBSCRIPTION'`). `cost_millicents` stays 0.
  `paid_by` is separate because an unmetered self-hosted model also costs 0, and is not a seat.
- **Pricing.** `priceUnmetered` also prices each line by the model's catalog rates. No rate, or an unsplit `TOTAL`,
  gives a null list cost, never 0. A type the operator marked as not billed gives 0. Both writers (`RunCharges`,
  `ReviewRunCharges`) pass it on.
- **Old rows.** The migration marks `paid_by` from the run that paid (`factory_run.paid_by`): a run charge by its run
  id, a review charge by its call reference. At startup a job fills each marked line that has no list cost from the
  current rates. Each line is filled once. A charge whose run row is gone stays as it is.
- **Reviews.** The list and detail payloads gain the seat call count, the API call count and the seat list cost. Only
  seat calls: blue list price. Any API call: the real cost in its colour, and the seat part in the tooltip. Rates
  stay unsent (they are admin-only).
  **Amended 2026-12-13:** a review paid both ways shows the seat's price in blue under the real cost. The wide list
  stacks the icons of both models when the server names two different ones, and shows one icon otherwise. The compact
  layout hides the Model column and puts each icon beside its price, when the server names both models.
- **Run.** A review run's charge is found by its call reference, `CallRefs.of(reviewId, callSlot, kind)`. This is a
  read only: no second charge is written, so nothing counts twice. The card keeps "Charged under its review".
- **UI.** One `CostText` component owns the colours and tooltips. The reviews list, Model usage, the runs list and the
  Spend card use it. Colour is never the only sign: the tooltip says the words. Threshold colours apply to a review's
  or a run's total, not to one token line. Add the component to `spire-ui/docs/WIDGETS.md`.

## Tests (CI only)

- Seat charge: real cost 0, list cost priced; a missing rate is null; `SpendWindow` ignores list cost.
- The startup job fills a line once and leaves an unmetered model alone.
- A review run's spend is read by its call reference, and only its own call.
- UI: each threshold at and just over its edge; seat, mixed, unpriced and partial cells; newest call first.

## Left to the builder

Exact colour values (readable in both themes), and names inside the code.
