# The work item page: one step at a time

Status: approved by the operator on 2026-12-28. Built in three pull requests. Operator choices of 2026-12-27/28, made on mocks
with the real data of the work item for artyomsv/code-spire#693.

## Why

The operator cannot follow the page of a long work item. Everything is open at once. The specification is raw Markdown
in a small scroll box, the plan and the summaries are walls of text, a run is a link that says nothing, and 69 findings
and 17 repair rounds fill many screens.

Some facts on the page are also wrong or too weak:

- "Draft pull request", although the pull request is ready for review: the value is the one from the first delivery.
- "one step" for a plan of six steps (`Prepared` in `WorkItemSteps.tsx` writes it for every plan).
- "sent" for every run: that is the state of the dispatch, not of the run.
- "Skipped: no check commands are set" once for each build, 18 times for this item.

## Goals

- A person sees in five seconds: where the item is, what it waits for, and what they must do.
- One step is open. The others are one click away.
- Specification and plan read like documents, in full, with no inner scroll box.

Not goals: a new Verify step (later, by the operator), any change of what the factory does or decides, other pages.

A failure even if it works: a decision or an action that is hidden behind a step that is not open.

## What the operator chose

| Part | Choice |
|---|---|
| Page | C: the eight steps across the top, one open below |
| Specification | B: outcome first, the other sections open and close; ready for diagrams and images |
| Plan | B: steps at the left, detail at the right; ready for diagrams and images |
| Build | A: table of runs, then what the agent decided for each step |
| Deliver | B and C together: the pull request card, then the push history |
| Review findings | A: by severity |
| Review repair rounds | A: table |

Picked up keeps its content. Verify keeps its content, and the repeated "Skipped" lines become one line with a count.

## Approaches

1. **Rework the present components, step by step (chosen).** The reads, live updates, actions and dialogs stay as they
   are. Only what draws them changes. Each part can be reviewed alone.
2. A new page beside the old one, behind a switch. Both pages must then follow each change of the factory, and the
   tests exist twice. Not worth it for one screen.
3. Styles only. It cannot repair the wrong facts or show the status of a run.

## The page

From top to bottom:

1. Heading: ticket title, key, repository, profile, updated. Links to the ticket and the pull request, and Refresh.
2. Step row: eight buttons with a number or a mark, and the name. The colours and rules stay those of `workJourney.ts`.
3. Status box: why the item stands here, the total cost, repairs used, and **every action a person can take now**. It is
   outside the steps, so it is visible whichever step is open.
4. The open step.
5. Policy and limits, Ticket, Full history: closed, as today. Run history goes, because the Build table replaces it.

Rules:

- The address names the open step (`?step=plan`), so a link opens the same step. With no name, the active step is open
  and the page follows the item when it moves on. After a person chose a step, a live update never changes it.
- `useDetail` writes the whole query string when it opens or closes a panel. It must keep `step`.
- A step that has not started can be opened. It says who decides it.
- On a narrow screen the step row scrolls sideways and the plan's step list goes above its detail.
- The step row works with the keyboard and names the open and the active step for assistive technology.

## Specification and plan texts

One new component draws both, `FactoryDocument`. The texts are model output from a ticket anyone could write, and today
they are deliberately shown raw. The new component draws Markdown and keeps that protection:

- raw HTML is never drawn (`react-markdown` without `rehype-raw`, as in `MessageText`);
- links open http and https only, in a new tab;
- **no image is loaded from the internet.** An address in the text could tell a stranger that it was opened. An image is
  shown as its name and a link;
- "Show source" gives the exact stored text, because an approval binds the digest of that text.

Specification: the Outcome section first, then open questions, then each other section as a row that opens. The sections
come from the headings. A text without the expected headings is shown whole; nothing is ever dropped.

Plan: the detail has three tabs, Done when, Instructions and Build result. A long instruction with no list of its own is
shown as one point for each sentence. The words do not change. What a person must do is one box below.

**The decision panel opens on the stored text** (changed 2026-12-28, before the first release). Markdown takes `*`, `_` and `\`
for marks: `src/**/*.ts` was drawn without its stars. "Show formatted" draws the text.

**In the decision panel every section is open**, so nobody approves a text that was folded away. There the plan shows
its steps one below the other, each in full.

### Diagrams and images

Ready now: text keeps a readable width, and a block can use the full width. A code block marked `mermaid` gets this wide
frame and shows its source.

Later, each as its own change, and with no new layout: draw `mermaid` blocks in the browser (loaded only when a text has
one, in its strict mode), and show images that Spire itself stores and serves. The factory writes neither today.

## Build

A table with run ID (a link), type, what it was for, status, started, time and cost. Groups: plan steps (open), repairs
after review, specification and plan, earlier attempts. Each group shows its count and cost, so the groups add up to the
total. A run with no recorded end shows "—" for the time, and an unknown price stays unknown.

Below: one row for each plan step. It opens to Not as planned, Decided and Rejected.

Server: `WorkItemCostReader.Run` gains `status`, `generation`, `startedAt`, `endedAt` and `failureCause`, all from
`factory_run`, which the query reads already. A plan step's row gains the run that built it. The words for a status and a
cause are the ones the Runs page uses.

## Deliver

The card: state (open, draft, merged, closed), number, branches, conflict, size, commits, opened, and checks. Below it:
the newest three pushes with what each one was and how its CI ended, and the older ones behind "Show earlier pushes".
The pushes come from the build steps and the repair rounds, so they need no new read.

Server: `WorkPullRequestWatch` already reads the pull request every 2 minutes and drops the answer. It will store it:

- `PullRequestLander.LandState` gains size, commits and the opened time. GitHub sends them in the answer that is read
  now, so there is **no new GitHub request**. Another forge leaves them empty, and the page then leaves them out.
- A new table with one row for each item and pull request (next free migration number). It holds no title and no text.
- The change notice is sent only when a fact changed, not for a new read time, or every open page would read again every
  2 minutes. `WorkItemChangeCoverageTest` needs its entry.
- The page says when the facts were read. The watch does not read a stopped or completed item, nor one whose repair is
  being built, so the facts can be old. Before the first read the page shows the number and the link only, and never
  "Draft" from the first delivery.
- Display only. Land and every other decision still read the forge themselves.

## Review

Findings: two numbers first (block approval, do not block). Then Blocks approval (open), and Suggestions and Nits
(closed). One line for each finding: severity, the text cut to one line, file and line. It opens to the full text and the
link to its comment. A group shows 8 and then "Show more". Closed and not posted findings stay in their own groups. What
is open and what blocks still comes from the server alone.

Repair rounds: a table, newest first, with round, what it had to fix, result, commit, time, cost and run. A row opens to
the reason, the list of targets and what the fixer left. Six rows, then "Show earlier rounds". The note that the fix and
the review use the same model is shown once, not for each round.

## Order of work

Three pull requests, one after the other. Each one leaves a page that works.

1. The page, the status box, Specification, Plan, and the wrong "one step" and repeated "Skipped" lines.
2. Build, Findings and Repair rounds, with the new run facts.
3. Deliver, with the stored pull request facts.

An old server with a new page, and the reverse, must both work: a missing field is shown as "—" or left out.

## How we know it works

- Tests: an action is visible with another step open; a live update keeps a chosen step; a panel keeps `step`; raw HTML,
  a `javascript:` link and an image in a specification do nothing; the decision panel folds nothing; a text without
  headings is whole; the group costs add up; a stored pull request changes from draft to ready and sends one notice; the
  same facts read again send none.
- CI is green on each pull request.
- A live look on the local dev stack before each merge, at a wide and a narrow window.

## Left to the builder

Names and file cuts, exact spacing (the mocks and `index.css` guide it), and the text of the short summaries.
