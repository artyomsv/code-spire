# Decide where the plan is

Status: approved by the operator on 2026-12-30.

## Why

"Review the plan decision" is in three places: a row of the Work items table, the "Needs you" box above it, and the
work item page. All three open the old right-side panel. On the work item page the plan is already on the screen, so the
panel shows it a second time, in an older look.

## Goals

- On the work item page a person decides on the page. No panel or dialog opens.
- On the list a person on a desktop chooses: decide in a centered dialog, or open the page.
- On a narrow window the list always opens the page.
- The plan looks the same everywhere: the step list with one step open beside it.

Not goals: a change to the decisions, their requests or the server; the Prepare, Raise limits and Past decisions panels.

Must not happen: an approval of another text than the one on the screen; a note that a live update deletes; a fact or a
warning of the old panel that is lost.

## Approaches for the list

| Approach | Trade-off |
|---|---|
| 1. Open the page only | One place to decide; the person leaves the list |
| 2. Two buttons: dialog and page | The person can stay on the list; one more button in each row, and a long plan has less room |

**Selected by the operator:** 2 on a desktop. A narrow window gets the page only.

## Design

**All five decisions move**: specification, plan, failed checks, refused push and land. The old decision panel is removed.

**Work item page.** The box "Your decision is needed" holds the decision. It replaces the "Review the … decision" button.

```
[person] Your decision is needed              $1.04 | 0 of 15
One build starts. It stops at $20.000 or after 6 hours.
The plan may use up to 15 builds. Repairs have their own limit.
Opened Dec 29, 23:39 · expires in 24 h
Decision note [____________________________________________]
[Approve] [Revise with a note] [Reject]      0 of 3 revisions used
> Answer on the ticket          > Stop this work item
```

- The texts stay in their step below the box. The checks, the refused paths and what land will do are in the box.
- While another step is open, the box shows "Show the plan" in place of Approve. Reject stays.
- The note is kept through a live update and through a change of the open step.

**List, window wider than 900 px.** A row and the "Needs you" box show two buttons for an open decision:

- "Review the plan decision" opens the dialog.
- "Open the plan" opens the page on that step (`/work-items/<id>?step=plan`).

**Dialog.** It is centered, up to 1100 px wide. The plan scrolls. The limits, the note and the buttons stay below
it, and scroll apart from it in a window that is not high enough for them. "Open the plan" is in its head too. A small decision, for example a failed check, gets a smaller dialog.

**List, 900 px or less.** There is one button, "Review the plan decision", and it opens the page. A saved address with
`?decide=<id>` opens the page there too. A saved address of the page with `?decide=1` opens the decision's step.

**The stored text.** An approval binds the stored text, and Markdown can drop marks such as `**`. While a decision is
open, "Done when", "Instructions" and the specification open on the stored text, with "Show formatted" beside it.
"You must do this" stays in plain text. This is so on the page and in the dialog.

**What changes in the old rule.** The old panel showed each plan step in full, so that no text was folded away. The new
view shows one step at a time. A person can approve and not open each step. The step list names every step, and the
warnings (protected paths, no retry left) and "You must do this" are always in full.

**Safety that stays.** Approve waits until the text on the screen has the digest that the decision binds. A changed or
replaced decision offers no answer until the person opens the new one. A repeated answer keeps its key. Revise and Accept
unverified need a note. Only an administrator can answer.

## Left to the builder

File layout, exact widths and spacing. The page and the dialog share one set of decision parts, so the rules above exist once.

## Success check

- Tests cover: no dialog on the page, both list buttons, the narrow window, the old addresses, Approve hidden while
  another step is open, the note kept through a live update, and each of the five decisions.
- CI passes.
- The operator sees pictures of the page, the dialog and the narrow window, and says yes, before the merge.
