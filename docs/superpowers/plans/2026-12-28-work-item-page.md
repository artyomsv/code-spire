# Work Item Page Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Show a work item one step at a time, with readable texts, real run facts and true pull request facts.

**Architecture:** `WorkItemDetail` keeps its reads, live feed, actions and dialogs. A step row picks one step, a status box holds the reason and all actions, and each step's evidence gets a new component. The server adds run facts to `WorkItemCostReader.Run` and stores what `WorkPullRequestWatch` already reads.

**Tech Stack:** React, React Query, react-router, react-markdown + remark-gfm, lucide-react, vitest; Java 25, Quarkus, PostgreSQL (Flyway).

**Spec:** `docs/superpowers/specs/2026-12-28-work-item-page-design.md`. Mock: https://claude.ai/artifact/DgFdtTCK1v35xmnK7Y4FtF?v=2#play-Final (private to the operator; the generated HTML is the visual guide).

## Global Constraints

- **No local builds, tests or linters.** Every "run" step means: push, then read the named CI check of the pull request (`gh api repos/artyomsv/code-spire/commits/<sha>/check-runs`). A test and its code go in one push; prove a guard by the mutation step of each pull request.
- Three pull requests, strictly one after the other. Not drafts. Merge only after the live look and the review approval. No AI attribution in commits or pull requests; issue references in the form `owner/repo#N`, never with a closing keyword.
- Java class at most 300 lines, TS/TSX file at most 250, function at most 30 lines, at most 8 props and 8 `useState` per component (`.codespire`).
- TypeScript: `interface` for object shapes, 2 spaces. Java: 4 spaces, explicit types.
- Icons from lucide-react only, never emoji. New classes in `spire-ui/src/index.css`, colours from its tokens, both themes.
- Model text is never HTML. No image address from a text is ever loaded. No new dependency.
- No new GitHub request. The stored pull request facts are for display: no decision reads them.
- Each pull request adds a changelog fragment (`changelog.d/changed-<slug>.md`), updates `spire-ui/docs/WIDGETS.md`, and adds "built, not live-proven" to `docs/UNVERIFIED.md`. CLAUDE.md gets one short entry with the last one.
- Test data starts with `TEST-`.

## Review Focus

- A live update arrives while a person reads another step: the open step and any typed note stay (Task 1).
- A decision waits, and the address opens a different step: the button to decide is still on screen (Task 1).
- A specification with unexpected headings, none, or a `#` inside a code block: every line is shown (Task 2).
- An older server sends runs with no status or time: "—", never "Invalid Date" or a crash (Task 5).
- A pull request is closed or merged while its stored facts still say open: the merge the item recorded wins (Task 9).

---

## Pull request 1: the page, Specification and Plan (branch `feat/work-item-page`)

Before Task 1: bring this branch to `origin/master` (it is 1 behind), then make the new branch. Commit the spec and this plan first.

### Task 1: Step row, status box and open step

**Files:**
- Create: `spire-ui/src/components/work-items/StepNav.tsx`, `ItemStatusBox.tsx`, `useOpenStep.ts`, `StepEvidence.tsx`
- Modify: `WorkItemSteps.tsx` (becomes the open step only), `WorkItemDetail.tsx`, `spire-ui/src/index.css`
- Test: `StepNav.test.tsx`, `WorkItemDetail.steps.test.tsx`; update `WorkItemSteps*.test.tsx`, `WorkItemDetail*.test.tsx`

**Interfaces:**
- Produces:
  - `useOpenStep(item: Pick<WorkItemRow, 'phase' | 'workflowStatus' | 'effectiveModes' | 'queue' | 'preparing'> | null): { open: JourneyPhase; active: JourneyPhase | null; choose: (phase: JourneyPhase) => void }`. Reads `?step=`; an unknown value counts as none. `active` is the `now-` cell of `journeyCells`; with no `now-` cell, `open` is `land`.
  - `StepNav({ item, open, choose })`: `<nav aria-label="Steps">` with eight buttons; the open one has `aria-current="true"`; each accessible name is `Step N: <name>, <state words>`, plus `, active` for the active step.
  - `ItemStatusBox({ item, actions }: { item: WorkItemDetail; actions: ReactNode })`: `CurrentReason`, `WorkItemCost`, `N of M repairs used` (from `progress.repairs` and `maxRepairs`; left out when either is missing), then `actions`.
  - `StepEvidence({ item, phase })`: today's `Evidence` switch, moved with the helpers it uses. `STEP_NAMES: Record<JourneyPhase, string>` is today's `QUESTIONS`.

- [ ] **Step 1: Write the tests** in `WorkItemDetail.steps.test.tsx`, on `workItemTestFixture`:
  - `opens the active step when the address names none`: only that step's region is in the document.
  - `opens the step in the address`: `?step=plan` with the item at review shows the region `Plan`.
  - `keeps a chosen step when a live update moves the item`: choose Plan, deliver a notice through `FakeSocket` with phase `review`; Plan stays open.
  - `follows the item while nobody chose a step`: the same notice opens Review.
  - `shows the decision button with another step open`: `waitingItem()` and `?step=intake`; `Review the plan decision` is present.
  - `keeps the step when a panel opens and closes`: `?step=build`, open the decision, close it; the search is `?step=build`.
  - `a later step says who decides it`: `?step=land` shows `Not started` and the mode words.
  - `shows the actions after the journey ended`: a completed item still offers what `CurrentActions` gives.
- [ ] **Step 2: Implement.** `open` and `close` in `useDetail` change only `decide` and `prepare` in the current parameters. `choose` uses `replace: true`, so Back leaves the page. A finished item's actions are in the status box too; the old block after the journey goes.
- [ ] **Step 3: Style.** `.step-nav` is a grid of 8; under 760 px it scrolls sideways and brings the open step into view. State colours are those of `.factory-step`.
- [ ] **Step 4: Move the assertions** of the existing tests that looked for all steps at once: open the step they check. Delete none.
- [ ] **Step 5: Commit** `Show one step of a work item at a time`.

### Task 2: `FactoryDocument`, the safe text

**Files:**
- Create: `spire-ui/src/components/work-items/FactoryDocument.tsx`, `documentSections.ts`
- Test: `FactoryDocument.test.tsx`, `documentSections.test.ts`

**Interfaces:**
- Produces:
  - `documentSections(markdown: string): { intro: string; sections: { title: string; body: string }[] }`. Splits at the smallest heading level that the text uses, outside fenced code. Joining the parts gives every line of the input.
  - `FactoryDocument({ text }: { text: string })`: the whole text as Markdown.
  - `SourceToggle({ text, label, children })`: a `Show source` / `Show formatted` button; the source is in `<pre aria-label={label}>`, exactly as stored.

- [ ] **Step 1: Write the tests:**
  - `raw HTML stays text`: `<img src=x onerror=alert(1)>` and `<script>` make no `img` and no `script` element.
  - `an image is a link and is never loaded`: `![TEST-flow](https://example.test/a.png)` gives no `img`, and a link named `Image: TEST-flow`. With `javascript:` or `data:` it gives the name only.
  - `opens only http and https`: `[x](javascript:alert(1))` has no `href`; an https link has `rel="noopener noreferrer nofollow"`.
  - `a mermaid block gets the wide frame with its source`: a `figure` named `Diagram source` holds the text.
  - `keeps every line`: for texts with no heading, only `###`, a `#` in a fence, and two equal headings.
  - `source is the exact text`, trailing spaces included.
- [ ] **Step 2: Implement** with `ReactMarkdown`, `remarkGfm` and `components` for `a`, `img` and `pre`. Never add `rehype-raw`.
- [ ] **Step 3: Style** `.doc`: text at most 860 px wide, `figure` and tables at full width with their own sideways scroll. No fixed or maximum height.
- [ ] **Step 4: Commit** `Draw factory texts as documents`.

### Task 3: Specification

**Files:**
- Modify: `SpecificationView.tsx`, `DecisionEvidence.tsx:125`, `DecisionPanel.tsx:201`, `StepEvidence.tsx` (`Prepared`)
- Test: `SpecificationView.test.tsx`, `DecisionPanel.test.tsx`, `WorkItemSteps.test.tsx`

**Interfaces:**
- Consumes: Task 2.
- Produces: `SpecificationView({ specification, ticketLink, isDecision = false })`.

- [ ] **Step 1: Write the tests:**
  - `shows the outcome first and folds the rest`: headings Context, Outcome, Open questions, Acceptance criteria: Outcome and Open questions are open and first; the others are closed `details`; Acceptance criteria shows its count of top-level list items.
  - `without an Outcome heading the whole text is open`.
  - `a decision folds nothing`: with `isDecision` there is no closed `details` and the order is the order of the text.
  - `no inner scroll box`: the formatted text has no `decision-quote` class.
  - In `WorkItemSteps.test.tsx`: no plan says `one step`; a composed plan (`bindingVersion` below `STEPS_BINDING`) has one, so only that one keeps the words.
- [ ] **Step 2: Implement.** Heading names compare without case. `DecisionEvidence` draws its specification with `FactoryDocument` and `SourceToggle`; the instruction of a composed plan stays as it is. Replace the comment that says the text is never parsed with the reason why it is safe now, and change `docs/SECURITY.md` where it says so.
- [ ] **Step 3: Commit** `Make the specification readable`.

### Task 4: Plan

**Files:**
- Create: `PlanSteps.tsx` (list and detail), `sentences.ts`, `StepSummaryView.tsx` (today's `Summary` of `StepRows.tsx`)
- Modify: `PlanView.tsx`, `DraftArtifact.tsx`, `StepRows.tsx`, `StepEvidence.tsx`
- Test: `PlanSteps.test.tsx`, `sentences.test.ts`, `PlanView.test.tsx`

**Interfaces:**
- Produces:
  - `sentences(text: string): string[]`: splits after `.`, `!` or `?` when white space and a capital, a digit or a backtick follow, never inside backticks; `parts.join(' ')` equals the input with its white space folded.
  - `PlanSteps({ steps, rows }: { steps: PlanStep[]; rows: StepRow[] })`, `StepSummaryView({ summary })`.
  - `PlanView` keeps its props. It is the decision form: every step in full, one below the other.

- [ ] **Step 1: Write the tests:**
  - `sentences`: `Use WorkRun.java. Then stop.` gives 2; `` Call `a. B`. Go. `` gives 2; `See e.g. the docs` gives 1; no text is lost.
  - `selecting a step shows its texts`; the default is the step that runs, else the first. The tabs `Done when`, `Instructions`, `Build result` work with arrow keys.
  - `a text with its own list is drawn as Markdown, not split`.
  - `without a step row the Build result says that nothing was built yet`; a viewer gets no rows (403), and the tab says `Only an administrator can read this`.
  - `PlanView shows every instruction in full` and has no tab and no closed `details`.
  - `operator actions are in one box named You must do this`.
- [ ] **Step 2: Implement.** `DraftArtifact` uses `PlanSteps` for the plan. Order in Build result: Not as planned, Decided, Rejected.
- [ ] **Step 3: One line for skipped checks.** In `AcceptedUnverified`, all `VERIFY_SKIPPED` of this attempt become `Skipped N times: no check commands are set · last <time>`; one alone keeps its present words. Test both.
- [ ] **Step 4: Commit** `Show the plan as a list with details`.
- [ ] **Step 5: Finish the pull request:** documents and fragment, push, open it, all checks green. Then break these lines on the branch one at a time in one throwaway commit series and read the red test in CI: the `img` override, the kept `step` parameter, `isDecision`. Remove them before the review. Look at it live on the local stack at 1600 px and 400 px, light and dark.

---

## Pull request 2: Build, Findings and Repair rounds (branch `feat/work-item-runs`)

### Task 5: Run facts from the server

**Files:**
- Modify: `spire-orchestrator/.../factory/WorkItemCostReader.java`, `.../work/WorkStepsResource.java`, `spire-ui/src/components/work-items/workItemTypes.ts`, `workPreparationApi.ts`, `docs/CONTRACT.md`
- Test: `WorkItemCostsTest.java`, `WorkStepsIT.java`

**Interfaces:**
- Produces:
  - `WorkItemCostReader.Run(String runId, String kind, RunCost cost, RunCost listCost, String status, Long generation, Instant startedAt, Instant endedAt, String failureCause)`; from `factory_run.status`, `work_item_generation`, `started_at`, `ended_at`, `failure_cause`.
  - `WorkStepsResource.Row(..., String runId)`: the run of the step's execution, null while it has none.
  - TypeScript: the same names, all optional and nullable; `StepRow.runId?: string | null`.

- [ ] **Step 1: Write the tests:** `aRunCarriesItsStatusTimesAndGeneration` (a finished and a running run; the running one has no end); `aPassedStepNamesTheRunThatBuiltIt`, also after a retry of that step (the later run).
- [ ] **Step 2: Implement.** Every new column is of `factory_run`, whose key is `run_id`, so the `GROUP BY` stays. `bothReads()` proves that the list gets the same.
- [ ] **Step 3: Commit** `Give a work item's runs their status and times`.

### Task 6: Build table

**Files:**
- Create: `BuildRuns.tsx`, `buildRuns.ts`
- Modify: `StepEvidence.tsx` (`Build`), `StepRows.tsx`, `WorkItemDetail.tsx`; delete `WorkItemRuns.tsx`; export `RUN_STATUS` and its safe reader from `spire-ui/src/components/Runs.tsx` through a new `runStatus.ts`
- Test: `buildRuns.test.ts`, `BuildRuns.test.tsx`, `StepRows.test.tsx`

**Interfaces:**
- Consumes: Task 5; `ReviewFixView.runId`, `.round`, `.targetKind`; `workKeys.steps`, `workKeys.reviewFixes`.
- Produces: `groupRuns(input: { runs: WorkItemRun[]; generation: number; steps: StepRow[]; rounds: ReviewFixView[] }): RunGroup[]` with `RunGroup { id: 'steps' | 'repairs' | 'drafts' | 'earlier'; title: string; rows: { run: WorkItemRun; type: string; purpose: string }[] }`.

Rules of `groupRuns`, first match wins: another generation → `earlier`; `SPEC` or `PLAN` → `drafts`; the run of a round → `repairs`, type `Fix findings`, `Fix checks` or `Fix conflict`, purpose `Round N`; the run of a step → `steps`, purpose `N. <title>`; a run of any other kind than `BUILD` → `repairs`, type from its kind; else `steps`, type `Build`, purpose empty. A null generation counts as the current one.

- [ ] **Step 1: Write the tests:** each rule; `every run is in exactly one group`; the group costs add up to the item's costs, with an unknown price kept unknown (`—` plus "1 unknown"); a missing status or time shows `—`; a status that this page does not know shows as its own text; `awaiting_delivery` reads `Built`, since "publication held" is wrong after the delivery; no group is shown empty; only `Plan steps` is open.
- [ ] **Step 2: Implement.** Columns: Run, Type, For, Status, Started, Time, Cost. Time only with both times. The run ID is shortened on screen, whole in `title` and in the link. A `failureCause` is the `title` of the status, in the words of `runFailureWords.ts`. Below the table: `StepRows` as rows that open, with `StepSummaryView`. Keep `Built commit`, a refused dispatch with its reason, and `Build dispatch pending`.
- [ ] **Step 3: Commit** `Show each run of a work item with its status and cost`.

### Task 7: Findings by severity

**Files:**
- Modify: `ReviewFindings.tsx`; create `FindingRows.tsx`
- Test: `ReviewFindings.test.tsx`

**Interfaces:**
- Produces: `FindingRows({ label, findings, isOpen }: { label: string; findings: ReviewFindingLine[]; isOpen: boolean })`: a group with its count, 8 rows, then `Show N more`.

- [ ] **Step 1: Write the tests:** 22 blocking and 47 others give the two numbers and the groups `Blocks approval` (open), `Suggestions` and `Nits` (closed); a non-blocking warning goes to `Does not block`, so no finding is lost; 8 rows, then all after `Show 14 more`; a row opens to the full text, `path:line` and `Open comment`; no comment, no link; `unreadable` shows its error and never `0`; Closed and Not posted keep their groups and texts.
- [ ] **Step 2: Implement.** Counts come from `review.blocking` and `finding.blocking` only. A row is a `details`; its summary cuts the text by CSS, so a screen reader gets all of it.
- [ ] **Step 3: Commit** `Make the review findings compact`.

### Task 8: Repair rounds table

**Files:**
- Modify: `ReviewFixRounds.tsx`; create `RoundRows.tsx`
- Test: `ReviewFixRounds.test.tsx`

**Interfaces:**
- Consumes: `item.costs.runs` (Task 5) for the time and the cost of a round, by `runId`.
- Produces: `RoundRows({ rounds, runs }: { rounds: ReviewFixView[]; runs: WorkItemRun[] })`.

- [ ] **Step 1: Write the tests:** newest first; 6 rows, then `Show 11 earlier rounds`; a row's button opens the reason, the targets, what the fixer left and "A later round replaced this one"; `sameModel` in all of 17 rounds is said once; a round with no run shows `—` for time and cost; the check log warning stays.
- [ ] **Step 2: Implement.** Columns: Round, Had to fix, Result, Commit, When, Time, Cost, Run. A detail is a second table row, named by its button (`aria-expanded`, `aria-controls`). The words stay those of `STATE_WORDS`, `reasonOf` and `Remaining`.
- [ ] **Step 3: Commit** `Show the repair rounds as a table`, then finish the pull request as in Task 4, Step 5. Mutations: the generation rule, the `—` for an unknown price, the `Does not block` group.

---

## Pull request 3: Deliver (branch `feat/work-item-pull-request`)

### Task 9: Store what the watch reads

**Files:**
- Create: `V<next>__work_pull_request_state.sql` (check the next free number just before the push), `.../work/WorkPullRequestStates.java`
- Modify: `spire-contract/.../port/PullRequestLander.java`, `spire-scm-github/.../GitHubPullRequestLander.java`, `.../work/WorkPullRequestWatch.java`, `.../work/WorkItemResource.java`, `WorkItemSnapshot.java`, `docs/CONTRACT.md`, `docs/DATA-MODEL.md`
- Test: `GitHubPullRequestLanderTest.java`, `WorkPullRequestStatesIT.java`, `WorkLandUnwatchedIT.java`, `WorkItemChangeCoverageTest.java`

**Interfaces:**
- Produces:
  - `LandState` gains a last component `Size size`, with `record Size(int additions, int deletions, int changedFiles, int commits, Instant openedAt)`, null when the read has none. Both present shorter constructors stay and give null.
  - Table `work_pull_request_state`: key `(work_item_id, pr_number)`; `state`, `merged`, `draft`, `head_sha`, `head_branch`, `base_branch`, `conflict` (boolean, null when unknown), `checks_state`, `checks_done`, `checks_total`, `checks_failed`, `additions`, `deletions`, `changed_files`, `commits`, `opened_at`, `read_at`. No title.
  - `WorkPullRequestStates.record(String workItemId, long number, LandState read)` and `static Map<String, State> read(Connection c, List<String> ids)`; `record State(long number, ...)` with the columns above.
  - `View.pullRequestState`: the row of the item's `DeliveredPullRequest`, else null. Null in the list, so the list makes no extra read.

- [ ] **Step 1: Write the tests:**
  - `aPullRequestReadCarriesItsSize`: WireMock answer with `additions`, `deletions`, `changed_files`, `commits`, `created_at`; the number of requests is the same as before; an answer without them gives a null size.
  - `aDraftThatBecameReadyIsStoredAndToldOnce`: the first read and the changed read send one notice each on `work_item_changed`; the same facts again send none and move `read_at`.
  - `anOlderReadNeverReplacesANewerOne`: `read_at` is when the read began, by the database's clock; the upsert has `WHERE work_pull_request_state.read_at <= EXCLUDED.read_at`.
  - `aFailedStoreDoesNotStopTheWatch`: the merge by hand is still recorded.
  - `everyTableAWorkItemReadSelectsHasADecision` passes with the table in `ITEM`.
- [ ] **Step 2: Implement.** Triggers as in V104, named `work_item_changed_work_pull_request_state`, the update one without `read_at`. `converge` stores right after the null check, before it decides. `conflict` is true for `mergeable_state` `dirty`, false when `mergeable` is true, else null. `checks_failed` is the count of `failed`.
- [ ] **Step 3: Commit** `Keep the pull request facts that the watch reads`.

### Task 10: Deliver card and pushes

**Files:**
- Modify: `DeliveryEvidence.tsx`, `workItemDetailTypes.ts`; create `PullRequestCard.tsx`, `pushes.ts`, `PushList.tsx`
- Test: `DeliveryEvidence.test.tsx`, `pushes.test.ts`

**Interfaces:**
- Consumes: `item.pullRequestState` (Task 9), `StepRow.head`, `ReviewFixView.fixedHead`, `.state`, `.createdAt`, `WorkItemRun.endedAt`.
- Produces: `pushesOf({ steps, rounds, runs, execution }): Push[]`, oldest first; `Push { head: string; what: string; at: string | null; result: 'ci_failed' | 'reviewed' | 'conflicted' | null }`. The first push is the last built step of the plan (`N plan steps`) or the build (`First build`); then one for each round with a `fixedHead`.

- [ ] **Step 1: Write the tests:**
  - Card: ready for review after a first delivery as a draft; merged and closed; `28 of 33 checks passed, 5 running` from done, failed and total; failed checks are counted as failed; a conflict; an unknown conflict says nothing; no size leaves the size out.
  - `the recorded merge wins`: `execution.landing` set and a stored `open` shows Merged.
  - `without stored facts it never says Draft`: number and link only.
  - `says when it was read`: `Read <time>`; older than 10 minutes, and the item is not finished: `These facts can be old.`
  - Pushes: newest first, 3 rows, then `Show 10 earlier pushes`; a round that pushed nothing is not a push; the newest push shows the live checks only when its head is the stored `headSha`.
- [ ] **Step 2: Implement.** Keep `DeliveryWait` above the card. The pull request's title is not stored, so the card's title is `Pull request #N`.
- [ ] **Step 3: Commit** `Show the pull request and its pushes`.
- [ ] **Step 4: Finish** as in Task 4, Step 5. Mutations: the `read_at` guard, the notice without `read_at`, the recorded merge. Upgrade note in `docs/HISTORY.md`: the table fills within minutes after the start; nothing to do. Add the CLAUDE.md entry.
