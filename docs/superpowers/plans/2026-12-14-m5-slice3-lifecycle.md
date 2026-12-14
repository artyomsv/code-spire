# M5 Slice 3: Lifecycle under load — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A harness review on Kubernetes ends fast, with the right cause, once, and leaves nothing behind when an
image is missing, a node takes the pod away, the run worker stops, or several reviews run at once.

**Architecture:** The Kubernetes arm learns three things: an image problem fails early, a pod taken away by the
cluster is `SANDBOX_LOST`, and a failed create removes the whole unit. The runtime SPI gains one method, so the
orphan watchdog ends an abandoned unit without waiting for its wall clock. The run worker answers for its open
review runs when it stops, and one answer per run is enforced in `RunRegistry`.

**Tech Stack:** Java 25, Quarkus 3.38.3, fabric8 `kubernetes-client`, JUnit, kind + Calico in GitHub Actions, Helm.

**Spec:** `docs/superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md`, "Slices" row 3: M5-FR-16,
FR-20, FR-21, the failure table, and M5-AC-12, 14, 16, 20, 37. Also read `docs/factory/M5-SLICE2-ACCEPTANCE.md`.

## Global Constraints

- **No builds, tests or linters on the host.** Every "run the test" step is: push, then `gh pr checks <n> --watch`;
  on red, `gh run view <run-id> --log-failed`. Never report a result you did not read in a CI log.
- CI jobs: `fast tests`, `service tests + packaging`, `kubernetes arm` (kind + Calico), `kubernetes arm, no policy`
  (kind + flannel), `manifests.yml` for the chart.
- Tests and code are pushed together. **The mutation check (Task 8) is the proof that a test bites.**
- Explicit types, no `var`; 4-space indent. Class ≤ 300 lines (tests too), method ≤ 30 lines, ≤ 3 parameters, no
  boolean flag parameter. A file already over 300 lines must not grow: `OrphanWatchdog.java` (346),
  `RunLauncher.java` (364), `OrphanWatchdogTest.java` (712). `KubernetesRunRuntime.java` (290) has 10 lines left.
- `spire-runtime` and `spire-runtime-k8s` stay framework-free. No harness or vendor name in their main sources or in
  the chart templates. Standard Kubernetes APIs only.
- No raw fabric8 text leaves the arm (`ApiServerFault`). The chart's Role does not grow.
- Test data uses `TEST-` names and `.example` hosts.
- Commits: imperative, first line ≤ 72 characters, `Part of artyomsv/code-spire#116`. Full issue references only, no
  closing keyword, no mention of AI or tools.
- One pull request, not a draft, branch `feat/m5-slice3-lifecycle`. After each push that answers findings or red CI:
  `node "E:/Projects/Stukans/dotai/shared/skills/pr-review/scripts/pr-review.mjs" request-review --pr <n>`.
- A step marked **[OK]** touches shared state or starts something the operator stopped. It waits for their word.

## Gaps found by reading the code (none reproduced yet)

| | Today | Wanted |
|---|---|---|
| G1 | A missing agent image is named only after 660 s (start 300 + seal 60 + init 300). | Within the start timeout (FR-21). |
| G2 | An evicted pod is `AGENT_FAILED` (exit 137, never restarted) or `SALVAGE_FAILED` with no reason. | `SANDBOX_LOST` with the pod's last known reason. |
| G3 | The watchdog's `salvage` waits out an abandoned agent's whole deadline, in the one sweep thread. | The agent is stopped and the unit removed in the same sweep (AC-12). |
| G4 | A worker that stops says nothing. Its pods run on; the review waits about 15 min. | It stops its review runs and says so at once. |
| G5 | A failed create leaves the anchor and policies. The watchdog then reports the run a **second** time as `SANDBOX_LOST`, a cause that records a charge, for a run that never started. | Nothing is left, and one result per run (AC-14). |
| G6 | A quota refusal reads only "403 (Forbidden)". | It says `quota_exceeded`. |

## Review Focus

1. **A short registry problem:** an `ErrImagePull` that heals inside the limit must not fail the run. → Task 2.
2. **A run that finishes in the same moment the worker stops:** exactly one result, never a success and then a
   failure. → Task 6.
3. **Deletes refused after a failed create** (API server down): the anchor must stay, so the unit can still be found,
   and the watchdog must still not report it again. → Task 4.
4. **An agent that finished well just before its pod was disrupted:** the paid answer is kept. → Task 3.
5. **The broker is gone while the worker stops:** the run is not lost; the lease ages and the watchdog reports it. → Task 6.

## Rulings

- **The new worker does not adopt a running unit.** AC-12 allows "finishes the run **or** reaps it". The command is
  not stored, so adoption would be a new design.
- **On a stop the worker ends its review runs; it does not drain them.** A review can last 30 minutes, longer than
  most clusters let a pod stay. Automatic restart runs the review again (default 15 minutes later). The
  operator chose this on 2026-12-14 over a drain of up to 45 minutes on each deploy.
- **Only review runs are ended on a stop,** on both arms. A Docker build keeps today's path: its checkpoint may be held.
- **The stop is reported as `WORKER_FAILED`,** which automatic restart accepts. It must not be `CANCELLED`, which is
  never restarted.
- **The image limit is 120 s,** capped by the start timeout: about four pull attempts of the kubelet's back-off.
- **A disrupted pod answers `VANISHED`.** It already maps to `SANDBOX_LOST`. A new outcome would add a value that every
  caller treats the same way.
- **Docker keeps its blocking `salvage` in the watchdog** (recorded in `docs/UNVERIFIED.md`, not changed here).

---

### Task 1: Documentation corrections and the pull request

**Files:**
- Modify: `docs/UNVERIFIED.md`, `docs/HISTORY.md` (last entry), `CLAUDE.md`
- Create: this plan (committed here)

- [ ] **Step 1: Correct the records of 2026-12-14**
  - `docs/UNVERIFIED.md`: no text may say that `review: ci-failed` was never applied live. It was, on
    `artyomsv/spire-test#120`.
  - `docs/UNVERIFIED.md`, "Check numbers and the repository filter", and the last `docs/HISTORY.md` entry: live-proven
    on `artyomsv/spire-test#121`. The badge went from 1/5 to 4/5, a red run showed "2", and no number shows until the
    first job ends. Replace the `0/N` to `N/N` wording.
  - `CLAUDE.md`, "Review waits for CI": `ChecksProgress` is live-proven, with the same date and pull request.
- [ ] **Step 2: Commit** `Correct the check badge and label records`, push, and open the pull request
  `M5 slice 3: lifecycle under load` with `Part of artyomsv/code-spire#116`.

---

### Task 2: An image that cannot be pulled fails early (G1, FR-21)

**Files:**
- Create: `spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/ImagePullWait.java`
- Modify: `UnitStart.java` (`awaitProxies`, `awaitAgent`)
- Test: create `ImagePullWaitTest.java`; modify `UnitStartMappingTest.java`, `KubernetesCreateIT.java`

**Interfaces:**
- Consumes: `UnitStartFailure.isImageProblem(Pod)`, `UnitStartFailure.detail(String, Pod, List<String>)`.
- Produces: `ImagePullWait(Duration unitStartTimeout)`; `boolean isOver(Pod pod, long nowNanos)`;
  `static final Duration LIMIT = Duration.ofSeconds(120)`.

- [ ] **Step 1: Write the failing tests**

`ImagePullWaitTest` (pods built with `ContainerStatusBuilder`, time given as nanos, no sleep):

```java
@Test void anInvalidImageNameIsOverAtOnce()             // InvalidImageName at t=0 -> true
@Test void aPullProblemIsOverAfterTheLimit()            // ErrImagePull t=0 -> false; ImagePullBackOff t=120s -> true
@Test void theAlternatingReasonsAreOneProblem()         // ErrImagePull 0, ContainerCreating 60 s, ImagePullBackOff 120 s -> true
@Test void aContainerThatStartedEndsTheProblem()        // ErrImagePull 0, running 60 s, ErrImagePull 121 s -> false
@Test void theLimitIsNeverLongerThanTheStartTimeout()   // start timeout 30 s: over at 30 s
```

`UnitStartMappingTest.anAgentImageThatCannotBePulledFailsBeforeTheAgentsWaitEnds`: the agent waits in
`ImagePullBackOff` (start timeout 2 s, agent wait 4 s). Assert `failed.imageProblem()`, and that the detail starts with
`the image of a container of ` and does not contain `did not start within`.

`KubernetesCreateIT.aMissingAgentImageIsAnImageProblemWithinTheStartTimeout`: agent image
`registry.invalid/test-missing:TEST`. Assert `imageProblem()` and that less than the unit start timeout (180 s) passed.

- [ ] **Step 2: Implement `ImagePullWait`**

One instance for each wait. It stores when **this container** first had an image problem, keyed by container name, and
clears the entry only when that container runs or has ended. `InvalidImageName` is over at once.

- [ ] **Step 3: Call it in both waits**, after `failIfUncreatable(pod)`. When over, throw `failure(pod, "the image of a
  container of " + name + " could not be pulled")`.
- [ ] **Step 4: Push and read CI.** Expected: `fast tests` and `kubernetes arm` green.
- [ ] **Step 5: Commit** `Fail a run early when its image cannot be pulled`

---

### Task 3: A pod the cluster took away is a lost sandbox (G2, AC-37)

**Files:**
- Create: `spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PodDisruption.java`
- Modify: `UnitOutcome.java`, `UnitSalvage.java`, and the `VANISHED` javadoc in
  `spire-runtime/src/main/java/dev/codespire/runtime/Finalization.java`
- Test: create `PodDisruptionTest.java`, `DisruptedSalvageTest.java`; modify `KubernetesRunRuntimeIT.java`

**Interfaces:**
- Produces: `static Optional<String> PodDisruption.reasonOf(Pod pod)`.

- [ ] **Step 1: Write the failing tests**

`PodDisruptionTest`:

```java
@Test void theDisruptionConditionsReasonIsUsed()      // DisruptionTarget=True, reason EvictionByEvictionAPI
@Test void aFalseConditionIsNoDisruption()            // DisruptionTarget=False -> empty
@Test void thePodsOwnReasonIsUsedWithoutACondition()  // status.reason Evicted
@Test void theDeadlineIsNoDisruption()                // status.reason DeadlineExceeded -> empty
@Test void aContainersOwnReasonIsNoDisruption()       // agent OOMKilled, no pod reason -> empty
```

`DisruptedSalvageTest` (with `MockUnits`):

```java
@Test void anEvictedPodWhoseAgentWasKilledIsVanishedWithItsReason()   // Evicted, agent 137
@Test void anEvictedPodWithNoAgentExitIsVanishedWithItsReason()
@Test void anAgentThatHandedOffBeforeTheDisruptionKeepsItsResult()    // Evicted, publisher 0, agent 0 -> salvaged(0, ...)
@Test void aPodDeletedDuringTheWaitKeepsTheReasonItLastShowed()       // condition seen on one poll, then the pod is gone
```

The first, second and fourth assert `Outcome.VANISHED` and a detail that contains the reason.
`SalvageTest.anAgentThatFailedBeforeDoneIsSalvagedWithItsCode` (OOMKilled) stays unchanged and green.

`KubernetesRunRuntimeIT.anAgentPastItsDeadlineOverran`: also assert, before `destroy`, that the unit pod still exists and
that its publisher log can be read (AC-37).

- [ ] **Step 2: Implement.** In `UnitOutcome.of`, the order is: deadline, then disruption when the agent has no exit, a
  non-zero exit, or exit 0 without DONE, then today's rules. `UnitSalvage` keeps the last reason it read and adds
  `; its last known state was <reason>` to the vanished detail. Amend the `VANISHED` javadoc: it also covers a sandbox
  that its platform took away, whose objects may still be listed.
- [ ] **Step 3: Push and read CI.** Expected: green.
- [ ] **Step 4: Commit** `Report a disrupted pod as a lost sandbox`

---

### Task 4: A failed start leaves nothing and is reported once (G5, G6, AC-14)

**Files:**
- Modify: `KubernetesRunRuntime.java` (`stopAfterFailedCreate`), `UnitTeardown.java`, `ApiServerFault.java`
- Modify: `spire-run-worker/src/main/java/dev/codespire/runworker/LaneResults.java`, `RunExecution.java`,
  `RunLeaseKeeper.java`
- Test: create `FailedCreateTest.java`, `ApiServerFaultTest.java` (or extend it when present) in the arm, and
  `FailedStartReportTest.java` in the run worker; modify `UnitStartMappingTest.java`

**Interfaces:**
- Produces: `void UnitTeardown.removeAfterFailedCreate(String runId, RuntimeException failure)`, which replaces the
  call of `stopPods`; `boolean LaneResults.emit(RunResult result)`, true when the broker took the result in full or
  compacted; `boolean RunLeaseKeeper.unitExisted()`.

- [ ] **Step 1: Write the failing tests**

```java
// FailedCreateTest
@Test void aFailedCreateLeavesNoObjectOfTheUnit()                  // units.objectsOf(runId) is empty
@Test void aRefusedDeleteKeepsTheAnchorSoTheUnitCanBeFound()       // pod delete answers 500 -> anchor present, fault suppressed on the failure
@Test void theCreatesOwnFailureIsTheOneThrown()                    // also when the removal fails

// ApiServerFaultTest
@Test void aQuotaRefusalIsNamed()     // 403 Forbidden, message has "exceeded quota: TEST-quota" -> "the API server answered 403 (Forbidden, quota_exceeded)"
@Test void theQuotasOwnTextIsNotCarried()                          // "TEST-quota" is absent

// FailedStartReportTest (a lane with the fakes of RunDispatcherTest, and an OrphanWatchdog on the same claims)
@Test void aRunThatFailedToStartIsNotReportedAgainByTheWatchdog()  // one RunFailed, IMAGE_UNAVAILABLE
@Test void aResultTheBrokerRefusedIsStillReportedByTheWatchdog()   // refuseAll, then the sweep reports SANDBOX_LOST
```

`anAgentThatDoesNotStartInTimeLeavesNoPodButKeepsTheAnchor` becomes
`anAgentThatDoesNotStartInTimeLeavesNothing`: no pod and no anchor.

- [ ] **Step 2: Implement the arm.** `removeAfterFailedCreate` runs today's deletes; when none failed, it calls
  `destroy(runId)`. A failed or late destroy is added to `failure` as suppressed, by code and reason. The interrupt
  handling in `stopAfterFailedCreate` stays.
- [ ] **Step 3: Implement the worker.** After the emit in `RunExecution.run`, when the result was published and
  `!keeper.unitExisted()`, claim `OrphanWatchdog.REAP_SLOT`. A claim that throws is logged with its class name and
  changes nothing else.
- [ ] **Step 4: Push and read CI.** Expected: green, with every existing order assertion of the two dispatcher tests
  unchanged for a run whose unit existed.
- [ ] **Step 5: Commit** `Leave nothing after a failed start and report it once`

---

### Task 5: The watchdog ends an abandoned agent without waiting (G3, AC-12)

**Files:**
- Modify: `spire-runtime/src/main/java/dev/codespire/runtime/RunRuntime.java`, `UnitSalvage.java`,
  `KubernetesRunRuntime.java`, `OrphanWatchdog.java` (one line in `salvage`)
- Test: create `AbandonedUnitTest.java` in the arm and `OrphanWatchdogAbandonedTest.java` in the run worker; modify
  `KubernetesRunRuntimeIT.java`

**Interfaces:**
- Produces, on `RunRuntime`:

```java
/** How an abandoned unit ended. An arm that can stop a running agent here must not wait for its wall clock. */
default Finalization salvageAbandoned(RunHandle handle) {
    return salvage(handle);
}
```

- [ ] **Step 1: Write the failing tests**

```java
// AbandonedUnitTest
@Test void aRunningAbandonedAgentIsStoppedAtOnce()         // VANISHED in < 5 s; no pod and no Secret left; anchor left
@Test void anEndedAbandonedUnitKeepsItsExit()              // same value as salvage(...)
@Test void aMissingPodVanished()
@Test void anUnreadablePodIsFaultedAndNothingIsDeleted()   // 403 on the pod read

// OrphanWatchdogAbandonedTest
@Test void anAbandonedUnitIsReportedOnceAndRemovedInOneSweep()   // SANDBOX_LOST, destroy called, lease released
@Test void oneSlowUnitDoesNotHoldTheNextOne()                    // salvage throws AssertionError; only salvageAbandoned is used

// KubernetesRunRuntimeIT
@Test void anAbandonedRunningUnitIsGoneWithinThirtySeconds()     // salvageAbandoned, then destroy; nothing with the label
```

- [ ] **Step 2: Implement.** The Kubernetes arm reads the pod once. Ended: `UnitOutcome.of`. Missing: vanished. Still
  running: `teardown.cancel`, then `vanished("the agent was still running with no worker and was stopped")`. Put the
  read in `UnitSalvage`, so `KubernetesRunRuntime` grows by at most 8 lines.
- [ ] **Step 3: Push and read CI.** Expected: green.
- [ ] **Step 4: Commit** `End an abandoned agent in the sweep that finds it`

---

### Task 6: A stopping worker answers for its review runs (G4)

**Files:**
- Create: `spire-run-worker/src/main/java/dev/codespire/runworker/ReviewRunShutdown.java`
- Modify: `RunRegistry.java`, `RunExecution.java`, `ReviewRunDispatcher.java`,
  `deploy/helm/spire/templates/run-worker.yaml`, `deploy/helm/spire/tests/render.sh`, the rendered manifests
- Test: create `ReviewRunShutdownTest.java`, `RunRegistryAnswerTest.java`

**Interfaces:**
- Consumes: `RunResultReporter.report(RunResult)`, `WorkspaceLeases.preserve(String)`, `RunRuntime.discoverUnits()`.
- Produces, on `RunRegistry`:

```java
void begin(String runId);            // a review run starts; called inside the launch, after its claim
boolean answer(String runId);        // true for the first caller only; always true for a run that never began
Set<String> unanswered();            // begun, not answered, not forgotten
void stop();                         // no further run is taken
boolean isStopping();
```

- [ ] **Step 1: Write the failing tests**

```java
// RunRegistryAnswerTest
@Test void onlyTheFirstAnswerOfARunWins()
@Test void aRunThatNeverBeganMayAlwaysAnswer()             // the build lane is untouched
@Test void aForgottenRunIsNoLongerUnanswered()

// ReviewRunShutdownTest
@Test void everyOpenReviewRunIsStoppedAndReported()        // WORKER_FAILED, retryable, detail starts "worker_stopped: "
@Test void aRunStillBeingCreatedIsStoppedThroughItsDiscoveredUnit()
@Test void aRunThatAlreadyAnsweredIsNotReportedAgain()
@Test void theRunsOwnThreadSaysNothingAfterTheShutdownAnswered()
@Test void aReportedRunsLeaseIsMarkedPreserved()           // so the next sweep removes the rest without a report
@Test void anUnpublishedReportLeavesTheLeaseToAge()        // so the watchdog reports the run
@Test void oneUnitThatCannotBeStoppedDoesNotHoldTheOthers()
@Test void aStoppingWorkerTakesNoNewRun()                  // no claim, no ack: Kafka delivers it to the next worker
```

- [ ] **Step 2: Implement.** `ReviewRunShutdown.stop(@Observes ShutdownEvent)` calls `registry.stop()`. Then, for each
  unanswered run: `runtime.cancel`, take `answer`, `report`, and `leases.preserve` only when the report was published.
  Every step is guarded. The detail is
  `worker_stopped: the run worker stopped while this review ran (a deploy, a drain or a restart)`.
  `RunExecution.run` emits only when `registry.answer(runId)` is true. `RunExecution.execute` checks `isStopping()`
  before the claim and returns without an ack. `ReviewRunDispatcher` calls `begin` in both launch lambdas.
- [ ] **Step 3: Chart.** Set `terminationGracePeriodSeconds: 60` on the run worker pod, with a render check and its
  `--self-test` break. Regenerate the manifests through CI's drift output.
- [ ] **Step 4: Push and read CI.** Expected: green, `manifests.yml` included.
- [ ] **Step 5: Commit** `Answer for open review runs when the worker stops`

---

### Task 7: Documents

**Files:**
- Modify: `docs/DECISIONS.md` (ADR-052, "Amended 2026-12-14"), `docs/UNVERIFIED.md`, `docs/HISTORY.md`, `CLAUDE.md`,
  `docs/factory/ROADMAP.md`, `docs/factory/RUN-TOPOLOGY.md` §6B.3, `deploy/README.md`

- [ ] **Step 1: Write them.** `deploy/README.md` gets a short table: what an operator sees for a missing image, an
  evicted pod, a full quota and a stopped worker, and what to do. `UNVERIFIED.md` gets a "slice 3" entry: whether the
  broker still takes a result during shutdown, node loss, a real eviction, and the Docker watchdog's blocking wait.
  `HISTORY.md` names the upgrade: roll the run worker with the new chart; the orchestrator does not change.
- [ ] **Step 2: Commit** `Document the lifecycle rules of slice 3`

---

### Task 8: Mutation checks, before the last review

One commit for each, message `MUTATION: <what>`, reverted in the next commit. Expected: exactly the named test is red.
List the results in the pull request.

- [ ] `ImagePullWait` clears its entry on any waiting reason → `theAlternatingReasonsAreOneProblem`
- [ ] `ImagePullWait` ignores the start timeout → `theLimitIsNeverLongerThanTheStartTimeout`
- [ ] `UnitOutcome` checks the disruption before the hand-off → `anAgentThatHandedOffBeforeTheDisruptionKeepsItsResult`
- [ ] `removeAfterFailedCreate` destroys after a failed delete → `aRefusedDeleteKeepsTheAnchorSoTheUnitCanBeFound`
- [ ] No `REAP_SLOT` claim after a failed start → `aRunThatFailedToStartIsNotReportedAgainByTheWatchdog`
- [ ] The claim is taken after an unpublished result → `aResultTheBrokerRefusedIsStillReportedByTheWatchdog`
- [ ] The watchdog calls `salvage` → `oneSlowUnitDoesNotHoldTheNextOne`
- [ ] `RunExecution` emits without `answer` → `theRunsOwnThreadSaysNothingAfterTheShutdownAnswered`
- [ ] `preserve` without a published report → `anUnpublishedReportLeavesTheLeaseToAge`
- [ ] No `isStopping` check → `aStoppingWorkerTakesNoNewRun`

---

### Task 9: Live acceptance

**Files:**
- Create: `docs/factory/M5-SLICE3-ACCEPTANCE.md`

On a local kind cluster with Calico, with images built by hand from the branch. The run worker runs **in** the cluster,
from the chart: AC-12 needs a worker pod to delete. Pull requests are in `artyomsv/spire-test`, reviewed on a seat.

- [ ] **Step 1: [OK] Ask the operator** before the cluster starts (memory on the host) and before the test repository's
  reviews move to it. Say how many reviews run (about 16) and on which seat.
- [ ] **Step 2: Run the checks.** Record times, pod lists and the run rows.

| Check | How | Pass |
|---|---|---|
| Clean stop | `kubectl delete pod <run worker>` mid-review | the run is `WORKER_FAILED` in under 60 s, its pods are gone, one result, a restart is scheduled |
| AC-12 | the same with `--grace-period=0 --force` | `SANDBOX_LOST` within 600 s plus one sweep; nothing with the unit's label |
| AC-14 | a Codex agent image tag that does not exist | `IMAGE_UNAVAILABLE` in under 300 s; nothing left; one result; no charge |
| AC-20 | three pull requests opened together | two units, then one |
| AC-16 | after ten reviews | no pod, ConfigMap or policy of a unit; each Secret name answers `NotFound` |
| New push | push during a review | the old unit ends within 30 s; the new head is reviewed |
| Eviction | `kubectl drain`-style eviction of the unit pod (Eviction API) | `SANDBOX_LOST` with `EvictionByEvictionAPI` |
| AC-13, if a refused key is at hand | a review on that key | `CREDENTIAL_REJECTED`, and the pool member is marked |
| AC-7 | read the model proxy's log during one review | only declared paths |

- [ ] **Step 3: Write the record,** with what failed and what was not run. Correct `UNVERIFIED.md` and `CLAUDE.md`.
- [ ] **Step 4: [OK] Restore** the settings the test changed, after the operator agrees. Do not
  clean up the test repository, `artyomsv/spire-test#119` or the dev stack.
- [ ] **Step 5: Commit** `Record the slice 3 live proof`, ask for the final review, and merge on the operator's word.
