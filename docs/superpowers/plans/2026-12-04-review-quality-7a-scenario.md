# Review quality 7a: findings carry a failure scenario

> Executed natively. Spec: docs/superpowers/specs/2026-12-03-review-quality-design.md §6, first half. Part of #391.
> Increment 7 is split: 7a (this: the scenario field and the drop rule), 7b (the verify pass).

**Goal:** every MINOR or higher finding names the concrete failing input or state and the wrong result; one that does
not is left out and counted, and the posted comment shows the scenario.

## Tasks

1. `Finding.scenario` (8th component, nullable; `withScenario`; every wither carries it). Schema golden updated.
2. The locked JSON contract asks for `"scenario"`; `FindingsParser` reads it (blank or "null" is none);
   `tools/review-eval/prompt.txt` follows.
3. `UnprovenFindings.dropped`: after the rule cap on both paths (`ReviewClipping`, `HarnessRules.applied`), a MINOR or
   higher finding with no scenario is left out; `ReviewResult.unprovenDropped` counts them; INFO and NIT need none.
4. `PartialReviewNote` says how many were left out; `ReviewWorker.renderInline` shows "**Failure scenario:** …".
5. The e2e LLM mock's findings carry a scenario.

## Rulings

- Ruling: a finding with no scenario is dropped at parse time, before the scope bound and before it is stored or
  posted — the spec's rule; the model is told in the contract, and the persona already asked for it.

## Worked if

Measured with 7b: the rejected share falls and fixed-finding recall stays level.
