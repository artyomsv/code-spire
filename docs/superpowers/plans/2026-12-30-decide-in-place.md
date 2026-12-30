# Decide in Place Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A person answers a work item decision on the item page, or in a centered dialog on the list, and the old side panel is gone.

**Architecture:** The logic of `DecisionPanel` moves into one hook, `useDecision`. Its content splits into parts that take that hook's result. Two frames use the parts: `DecisionBox` (item page) and `DecisionDialog` (list). The text on the screen and the digest check read the same object.

**Tech Stack:** React, TypeScript, React Query, React Router, Vitest, plain CSS in `src/index.css`.

**Spec:** `docs/superpowers/specs/2026-12-30-decide-in-place-design.md`

## Global Constraints

- UI only. No change in the server, the requests or the wording of an existing warning.
- "Desktop" is `useMediaQuery('(min-width: 901px)')`. In tests every query answers false unless stubbed, so tests are narrow by default.
- Dialog width: up to 1100 px.
- While a decision is open its texts open on the stored text, with "Show formatted" beside it.
- No tests, builds or linters on this PC. CI proves each step: push, then read the checks over REST.
- Files up to 250 lines. `interface` for props. 2 spaces. lucide icons, no emoji.
- Commit text: imperative, no AI attribution, full `owner/repo#N` references.
- Nothing is merged before the operator says yes to the pictures.

All paths below are under `spire-ui/src/components/work-items/` unless they start with `spire-ui/`, `docs/` or `changelog.d/`.

## Review Focus

1. The window gets narrow while the dialog is open: the dialog and its note stay (Task 3).
2. A live update raises the item's revision while a note is written on the page: the note stays (Task 2).
3. The decision is answered elsewhere while the page is open: the answers go away, and a refused answer still shows why (Task 2).
4. The person goes from one waiting item to another: the note does not follow (Task 2).
5. A viewer who is not an administrator opens a waiting item: the plan step says who can read it, and no answer is offered (Task 2).

---

### Task 1: One decision hook, and the plan in its new look

**Files:**
- Create: `useDecision.ts`, `DecisionTexts.tsx`, `DecisionTerms.tsx`, `DecisionAnswers.tsx`
- Modify: `DecisionPanel.tsx` (becomes a thin `SidePanel` frame), `DecisionEvidence.tsx` (its parts move; delete it when empty), `DecisionReplaced.tsx` (content without a frame), `PlanView.tsx`, `PlanSteps.tsx`
- Test: the `DecisionPanel*.test.tsx` files, `PlanSteps.test.tsx`, `PlanView.test.tsx`

**Interfaces — produces:**

```ts
// useDecision.ts
export interface UseDecisionOptions { enabled?: boolean; onDecided: (notice: string) => void }
export function useDecision(itemId: string, options: UseDecisionOptions): Decision;
export type Decision = ReturnType<typeof useDecision>;
// Decision holds: admin, loaded, gate, apart, reading, error, note, setNote, answering, send,
// closed, replacement (Gate | null), reviewReplacement, heading, words, draft, written, evidence, isRefusal, isResult,
// problems (draftChanged, mismatched, orphaned, unreported, waitsForTexts),
// can: { approve, retryOffered, accept, revise }, revisionsUsed,
// textsPhase: JourneyPhase | null   — the step that shows the bound texts; null when Approve needs no text on screen
// decide(approve: boolean), revise(), acceptUnverified()

// Each part: ({ decision }: { decision: Decision })
export function DecisionTexts    // what is bound: the specification, the plan, or the prepared tickets and facts
export function DecisionProblems // the five alerts, word for word as today
export function DecisionFindings // VerifyResult, RefusalEvidence or LandPreview
export function DecisionTerms    // "If you approve", opened and expires
export function DecisionTracker  // <details> "Answer on the ticket" with the CopyField
export function DecisionNote
export function DecisionAnswers  // props: { decision; locked?: boolean; hiddenTexts?: { label: string; show: () => void } }
```

- `textsPhase` is `gate.phase` when `needsTexts || draftPhase`, else null (land and refused push).
- `PlanSteps` and `PlanView` get `isDecision`. `PlanSteps` passes it to each `StepText`. `PlanView` draws `PlanSteps` in place of the full list and keeps the warnings, `OperatorActions isDecision`, internet, image and check lines.

- [ ] **Step 1: Write the tests.** In `PlanSteps.test.tsx`:

```tsx
it('opens a step on its stored text while the plan is being approved', () => {
  render(<PlanSteps steps={[{ id: '1', title: 'TEST-one', instruction: 'Change `src/**/*.ts`.', doneWhen: 'It **works**.' }]} rows={[]} isDecision />);
  expect(screen.getByLabelText('Step 1 done when')).toHaveTextContent('It **works**.');
  fireEvent.click(screen.getByRole('tab', { name: 'Instructions' }));
  expect(screen.getByLabelText('Step 1 instructions')).toHaveTextContent('Change `src/**/*.ts`.');
});
```

In `DecisionPanel.test.tsx`, change "a plan gate shows the steps as evidence" to assert that every step title is listed, step 1 is open, and picking step 2 shows its instruction under the Instructions tab. Do not weaken any other test in these files: they prove that the move kept the rules.

- [ ] **Step 2: Move the logic** into `useDecision` and the content into the parts. `enabled: false` stops both reads in `useDecisionReads`.
- [ ] **Step 3: Commit** `Split the decision panel into a hook and its parts`. Push. Expected: the CI job for `spire-ui` is green.

### Task 2: Decide on the work item page

**Files:**
- Create: `DecisionBox.tsx`, `DecisionBox.test.tsx`
- Modify: `WorkItemDetail.tsx`, `WorkItemSteps.tsx`, `StepEvidence.tsx`, `ItemStatusBox.tsx`, `useItemPanel.ts`, `spire-ui/src/index.css`
- Test: `WorkItemDecisionFeed.test.tsx`, `WorkItemDetail.steps.test.tsx`, `WorkItems.decisions.test.tsx`

**Interfaces:**
- Consumes: Task 1.
- Produces: `DecisionBox({ decision, step, locked }: { decision: Decision; step: OpenStep; locked: boolean })`; `WorkItemSteps` gets `decision?: Decision`.

**Decisions:**
- `Workflow` calls `useDecision` and has `key={item.id}`, so the note outlives a revision and not a change of item. `enabled` is `workflowStatus === 'waiting_approval' && gate?.state === 'OPEN'`.
- The step equal to `decision.textsPhase` draws `DecisionTexts` in place of `DraftArtifact` and `Prepared`. A viewer keeps `DraftArtifact`.
- When `step.open !== decision.textsPhase`, `DecisionAnswers` gets `hiddenTexts`: "Show the plan", "Show the specification", or "Show the <step name> step". It replaces Approve, Retry build, Accept unverified and Revise. Reject and Stop stay.
- `locked` is `useStoppingWorkItem(item.id)`.
- A closed or replaced decision shows its message in the box. A refused answer's error stays when the gate is gone.
- `ItemPanel` loses `'decide'`. The page removes `decide` and `step` from the address `?decide=1`, and so follows the active step.

- [ ] **Step 1: Write the tests** in `DecisionBox.test.tsx`, with `waitingItem`, `openGate`, `showDetail` and a generated plan draft:

```tsx
it('answers on the page and opens no dialog')
  // no button "Review the plan decision"; no role dialog; Approve becomes enabled; click calls approvalsApi.answer once
it('offers Approve only while the plan is on the screen')
  // open step Specification: no Approve, Reject enabled; click "Show the plan": Approve is back
it('keeps the note when a live update raises the revision')
it('starts with an empty note on another item')
it('takes the answers away when the decision is answered elsewhere')
it('says why an answer was refused after its decision closed')
it('offers a viewer no answer')
  // "Only an administrator can answer this decision."
it('replaces the old decision address with the step')
  // showDetail('?decide=1') → step Plan is open, no dialog
it.each(['spec', 'verify', 'land', 'refusal'])('answers a %s decision in the box')
```

  In `WorkItemDecisionFeed.test.tsx` the locked control is now Approve and Reject. In `WorkItems.decisions.test.tsx` the superseded test expects "Retry build" or "Stop" in the box.

- [ ] **Step 2: Build `DecisionBox`** in this order: terms, findings, problems, note, answers with "n of 3 revisions used", then the folds "Answer on the ticket" and "Stop this work item". Style it inside `.status-actions`; the note is full width; its font is 16 px at 560 px or less.
- [ ] **Step 3: Commit** `Answer a decision on the work item page`. Push. Expected: CI green.

### Task 3: Two ways from the list

**Files:**
- Create: `DecisionDialog.tsx`, `NextActionLinks.tsx`, `NextActionLinks.test.tsx`
- Delete: `DecisionPanel.tsx`
- Rename: `DecisionPanel*.test.tsx` to `DecisionDialog*.test.tsx`
- Modify: `workJourney.ts`, `WorkItemTable.tsx`, `WorkItemFilters.tsx`, `WorkItems.tsx`, `spire-ui/src/index.css`
- Test: `workJourney.test.ts`, `WorkItems.decisions.test.tsx`

**Interfaces:**

```ts
export interface NextAction { label: string; to: string; page?: { label: string; to: string } }
// decision: page = { label: 'Open the plan' | 'Open the specification' | 'Open the item', to: '/work-items/<id>?step=<phase>' }
export default function NextActionLinks({ action, ticket }: { action: NextAction; ticket?: string }): ReactNode;
export default function DecisionDialog(props: { itemId: string; title: string | null; onClose: () => void; onDecided: (notice: string) => void }): ReactNode;
```

**Decisions:**
- Desktop: `label → to` and `page.label → page.to`. Narrow, with `page`: one link, `label → page.to`.
- `ticket` is added to each accessible name, as the banner does today.
- The dialog uses `modal-overlay` and `modal tall decision-dialog`, `role="dialog"`, the heading as its name. 1100 px for a decision with texts, 640 px for others. Header: title, ticket line, "Open the plan", close. The body scrolls. The footer holds terms, note and answers. It stays below the body and scrolls by itself when it is higher than half of the window. Focus moves into the dialog on open. An overlay click does not close it.
- `WorkItems` reads the width once when `?decide=` appears. Narrow: `<Navigate replace>` to the page of the item. A later resize changes nothing.

- [ ] **Step 1: Write the tests** (stub `matchMedia` as `ResumeLayouts.test.tsx` does, for `(min-width: 901px)`):

```tsx
it('offers the dialog and the page on a desktop')      // both hrefs, in the row and in the banner
it('offers only the page in a narrow window')          // one link, '/work-items/TEST-item-0?step=plan'
it('opens the page for a decision address in a narrow window')
it('keeps the dialog and its note when the window gets narrow')
it('opens the plan page from the head of the dialog')
```

  Run the existing dialog tests of `WorkItems.decisions.test.tsx` with a desktop width.

- [ ] **Step 2: Build it** and delete the panel.
- [ ] **Step 3: Commit** `Offer a decision dialog and the item page from the list`. Push. Expected: CI green.

### Task 4: Docs, pictures and the operator's yes

**Files:** `spire-ui/docs/WIDGETS.md` (row "A decision someone must answer"), `docs/factory/AUTONOMY.md` and `docs/UNVERIFIED.md` (where they name the panel), `docs/HISTORY.md`, `changelog.d/changed-decide-in-place.md`

- [ ] **Step 1: Changelog fragment**, headline: `Answer a work item decision on its page, or in a dialog on the list`.
- [ ] **Step 2: Update the docs.** In `docs/UNVERIFIED.md` add what no live decision has proven yet.
- [ ] **Step 3: Take pictures** from the Vite dev server with stand-in data marked `TEST-`: the page on Plan, the page on another step, the dialog, the narrow list and the narrow page; dark and light. Compare them with the spec and with the operator's screenshots.
- [ ] **Step 4: Commit** `Describe the new decision screens`. Push. Expected: all CI checks green.
- [ ] **Step 5: Whole-branch review**, then show the operator the pictures and wait for a yes. Do not merge before it.
