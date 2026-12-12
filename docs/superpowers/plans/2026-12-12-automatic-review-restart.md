# Automatic restart of failed reviews — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A review that failed for a cause that can go away starts again by itself, and the operator sets both restart
switches, the interval, the window and the maximum in Settings → General.

**Architecture:** `ResultSaga`'s terminal failure path writes one `review_restart` row per failed round. A sweep claims
due rows and, under the review's round lock, asks the aggregate for a new round (`RestartReview`), reusing the skipped
revival's gates, claim clearing and header. The skipped recheck reads the same settings instead of constants.

**Tech Stack:** Java 25, Quarkus 3.38, PostgreSQL (Flyway), React + React Query (spire-ui), Vitest.

**Spec:** `docs/superpowers/specs/2026-12-12-automatic-review-restart-design.md`

## Global Constraints

- Defaults: skipped on, failed on, 15 minutes, 24 hours, 3 restarts. Ranges: 5 to 1440 minutes, 1 to 168 hours, 1 to 10
  restarts; the interval is never longer than the window.
- One app setting, `review.automatic-restart`, a JSON object, so the five values are saved and read together. No row means
  the defaults. A failed read or a damaged value means "start nothing new", with a WARN.
- Migration V139, additive, LF line endings.
- No local builds, tests or linters: CI runs them. A failing-first run is read in CI only where it is worth a round.
- Java: max 3 parameters, no boolean flag parameters, explicit types, methods under 30 lines. TypeScript: `interface`.
- Commits: no AI attribution; references as `artyomsv/code-spire#539`; no closing keywords.

## Review Focus

1. **A refusal after a scheduled restart.** The restarted round is refused by a cap: no further restart, and the bell does
   not stay silent because of the old round's row. (Tasks 3 and 5)
2. **A failure and a skip in turn.** Fail, restart, red checks, skip, green, revive, fail: the count goes on. (Task 3)
3. **The pull request is merged while a restart waits.** The sweep ends the series and spends nothing. (Task 4)
4. **The settings table cannot be read in a sweep.** A claimed restart is finished; nothing new starts. (Task 4)
5. **A failed write of the restart row.** The review still ends failed and leaves `reviewing`. (Task 3)

---

### Task 1: The settings

**Files:**
- Create: `spire-orchestrator/.../settings/AutomaticRestart.java`, `AutomaticRestartSettings.java`,
  `AutomaticRestartResource.java`
- Test: `AutomaticRestartSettingsTest.java` (plain), `AutomaticRestartResourceTest.java` (Quarkus)

**Interfaces (produces):**
- `record AutomaticRestart(boolean skipped, boolean failed, int intervalMinutes, int windowHours, int maximum)` with
  `DEFAULT`, `Duration interval()`, `Duration window()`, `Optional<String> refusal()`.
- `AutomaticRestartSettings`: `Optional<AutomaticRestart> current()` (empty: start nothing), `AutomaticRestart orDefault()`,
  `boolean damaged()`, `void set(AutomaticRestart)`.
- `GET`/`PUT /api/settings/automatic-restart`, `spire-admin`; the view adds `invalidStoredValue`. A PUT with a missing or
  out-of-range value answers 400 with one sentence.

- [ ] Tests: no row reads `DEFAULT`; a stored value round-trips; a damaged value and `ReadFailed` read empty; each range's
  edges 5/1440, 1/168, 1/10 are accepted and one step outside is refused; interval 120 with window 1 is refused; a viewer
  gets 403.
- [ ] Implement, commit.

### Task 2: The skipped recheck reads the settings

**Files:** Modify `review/checks/ChecksWaitDecision.java` (drop `RECHECK`, `RECHECK_WINDOW`), `ChecksRecheckStore.java`,
`ChecksWaitStore.java` (`finish`), `ChecksWaitResolver.java` (`reconsider`), `ChecksWaitSweep.java`; tests beside them.

**Interfaces (produces):** `ChecksRecheckStore.bringForward(Duration)`; the PUT of task 1 calls it.

- [ ] Tests: switch off, a webhook and a sweep revive nothing and read no forge; switch off, a `reviving` row is still
  finished; settings unreadable, the same; the interval and the window of the settings are the ones used; `bringForward`
  moves a far row nearer and never a near row further.
- [ ] Implement, commit.

### Task 3: Scheduling

**Files:**
- Create: `db/migration/V139__review_restart.sql`; `review/restart/ReviewRestart.java`, `ReviewRestartStore.java`,
  `ReviewRestarts.java`, `RestartableFailure.java`
- Modify: contract `RecordCommand.java`, `ReviewLifecycle.java`; `pipeline/ResultSaga.java`, `AgentResults.java`,
  `AgentFailureReasons.java`, `ReviewRerunService.java`; `review/run/HarnessReviewResults.java`; `docs/CONTRACT.md`

**Interfaces (produces):**
- `RecordCommand.RestartReview(String commit, int round)`, `TRIGGER = "auto-restart"`: accepted only while `FAILED` on that
  commit and round.
- `ReviewRestart(reviewId, head, round, number, since, dueAt, state)`; states `scheduled`, `starting`, `started`, `ended`;
  end reasons `maximum`, `window`, `switched_off`, `cancelled`, `moved_on`.
- `ReviewRestarts.schedule(String reviewId, String commit)` → `Optional<ReviewRestart>` (a live one), `cancel(reviewId)`,
  `forget(reviewId)`.
- `enum FailureOutlook { CAN_GO_AWAY, STAYS }`, decided by `RestartableFailure` (phase or cause) and
  `AgentFailureReasons.outlook(List<FailedAgent>)`; `ResultSaga.onReviewFailed(ReviewFailed, FailureOutlook)`.

- [ ] Tests: the decider accepts and refuses (reviewing, completed, cancelled, other commit, other round); every
  `RunFailureCause` is decided by one table-driven test, plus raw `NO_MODEL_RESPONSE` (yes) and `OUT_OF_MEMORY` (no); each
  phase; each agent reason, mixed and empty; number 1, then 2 after `auto-restart` and after `checks-passed`, 1 after another
  trigger or head; the same round twice is one row; past the maximum and past the window it is ended; a store failure still
  fails the review; a refusal schedules nothing; a Re-run forgets the row.
- [ ] Implement, commit.

### Task 4: Starting

**Files:**
- Create: `review/restart/FailedReviewRestart.java`, `ReviewRestartSweep.java`; `review/checks/AutomaticReviewGate.java`
  (the gates `SkippedRunRevival.refusal` has, shared; each refusal says whether it can change)
- Modify: `SkippedRunRevival.java`, `RevivalHeader.java` (a note, `attempt = 1`), `ReviewStartGate.java` (visibility)

**Interfaces (produces):** `FailedReviewRestart.resume(ReviewRestart, Optional<AutomaticRestart>)`; the sweep runs every
30 s (`spire.review.restart-sweep-interval`).

- [ ] Tests: starts at once and waits for checks; merged and archived end the series; Observe mode, the allowlist and no
  account put it off and keep the number; a push, a Re-run and a stop admit nothing; two resumes admit one round; a crash
  after the acceptance is recovered without a second round, in the start mode fixed at admission; switched off ends the
  scheduled rows; the maximum and the window are read again at the start; unreadable settings finish a claimed row only.
- [ ] Implement, commit, push, open the pull request: the first CI run.

### Task 5: What the operator sees

**Files:** Modify `attention/AttentionQueries.java`, `readmodel/ReviewDetail.java`, `ReviewProjection.java`,
`pipeline/ReviewStopService.java`; UI: create `automaticRestartApi.ts`, `components/AutomaticRestartFields.tsx`; modify
`generalSettingsForm.ts`, `SettingsGeneral.tsx`, `StopReviewButton.tsx`, `render.tsx`, `api.ts`.

- [ ] Tests: no `REVIEW_FAILED` row with a live restart of the current round, one with an ended or an older round's row; the
  detail carries the restart only for a failed review's current round; Stop ends a scheduled restart and answers 409 with
  none; the form loads, refuses, saves and leaves an untouched group alone; the card's three sentences; the button label.
- [ ] Implement, commit, push, read CI.

### Task 6: Documents and proof

- [ ] `docs/DECISIONS.md` (ADR-016, ADR-047), `docs/HISTORY.md` with the upgrade note, `docs/UNVERIFIED.md`,
  `docs/DATA-MODEL.md`, `CLAUDE.md` status line.
- [ ] Mutation-check the guards in CI, then ask for the review (`review: requested`).
- [x] Live proof before the merge, with the operator (2026-12-12, dev stack; `docs/UNVERIFIED.md` says what it covers).
