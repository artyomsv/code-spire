# Review quality 7b: the harness review checks its own findings

> Executed natively. Spec: docs/superpowers/specs/2026-12-03-review-quality-design.md §6, the verify pass. Part of #391.
> Increment 7 is split three ways: 7a (the scenario field, merged #497), 7b (this: the harness self-check), 7c (the
> API path's verify call: its own command, charge kind, locked suffix and LLM mock).

**Goal:** on the harness path the agent's last step re-reads every finding's cited lines, the code around them and
their callers, and removes the ones it cannot confirm. The posted summary says how many it removed.

## Tasks

1. `ReviewResult.verifyDropped` (11th component, `int`; `withVerifyDropped`; every wither carries it). A result
   written before 7b decodes with 0.
2. `HarnessReviewPrompt`: a self-check step after the working rules (after the re-review rules on a re-review) and
   one more answer member, `"verifyDropped"`, on both prompts. `tools/review-eval/prompt.txt` follows.
3. `FindingsParser.verifyDropped(String answer)`: the answer's `verifyDropped` as a whole number of zero or more; absent,
   negative, fractional or unparseable is 0. `HarnessReviewWorker` sets it on the result after the rules.
4. `PartialReviewNote` says how many findings the check removed.

## Rulings

- Ruling: 7b is the harness half only; the API verify call is 7c — the API half needs a new command, a charge kind
  (a ledger CHECK migration), a locked suffix and a mock change, which would double this PR — cost if wrong: one more
  PR round.
- Ruling: the count is the agent's own report and is not checked — the worker never sees the removed findings, so it
  cannot count them; the note says "the review's self-check removed", not that Code Spire verified anything — cost if
  wrong: an agent that under-reports makes the note read low.
- Ruling: the API path does not read `verifyDropped` from a review answer — only the harness prompt asks for it, and
  7c sets it from the verify call — cost if wrong: none until 7c.

## Worked if

Measured after 7c: the rejected share falls and fixed-finding recall stays level.
