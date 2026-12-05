# Review quality 7c: the API review's verify call

> Executed natively. Spec: docs/superpowers/specs/2026-12-03-review-quality-design.md §6, the verify pass on the API
> path. Part of #391. 7a (scenario, #497) and 7b (harness self-check, #498) are merged.

**Goal:** after an API review generates its findings, one more paid call checks each MINOR or higher finding against
the diff lines around it and drops the ones it cannot confirm. The call is its own command and its own charge kind,
counts against caps, and has its own locked suffix that the e2e LLM mock tells apart.

## Flow

`ReviewGenerated` (API path only: `ResultSaga.handle`, never `acceptHarnessOutcome`) → charge REVIEW/RECONCILE as
today → if the result has a MINOR or higher finding and the review may spend: `VerifyFindings` → worker
`VerifyWorker` (claim `LLM:verify`, re-fetch the diff by commit, one call) → `FindingsVerified` → charge VERIFY →
`onReviewGenerated` with the verified result, unchanged from there on.

## Tasks

1. **Contract.** `ActionCommand.VerifyFindings(reviewId, repo, prId, commit, result, verdicts, reconcileUsage,
   llmCredential, scmCredential, llmModel…)` (the fields `GenerateReview` carries for the client choice) and
   `IntegrationEvent.FindingsVerified(reviewId, prId, commit, result, verdicts, reconcileUsage, verifyUsage)`.
   `EventKeys`, `DlqTopics`, `contract-schema.txt`.
2. **Prompt.** `PromptCatalog.VERIFY_SYSTEM` and `lockedVerifySuffix()`: locked, not a `PromptKind`, not editable.
   The answer: `{"checks": [{"id": <finding number>, "confirmed": true|false, "reason": "..."}]}`.
   `VerifyPrompt.build(findings, diff)`: each checked finding numbered from 1 with its message and scenario, and the
   hunks of its file that contain its lines, at most `MAX_VERIFIED` (20) findings and a character budget.
3. **Parse.** `VerifyParser.confirmed(answer, count)`: the set of ids answered `false`. Unreadable, missing or
   unknown ids keep the finding (fail open).
4. **Worker.** `VerifyWorker.verify`: claim `LLM:verify` (redelivery re-emits the stored event), the paid call, drop
   the unconfirmed findings, `result.withVerifyDropped(n)`, emit `FindingsVerified`. INFO and NIT are never sent and
   never dropped. A failed call or an unreadable diff emits `FindingsVerified` with the result unchanged, no usage
   when nothing was paid, and an input note "The findings were not verified: <reason>." `InlineRecovery`
   `NON_INLINE_KEYS` gains `LLM:verify`. `CommandDispatcher` routes it; `WorkerLlmProvider.forCommand` overload.
5. **Orchestrator.** `ResultSaga`: on `ReviewGenerated` from the API path, `verifyOrPost`: no MINOR or higher
   finding → `onReviewGenerated` as today; else the spend gate and `isSpendable`; refused → `onReviewGenerated` with
   the note "The findings were not verified: <reason>."; else emit `VerifyFindings`. On `FindingsVerified`: charge
   VERIFY outside the stale-run guard, then `ifCurrentRun` → `onReviewGenerated`.
6. **Charges.** `ChargeKind.VERIFY`, V128 replaces the `llm_charge_kind` CHECK with VERIFY added, `ReviewSpend` and
   `RunSpend` lists, UI `api.ts` `ChargeKind` and `ReviewCostCard` label "Verify".
7. **Mock.** `verify-keep.json` answers `{"checks": []}` (keep all) on the verify fragment; `LlmMockContractTest`
   learns the fourth kind.
8. **Docs.** CONTRACT.md, EVENT-MODEL.md, HISTORY, UNVERIFIED.

## Rulings

- Ruling: the verify call fails open — a refused cap, an unspendable key, a failed call or an unreadable answer posts
  the review unverified with a note — the review was already paid for, and a lost review costs more than an unchecked
  finding — cost if wrong: an unverified review can carry a finding the check would have dropped.
- Ruling: the verify prompt is locked and not a `PromptKind` — the spec gives it a locked suffix and no editable
  part; a `PromptKind` would add a Settings → Prompts entry and UI work — cost if wrong: a later PR adds an editable
  part.
- Ruling: the surrounding lines are the cited file's diff hunks, re-fetched by commit (ADR-011) — every forge has
  them and the contract already restricts citations to them; a file read at a commit needs a new `DiffSource` method on
  three forges — cost if wrong: a finding that needs code outside the hunks may be dropped.
- Ruling: verify runs before the corpus and the preference filter — a dropped finding was never a finding — cost if
  wrong: learned memory does not see findings the check dropped.
- Ruling: only MINOR and higher findings are checked; with none, no call is made — INFO and NIT never block and 7a
  lets them stand without a scenario — cost if wrong: unchecked nits.

## Worked if

The rejected share falls and fixed-finding recall stays level on the evaluation set (spec increment 7).
