# Review quality: make the Code Spire reviewer strong enough to retire the second reviewer

Date: 2026-12-03. Status: design, not built.

## Intent

Two bots review code-spire pull requests today:

- **mole** (`code-spire-mole`) is Code Spire's own reviewer.
- **beaver** (`code-spire-beaver`) is the operator's personal Codex/Claude Code setup in `artyomsv/dotai`.

Beaver finds more of the issues that matter. The operator wants to **retire beaver and rely on Code Spire
alone**. What makes beaver better must become part of the product. It must be configurable, and the
rules a developer is held to must be visible to developers in the repository.

The operator accepts a little more noise if review quality and efficiency improve overall.

## What we know (evidence)

**Counts.** Top-level inline findings on the last 30 merged code-spire PRs:

| Reviewer | Findings | High | Medium | Low |
|---|---|---|---|---|
| beaver | 86 | 24 HIGH | 35 MEDIUM | 27 LOW |
| mole | 55 | 19 MAJOR | 34 MINOR | 2 NIT |

Beaver's findings by lens: rules 28, code-quality 25, docs 10, qa 9, security 7, correctness 6.

**An independent review of PRs #485, #461, #457, #456 and #468 found:**

1. **Mole's persona suppresses recall.** This is the largest factor. `PromptCatalog.java:51-60` says
   "precision over recall… when unsure a finding is real, leave it out", "Judge only what the diff shows",
   and to skip "anything a linter… owns". The harness prompt puts this first, then contradicts it with
   "whole changed method and its callers" and "four lenses" (`HarnessReviewPrompt.java:23-38`). On #485
   (+5,064 lines, 111 files) mole reported 2 findings and "no additional high-confidence defects".
2. **Beaver reads rules mole never gets.** Many of its rule findings cite `dotai/claude/rules/`
   (`clean-code-java.md`, `observability-and-logging.md`), not `.codespire`.
   - Where a rule *is* in `.codespire`, mole finds the break, but grades it MINOR where beaver says HIGH.
3. **Old API reviews were partial.** Older API-path reviews were truncated. #456 fixed that limit, so old
   PRs overstate the gap.
4. **Time and effort.** Beaver runs at reasoning effort `xhigh` with no clock. Mole's harness run has
   900 s (`application.yml:451`), even on PRs of 100 files or more.
5. **The counts overstate the gap.** Beaver is conditioned on mole: it reads mole's threads and skips
   those issues.
6. **About a third of beaver's surplus is noise.** Examples: "method grows 241→242 lines" as MEDIUM, and a
   HIGH on a 4-parameter override of an existing interface in a test fake. Beaver also widens findings
   round after round.
7. **Mole is already strong on correctness.** It had 13 MAJOR findings on #468 and 30 findings on #461.
   Its low yield per pass points to the prompt, not to the number of passes.

**Beaver's setup** (`dotai`):
- A dispatcher writes a PR-specific brief.
- Codex workers run `codex/skills/review-all/SKILL.md`: four lenses in one agent, with checklists from
  `claude/agents/{security-officer,code-reviewer,rules-compliance,qa}.md`.
- "Run every lens even after the first finding."
- Rule wording maps to severity: must/never → HIGH, should/prefer → MEDIUM.
- It reads CI logs, prior threads and author replies. Every finding gives file:line, a scenario and a fix.

## Goals

1. Mole catches the issues beaver catches that authors actually fix, across correctness, security, tests,
   docs and the repository's rules.
2. **"How to review"** is product configuration:
   - The persona, the four lens checklists, the output contract and the security clause.
   - The defaults are in Code Spire's source code.
   - It is editable in Settings → Prompts, globally and per repository.
   - The security parts stay locked.
3. **"What this repository requires"** lives in the repository, visible to developers and changed by pull
   request: `.codespire` plus rule files in `.codespire.d/`.
4. Big pull requests get enough time and effort to be reviewed whole.
5. A measured comparison decides when beaver is retired.

## Non-goals

- Including rules from another repository (for example a shared pack from `artyomsv/dotai`).
  - Each repository keeps its own copy for now.
  - Listed as a future idea.
- A separate model pass per lens, or a PR-brief step that runs before the review. They are deferred, and
  built only if the measurement in step 8 shows the gap remains (see Increments).
- Building or running tests inside the review. The never-build rule stays.
- Changing which forges, harnesses or payment methods can review.

## Anti-goals (a failure even if it "works")

- A repository file that can **weaken** a review: turn off a lens, lower a severity, change when a review
  blocks, or change the output contract. One merged PR must never weaken every later review.
- Rule-only findings that block a merge by default. For example, "method is 34 lines" stopping a land at
  "Major and above".
- Beaver's widening: new findings in round 3 about code that did not change since round 1.
- Review timeouts on big pull requests. A timed-out review is a failed review.
- Rules hidden from developers, living only inside app prompts.

## Constraints

- **Rules are read only from the pull request's target branch.** This is the existing provenance defence
  (`docs/REPO-RULES.md`, "Which branch it is read from"). It holds for every new rule file too.
- **Repository rule files can only add.** They add rules and can mark a rule `blocking`.
  - They cannot remove or override built-in lenses, the persona, the locked suffix (`SECURITY_CLAUSE`, the
    JSON contract), "no verdict from the agent", the never-build rule, or the severity → verdict mapping
    in the orchestrator (`ReviewVerdictDecision`, `BlockApprovalAt`).
- **Both review paths get the same lenses and rules:** the API path (`ReviewWorker`, one model call) and
  the harness path (`HarnessReviewPrompt`, a Codex or Claude Code run).
- **A fork pull request gets the target branch's rules.** Their provenance is the same, because the target
  branch belongs to the upstream repository. It never gets anything from the head checkout.
- **Adding a component to a wire record** (`Finding`) follows the wither rule in CLAUDE.md, and
  `ContractSchemaSnapshotTest` changes on purpose.
- **Project rules apply:** no local builds (CI only), mutation-check every guard, one PR at a time,
  money in millicents, no synthetic data.

## The design

### 1. The persona and lens checklists become editable prompt parts

- **Rewrite the default REVIEW persona.**
  - Remove "precision over recall… leave it out" and the ban on reviewing beyond the changed lines.
  - The new stance: run every lens even after the first finding, and report what is real.
  - Every finding needs a concrete failure scenario. A finding without one is dropped (this is the noise
    control, replacing "leave it out").
  - The scope rule stays: report on code the change adds or alters, but read surrounding code and callers
    to judge it.
- **The four lenses become separate prompt parts:** security, correctness and design, rules, and tests and
  docs.
  - Each lens has a **locked built-in base text**, always included and never editable. Each also has an
    **editable addition**, global and per repository in Settings → Prompts.
  - An addition can only add checklist lines. Blanking it removes nothing from the base.
  - This keeps the security lens locked, as Goal 2 requires.
  - They compose into REVIEW for both paths.
  - They are separate rows, so a repository override of the persona does not silently drop a lens. (Today
    a per-repository row replaces the whole system text: `PromptRegistry.java:27-29`.)
- **Existing REVIEW override rows** (global or per repository) keep working, as the persona only. The lens
  bases are always appended after them.
  - An override that repeats old "four lenses" wording then duplicates harmlessly. An override that says
    "leave it out" contradicts the lenses (see below).
  - The upgrade note tells operators to review their overrides.
  - No database migration rewrites them.
- **The default lens texts** adapt beaver's checklists into language-neutral, product-owned text:
  - `review-all/SKILL.md` §3: the enum/switch sweep, "would this test fail on the old code?", and reading
    callers.
  - `claude/agents/*.md`.
  - They are rewritten, not copied verbatim, and they name no vendor.
- **The harness preamble's four-lens sentence** is replaced by the composed lens parts.
- **One composing function.** `PromptCatalog` gets one function that builds the REVIEW system text from
  the persona (default or override), the four lens bases, and the four additions. `PromptRenderer` (API
  path) and `HarnessReviewPrompt` (harness path) both call it, so no path can skip a lens base.
  - API order: persona, lenses, locked suffix. The suffix stays last.
  - Harness re-review order: persona, lenses, RECONCILE text, preamble.
- **Storage and transport of the additions (increment 2b).** Each addition is its own `PromptKind`
  (four new kinds), so the existing `(scope, kind)` rows, Settings → Prompts and drift checks apply. The API
  path gets them as a new optional component on `GenerateReview` (null = no additions), next to
  `reviewPrompt`. The harness path composes them in the orchestrator.
- **The locked suffix changes too.** It is product text, so this is in scope:
  - "An empty findings array is a valid and welcome answer" becomes "An empty array is valid only when no
    lens found anything." Today's wording invites an early stop.
  - The category enum gains `rules`.
  - "Cite only line numbers in the provided diff hunks" stays: an anchor outside the diff cannot be
    posted. The persona tells the reviewer to read outside the hunks but anchor inside them.
- **Old override rows that keep "precision over recall… leave it out"** will contradict the lens text. The
  drift flag marks every override when the default changes, and the upgrade note tells operators to
  remove that sentence.

### 2. Repository rules: `.codespire` plus `.codespire.d/`

- **`.codespire` stays the main file**, unchanged in meaning.
- **New: a `.codespire.d/` folder** at the repository root. It holds Markdown rule files, for example
  `java.md`, `tests.md` and `logging.md`. Each file may start with a small header:

  ```markdown
  ---
  paths: ["**/*.java"]      # load this file only when the PR changes a matching path; absent = always
  blocking: true            # a break of a rule in this file may be MAJOR; absent = false
  ---
  ```

- **Selection.** A file whose `paths` match no changed path is not loaded, which keeps the prompt small.
  Files that match load in name order.
- **Budget.**
  - Today the rules are one item inside `{{context}}`, sharing its 4,000-token budget with tickets
    (`RulesContextProvider.java:63`). The 8,000-character cap is not the real limit.
  - Rules get their **own prompt variable, `{{rules}}`, with its own budget** that scales with the
    model's window (`InputBudgets`). It covers `.codespire` plus the matched files.
  - A stored override body has no `{{rules}}`. If a body lacks it, the renderer appends the rules block
    after the context block, so no override silently loses the rules.
  - Files that do not fit are named in the review summary, never dropped silently. The cut is at file
    boundaries; today's mid-file clip with "…" (`RulesContextProvider.java:73-75`) goes.
- **Delivery, on both paths.**
  - Code Spire reads the files from the target branch and delivers them itself: in the context slot on
    the API path, and as `/inputs/rules/*.md` on the harness path.
  - The harness prompt stops telling the agent to read `.codespire`, `CLAUDE.md` and `AGENTS.md` from the
    repository. This closes the gap where only prompt wording separates the target branch's files from
    the head checkout's.
  - **Wire change.** `repoRules` is one String on `DiffFetched`, `GatherContext` and `ContextRequest`
    (`IntegrationEvent.java:224`, `ActionCommand.java:115`). It becomes a list of rule files (name, header,
    text), through withers, in all three.
  - Listing `.codespire.d/` is a new `DiffSource` method per forge. `RetryingDiffSource` must delegate
    it explicitly: an undelegated default method already failed once (`RetryingDiffSource.java:40`).
- **Severity of rule findings.**
  - A rule break is **MINOR** by default.
  - A break of a rule in a `blocking: true` file may be **MAJOR**.
  - Rule text can never make a finding BLOCKER. Only a correctness or security lens can.
- **Validation.** A malformed header is reported in the review summary as one line. The file is then
  treated as always-loaded and non-blocking.
- **The rule category is enforced in code, not only in the prompt.** `Finding` gains an optional `rule`
  component: the rule file it cites (`.codespire` or `.codespire.d/<name>`). This goes in the same wire change
  as `scenario`, through withers.
  - **The review worker caps severity**, right after parsing, in one function both paths call: the API
    path in `ReviewWorker` and the harness path in its finish step, which already uses the same parsers.
    The worker knows which delivered files are `blocking`, so no blocking set has to travel to the
    orchestrator. The cap runs before the finding leaves the worker, so the posted comment and the
    verdict see the same severity.
    - A finding with category `rules`, or with a `rule`, is at most MINOR.
    - If its `rule` names a delivered `blocking` file, it is at most MAJOR.
    - `rule` is model text. It is resolved against the delivered file names; an unknown name counts as
      non-blocking.
  - The cap is a guard, so it is mutation-checked.
  - **Limit, stated on purpose:** a finding with no `rule` and a non-rules category escapes the cap. That
    is a correctness or security claim, and from increment 7 it must carry a failure scenario. The
    "worked if" for increment 5 measures how often this happens.
- **Budget order when the rules do not all fit:**
  1. `blocking` files, in name order;
  2. `.codespire`;
  3. the other matched `.codespire.d/` files.

  The cut is at file boundaries, and every file that is cut is named in the summary.
- **`CLAUDE.md` and `AGENTS.md` are not delivered as rules.** They are often long status documents (this
  repository's is far over any rules budget). Rules a developer is held to belong in `.codespire` and
  `.codespire.d/`, where they are visible as rules. The harness agent may still read any file as code.
- **For this repository,** the operator's relevant rules move into code-spire's `.codespire.d/` by hand,
  in the same change: `clean-code-general.md`, `clean-code-java.md`, `observability-and-logging.md`, and
  `secrets-and-env-handling.md` where it applies. They are edited where they conflict with code-spire's
  own conventions in `.codespire`.

### 3. Re-review scope bound (no widening)

On any review after the first completed one, a **new** finding must be on lines changed since the last
reviewed head, unless it is MAJOR or above. The rule is stated in the prompt and enforced in code:
- It applies to every later review, not only RECONCILE: a review with no open prior findings skips
  reconcile and runs a plain REVIEW (`ReviewWorker.java:157`), and that is exactly the round that widens.
- **The inter-head diff is computed on its own,** from the last completed review's head
  (`priorRun.headCommit()`) to the new head. It does not come from inside `ReconcileCall`, which exposes
  it only internally (`ReconcileSteps.java:46-52`).
- It is enforced after parsing, in the worker, on both paths. A dropped finding is counted in the summary.
- **Same head** (a Re-run on an unchanged head): the compare is empty, so only MAJOR and above may be
  new. Today `compareOrNull` turns a blank compare into null (`ReconcileSteps.java:56-58`); the bound must
  treat blank as "nothing new in scope", not as "unreachable".
- **If the prior head cannot be reached** (a force push or rebase), the bound fails **open**: the whole
  change is in scope, and the summary says the bound was not applied. Hiding real findings is worse than
  one wider round.
- This is its own pull request (increment 4 below).

### 4. More inputs

- **CI state.** The head commit's check runs are added to the context:
  - each check's name and conclusion;
  - for failed checks on GitHub, a short tail of the failed step's log, if the reviewer's credential can
    read it.
  - It reuses what "Review waits for CI" already reads.
- **Prior threads with replies.** Prior findings already reach a re-review. Add each thread's later
  replies, so the reviewer can judge "won't fix, because…" answers and does not re-raise them.
  - Only replies from people with push access are included (the PR 8b rule; the bot never counts). A
    "won't fix" from anyone else is a lever to silence a finding, so it is left out on every PR.
- **Code scanning alerts.** Open GitHub code-scanning alerts on changed files are added as context
  (Semgrep and CodeQL already run in CI). They are data for the reviewer, not findings by themselves.
- **Trust.** All new inputs are fenced as untrusted data, like every other context item.
  - **A fork pull request gets check names and conclusions only.** It gets no log tails and no alert
    text, because both are built from the fork's own code.
  - On a same-repository PR, log tails and alert text are still author-controlled. They are fenced and
    each has a hard length cap.
- **A missing permission** (for example `actions:read` for logs) omits that input, with one line in the
  review summary. It is not an attention row. The upgrade note names the permission.

### 5. Time and effort scale with the change

- **The harness wall clock scales with diff size,** above today's 900 s, up to a configured ceiling.
  The worker's own deadlines must still fit: ack budgets and the unit start timeout.
  - Today the headroom is 2x only: `ReviewWorker`'s clock is refused above `wall-clock-seconds` 1800
    (`ReviewRunWallClock.java:20`), and the run worker caps at `max-wall-clock-seconds` 1800
    (`spire-run-worker` `application.yml:99`). A ceiling above 1800 s changes both, and the ack age
    (3,900,000 ms) with them.
- **Reasoning effort stays a per-repository setting,** as today. The documentation recommends the
  highest effort for large repositories.
- A Claude Code review gets a thinking setting where the CLI supports one. Today it is refused
  (`ClaudeCodeAdapter.java:80-82`). If the CLI cannot take one, that is documented, not worked around.

### 6. Findings carry a scenario, and one verify pass drops unproven ones

- **The `Finding` wire record gains an optional `scenario`:** the concrete failing input or state.
  - The locked JSON contract asks for it.
  - The posted comment shows it.
  - A finding with no scenario is dropped, except NIT and INFO.
- **One verify pass after the review:**
  - It checks each finding against the code (the cited lines and their surroundings), and drops findings
    it cannot confirm.
  - On the harness path it is the last step of the same run, a self-check against the checkout.
  - On the API path it is one extra call with each cited file's surrounding lines.
    - It runs as its own step (its own command), so the existing ack budget for two calls
      (`LlmTimeoutBudget`) is unchanged.
    - It is charged under its own call kind, so the ledger and the `/usage` page show it.
    - It counts against caps like any review call.
    - It has its own locked suffix. The e2e LLM mock tells call kinds apart by suffix
      (`LlmMockContractTest.java:25`), so the mock learns the new one.
  - Dropped findings are counted in the summary.

## Increments

Each increment is one pull request, and each has a check that says it worked. Increment 1 comes first,
so every later one is measured.

1. **The evaluation set.**
   - 10–15 past code-spire PRs.
   - For each, every bot finding is labelled from the PR history:
     - **fixed:** its thread was resolved and a later commit changed the cited lines;
     - **rejected:** resolved or answered with no code change;
     - **unclear:** neither.
   - The set excludes PRs whose old API review was truncated, or reports them apart.
   - **Ground truth is the union of both bots' fixed findings.**
     - Two findings are one issue when they cite the same file, within a few lines, about the same defect.
     - The matching is decided while labelling and stored in the set.
     - Recall = the share of ground-truth issues a replay reports.
     - Each issue keeps its class (correctness, security, tests, docs, rules) for per-class results.
   - **Rules in a replay:**
     - Every increment except 5 replays with the target branch's rules as of each PR's date.
     - Increment 5 replays twice, with the rules as of that date and with today's `.codespire.d/`, and
       reports both.
   - **Smallest useful version (harness path only):**
     - a labelled set file built from `gh` review threads;
     - a replay script: it checks out **every reviewed head** in a scratch clone (operator's call
       2026-12-03: a first-head-only replay left most issues unfindable), scores each issue only at the head
       it was raised on, sets
       `refs/spire-base/<target>` to the PR's base commit, writes a fixed `/inputs/context.md` equivalent
       (the PR's title and body only, held constant across prompt versions), pipes the prompt to
       `codex exec` read-only with no forge token, and stores the JSON answer;
     - matching an answer's findings to ground truth is done by hand, with a helper that lists candidate
       matches (same file, within 10 lines).
   - **The prompt as text.** The prompt is composed in Java, and this host does not run Gradle. A CI test
     writes the composed harness REVIEW prompt to a checked-in file (`tools/review-eval/prompt.txt`) and
     fails when the file does not match `compose`. The script reads that file.
   - Mole's historical reviews mixed the API path (some truncated before #456), the harness path and
     several models. One replay configuration cannot reproduce them, so they are not the baseline.
   - *Worked if:* two replays of the current prompt agree with each other within a stated variance. That
     pair is the baseline increment 2a is measured against.
   - Replays spend seat or key usage. The operator starts them; the script never runs on its own.
2. **2a: the persona rewrite, locked lens bases, and the locked-suffix change (design §1).** Prompt-only:
   no migration, no UI, no wire change.
   - *Worked if:* fixed-finding recall rises over the baseline, and the rejected share of new findings
     stays under 25 %.
3. **2b: editable lens additions** (four `PromptKind`s, REST, Settings → Prompts, the `GenerateReview`
   component). With empty additions it cannot move recall, so it does not gate the measurement.
   - *Worked if:* an addition saved for one repository reaches that repository's API and harness prompts,
     and not another's.
4. **The re-review scope bound (§3).**
   - *Worked if:* new findings per later round do not grow on the set's multi-round PRs.
5. **`.codespire.d/`, rule delivery and rule severity, plus code-spire's own rule files (design §2).**
   - *Worked if:* rule findings appear for rules only in `.codespire.d/`, and no rule finding blocks
     without `blocking: true`. Report how many rule-like findings escaped the cap without a `rule`.
6. **CI state, thread replies and scanning alerts in the inputs, and time scaling (§4, §5).**
   - *Worked if:* there are no timeouts on the three largest PRs in the set, and findings that cite a
     failing check appear where CI was red.
7. **The scenario field and the verify pass (§6).**
   - *Worked if:* the rejected share falls and fixed-finding recall stays level.
8. **Decide on the deferred options.**
   - If recall on correctness, security or tests is still clearly below what beaver's fixed findings
     show, design lens helper agents inside the one harness run (Codex and Claude Code support must be
     proven first under `--bare --safe-mode`).
   - Otherwise, close.
9. **Retirement.**
   - Mole runs alone for two weeks, with beaver in shadow (its reviews not posted, or posted to a scratch
     place).
   - Beaver is retired when its shadow output on those weeks holds no fixed-class finding that mole missed
     more than once per ten PRs.

## Left to the builder

- Prompt-row keys and Settings → Prompts layout for the lens parts. The persona and lens text wording
  follows the stance above.
- How `.codespire.d/` is listed on the target branch (a new `DiffSource` method or a tree read per forge),
  and the glob syntax library.
- The scaling formula for wall clock and the rules budget, and the ceiling's default.
- How the replay script runs (for example the Codex CLI on a seat against a local checkout). It must never
  post to a pull request.
- The log-tail length and which forges get CI logs first (GitHub is required, the others may follow).
- Comment rendering of the scenario.

## Calls made in this design (not the operator's words)

These are my own decisions. They are not the operator's words, so check them:
- The folder name `.codespire.d/` and the header keys `paths` and `blocking`.
- Rule breaks default to MINOR; `blocking` allows MAJOR; never BLOCKER. This is enforced in code through a
  new `rule` component on `Finding`.
- `CLAUDE.md` and `AGENTS.md` are not delivered as rules.
- Each lens has a locked base text plus an editable addition.
- Old REVIEW override rows act as the persona only, with no migration.
- The re-review bound fails open when the prior head is unreachable.
- Fork PRs get check names and conclusions only.
- A missing permission is a one-line summary note.
- The API verify pass is its own step with its own charge kind.
- Ground truth is the union of both bots' fixed findings.
- The re-review scope bound, MAJOR and above excepted.
- The scenario becomes required for MINOR and above.
- The verify pass sits inside the harness run, not in a separate run.
- The 25 % rejected-share target, and the "once per ten PRs" retirement bar.
- Labelling the evaluation set from PR history rather than by hand.

### Calls added after the final review (2026-12-03)

- Rules get their own `{{rules}}` variable and budget; an override body without it gets the rules
  appended after the context.
- The locked suffix's "empty array is welcome" line is reworded, and the category enum gains `rules`.
- The severity cap runs in the review worker, after parsing, on both paths. No blocking set travels to
  the orchestrator.
- The scope bound covers every later review, not only RECONCILE, and computes its own inter-head diff.
  A same-head Re-run allows only MAJOR and above as new.
- Lens additions are four new `PromptKind`s and one new `GenerateReview` component.
- Thread replies count only from people with push access.
- Increment 1's check is replay-to-replay agreement, not agreement with mole's history. The prompt reaches
  the replay script as a checked-in file pinned by a CI test.
- Increment 2 splits into 2a (prompt-only) and 2b (editable additions). The scope bound is its own PR.
