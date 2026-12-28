# Resume dialog redesign

Status: approved by the operator on 2026-12-27. Mockups: https://claude.ai/artifact/8cJg51xuFNm6ReRSyfvPDG

## Why

The "Recheck and resume" dialog shows every fact as the same plain line of text, in a narrow and long box.
The operator cannot see what each option keeps, what it removes, or why an option is blocked. The note field is
an unstyled text area.

## Goals

- A person can compare the three options in a few seconds.
- What stays, what goes away and what comes next look different.
- A blocked option says why, next to the option or directly below the options.
- The dialog works on a wide screen and on an iPhone in portrait mode.

Not goals: a change to what Resume does, which options are available, or the resume request.

Must not happen: a fact that the dialog shows today is lost, or a preselected option starts work by accident.

## Approaches

| Approach | Trade-off |
|---|---|
| A. List and detail | Most room for long reasons; the options cannot be compared at a glance |
| B. Side-by-side table | Best comparison; needs about 900 px |
| C. Short list that opens | Works in a narrow window; shows one option at a time |

**Selected by the operator:** B on a wide desktop screen, C on an iPhone in portrait mode.

## Design

**One dialog, two layouts.** The layout changes at a window width of 900 px. From 900 px the dialog is up to 980 px
wide and shows the table, when every option has the short facts. Otherwise it shows the list, and at 560 px or less it fills the screen, with the buttons
fixed at the bottom and space for the iPhone safe areas. Only one layout is in the page at a time, so a screen
reader finds each option once. The selected option and the note live above both layouts, so they stay when a person
turns or resizes the window.

**Header.** Title "Resume this work item", the phase in which it stopped, a link to the pull request, builds used and
repairs used, and a close button.

**Options.** Five facts for each: specification and plan, finished steps, pull request, what comes next, builds
needed. The option names stay as the server sends them ("Go back to the plan decision"), because other screens and the
docs use them. A green check means it stays, a red cross means it goes away, an arrow means it comes next. The icons have
words beside them, so color is never the only sign. Nothing is selected at the start, as today. A blocked option
cannot be selected, and all of its reasons are always visible. In the list, "What it would do" opens its facts.

**Note.** Label "Why are you resuming it?", an example as placeholder, the normal field style. It stays required. On the
list layout it is inside the open option. The font is 16 px on a phone, or iOS zooms the page.

**Footer.** One short hint says what is missing. The main button names the action: Continue, Go back to the plan decision,
Start over. The two restarts are red and still ask for a second confirmation, which uses the same fact list.

**Details.** Branch names, full commits, the generation and the checkpoint run are behind "Branches and commits".

**Special states keep their messages**, as notice boxes: checking, error with Refresh, evidence changed, item changed,
a reserved restart, a land decision, a retried step, too few builds.

## Where the facts come from

Today the server sends one long sentence (`consequence`) for each option. It differs by phase, fix kind and pull
request state. The dashboard must not guess these rules or cut the sentence apart.

`ResumeOptions.Option` gets one more field, `effects`: a list of `{aspect, kind, text}`. `aspect` is `PLAN`, `STEPS`,
`PULL_REQUEST` or `NEXT`; `kind` is `KEEP`, `REMOVE` or `NEXT`. It is made in the same place as `consequence`.
Repairs used becomes a pair of numbers beside `runs`, because today it exists only inside `costNote`.
`consequence` and `costNote` stay for one release, so an older dashboard still works. When `effects` is missing, the
dashboard shows `consequence`.

The preview's binding covers the options, so a dialog that is open during the update asks for a refresh once.

## Tests

- Server: `effects` for each option in the phases build, review and land, with and without a pull request, and for a fix.
- Dashboard: both layouts show every fact and every reason; nothing is selected at the start; a blocked option cannot
  be selected; the option and the note stay when the layout changes; the existing safety tests stay, with new words.
- By eye on the local stack: a wide window and 393 x 852.

CI runs the suites. The pull request needs a changelog fragment and the new fields in `docs/CONTRACT.md`.

## Calls made here, not by the operator

The 900 px limit, the list layout for tablets and small windows, no preselected option, the new words, and the
server field in place of text rules in the dashboard.
