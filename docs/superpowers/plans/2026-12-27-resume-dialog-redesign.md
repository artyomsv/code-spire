# Resume dialog redesign Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Show the three resume options as a comparable table on a wide screen and as a short list that opens on a phone.

**Architecture:** The server adds short structured facts (`effects`) beside each option's sentence. The dialog keeps its
state machine (preview, selection, confirmation, submit) and renders the facts through one of two layouts.

**Tech Stack:** Java 25 / Quarkus, React, TypeScript, vitest, plain CSS in `spire-ui/src/index.css`, lucide-react.

**Spec:** docs/superpowers/specs/2026-12-27-resume-dialog-redesign-design.md

## Global Constraints

- Table from 900 px; list below; full screen at 560 px or less. Dialog at most 980 px wide.
- Only one layout is in the page at a time. The selection and the note survive a layout change.
- Nothing is preselected. A blocked option cannot be selected and always shows all its reasons.
- `consequence` and `costNote` stay on the wire. No local builds: CI runs the suites.
- Option names stay the server's `label` ("Go back to the plan decision"), because other screens and docs use them.

## Review Focus

- The window crosses 900 px after a person typed a note: selection and note stay (Task 2 test).
- An answer without `effects` (older server): the sentence is shown (Task 2 test).
- All three options blocked: every reason is readable, the button stays off (existing reserved-restart test).
- No pull request yet: no link and no "null" in the text (Task 2, build preview).
- A 40-character commit or a long branch on a 393 px screen: it wraps (`overflow-wrap`, checked by eye).

### Task 1: Structured facts from the server

**Files:** create `ResumeEffects.java`, test `ResumeEffectsTest.java`; modify `ResumeOptions.java`,
`WorkResumePreview.java`, `WorkResumeResourceTest.java` (all in `dev.codespire.orchestrator.work`); `docs/CONTRACT.md`.

**Produces:** `Option.effects: [{aspect: PLAN|STEPS|PULL_REQUEST|NEXT, kind: KEEP|REMOVE|NEXT, text}]`, always four, one per
aspect in that order; `Preview.repairs: {spent, maximum}`.

- [x] Test: each option gives the four aspects once; Start over removes the plan, Go back keeps it; a pull request is
  NONE / OPEN / CLOSED; land never says that Continue merges; a fix names its kind.
- [x] Implement `ResumeEffects.continued(boolean delivered, String next)`, `fixed(String kind)`,
  `restarted(Choice choice, PullRequest state)`, `next(String phase, boolean decides, boolean needsReview)`.
- [x] Assert `effects` and `repairs` in the JSON of `WorkResumeResourceTest`.

### Task 2: The dialog

**Files:** create `hooks/useMediaQuery.ts`, `components/work-items/ResumeFacts.tsx` (header, notices, details, effect
list, builds text) and `ResumeChoices.tsx` (table, list); modify `ResumeDialog.tsx`, `resumeApi.ts`, `index.css`, the test
data and the tests that open the dialog; add `changelog.d/changed-resume-dialog.md`.

**Consumes:** the Task 1 fields, both optional in TypeScript.

- [x] Tests: the table shows every fact and reason with no selection; the list opens one option with the note; the
  layout change keeps both; the fallback sentence; the main button is named after the option.
- [x] Implement, then compare with the mockups at 1440 px and 393 px in a browser.
- [ ] Commit, push, open the pull request, read CI.
