# Review quality, increment 2b (editable lens additions), Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Each of the four review lenses gets an editable addition (global and per repository, Settings → Prompts) that is appended under its locked base on the API path and the harness path.

**Architecture:** Four new `PromptKind`s (`lens-security`, `lens-correctness`, `lens-rules`, `lens-tests`) stored in the existing `prompt_template` rows (no migration: `kind` has no CHECK). The addition text is the row's `system`; its `body` is always empty. A new wire value `LensAdditions` carries the four texts; `PromptCatalog.reviewLenses(LensAdditions)` puts each addition directly under its lens base. The orchestrator resolves the additions per repository (repo row, else global row, else empty) and sends them on `GenerateReview` (new last component, null = none) for the API path, and composes them into the harness prompt itself.

**Tech Stack:** Java 25 (JUnit 5, Quarkus tests), React + TypeScript (vitest).

**Spec:** `docs/superpowers/specs/2026-12-03-review-quality-design.md` (§1 "Storage and transport of the additions", Increments item 3).

## Global Constraints

- No local builds, tests or linters. CI runs them; read `gh pr checks` / `gh run view --log-failed`.
- Commits: subject ≤72 chars, imperative; body ends `Part of #391`; no closing keywords; no AI attribution, no Co-Authored-By. PR body without a "Generated with" line.
- One PR at a time. Merge only on the operator's word.
- Java: 4-space indent, explicit types (no `var`). Other files: 2-space indent. Files here are CRLF: normalise after Edit/Write.
- Mutation-check every guard: break the production line, see exactly the named tests fail.
- An addition can only add: a blank addition leaves the base text byte-identical (`reviewLenses(LensAdditions.NONE).equals(reviewLenses())`), so `tools/review-eval/prompt.txt` does not change.
- Adding a component to `GenerateReview` follows the wither rule (CLAUDE.md gotcha) and changes `contract-schema.txt` on purpose.
- Test strings use `TEST-` prefixes.

## Review Focus

1. An addition saved for repository A reaches A's API prompt and A's harness prompt, and not B's → tests in Task 3 (`WorkerPromptTemplatesTest.lensAdditionsAreScopedToTheRepository`) and Task 4 (`HarnessReviewLaunch` / `ResultSaga` carry what the resolver returns).
2. A blank repository row means "this repository adds nothing" and overrides a non-blank global row, as a repository row does for every other kind → `aBlankRepositoryRowOverridesTheGlobalAddition`.
3. An addition with `{{diff}}` or a body must be refused with a 400, never stored → `PromptValidationTest.aLensAdditionTakesNoVariablesAndNoBody`.
4. A very long addition must not crowd out the diff → cap 2,000 characters per addition, refused on save → same validation test.
5. An old worker receiving a `GenerateReview` with the new component ignores it (Jackson ignores unknown properties); a new worker receiving an old one treats null as none → `ActionCommandPromptWireTest.anOldCommandWithoutLensAdditionsReadsAsNone`.

---

### Task 1: lens kinds and composition in the contract

**Files:**
- Modify: `spire-contract/src/main/java/dev/codespire/contract/llm/PromptKind.java` (four kinds, `isLensAddition()`, `fromSlug` message derived from `values()`)
- Create: `spire-contract/src/main/java/dev/codespire/contract/llm/LensAdditions.java`
- Modify: `spire-contract/src/main/java/dev/codespire/contract/llm/PromptCatalog.java`, `PromptValidation.java`
- Test: `PromptCatalogTest`, `PromptValidationTest`, `LensAdditionsTest` (new)

**Interfaces (produces):**
- `PromptKind.LENS_SECURITY("lens-security")`, `LENS_CORRECTNESS("lens-correctness")`, `LENS_RULES("lens-rules")`, `LENS_TESTS("lens-tests")`; `boolean isLensAddition()`.
- `record LensAdditions(String security, String correctness, String rules, String tests)`: nulls become `""`, each value stripped; `static final LensAdditions NONE`; `String of(PromptKind lensKind)`; `static LensAdditions from(java.util.function.Function<PromptKind, String> textOf)`.
- `PromptCatalog.reviewLenses(LensAdditions additions)`: the base with each non-blank addition on its own lines directly after its lens's list (`"\n" + addition`); `reviewLenses()` = `reviewLenses(LensAdditions.NONE)`, text unchanged from 2a.
- `PromptCatalog.lockedText(REVIEW, LensAdditions)`; `lockedText(kind)` keeps its meaning. For a lens kind, `lockedText(kind)` is that lens's base block (shown read-only above the editor). `defaultTemplate(lens kind)` = empty system and body; `palette(lens kind)` = empty list; `lockedSystemSuffix(lens kind)` = `""`.
- `PromptValidation.validate` for a lens kind: body must be blank (`A lens addition has no body.`), system at most `LENS_ADDITION_MAX_CHARS = 2000` characters (`A lens addition is at most 2000 characters.`); the existing no-variables-in-system rule applies. `preview` for a lens kind: system = base block + addition.

- [ ] Step 1: tests — `reviewLenses(NONE)` equals `reviewLenses()`; an addition for each lens appears after its own base heading and before the next heading (`indexOf` checks); blank additions add nothing; `lockedText(LENS_RULES)` contains `Rules lens` and not `Security lens`; `everyKindHasADefaultTemplateAndPalette` limited to `!isLensAddition()`, plus `aLensKindHasAnEmptyDefaultAndNoVariables`; validation cases from Review Focus 3–4; `LensAdditions.from` maps each kind; `fromSlug("lens-rules")`.
- [ ] Step 2: implement (split `REVIEW_LENSES` into an intro line and four block constants joined by `"\n\n"`, byte-identical to 2a).
- [ ] Step 3: every exhaustive switch over `PromptKind` gets the lens cases (`PromptSampleRenderer.valuesFor`: empty map).

### Task 2: the API path carries and renders the additions

**Files:**
- Modify: `spire-contract/src/main/java/dev/codespire/contract/command/ActionCommand.java` (`GenerateReview` gains `LensAdditions lensAdditions` last; the 12-arg constructor delegates with null; add `withLensAdditions`)
- Modify: `spire-contract/src/test/resources/contract-schema.txt` (GenerateReview line)
- Modify: `spire-llm/src/main/java/dev/codespire/llm/PromptRenderer.java`, `ReviewPromptBuilder.java`; `spire-review-worker/.../pipeline/ReviewWorker.java`
- Test: `ActionCommandPromptWireTest`, `PromptRendererTest`, `ReviewPromptBuilderTest` (or the existing builder test)

- [ ] Step 1: tests — wire round trip keeps `lensAdditions`; an old JSON without it reads null; `withLensAdditions` keeps every other component; `render(REVIEW template, values, additions)` system contains the addition after its lens and before the suffix; null additions render as today.
- [ ] Step 2: implement; the worker passes `command.lensAdditions()` (null → `NONE`) to the REVIEW render only.

### Task 3: the orchestrator resolves additions per repository

**Files:**
- Modify: `spire-orchestrator/.../prompt/WorkerPromptTemplates.java` (`LensAdditions lensAdditions(RepoRef repo)`: per lens kind, the repo row's system, else the global row's, else `""`; a repo row overrides even when blank)
- Modify: `spire-orchestrator/.../pipeline/ResultSaga.java` (GenerateReview gets the additions), `spire-orchestrator/.../review/run/HarnessReviewLaunch.java` and `HarnessReviewPrompt.java` (`compose(review, additions, target)`, `composeReReview(review, reconcile, additions, target)`; old signatures removed)
- Test: `WorkerPromptTemplatesTest` (Quarkus, real rows), `HarnessReviewPromptTest`, the ResultSaga and HarnessReviewLaunch tests that build GenerateReview / the prompt (fakes overridden)

- [ ] Step 1: tests — Review Focus 1 and 2; harness prompt contains the addition under its lens on first review and re-review; `ReviewEvalPromptFileTest` still passes (no additions).
- [ ] Step 2: implement.

### Task 4: Settings → Prompts shows the lens additions

**Files:**
- Modify: `spire-ui/src/components/promptKinds.ts` (`KIND_LABELS` for the four slugs, `isLensAddition(kind)`), `PromptsSettings.tsx` (blurbs), `PromptDetail.tsx` (for a lens kind: one field "Lines added to this lens", no body, no palette, locked block titled "The built-in lens (locked, always included)")
- Test: `PromptsSettings.test.tsx`, a new `PromptDetail.lens.test.tsx`

- [ ] Step 1: tests — the list renders labels for lens rows; a lens detail page shows the locked base and one editable field and saves `body: ''`.
- [ ] Step 2: implement.

### Task 5: docs, mutation checks, PR

- [ ] Docs: `docs/DECISIONS.md` ADR-050 prompt order names the additions; `docs/HISTORY.md` entry (no migration; roll any order; a blank repo addition overrides the global one); `docs/REPO-RULES.md` one line on where team-wide checks go (lens additions) versus repository rules (`.codespire`).
- [ ] Open the PR, CI green, then mutation batches (one per guard set, reverted), table in the PR body, request review (mole automatic, beaver through quil).
