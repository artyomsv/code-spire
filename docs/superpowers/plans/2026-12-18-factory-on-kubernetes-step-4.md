# The factory on Kubernetes, step 4: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** a work item's first build runs on a Kubernetes run worker: it ends at a checkpoint, is parked with no pod and no
Secret, and a permit that any worker gets later publishes it.

**Architecture:** the Kubernetes arm becomes a `PublicationRuntime`. A held unit is a step 2 pushing unit whose late publisher is
a gate (`spire-publish-held --agent-ended`, pod G). The launcher then calls the new port step `park`. `publishHeld` makes pod B
from the stored unit spec and the anchor it reads. A retention sweep on both arms deletes work that can no longer be published.

**Tech stack:** Java 25, fabric8, JGit, Quarkus, Flyway, Helm, kind in CI.

**Spec:** docs/superpowers/specs/2026-12-18-factory-on-kubernetes-step-4-design.md

## Global constraints

- No build, test or linter on this host. Push to the pull request into `feat/factory-on-k8s` and read CI. A red test is seen in the
  mutation commit of task 8, not per step.
- Java class and test class at most 300 lines, method at most 30, at most 3 parameters, no boolean mode parameter. A file already
  over the limit does not grow: `RunLauncher` (305), `WorkRunWorker` (331), `OrphanWatchdog` (341). `KubernetesRunRuntime` is at
  300 and `UnitStart` at 299.
- Core modules name no arm (`CoreIsProviderNeutralTest`).
- Reviews, drafts and `/fix` on Kubernetes do not change. On Docker only the retention changes.
- Values: annotations `dev.codespire/publication-hold` and `dev.codespire/publication-permit` on the anchor; label
  `dev.codespire/publication-hold: "true"` on the claim; pod `unit-<d>-gate`, policy `unit-<d>-gate-policy`; retention
  `spire.run.held-retention` (`SPIRE_RUN_HELD_RETENTION`, `7d`, `0` keeps for ever), sweep every 10 minutes, 20 rows; quota 12
  claims and `24Gi`; refusal `kubernetes_cannot_continue_a_build`.
- Documents change in the same commit as the behaviour they describe. One changelog fragment.

## Review focus

1. A watchdog sweep, a cancel of another run or a worker restart makes a parked build unpublishable → tasks 4 and 5.
2. A permit is published twice, or tried again after a publisher pod whose end is not known → task 5.
3. The gate pushes, or a build is reported ready from a gate that did not end cleanly → tasks 1 and 2.
4. A Secret or a pod stays while the build is called parked → task 4.
5. The retention sweep deletes work that a build in progress starts from, or marks released a unit it never saw → task 6.

---

### Task 1: `spire-publish-held --agent-ended`

**Files:** modify `spire-publisher/.../HeldPublisherMain.java`, `PublisherMain.java`; create `EndedGate.java`, test `EndedGateTest.java`.

**Produces:** the argument `--agent-ended` of `spire-publish-held`. `static boolean EndedGate.gate(Path handoff, PublishCycle cycle,
OutcomeWriter outcome)`: refuses a handoff that is not a directory, gates each bundle in order with `handle`, then `reportEmpty`,
the step summary and `finish`. It never calls `handleAll`.

- [ ] Tests, against a local bare repository: two bundles and no `DONE` print a checkpoint at the second head and no `pushed`
  line, and the remote branch does not exist; the same with `DONE`; a protected path in the second bundle is refused; an empty
  handoff with `SPIRE_EMPTY_ALLOWED` prints the empty checkpoint; no handoff directory fails with `PUBLISHER_FAILED`; any other
  argument exits 2.
- [ ] Implement. Without the argument nothing changes. Commit.

### Task 2: the port, the launcher and the worker

**Files:** modify `spire-runtime/.../PublicationRuntime.java`, `RunRuntime.java`, `LaneWork.java`; modify
`spire-run-worker/.../LatePublish.java`, `PublisherOutcome.java`, `UnitRelease.java`, `RunLauncher.java`, `WorkRunWorker.java`,
`RunControlListener.java`, `RunAckBudget.java`, `application.yml`; create `HeldBuildObserver.java` (moved out of
`WorkRunWorker`), `HeldLaneWork.java`; tests `LatePublishHeldTest`, `HeldParkTest`, `HeldLaneWorkTest`, `CancelWhileCreatingTest`,
`RunAckBudgetControlTest`.

**Produces:**
- `default void PublicationRuntime.park(RunHandle handle)` (empty).
- `default boolean RunRuntime.cancelsWhileCreating(RunHandle handle)` (true); `PublicationRuntime` overrides the default with
  `publicationHeld(handle)`.
- `LaneWork.CONTINUED_BUILD`: a held build that starts from another run, or works on a branch that was delivered (a later plan
  step, a retried build, a land fix). `HeldLaneWork.of(ExecuteWorkRun)` answers it when `startFromRunId` or `mergedBaseTip` is
  set or the branch exists; else `HELD_BUILD`.
- `PublisherOutcome.gateAnswered()`: a checkpoint line, a refusal or a terminal failure was read.
- `LatePublish` is late for a held wrapper on an arm with a publish window. For it, an `ENDED` gate must have answered; `shaped`
  never makes `SALVAGE_FAILED`: a gate that did not end cleanly turns a ready or finished result into `PUBLISHER_FAILED` with
  the reason and the usage.
- `UnitRelease.settle(Ending, RunResult)`: destroy, park or stop-and-keep. A park that throws makes the result
  `PUBLISHER_FAILED` "the held build could not be parked", with the usage.
- `HeldBuildObserver.mayPublish()` is false for a cancelled or revoked build.
- `RunAckBudget.verifyPublication(Duration window, Duration controlMaxAge)`: on an arm that holds builds and publishes late,
  the control channel's record age is at least the window plus the allowance. The shipped age rises to fit the defaults.

- [ ] Tests with fakes: a held build on a late arm reads the gate's lines and becomes `RunWorkReady`; no `attach(PUBLISHER)`;
  the order salvage, records, publish, park; a gate with no checkpoint, a gate not started and a gate unread are each
  `PUBLISHER_FAILED`, never `SALVAGE_FAILED`; a checkpoint from a gate that was killed is not ready; a cancelled build makes no
  gate; a failed park fails the build and keeps the usage; Docker's fake (window zero) is unchanged; a cancel during a
  review's create on a `PublicationRuntime` arm that answers true cancels the unit; each `HeldLaneWork` case; the control
  check with the cluster arm's defaults, and one second short.
- [ ] Implement, and commit.

### Task 3: a held unit is created, found and removed

**Files:** modify `UnitRefusals`, `UnitAnchor`, `UnitNames`, `HandoffStore`, `DiskHandoff`, `UnitSecrets`, `UnitPod`,
`UnitTeardown`, `KubernetesRunRuntime` (now `implements PublicationRuntime`); create `UnitCreate` (the object creation moved
out of the runtime), `HeldUnits`; tests `HeldUnitTest`, additions in new files beside `UnitRefusalsTest` and `PushingUnitTest`.

**Produces:** `UnitRefusals.writesToTheClaim(spec)` (replaces `pushes`; `spire-publish` or `spire-publish-held`) and
`UnitRefusals.isHeld(spec)`; `UnitAnchor.create(spec, PublicationKey)`, `UnitAnchor.read(runId)`, `UnitAnchor.holdOf(anchor)`;
`HeldUnits.requireHeld(handle, binding)`; `createHeld`, `publicationHeld`, `destroyHeld`, `verifyHeld` (could not run),
`removeVerify` (nothing), `cancelsWhileCreating` (true), `refusalOf(CONTINUED_BUILD)`.

- [ ] Tests: `create` refuses a held publisher and `createHeld` any other; the anchor carries the binding and the claim the
  label; a held unit has the claim, no publisher Secret, no sidecar, the strict drop of the clone's Secret and may have a web
  pod; a failed `createHeld` leaves nothing; `publicationHeld` is true for a damaged mark and false with no anchor; `destroy`
  refuses a held unit and `destroyHeld` with another binding refuses; `destroyHeld` removes the claim; `HELD_BUILD` is
  accepted and `CONTINUED_BUILD` refused by name.
- [ ] Implement, and commit.

### Task 4: the gate and park

**Files:** create `LatePublisher` (the three kinds: `PUSH`, `GATE`, `PERMITTED`, each with its pod, policy, role and arguments),
`LatePod` (create, await, read and withdraw one such pod, moved out of `PublishStep`); modify `PublishStep`, `PublisherPod`,
`UnitPolicies`, `UnitStart` (`awaitPublisher(String podName)`), `FinishedLog`, `UnitTeardown` (`park`, the gate in every
delete), `HeldUnits`, `KubernetesRunRuntime`; tests `GatePodTest`, `ParkTest`, additions beside `PublishStepTest`, `CancelTest`.

**Produces:** `PublishStep.publish` makes pod G for a held unit; `UnitTeardown.park(runId)`: every Secret by name, then every pod
and policy with the unit's label until none is listed, within 60 s, else it throws with their names.

- [ ] Tests: pod G's name, role, command `spire-publish-held --agent-ended`, read-only handoff, seal first; its Secret is made
  after pod U ended and deleted at its end; a cancel mark makes no gate; a cancel deletes pod G and its Secret; park leaves the
  anchor and the claim only; park throws when a Secret delete is refused or a pod stays; `AbandonedPublisher` answers "beside"
  for a unit with only a gate.
- [ ] Implement, and commit.

### Task 5: the permitted publisher

**Files:** create `HeldPublication` (the permit mark and the publication), `PublicationEnds` (pure: `PublishEnd` to
`Finalization` and the line the worker reads); modify `UnitAnchor` (`markPermit`, `clearPermit`, `permitOf`), `UnitTeardown.cancel`,
`UnitStartFailure` (`claimUnusable(pod)`), `HeldUnits`, `KubernetesRunRuntime`; tests `HeldPublicationTest`, `PublicationEndsTest`,
`HeldCancelTest`.

**Produces:** `publishHeld`. It never reads the cancel mark. Order: `requireHeld`; the anchor's permit; `mayStart`; the claim is
listed and not `Lost`; the mark; policy, Secret, pod B; `mayStart` again; await; read. Ends: not started and withdrawn →
`Finalization.faulted`, mark cleared; the claim gone, lost or unschedulable for its volume → a `failed` line `HANDOFF_LOST` and
`salvaged`; ended and read → its lines and `salvaged`; gone with the mark, or unread → a `failed` line `PUBLICATION_UNKNOWN` and
`salvaged`; a false `mayStart` → the line `PUBLICATION_CANCELLED` and `faulted`. A cancel of a unit whose anchor carries a permit
leaves pod B and its Secret.

- [ ] Tests: a context built from the spec and the anchor read, with nothing held in memory; the mark is written before the pod; a
  repeated permit observes the pod and makes none; another permit id is refused; each end of the table; a revoke between the
  two reads withdraws pod B; a cancel mark on the anchor does not stop a publication; a watchdog cancel while pod B works leaves
  it; only the publisher's Secret is made.
- [ ] Implement, and commit.

### Task 6: work that can no longer be published

**Files:** create `spire-run-worker/src/main/resources/db/migration/V6__held_release.sql`, `HeldRetention.java`, test
`HeldRetentionTest`, `WorkRunStoreRetentionIT`; modify `WorkRunStore`, `WorkRunWorker` (`releaseRetired`), `application.yml`.

**Produces:** columns `released_at`, `start_from_run_id`, `release_checked_at` on `runworker.work_run`;
`WorkRunStore.releasable(Duration retention)` (at most 20: `finished`, not `release_pending`, no `released_at`, older than the
retention, no `building` row starts from it; least recently checked first, and each returned row is stamped checked);
`released(runId)` also sets `released_at`; `HeldRetention.sweep()` every 10 minutes. A row is marked released only after
`destroyHeld` ran on a unit this worker found; a unit it cannot find is skipped.

- [ ] Tests: older and younger than the retention; a `ready` row; retention `0`; a row a `building` row starts from; a unit this
  worker cannot see is not marked and does not starve later rows; `releaseRetired` with no unit marks nothing; a failed
  `destroyHeld` marks nothing; the stored unit spec round trip with `web`, `fetchHosts` and `inputs`.
- [ ] Implement, and commit.

### Task 7: the chart and the cluster test

**Files:** modify `deploy/helm/spire/values.yaml`, `templates/run-worker.yaml`, `tests/render.sh`, the rendered manifests; create
`HeldBuildIT` (`@Tag("kind")`).

- [ ] The cluster test, with the chart's Role: a stand-in agent commits; the gate prints the checkpoint; after park the namespace
  holds the anchor and the claim and no pod, Secret or unit policy; a second runtime instance publishes with a permit to the git
  server in the cluster; the same permit again makes no second pod; a false `mayStart` pushes nothing; `destroyHeld` removes the
  claim.
- [ ] The quota values, the retention variable, the render check. Commit.

### Task 8: documents, CI, review, mutations

- [ ] ADR-052 amendment, RUN-TOPOLOGY, SECURITY, deploy/README.md (the quota rule, network storage, the retention), HISTORY with
  Upgrading, UNVERIFIED, CLAUDE.md, ROADMAP, the architecture sheets that count migrations or draw the unit, the changelog fragment.
- [ ] A fresh whole-branch review, then the pull request. Every job green, and the new cluster test seen as run.
- [ ] One commit that breaks: the gate's refusal to push, the clean-end rule for ready, park's check, the permit mark before the
  pod, the repeated permit's "no second pod", the cancel that spares pod B, `destroy`'s refusal, the sweep's "found" rule and its
  "starts from" rule. Each turns a test red; revert.

### Task 9: the live proof

- [ ] The design's "Live proof". Record it in `docs/factory/M5-K8S-HELD-ACCEPTANCE.md`.
