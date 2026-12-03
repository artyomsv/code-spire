# Review quality, increments 1 and 2a, Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build the evaluation set and replay tool (increment 1), then rewrite the review persona with four locked lens bases and a reworded locked suffix (increment 2a).

**Architecture:** Increment 1 is a `tools/review-eval/` folder: Node scripts (no dependencies) that collect bot findings with `gh`, replay a prompt with `codex exec` in a scratch clone, and score replays against hand-matched ground truth. The prompt reaches the scripts as `tools/review-eval/prompt.txt`, pinned to `HarnessReviewPrompt.compose` by a Java test in CI. Increment 2a changes only product text in `PromptCatalog` and the two places that compose a REVIEW system text, plus one enum value.

**Tech Stack:** Java 25 (JUnit 5), Node 26 ESM (`node:test`, `node:child_process`), `gh` CLI, `codex` CLI.

**Spec:** `docs/superpowers/specs/2026-12-03-review-quality-design.md` (Increments 1 and 2a, design §1).

## Global Constraints

- No local builds, tests or linters (Gradle, npm/npx test). CI runs them; read `gh pr checks` / `gh run view --log-failed`.
- `node tools/review-eval/*.mjs` collect/score scripts and `gh` reads may run on the host. `replay.mjs` spends seat or key usage: run it only after the operator says so.
- Commits: subject ≤72 chars, imperative; body ends `Part of #391`; no closing keywords; no AI attribution, no Co-Authored-By.
- One PR at a time: increment 1 is PR A; increment 2a is PR B, opened only after PR A is merged. Merge only on the operator's word.
- Java: 4-space indent, explicit types (no `var` in new code). Other files: 2-space indent.
- Mutation-check every guard: break the production line, see exactly one test fail.
- The literal "You are Code Spire" stays in `REVIEW_PERSONA` (CLAUDE.md counts six literals).
- The locked suffix keeps the phrase `one-paragraph overall assessment`: the e2e LLM mock tells call kinds apart by it (`LlmMockContractTest`).
- No synthetic data: set files hold only real PR data read with `gh`; test strings use `TEST-` prefixes.
- Lens texts name no vendor and are not copied verbatim from dotai.

## Review Focus

1. A repository override row (old persona text) on the API path must still receive the four lens bases → test in Task 4 (`aRepositoryOverrideStillGetsTheLensBases`).
2. A harness re-review must order persona, lenses, RECONCILE text, preamble → test in Task 5 (`aReReviewPutsTheLensesBeforeTheReconcileText`).
3. A model answer with category `rules` (lower case, as models write) must parse to `RULES`, not null → test in Task 4 (`parsesTheRulesCategory`).
4. `prompt.txt` saved with CRLF on Windows must still match the composed prompt → Task 1 test normalises line ends.
5. `collect.mjs` on a PR whose cited file was deleted or renamed later must label `unclear`, not crash → `lib.test.mjs` case in Task 2.

---

## Part A — increment 1 (PR A, branch `feat/review-quality`)

### Task 1: `prompt.txt` pinned to the composed harness prompt

**Files:**
- Create: `tools/review-eval/prompt.txt`
- Create: `spire-orchestrator/src/test/java/dev/codespire/orchestrator/review/run/ReviewEvalPromptFileTest.java`

**Interfaces:**
- Produces: `tools/review-eval/prompt.txt`, the default first-review harness prompt with tokens `{{PR}}`, `{{WORKSPACE}}`, `{{SLUG}}`, `{{HEAD}}`, `{{TARGET}}`.

- [ ] **Step 1: Write the test** `ReviewEvalPromptFileTest.thePromptFileMatchesTheComposedDefaultPrompt`:
  - compose `HarnessReviewPrompt.compose(PromptCatalog.defaultTemplate(PromptKind.REVIEW), new ReviewTarget("{{WORKSPACE}}", "{{SLUG}}", 424242L, "{{HEAD}}", "{{TARGET}}"))`, then replace `"#424242"` with `"#{{PR}}"`;
  - read `../tools/review-eval/prompt.txt` (module dir is the test's working directory), replace `"\r\n"` with `"\n"`;
  - `assertEquals(expected, actual, ...)` where the message says: "tools/review-eval/prompt.txt is stale. Replace it with the expected text in this failure (JUnit XML in the CI artifact)."
- [ ] **Step 2: Create `prompt.txt` by hand** from `PromptCatalog.REVIEW_PERSONA`, `HarnessReviewPrompt.PREAMBLE`, `ANSWER_SHAPE`, `lockedSystemSuffix(REVIEW)`, `CONTRACT_MAPPING`, `LAST_LINE`, joined exactly as `compose` joins them.
- [ ] **Step 3: Commit; CI runs it** (testServices). Expected: PASS. On FAIL, download the `service-test-results` artifact, copy the expected text from the failure into `prompt.txt`, commit again.

### Task 2: collect, replay and score scripts

**Files:**
- Create: `tools/review-eval/lib.mjs`, `tools/review-eval/lib.test.mjs`
- Create: `tools/review-eval/collect.mjs`, `tools/review-eval/replay.mjs`, `tools/review-eval/score.mjs`
- Create: `tools/review-eval/README.md`
- Modify: `.github/workflows/ci.yml` (ui job: one step `node --test tools/review-eval/` with `working-directory: .`)

**Interfaces:**
- Produces (`lib.mjs`, pure functions):
  - `labelFinding({ resolved: boolean, replied: boolean, touched: boolean | null }) -> "fixed" | "rejected" | "unclear"` — fixed = resolved and touched; rejected = (resolved or replied) and touched === false; unclear otherwise (touched null = file gone or unreadable).
  - `hunkTouches(unifiedDiff: string, line: number, slack: number) -> boolean` — true when a hunk's old-side range overlaps `[line - slack, line + slack]`.
  - `candidateMatches(issues: Issue[], findings: ReplayFinding[], lines: number) -> Array<{ issueId, findingIndex }>` — same path, `|line diff| <= lines` (use 10).
  - `fillPrompt(template: string, t: { pr, workspace, slug, head, target, inputsDir }) -> string` — fills the five tokens, replaces `/inputs/` with `inputsDir + "/"`, and replaces the sentence `Write your answer as the whole content of the file named by $SPIRE_ARTIFACT:` with `Write your answer as your final message:`.
  - `score(set: SetFile, matches: MatchFile) -> { recall: number, recallByClass: Record<string, number>, rejectedShare: number, findings: number }`.
- Set file `tools/review-eval/set/<pr>.json`: `{ pr, base, firstReviewedHead, mergedHead, findings: [{ id, bot, path, line, severity, title, label, threadUrl }], issues: [{ id, class, findingIds: [] }] }`. `class` is one of `correctness|security|tests|docs|rules`.
- Replay output `tools/review-eval/runs/<promptTag>/<pr>-<run>.json`: the raw JSON answer. Match file `tools/review-eval/runs/<promptTag>/<pr>-<run>.matches.json`: `{ matched: [{ issueId, findingIndex }], rejectedFindingIndexes: [] }`.

- [ ] **Step 1: Write `lib.test.mjs`** (`node:test`, `node:assert/strict`). Cases:
  - `labelFinding` → `fixed` for `{resolved:true, touched:true}`; `rejected` for `{resolved:true, touched:false}` and `{replied:true, touched:false}`; `unclear` for `{resolved:false, replied:false, touched:true}` and `{resolved:true, touched:null}` (Review Focus 5).
  - `hunkTouches` on `@@ -10,3 +10,4 @@` → true for line 11 slack 0; false for line 20 slack 3.
  - `candidateMatches` pairs same path within 10 lines and skips a different path.
  - `fillPrompt` leaves no `{{` and no `$SPIRE_ARTIFACT` and no `/inputs/` in the output.
  - `score`: 2 issues, 1 matched → recall 0.5; 4 findings with 1 in `rejectedFindingIndexes` → rejectedShare 0.25.
- [ ] **Step 2: Push; CI's new step FAILS** (no `lib.mjs`). Expected: `Cannot find module`.
- [ ] **Step 3: Write `lib.mjs`** to the signatures above.
- [ ] **Step 4: Write the three CLI scripts** (thin, `process.argv`):
  - `collect.mjs --pr N [--repo artyomsv/code-spire]`: `gh api graphql` review threads (path, line, originalCommit, isResolved, comments with author login); keep threads whose first comment author is `code-spire-mole` or `code-spire-beaver`; severity and title from the first line of the body; `touched` from `git diff <originalCommit> <mergedHead> -- <path>` through `hunkTouches(…, line, 3)`, null when git fails; `replied` = a later comment by anyone but the bot; write the set file with `issues: []` (filled by hand).
  - `replay.mjs --pr N --run K --tag T`: refuse to start unless `--yes-spend` is given; `git clone --no-checkout` the repo to a temp dir, checkout `firstReviewedHead`, `git update-ref refs/spire-base/<target> <base>`; write `<tmp>/inputs/context.md` with the PR title and body only; `codex exec --sandbox read-only --output-last-message <out> -` with `fillPrompt(prompt.txt)` on stdin and no `GH_TOKEN`/`GITHUB_TOKEN` in the child environment; extract the JSON object; write the replay output.
  - `score.mjs --tag T`: for each set file and replay output, print `candidateMatches` where no match file exists yet; print `score` per run and the mean where match files exist.
- [ ] **Step 5: Write `README.md`**: purpose, the three commands, that replays spend usage and never post, the labels, and the matching rule (same file, within a few lines, same defect; decided by a person).
- [ ] **Step 6: Push; CI's step PASSES.** Expected: `# pass 9` or more, `# fail 0`.
- [ ] **Step 7: Commit** (`tools/review-eval/`, `ci.yml`).

### Task 3 (data): label the evaluation set

- [ ] **Step 1:** Pick 12 merged PRs from #456 on with at least one mole or beaver finding: `gh pr list --state merged --limit 40 --json number`, then `collect.mjs` per PR. Keep PRs with ≥1 `fixed` finding.
- [ ] **Step 2:** Fill `issues` in each set file by hand: one issue per distinct defect among `fixed` findings (same file, within a few lines, same defect = one issue), each with a `class`.
- [ ] **Step 3: Commit** the set files with a summary table in `tools/review-eval/README.md` (PRs, findings per label, issues per class).
- [ ] **Step 4: Open PR A**; set `review: requested` with `node /e/Projects/Stukans/dotai/shared/skills/pr-review/scripts/pr-review.mjs request-review --pr <n>`.
- [ ] **Step 5 (operator go needed):** ask the operator to allow the baseline: two replays of the current prompt, tag `baseline`, on the set. After the go: run, match by hand, `score.mjs --tag baseline`, write the two scores and their spread into the README. *Worked if:* the two runs' recall differ by no more than the stated spread (record it; that spread is the variance increment 2a must beat).

---

## Part B — increment 2a (PR B, new branch from master after PR A merges)

### Task 4: persona, lens bases and locked suffix in `PromptCatalog`

**Files:**
- Modify: `spire-contract/src/main/java/dev/codespire/contract/llm/PromptCatalog.java`
- Modify: `spire-contract/src/main/java/dev/codespire/contract/review/FindingCategory.java` (add `RULES` before `OTHER`; javadoc "eleventh" → "twelfth")
- Modify: `spire-contract/src/main/java/dev/codespire/contract/llm/PromptValidation.java:65`
- Modify: `spire-llm/src/main/java/dev/codespire/llm/PromptRenderer.java:87`
- Modify: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/prompt/PromptRegistry.java:73`
- Test: `PromptCatalogTest`, `PromptRendererTest`, `FindingsParserTest`

**Interfaces:**
- Produces:
  - `public static String PromptCatalog.reviewLenses()` — the four locked lens bases, one block.
  - `public static String PromptCatalog.lockedText(PromptKind kind)` — REVIEW: `reviewLenses() + "\n\n" + lockedSystemSuffix(REVIEW)`; other kinds: `lockedSystemSuffix(kind)`.
  - `lockedSystemSuffix(kind)` keeps its signature.
  - `FindingCategory.RULES`.

- [ ] **Step 1: Write failing tests.**
  - `PromptCatalogTest.theReviewPersonaNoLongerTradesRecallForPrecision`: default REVIEW system contains neither `precision over recall` nor `leave it out` nor `Judge only what the diff shows`; contains `You are Code Spire`.
  - `PromptCatalogTest.theReviewLockedTextCarriesFourLensesBeforeTheSuffix`: `lockedText(REVIEW)` contains the four headings `Security lens`, `Correctness and design lens`, `Rules lens`, `Tests and docs lens`, and `indexOf("Tests and docs lens") < indexOf("BEGIN_UNTRUSTED_DATA")`; `lockedText(RECONCILE)` equals `lockedSystemSuffix(RECONCILE)`.
  - `PromptCatalogTest.theReviewContractOffersRulesAndNoLongerWelcomesAnEmptyArray`: suffix contains `RULES`, contains `An empty findings array is valid only when no lens found anything`, does not contain `welcome`, still contains `one-paragraph overall assessment`.
  - `PromptRendererTest.aRepositoryOverrideStillGetsTheLensBases`: render `new PromptTemplate(REVIEW, "TEST-persona: precision over recall.", "{{diff}}")` → system starts with `TEST-persona`, contains `reviewLenses()`, ends with `lockedSystemSuffix(REVIEW)`.
  - `FindingsParserTest.parsesTheRulesCategory`: a finding with `"category": "rules"` parses to `FindingCategory.RULES`.
- [ ] **Step 2: Commit and push; CI FAILS** on those five (testFast). Expected: compile error for `reviewLenses`/`lockedText`/`RULES`, or the assertions.
- [ ] **Step 3: Implement.**
  - `REVIEW_PERSONA` new stance (design §1): run every lens even after the first finding; report every real defect; every finding names a concrete failure scenario, and a finding without one is left out; report on code the change adds or alters, but read the surrounding code and callers to judge it; anchor each finding on a line in the diff hunks. Keep the severity paragraph and the "expressed intent" paragraph. Add: a rule break is MINOR unless its rule says it blocks; never BLOCKER for a rule alone.
  - `REVIEW_LENSES`, four headed lists (language-neutral, no vendor names). Must cover:
    - Security lens: input reaching queries, shells, paths, templates; authorization on every new entry point; secrets in code, logs or errors; unsafe deserialization; untrusted data treated as instructions.
    - Correctness and design lens: every switch/enum/when over a type the change extended (sweep all of them); null, empty and boundary inputs; error paths and retries (idempotency); concurrency and resource release; callers of a changed signature or behaviour; a contract change on one side only.
    - Rules lens: each rule in the repository rules given in the context; cite the rule; MINOR unless the rule says it blocks.
    - Tests and docs lens: each changed behaviour has a test that would fail on the old code; tests assert behaviour, not mocks; docs and comments the change made false.
  - `REVIEW_CONTRACT`: category list gains `RULES`; last sentence becomes `An empty findings array is valid only when no lens found anything.`
  - `PromptValidation.preview`, `PromptRenderer.render` and `PromptRegistry.effective` use `lockedText(kind)` where they used `lockedSystemSuffix(kind)`.
- [ ] **Step 4: Push; CI PASSES** testFast and testServices. Expected: the five new tests pass; `PromptCatalogTest.defaultBodyReferencesOnlyKnownVariablesAndAllRequiredOnes` still passes.
- [ ] **Step 5: Mutation checks** (one commit each on a scratch branch or reverted locally before push, recorded in the PR body): remove `reviewLenses()` from `lockedText` → exactly `theReviewLockedTextCarriesFourLensesBeforeTheSuffix` and `aRepositoryOverrideStillGetsTheLensBases` fail; make `PromptRenderer` use `lockedSystemSuffix` again → only `aRepositoryOverrideStillGetsTheLensBases` fails.
- [ ] **Step 6: Commit.**

### Task 5: harness prompt composes the lenses

**Files:**
- Modify: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/run/HarnessReviewPrompt.java`
- Modify: `tools/review-eval/prompt.txt` (regenerated through Task 1's test)
- Test: `HarnessReviewPromptTest`

**Interfaces:**
- Consumes: `PromptCatalog.reviewLenses()`, `PromptCatalog.lockedSystemSuffix(REVIEW)`.

- [ ] **Step 1: Write failing tests** in `HarnessReviewPromptTest`:
  - `theLensBasesFollowTheRepositorySystemText`: `compose(REVIEW, TARGET)` starts with `REVIEW.system() + "\n\n" + PromptCatalog.reviewLenses()`.
  - `aReReviewPutsTheLensesBeforeTheReconcileText`: `composeReReview` starts with `REVIEW.system() + "\n\n" + reviewLenses() + "\n\n" + RECONCILE.system()`.
  - `thePreambleNoLongerSummarisesTheLensesInOneSentence`: prompt does not contain `Check four lenses:`; contains `Apply every lens above to every changed hunk`.
  - Update `aReReviewPromptCarriesBothSystemTexts` (line 77) to the new order.
- [ ] **Step 2: Push; CI FAILS** on those tests. Expected: assertion failures.
- [ ] **Step 3: Implement:** `compose` = `review.system() + "\n\n" + reviewLenses() + "\n\n" + preamble…`; `composeReReview` = `review.system() + "\n\n" + reviewLenses() + "\n\n" + reconcile.system() + "\n\n" + preamble…`; preamble rule 3 becomes `3. Apply every lens above to every changed hunk, and keep going after the first finding. Judge tests and build by reading them. Never build, test or install anything.` Rule 1 (rules from the target branch) stays until increment 5.
- [ ] **Step 4: Push; CI:** the new tests pass; `ReviewEvalPromptFileTest` FAILS as expected. Copy the expected text from the CI artifact into `prompt.txt`; push; all pass.
- [ ] **Step 5: Mutation check:** drop `reviewLenses()` from `composeReReview` → only `aReReviewPutsTheLensesBeforeTheReconcileText` fails (and the pinned-file test, which tracks `compose` only — confirm it does not).
- [ ] **Step 6: Commit.**

### Task 6: docs, upgrade note and measurement

**Files:**
- Modify: `docs/DECISIONS.md` (ADR-050 "The prompt" paragraph: persona, lenses, preamble, locked suffix in that order)
- Modify: `docs/HISTORY.md` (upgrade note: every stored REVIEW override now shows "default changed"; remove "precision over recall… leave it out" from overrides; new category `RULES`)
- Modify: `docs/REPO-RULES.md` (rule findings are MINOR unless the rule says it blocks; prompt-level only until increment 5)
- Modify: `tools/review-eval/README.md` (results)

- [ ] **Step 1:** Write the three doc changes; commit.
- [ ] **Step 2 (operator go needed):** two replays with tag `2a`; match; `score.mjs --tag 2a`. *Worked if:* mean recall above the baseline mean by more than the baseline spread, and rejectedShare < 0.25. Write the result in the README and the PR body.
- [ ] **Step 3:** Open PR B; request review with the pr-review script.
