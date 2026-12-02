# Seat Sign-in Progress and Recovery Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A seat sign-in on Kubernetes never kills the run worker, shows the operator what the backend is doing step by step, and always ends with a named reason (and no leftover unit) when a worker stops, dies or cannot start the unit.

**Architecture:** The run worker acks a sign-in command on receipt and runs it on its own threads. The sign-in runtime reports neutral steps through a callback after the unit exists; the owning worker sends them as a new `HarnessSignInResult.Progress` and repeats the current step as a heartbeat. The orchestrator stores step and heartbeat (V123), fails a row whose owner went quiet as `worker_lost` and sends Cancel; a worker that stops gracefully cancels its units and reports `worker_stopped` itself.

**Tech Stack:** Java 25, Quarkus 3.38.3, SmallRye Kafka, fabric8 (spire-runtime-k8s), docker-java (spire-runtime-docker), PostgreSQL + Flyway, React + React Query (spire-ui).

**Spec:** `docs/superpowers/specs/2026-12-01-m5-signin-progress-recovery-design.md` (Part 2, the review, is binding; section numbers below such as "§3b" point into it).

## Global Constraints

- No local builds, tests or linters (no gradle, npm, helm). Push and read CI (`gh pr checks`, `gh run view --log-failed`).
- Commits: first line ≤ 72 chars, imperative, body ends `Part of #391`. No closing keywords. No AI attribution, no Co-Authored-By.
- Java: 4-space indent, explicit types (no `var`), methods ≤ 30 lines, classes ≤ 300 lines, ≤ 3 parameters, no boolean flag params.
- TypeScript: 2-space indent, `interface` for object shapes.
- No harness or vendor name in `spire-runtime*` main sources or chart templates.
- Never log a secret, the user code's credential result, or the sealed envelope.
- The chart Role does not grow (no `events`, no `patch pods`).
- Wire: the step is a `String`, never an enum (§5e). Migration is `V123`, nullable columns only (§5f).
- Roll order: orchestrator before run worker (§5a).
- Every new guard is mutation-checked in CI (a `MUTATION:` commit that breaks it, exactly the named test fails, then a revert commit), as in slice 5.

## Review Focus

1. Orchestrator restart during a healthy open sign-in must NOT fail it as `worker_lost` (§3b) — Task 5 `HarnessSignInRetriesTest.restartedOrchestratorDoesNotFailAFreshSignIn`.
2. A re-sent Start reaching a non-owner must not refresh a dead owner's heartbeat or move the step back (§3a) — Task 3 `nonOwnerEmitsNothing`.
3. An old worker (no Progress) must keep today's behaviour: PROMPTED alone never arms `worker_lost` (§5b) — Task 5 `promptedWithoutHeartbeatIsNeverWorkerLost`.
4. A Progress applied after Prompted, after a later step, or after a terminal state changes nothing (§3c) — Task 5 `lateProgressDoesNotMoveBack`.
5. A Cancel for a unit this worker does not own removes it on Docker too (§3g) — Task 3 `cancelOfForeignUnitDestroysIt`.

---

### Task 1: Contract — `Progress` result, snapshot roots, null-payload guard

**Files:**
- Modify: `spire-contract/.../event/HarnessSignInResult.java` (add record + `@JsonSubTypes` entry; add `Failed.WORKER_LOST = "worker_lost"`, `Failed.WORKER_STOPPED = "worker_stopped"`)
- Modify: `spire-contract/src/test/.../ContractSchemaSnapshotTest.java` (add `HarnessSignInResult` and `HarnessSignInCommand` to `ROOTS` and `KAFKA_ROOTS`) and its golden file (hand-written to the test's format; CI is the check)
- Modify: `spire-orchestrator/.../factory/HarnessSignInResults.java` (null payload: warn and ack, no switch; exhaustive switch gains `Progress` → `signIns.progress(p)`)
- Modify: `spire-orchestrator/.../factory/HarnessSignIns.java` (add `public void progress(HarnessSignInResult.Progress p)` as a no-op stub that Task 5 fills)
- Test: `spire-contract` JSON round-trip test for `Progress`; `HarnessSignInResultsTest.nullPayloadIsAckedWithoutThrowing`

**Interfaces:**
- Produces: `record Progress(String signInId, String step, Instant at) implements HarnessSignInResult`, type id `"progress"`. Step values (wire strings, defined as constants on `Progress`): `UNIT_CREATED`, `PLACED`, `SEAL_RUNNING`, `SEAL_PASSED`, `TOOL_STARTING`, `WAITING_FOR_CODE`, `COLLECTING`.

- [ ] Step 1: write the round-trip test (serialize `Progress("TEST-1","SEAL_RUNNING",Instant.EPOCH)`, deserialize through `HarnessSignInResultDeserializer`, equal) and `nullPayloadIsAckedWithoutThrowing`.
- [ ] Step 2: implement; add roots and golden entries.
- [ ] Step 3: commit `Add the sign-in progress result to the contract`; push; CI `testFast` green (snapshot test included).

### Task 2: Runtime — step callback and owned start failure

**Files:**
- Create: `spire-runtime/.../SignInStep.java` (enum: `UNIT_CREATED, PLACED, SEAL_RUNNING, SEAL_PASSED, TOOL_STARTING, WAITING_FOR_CODE`)
- Create: `spire-runtime/.../SignInStartFailed.java` (`RuntimeException` with `String reason()`; thrown only after the unit exists)
- Modify: `spire-runtime/.../SignInRuntime.java` (`start(SignInUnitSpec spec, Consumer<String> output, Consumer<SignInStep> steps)`; javadoc: steps and `SignInStartFailed` only after the claim is won)
- Modify: `spire-runtime-k8s/.../KubernetesSignInRuntime.java`, `SignInWatch.java` (report each step once, in order, from the pod read the 500 ms poll already makes — mapping table in §4; after `createPod` returned, every failure becomes `SignInStartFailed` with the existing reason token: image reasons → `image_unavailable`, seal not holding → `policy_not_enforced`, `start_window_spent`, courier restart → `unit_failed`)
- Modify: `spire-runtime-docker/.../DockerSignInRuntime.java` (`UNIT_CREATED` after create, `WAITING_FOR_CODE` after start; a start failure after create is `SignInStartFailed("unit_failed")`; a missing image before create stays a plain exception)
- Test: `SignInWatchTest` (steps in order from scripted pod states; `ErrImagePull` → `SignInStartFailed("image_unavailable")`); `DockerSignInRuntimeIT` step order; the kind `KubernetesSignInRuntimeIT` asserts it saw `SEAL_PASSED` then `WAITING_FOR_CODE`.

**Interfaces:**
- Consumes: none. Produces: `SignInStep`, `SignInStartFailed.reason()`, the 3-arg `start`.

- [ ] Steps: failing tests → implement → commit `Report sign-in steps and owned start failures` → CI green (testFast, testServices, kind job).

### Task 3: Worker — ack on receipt, own threads, recovery

**Files:**
- Modify: `spire-run-worker/.../HarnessSignInWorker.java` (split if it passes 300 lines: e.g. `SignInSession` for one sign-in, `SignInRecovery` for cancel/shutdown/sweep)
- Modify: `spire-run-worker/src/main/resources/application.yml` (`harness-sign-in-commands-in`: `max.poll.records: 1`, `max-queue-size-factor: 1`, `throttled.unprocessed-record-max-age.ms: 300000`)
- Modify: `RunAckBudget.java` and `MessagingChannelsAreDeclaredTest` (the new channel's threshold checked; missing line refuses startup)
- Test: `HarnessSignInWorkerTest` (new cases below)

Behaviour (§2, §3a, §3g, §6a, §6c):
- `onCommand` only submits and returns `message.ack()`; no emit, no runtime call on the handler thread (also in its catch).
- Starts run on virtual threads behind a `Semaphore(4)`; a rejected Start says nothing. Cancels run on their own virtual thread, never behind Starts.
- Steps from the runtime callback are emitted as `Progress` only by the owner (after the claim). A Start that meets `AlreadyClaimed` emits nothing.
- `SignInStartFailed` → emit `Failed(signInId, reason(), …)`.
- Cancel finds the unit with `runtime.find(signInId)`; a unit not in `running` gets `cancel` then `destroy`.
- `@Observes ShutdownEvent`: stop taking Starts; for every owned unit `runtime.cancel`, emit `Failed(WORKER_STOPPED, "the run worker stopped during the sign-in; start again")`; no wait for the delete.
- `destroyAbandonedUnits` gets `delayed = "${spire.harness-sign-in.sweep-delay:2m}"`.

- [ ] Tests (fail first): `handlerAcksBeforeTheSignInEnds`, `cancelDoesNotWaitBehindStarts`, `nonOwnerEmitsNothing`, `ownedStartFailureIsReportedByName`, `cancelOfForeignUnitDestroysIt`, `shutdownCancelsOwnedUnitsAndReportsWorkerStopped`, `RunAckBudget` refuses a missing sign-in threshold.
- [ ] Implement → commit `Ack sign-in commands on receipt and recover units` → CI green.

### Task 4: Worker — heartbeat

**Files:** `HarnessSignInWorker.java` (or the `SignInSession` from Task 3); test `HarnessSignInWorkerTest`.

- A scheduled thread (`@Scheduled every "${spire.harness-sign-in.heartbeat-interval:20s}"`, `SKIP`) re-emits the current step of every owned unit as `Progress` with `at = now`. It never runs in a sign-in's task (§3e). After Prompted the repeated step is `WAITING_FOR_CODE`'s successor: use `Progress.APPROVAL` = `"WAITING_FOR_APPROVAL"` (add the constant in this task to the contract; String, so no wire break).
- [ ] Tests: `heartbeatRepeatsOwnedStepsOnly`, `heartbeatStopsWhenTheUnitEnds`. Commit `Send a heartbeat for each owned sign-in` → CI green.

### Task 5: Orchestrator — store progress, `worker_lost`

**Files:**
- Create: `spire-orchestrator/src/main/resources/db/migration/V123__sign_in_progress.sql` (`ALTER TABLE harness_sign_in ADD COLUMN step text, ADD COLUMN step_at timestamptz, ADD COLUMN heartbeat_at timestamptz;` all nullable)
- Modify: `HarnessSignIns.java` (split if > 300 lines, e.g. `SignInHeartbeats`), `View` gains `step`, `stepAt`, `heartbeatAt`; the REST resource that serves `View`.
- Test: `HarnessSignInRetriesTest` (fixed clock) and the sign-in DB test.

Behaviour (§3b–§3f, §5b):
- `progress(p)`: `UPDATE … SET heartbeat_at = now(), step = ?, step_at = CASE WHEN step IS DISTINCT FROM ? THEN now() ELSE step_at END WHERE id = ? AND state IN ('PENDING','PROMPTED')`, and never moves a step backwards (order = the constant list in Task 1, `WAITING_FOR_APPROVAL` last); touches no other column.
- Worker-lost rule, in the existing 30 s scheduler: a row is lost when `heartbeat_at IS NOT NULL` AND `greatest(heartbeat_at, processStartedAt) < now() - 90s` (`LOST_AFTER = Duration.ofSeconds(90)`). Write `state='FAILED', reason='worker_lost'` with that same guard in the `WHERE`; send Cancel only for rows the update changed.
- `resendUnclaimed` skips rows with a heartbeat younger than `LOST_AFTER`.
- [ ] Tests: `silentOwnerIsWorkerLost`, `restartedOrchestratorDoesNotFailAFreshSignIn`, `promptedWithoutHeartbeatIsNeverWorkerLost`, `lateProgressDoesNotMoveBack`, `progressAfterTerminalChangesNothing`, `heartbeatBetweenReadAndWriteWins`, `cancelSentOnlyForRowsMarkedLost`. Override every new method in the sign-in fakes (CLAUDE.md saga-fake gotcha).
- [ ] Commit `Store sign-in progress and end sign-ins a lost worker held` → CI green (testServices).

### Task 6: UI — step list and reasons

**Files:** `spire-ui/src/api.ts` (`HarnessSignInView` gains `step?: string | null`, `stepAt?: string | null`), `spire-ui/src/.../HarnessSubscriptionSignIn.tsx` (+ its test).

- Replace "This takes a few seconds." with an ordered step list: done steps ticked with their time from `stepAt`, the current one with elapsed time (server times only; the 2 s poll stays). Copy:
  - `UNIT_CREATED` "Sign-in unit created" · `PLACED` "Placed on a node" · `SEAL_RUNNING` "Checking the network lock" · `SEAL_PASSED` "Network lock holds" · `TOOL_STARTING` "Starting the sign-in tool (the node may be downloading its image)" · `WAITING_FOR_CODE` "Waiting for the code" · `WAITING_FOR_APPROVAL` "Waiting for you to approve the code" · `COLLECTING` "Saving the seat"
  - No step yet: "Waiting for a run worker to take the sign-in". Unknown step: show the raw token in a neutral line.
- `REASONS` gain: `worker_lost` "The run worker stopped answering during the sign-in. Start it again.", `worker_stopped` "The run worker stopped during the sign-in. Start it again.", `image_unavailable` "The sign-in image could not be pulled. Check the agent image, then start again.", `policy_not_enforced` "The network lock did not hold, so the sign-in did not start.", `start_window_spent` "The sign-in took too long to start (the image may still be downloading). Start it again."
- A failed sign-in shows its sentence and a "Start again" button.
- [ ] Tests (vitest): one per state above. Commit `Show sign-in steps and recovery reasons` → CI green (UI job).

### Task 7: Docs, mutation checks, PR

- docs/UNVERIFIED.md slice 5 entry: the live first try killed the worker; what this PR proves in CI; what stays against fakes (two workers, 90 s broker outage, shutdown emit, Docker channel failure after 60 s §1).
- docs/HISTORY.md "Upgrading": roll orchestrator first, then run worker; a deploy ends an open sign-in (`worker_stopped`). Same line in deploy/README.md "Signing a Codex seat in on Kubernetes".
- CLAUDE.md slice 5 bullet: one sentence on this fix.
- Mutation checks in CI for: ack-before-work, owner-only progress, start-time floor, guarded `worker_lost` write, monotonic progress write, null-payload guard, the `RunAckBudget` line. One `MUTATION:` commit, read exactly which tests fail, one revert commit.
- Open the PR (normal, not draft), set `review: requested`, delegate the review to the quil code-review pane.

## Live checks (after merge and release, each with the operator's OK)
From §6f: cold start with steps; approval after > 2 min with `/q/health/live` UP throughout; `kubectl delete pod` of the worker → `worker_stopped` at once, unit gone; hard kill → `worker_lost` in 90–120 s; orchestrator restart during a healthy sign-in → it survives; wrong image tag → named failure under a minute; Cancel before the prompt → unit gone; roll order orchestrator first.
