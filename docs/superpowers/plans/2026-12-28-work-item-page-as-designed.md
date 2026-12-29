# The Work Item Page As Designed: Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans. Steps use checkbox (`- [ ]`) syntax.

**Goal:** the page on a deployment looks like the mock that the operator approved, for a running item and for a completed one.

**Mock (the authority for the look):** https://claude.ai/artifact/DgFdtTCK1v35xmnK7Y4FtF, board "Final". Its source, with every size and colour, is
`Final.dc.html`, generated from `gen.mjs` and `css.css`. Task 0 puts the pictures beside this plan, because a scratch folder can be cleared.

**Design:** docs/superpowers/specs/2026-12-28-work-item-page-design.md. Where it and the mock differ in look, the mock wins.

## Why the first build missed the mock

1. Nobody put the mock and the page side by side. The browser looks checked for faults (dark, light, narrow), not for likeness.
2. The design said "exact spacing is left to the builder", and the plan turned the mock into a list of facts and tests. All of them passed on a page
   that looks different.
3. The page took the old styles (`prov-table`, `prov-sub` in 11 px monospace, `kv`, square pills) where the mock has its own.
4. The stand-in server had made-up data of another form. Its run IDs were `work:TEST-1:1`, and the real ones are `work-<uuid>:1`, so `shortRunId`
   looked right there and prints the whole ID on a deployment.
5. An item that was complete before 0.9.0 has no stored pull request facts, so its card is nearly empty. That was called "by design".

## Global constraints

- The page follows the mock. A deviation is allowed only when it is in the table "Differences that stay", which the operator approves first.
- No made-up fact. A value that is not known is left out or is "—".
- No change of what the factory decides. A decision still opens on the stored text (artyomsv/code-spire#792).
- `.codespire`: TSX up to 250 lines, function up to 30, 3 parameters. Every class is in `index.css`. Both themes, 420 px and up.
- Each action stays outside the steps and in sight.

## Each difference, and its repair

| # | Where | Mock | Now | Repair |
|---|---|---|---|---|
| F1 | Frame | panels on the page ground | all inside one more card | remove the outer card |
| F2 | Heading | one line under the title, plain font, "#693" | two lines in small monospace | one `work-sub` line |
| F3 | Heading | "Ticket ↗", "Pull request ↗" | "Open ticket in tracker", "Open pull request" | the mock's buttons with the icon |
| F4 | Step row | mark above the name, 72 px high, open step filled | mark beside the name, 44 px, outline only | `step-tab` as a column |
| F5 | Step row | Verify that was skipped: amber "–" | green tick, although nothing was checked | new state `skipped` from `VERIFY_SKIPPED` |
| F6 | Status | icon, bold title, one sentence; cost and repairs as two numbers at the right | pill and a line of small text | rebuild `ItemStatusBox` |
| F7 | Each step | title 20 px and a summary beside it | small title and "SPEC · RUNS BY ITSELF" | `StepSummary`; the mode shows only before the step starts |
| F8 | Links | violet | the colour of the text, so nobody sees a link | links inside the page get `--iris-ink` |
| F9 | Pills | round, soft, with an icon | square, monospace, a dot | `soft-pill` for this page |
| S1 | Specification | outcome 16 px with no heading | heading "Outcome", 14 px | lead paragraph |
| S2 | Specification | open question in an amber box | a plain list | `question-box`, one for each question |
| S3 | Specification | criteria open, numbered, first sentence bold, "+4 more" | closed, counted 10 | numbered rows; the count is that of the rows |
| S4 | Specification | section row: chevron, name, note at the right | browser triangle | shared `Fold` |
| S5 | Specification | source, cost, ticket link and digest in one line at the end | three lines at the top, "Show source" with its own row | one foot line with "Show source" in it |
| P1 | Plan | "Approved" pill, who, when, cost, digest in one line | two digest lines at the top, the approval at the end | one line at the top |
| P2 | Plan | green ring with the number | grey number and the word "passed" | the ring, as in the step row; other states keep their word |
| P3 | Plan | detail in a panel, title 18 px, no number | no panel | panel |
| P4 | Plan | "Done when" with ticks | dots | tick list; green only when the step passed |
| P5 | Plan | "You must do this": dark panel, amber border, icon, first sentence bold, "#641" as a link | brown fill, grey text, long names | as the mock; a reference to the item's own repository is short and is a link |
| B1 | Build | each group is its own panel with its own table | one table with group rows | `Fold` with a table |
| B2 | Build | run "3e5033c9" | "work-3e5033c9-8ab4-…:1" | short ID from the real form; the whole one in the tooltip |
| B3 | Build | type "Build step", "Fix findings", "Fix checks" | "Build" | words from the step and the round |
| B4 | Build | "Passed" | "Built", "Succeeded" | "Passed" when the plan step passed; a run with no such proof keeps its word |
| B5 | Build | group note "6 runs, all passed" and "17 runs · 12 of 15 repairs used" | a count only | group note |
| B6 | Build | decided: green tick, title, commit, chevron | small triangle, grey, "passed" | as the mock |
| B7 | Build | "Costs in blue are API prices…" | missing | the line, only when a seat paid |
| R1 | Review | red pill "22 block approval" beside the title | "Review recorded for this build." and a grey line | in the summary |
| R2 | Review | two panels: Findings, Repair rounds | loose text | two `Fold` |
| R3 | Review | large numbers with two lines of words | small text | `big-number` |
| R4 | Review | groups are panels with coloured counts | browser triangles | `Fold` |
| R5 | Rounds | three numbers and the cost first | missing | head line, counted from the rounds |
| R6 | Rounds | "4 failed checks", result as a coloured pill, "from → to", link "Run" | grey text, whole run ID | as the mock |
| D1 | Deliver | state, title and "#697" 20 px, button at the right | "Pull request #697", a word that is a link | as the mock |
| D2 | Deliver | branches in boxes with an arrow, "no conflicts" in green | text in a list | as the mock |
| D3 | Deliver | four facts side by side, size in green and red | list | as the mock |
| D4 | Deliver | bar of the checks | text | bar with passed, failed, running |
| D5 | Deliver | "What the factory pushed": commit, words, pill, time | table, commit second | rows as the mock |
| D6 | Deliver | "Repair round 17: 4 failed checks" | "Round 17: checks" | words and number from the round's targets |
| D7 | Deliver | full card for this item | nearly empty for a completed item | server: read a finished pull request once |

## Differences that stay (the operator approves them)

| What | Why |
|---|---|
| Refresh button, as an icon beside the two links | the mock forgot it; the page needs it |
| "Show source" in the foot line | a person must be able to see the exact text |
| Policy and limits, Ticket, Full history below the step | they are in the design, and the mock left them out |
| "Closed" and "Not posted" findings | the mock had none in its data |
| A merged pull request shows "Merged" and its time in place of "Draft: No" | the mock shows an open one only |
| The whole branch name at Deliver | the page has room for it; a longer one is cut |
| "These facts can be old" at Deliver, only after 10 minutes without a read | the numbers are of the last read |
| Actions, notices and errors in the status panel | the mock had an item that waits for nobody |
| "Stop this work item" as a closed line in the status panel | the form needs a reason, and it must stay in sight at every step |
| "Set check commands" button at Verify | the page knows the repository, so the way to repair it is one click |
| A part that the writer put after the criteria keeps the writer's title | the page does not rename a text that a person approved |
| "Specification and plan" runs as a third group in Build | their cost is part of the total, so they must be in a table |
| The sentence that the writer put before the criteria, and no note at a title the writer chose | the page shows the whole text and invents nothing about it |
| A chevron at each repair round, and "Pushed, waits for the review" | a round opens to its targets; the round does not know if CI still runs |
| The verdict with its two links at the end of Findings | the mock had no way to the review itself |
| The longer note about cut CI logs | it says which limit was too low and what helps |
| Green ticks in "Done when" for a step that passed | the same green as its ring |
| "No check commands were set for this item" at Verify | the item keeps the setup it started with, and the repository can have commands now |
| "CI runs … You do nothing now" only when a check runs | a conflict can keep the checks from starting, and then a person may have to act |
| `*` after a cost | a run in it has no known price, so the sum is too small |

## Order

One branch for each pull request, one after the other. **No release between them.**

### Task 0: a comparison that cannot be skipped

**Files:** create `docs/superpowers/specs/work-item-page/` with one picture for each mock screen; change the stand-in server (scratch, not committed).

- [ ] Draw the board "Final" at 1564 px, the width of the content on a 1920 px screen, one picture for each step, in the dark theme.
- [ ] Feed the stand-in server with the saved answers of the item for artyomsv/code-spire#693 from the deployment (read only), in place of the made-up runs, rounds and findings.
  Two items: as it was on 27 December (review waits for CI), and as it is now (complete). The saved answers stay out of git.
- [ ] A script puts mock and page side by side in one picture for each step.
- [ ] First run on the present page: the pictures must show the differences of the table above. A difference that is not in the table gets a row.

### Task 1 (pull request 1): frame, step row, status, shared parts

**Files:** `WorkItemDetail.tsx`, `StepNav.tsx`, `stepWords.ts`, `workJourney.ts`, `ItemStatusBox.tsx`, `WorkItemSteps.tsx`; new `Fold.tsx`, `SoftPill.tsx`, `StepSummary.tsx`, `IssueText.tsx`; `index.css`.
**Produces:** `Fold({ title, note, end, isOpen, children })`, `SoftPill({ tone, icon, children })` with tone `good | warn | crit | iris | muted | blue`, `StepSummary({ item, phase })`, `IssueText({ text, repository, trackerUrl })`.

- [ ] Tests first: a skipped Verify is not "done"; an item with a passed verify is; the summary of each step; a reference to another repository keeps its full name; a reference never becomes a link to a host other than the tracker's.
- [ ] F1 to F9. CI shows the tests red, then green.

### Task 2 (pull request 1): Specification and Plan

**Files:** `SpecificationView.tsx`, `documentSections.ts`, `FactoryDocument.tsx`, `PlanSteps.tsx`, `PlanView.tsx`, `StepEvidence.tsx`; new `Criteria.tsx`, `ArtifactFoot.tsx`.

- [ ] Tests first: nine criteria are nine rows, and every word of a criterion is there after "+N more" is opened; a text with no such sections is drawn whole; a decision still opens on its source and folds nothing; "Approved" only from a `GATE_RESOLVED` of this attempt.
- [ ] S1 to S5, P1 to P5.

### Task 3 (pull request 1): Build and Review

**Files:** `BuildRuns.tsx`, `runGroups.ts`, `StepRows.tsx`, `Runs.tsx` (`shortRunId`), `ReviewFindings.tsx`, `FindingRows.tsx`, `RoundRows.tsx`, `ReviewFixRounds.tsx`, `roundWords.ts`.

- [ ] Tests first: `shortRunId('work-3e5033c9-8ab4-488b-9e7a-d28aad15ec79:1')` is `3e5033c9` and a second try of a run can be told from the first; "Passed" needs a passed plan step; the group costs still add up to the total; the three numbers of the rounds come from the rounds.
- [ ] B1 to B7, R1 to R6.

### Task 4 (pull request 2): Deliver

**Files:** server `WorkPullRequestWatch.java`, `WorkPullRequestStates.java`, `PullRequestLander.LandState`, the GitHub adapter, new migration (next free number: title, encrypted, and the time of the merge); UI `PullRequestCard.tsx`, `PushList.tsx`, `pushes.ts`.

- [x] Tests first: a completed item with a pull request and no row is read once, at most 5 in a pass, and never again after a good answer; a refused read is not repeated every 2 minutes; the read changes no item; an encrypted title that cannot be opened leaves the number; the bar adds up to the total.
- [x] D1 to D7. An older server with no title shows "Pull request #697".

### The gate of each pull request

- [ ] Side-by-side pictures for each step, for both items, in dark at 1920 px; the page alone in light and at 420 px.
- [ ] Walk through every row of the table with the pictures open. A row is done only when the picture shows it.
- [ ] A fresh reviewer gets only the pictures and the table, and lists what differs.
- [ ] CI green, mole approves.
- [ ] **The operator gets the side-by-side pictures and says yes. No merge before that.**
- [ ] After the release: the same comparison with the pages on the deployment, read only.

## Review Focus

- An item with no specification sections, no plan, no rounds or no pull request: no empty panel and no zero that nobody counted.
- A failed or stopped item: the status panel shows its colour and every action.
- A long title, a long branch name and 420 px: nothing runs out of its panel.
- A live update while a panel is open: it stays open.
- An older server without the new fields: the page works.
