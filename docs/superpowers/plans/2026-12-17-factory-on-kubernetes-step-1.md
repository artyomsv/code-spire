# Factory on Kubernetes, step 1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The Kubernetes run worker runs a ticket's specification and plan runs, and still refuses every build by name.

**Architecture:** The runtime answers per kind of work instead of refusing the whole build lane. A draft becomes a proxied, read-only unit like a review, with no inputs. A switch lets a worker leave the build lane alone, for a deployment that also has a Docker worker.

**Tech Stack:** Java 25, Quarkus 3.38, SmallRye Reactive Messaging (Kafka), fabric8 Kubernetes client, JUnit 5, Helm, kind.

**Spec:** `docs/superpowers/specs/2026-12-17-factory-on-kubernetes-step-1-design.md`

## Global Constraints

- **No build, test or linter runs on this host** (`no-local-builds.md`). "Verify in CI" means: push, then read the named job's log. Never report a result that was not read there.
- Work on branch `feat/k8s-draft-runs` from `origin/master`. Push and open the pull request only after the operator says so; not a draft pull request.
- Commit subject: imperative, at most 72 characters. No AI attribution, no closing keyword, issues only as `owner/repo#N`.
- Names, verbatim: refusal `kubernetes_cannot_build`; variable `SPIRE_RUN_BUILD_LANE` (`on` default, `off`); property `spire.run.build-lane`; chart value `runWorker.buildLane`; proxy mode `ALL`.
- Quota: `pods` "12", `requests.cpu` "2", `requests.memory` 5Gi, `limits.cpu` "16", `limits.memory` 17Gi.
- The application default of `SPIRE_RUN_CREDENTIAL_PROXY_MODE` stays `REVIEWS`. Docker refuses nothing.
- Java: 4 spaces, explicit types. Files are CRLF in this checkout: keep each file's line endings.
- Test data is self-labelling (`TEST-…`).

Short names: `RW` = `spire-run-worker/src/main/java/dev/codespire/runworker`, `RWT` = the same under `src/test`, `K8` = `spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s`, `K8T` = the same under `src/test`.

## Review Focus

1. A worker with the lane `off` must not end a verify that another worker runs (Task 4).
2. A worker stopping between a draft's `begin` and its unit must create no paid unit (Task 5).
3. A pushing publisher with inputs attached must still be refused by the arm itself (Task 2).
4. `buildLane: off` without quotes arrives as a YAML boolean; the render must fail and say "quote it" (Task 6).
5. A deployment with a raised init timeout must get a refusal that names `run-commands-in`, not a dead consumer later (Task 4).

---

### Task 1: The refusal is per kind of work

**Files:**
- Create: `spire-runtime/src/main/java/dev/codespire/runtime/LaneWork.java`
- Modify: `spire-runtime/src/main/java/dev/codespire/runtime/RunRuntime.java:81-91`, `K8/KubernetesRunRuntime.java:43,90`, `K8/UnitRefusals.java:86`, `RW/RunDispatcher.java:166-179`, `RW/WorkRunWorker.java:224-227`, `RW/RunAckBudget.java:108-110`
- Test: `RunUnitSpecFetchTest.java:123`, `RWT/ArmFakeRuntime.java`, `RWT/RunDispatcherTest.java` (its `FakeRuntime`), `RWT/RunDispatcherBuildLaneTest.java`, `RWT/WorkRunWorkerBuildLaneTest.java`, `RWT/RunAckBudgetTest.java`, `RWT/ReviewRunDispatcherTest.java:150`, `K8T` (a runtime test)

**Interfaces:**
- Produces: `enum LaneWork { DRAFT, PUSHING_RUN, HELD_BUILD }`; `default Optional<String> RunRuntime.refusalOf(LaneWork work)` (empty), which replaces `buildLaneRefusal()`; `static final String KubernetesRunRuntime.CANNOT_BUILD = "kubernetes_cannot_build"`, which replaces `REVIEWS_ONLY`. Both test fakes get `final Map<LaneWork, String> refusals = new EnumMap<>(LaneWork.class)`.

- [ ] **Step 1: Write the failing tests**

In `RunDispatcherBuildLaneTest`, keep the present test with `refusals.put(PUSHING_RUN, "TEST-refusal")`, and add:

```java
@Test
void aDraftRunsOnAnArmThatRefusesOnlyBuilds() {
    fixture.runtime.refusals.put(LaneWork.PUSHING_RUN, "TEST-refusal");
    fixture.runtime.refusals.put(LaneWork.HELD_BUILD, "TEST-refusal");
    // deliver an ExecuteWorkDraftRun around EXECUTE
    assertEquals(1, fixture.launcher.launches);
}

@Test
void aRefusedDraftTakesNoLeaseAndLaunchesNothing() {
    fixture.runtime.refusals.put(LaneWork.DRAFT, "TEST-draft-refusal");
    // deliver the same draft
    assertEquals(0, fixture.launcher.launches);
    assertEquals(List.of("claim", "ack"), fixture.order);
    assertEquals("TEST-draft-refusal", ((RunResult.RunFailed) fixture.results.sent.getFirst()).detail());
}
```

In `RunAckBudgetTest`, `anArmThatRefusesTheBuildLaneAddsNoHoldToIt` refuses all three kinds. Add:

```java
@Test
void anArmThatRunsDraftsAddsItsHoldToTheBuildLane() {
    // same fixture: 41-minute work lane, 48-minute review lane, 7-minute hold; DRAFT is not refused
    IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> budget.check(null));
    assertTrue(refusal.getMessage().contains("run-commands-in"), refusal.getMessage());
}
```

For the arm: `refusalOf(DRAFT)` is empty; `PUSHING_RUN` and `HELD_BUILD` answer `"kubernetes_cannot_build"`. For the SPI default: all three are empty.

- [ ] **Step 2: Implement.** `RunDispatcher.execute` asks `DRAFT` or `PUSHING_RUN` inside the matching branch; `WorkRunWorker.refusal` asks `HELD_BUILD`. `RunAckBudget` uses a zero hold only when every `LaneWork` value is refused. Rewrite the SPI javadoc: a verify is still not asked about and reports that it could not run.
- [ ] **Step 3: Check statically.** `git grep -n "buildLaneRefusal\|REVIEWS_ONLY\|kubernetes_reviews_only" -- '*.java' '*.yml'` shows only the harness constants named `HARNESS_REVIEWS_ONLY` and Claude Code's own `REVIEWS_ONLY`.
- [ ] **Step 4: Commit** `Refuse build lane work per kind on a runtime`

---

### Task 2: The Kubernetes arm accepts a read-only unit without inputs

**Files:**
- Modify: `K8/UnitRefusals.java:83-91`
- Test: `K8T/UnitRefusalsTest.java`, `K8T/TestUnits.java:151`, `K8T/ClusterUnits.java:111`, `K8T/UnitPodTest.java`, `K8T/UnitSecretsTest.java`

**Interfaces:**
- Consumes: `KubernetesRunRuntime.CANNOT_BUILD`.
- Produces: `static final String UnitRefusals.READ_ONLY_PUBLISHER = "spire-publish-none"`.

- [ ] **Step 1: Write the failing tests.** Replace `aUnitWithNoInputsIsRefused`; add `withPublisher(ContainerSpec)` to `TestUnits.Unit`:

```java
@Test
void aReadOnlyUnitWithNoInputsIsNotRefused() {
    assertEquals(Optional.empty(), UnitRefusals.of(TestUnits.withoutInputs(RUN)));
}

@Test
void aPublisherThatCanPushIsRefusedEvenWithInputs() {
    for (String command : List.of("spire-publish", "spire-publish-held")) {
        assertEquals(Optional.of("kubernetes_cannot_build"),
                UnitRefusals.of(TestUnits.withPublisherCommand(RUN, command)), command);
    }
}

@Test
void aPublisherThatHidesItsCommandInAnEntrypointIsRefused() {
    // argv [spire-publish-none], entrypoint [spire-publish]
    assertEquals(Optional.of("kubernetes_cannot_build"), UnitRefusals.of(TestUnits.withPublisherEntrypoint(RUN)));
}
```

`aMountOfAnotherRunsVolumeIsRefused` now expects `kubernetes_cannot_build`. `UnitPodTest`: a unit without inputs has no inputs volume and its publisher's arguments are `[spire-publish-none, --stay-until-term]`. `UnitSecretsTest`: its inputs Secret exists and is empty.

- [ ] **Step 2: Fix the fixtures.** In `TestUnits` and `ClusterUnits` the publisher has `argv = List.of("spire-publish-none")` and a null entrypoint, the shape `RunUnitBuilder` makes. Read every `ContainerSpec` publisher in `K8T` for the same mistake, self-check and sign-in fixtures included.
- [ ] **Step 3: Implement.** Rename `reviewsOnlyRefusal` to `readOnlyRefusal`: pass when the publisher's `argv()` equals `List.of(READ_ONLY_PUBLISHER)`, its `entrypoint()` is null and no container mounts another run's volume. `inputsRefusal` is empty for null inputs.
- [ ] **Step 4: Commit** `Accept a read-only unit without inputs on Kubernetes`

---

### Task 3: The draft's unit names its forge, and a draft runs on kind

**Files:**
- Modify: `RW/RunUnitBuilder.java` (`builtReadOnly`; the `DISK_BYTES` javadoc, which wrongly says the workspace is in memory on Kubernetes)
- Create: `RWT/DraftOnKindIT.java`, `RWT/KindLaunchFixture.java`
- Modify: `RWT/NewHarnessOnKindIT.java`, `RWT/ReadOnlyRunUnitBuilderTest.java`

**Interfaces:**
- Consumes: Tasks 1 and 2; `ForgeFetchHost.added(RunUnitSpec, String)`.
- Produces: `KindLaunchFixture` with `closingTheFetch(ContainerSpec)` and `holdingItsImages(RunRuntime)`, moved from `NewHarnessOnKindIT`.

- [ ] **Step 1: Write the failing builder tests** in `ReadOnlyRunUnitBuilderTest`: the unit's `fetchHosts()` equals the remote's host; in mode `ALL` with egress `ENFORCE` the unit has a model proxy, `assertTheAgentNeverHolds(HARNESS_KEY, …)` passes, and the SCM token is in neither the agent's nor the publisher's environment; in mode `REVIEWS` the unit has no model proxy.
- [ ] **Step 2: Implement** the fetch host in `builtReadOnly`, after the publisher is set. Correct the javadoc.
- [ ] **Step 3: Write `DraftOnKindIT`** (`@Tag("kind")`), built like `NewHarnessOnKindIT` with mode `ALL`, through `launcher.launchReadOnly`:

```java
@Test
void aDraftReturnsItsArtifactFromARealCluster() {
    RunResult result = launchDraft(TestHarnessAdapter.answering("TEST-specification"));
    RunWorkArtifact artifact = assertInstanceOf(RunWorkArtifact.class, result, result.toString());
    assertEquals("TEST-specification", artifact.text().strip());
}

@Test
void anUnproxiedDraftIsRefusedByName() {
    // mode REVIEWS
    RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, result, result.toString());
    assertTrue(failed.detail().contains("kubernetes_requires_credential_proxy"), failed.detail());
}
```


- [ ] **Step 4: Commit** `Run specification and plan units on Kubernetes`

---

### Task 4: The build lane switch

**Files:**
- Create: `RW/BuildLane.java`, `RWT/BuildLaneTest.java`, `RWT/BuildLaneOffDeliveryTest.java`
- Modify: `spire-run-worker/src/main/resources/application.yml` (`spire.run`, `run-commands-in`), `RW/WorkVerifyWorker.java:96`, `RW/RunAckBudget.java`, `RWT/WorkVerifyWorkerTest.java`, `RWT/RunAckBudgetTest.java`

**Interfaces:**
- Produces:

```java
@ApplicationScoped
public class BuildLane {
    @ConfigProperty(name = "spire.run.build-lane") String setting;
    boolean isOn();                         // "on" or "off", stripped, any case
    void check(@Observes StartupEvent event); // refuses any other value; logs one line when off
}
```

- [ ] **Step 1: Write the failing unit tests.** `BuildLaneTest`: `on` and `OFF` are read; `""`, `true` and `TEST-bad` throw `IllegalStateException` naming `SPIRE_RUN_BUILD_LANE`. `WorkVerifyWorkerTest`: with `off`, `recover()` leaves a `running` row and sends nothing; the present `aVerifyLostToARestartIsReportedAsCouldNotRun` covers `on`. `RunAckBudgetTest`: with `off`, a work lane too short for a run starts; with `on` it is refused.
- [ ] **Step 2: Write the start-up test** `BuildLaneOffDeliveryTest` (`@QuarkusTest`, a `QuarkusTestProfile` that sets `spire.run.build-lane=off`), in the manner of `ReviewLaneDeliveryTest`: the application starts; an `ExecuteRun` sent to `cs.run-commands` writes no `run_claim` row; an `ExecuteReviewRun` sent after it to `cs.review-runs` does. Wait for the second, then assert the first is absent.
- [ ] **Step 3: Implement.** `application.yml`: `spire.run.build-lane: ${SPIRE_RUN_BUILD_LANE:on}` with a comment on when to use `off`, and `enabled: ${spire.run.build-lane}` on `run-commands-in`. `recover()` returns at once when the lane is off. `RunAckBudget.check` skips the work channel when it is off.
- [ ] **Step 4: If the start-up test fails on Quarkus wiring,** stop and report. Do not swap in another mechanism: the fallback changes the design.
- [ ] **Step 5: Commit** `Let a run worker leave the build lane alone`

---

### Task 5: A stopping worker answers for a draft

**Files:**
- Rename: `RW/ReviewRunShutdown.java` to `RW/ReadOnlyRunShutdown.java`, and its test; fix javadoc links and the comments in `application.yml`
- Modify: `RW/RunDispatcher.java` (draft branch), `RW/RunLauncher.java:79-81`, `RW/RunRegistry.java` (javadoc, and the field `reviews` becomes `readOnlyRuns`)
- Test: `RWT/ReadOnlyRunShutdownTest.java`, `RWT/RunDispatcherBuildLaneTest.java`, `RWT/ReadOnlyRunLauncherTest.java`

**Interfaces:**
- Consumes: `RunRegistry.begin(String)`, `RunObserver.beforeUnit()`.

- [ ] **Step 1: Write the failing tests.** A draft that is running when `stop` is called is cancelled and reported once, `WORKER_FAILED`, with a detail that starts with `worker_stopped: ` and contains `this run`. A launcher given an observer whose `beforeUnit()` throws creates no unit for a draft. A plain `ExecuteRun` is never in `registry.unanswered()`.
- [ ] **Step 2: Implement.** The draft's launch calls `registry.begin(runId)` first, as `ReviewRunDispatcher.begun` does; `launchReadOnly` passes `unit -> observer.beforeUnit()`. The detail reads: `worker_stopped: the run worker stopped during this run (a deploy, a drain or a restart)`.
- [ ] **Step 3: Commit** `Report a draft run at once when its worker stops`

---

### Task 6: The chart and the start-up warning

**Files:**
- Modify: `deploy/helm/spire/templates/run-worker.yaml`, `deploy/helm/spire/values.yaml:201-247`, `deploy/helm/spire/tests/render.sh`, `RW/KubernetesStartupCheck.java` and its test; regenerate `deploy/k8s/**` with `./deploy/render-manifests.sh` only if CI's `--check` says they drifted

**Interfaces:**
- Consumes: `SPIRE_RUN_BUILD_LANE`.

- [ ] **Step 1: Write the failing assertions in `render.sh`.** With the run worker on: `SPIRE_RUN_CREDENTIAL_PROXY_MODE` is `ALL`; `SPIRE_RUN_BUILD_LANE` is `on`, and `off` with `--set-string runWorker.buildLane=off`; each quota key has its Global Constraints value. `refuses` cases: `--set runWorker.buildLane=TEST-bad`; `--set runWorker.buildLane=false` with a message that contains `quote it`; `SPIRE_RUN_CREDENTIAL_PROXY_MODE` in `runWorker.extraEnv`. Add a `breaks` case for the mode and for the switch.
- [ ] **Step 2: Implement** the two entries, `buildLane: "on"` with a comment, and the quota with its new arithmetic (two reviews, one draft, a sign-in, the self-check). Check the type with `kindIs "string"` before the value.
- [ ] **Step 3: The warning.** `KubernetesStartupCheck` logs one WARN when the arm is Kubernetes, the build lane is on and the mode is not `ALL`: it names `SPIRE_RUN_CREDENTIAL_PROXY_MODE=ALL` and says that specification and plan runs will be refused. Test: one warning in `REVIEWS`, none in `ALL`, none with the lane off.
- [ ] **Step 4: Commit** `Run specification and plan runs from the chart`

---

### Task 7: Documents

**Files:** every document in the spec's "Documents to change", and `changelog.d/added-k8s-draft-runs.md`

- [ ] **Step 1: Write them.** Each says **built, not live-proven**. `deploy/README.md` gets: what runs on Kubernetes now; that a Kubernetes-only deployment pays for a specification and a plan and then fails the build with `kubernetes_cannot_build`; the two-worker table with the switch; that both workers need agent images from a registry; the new quota arithmetic. `docs/HISTORY.md`, Upgrading, gets the spec's three manual steps. `docs/UNVERIFIED.md` gets: mode `ALL` on a long build, a large clone within 300 s, two Docker workers ending each other's verifies.
- [ ] **Step 2: The fragment.** Headline: `Specification and plan runs now work on Kubernetes`. The body says that builds do not yet.
- [ ] **Step 3: Check.** `git grep -n "kubernetes_reviews_only"` finds only history, old designs and plans.
- [ ] **Step 4: Commit** `Document specification and plan runs on Kubernetes`

---

### Task 8: CI and the mutation check

- [ ] **Step 1: Ask the operator** for the word to push and open the pull request. Then push, open it, and set `review: requested`.
- [ ] **Step 2: Read CI.** `gh pr checks <n> --watch`. All green, the three Kubernetes jobs included. Confirm in the log that `DraftOnKindIT` and `BuildLaneOffDeliveryTest` ran, and were not skipped.
- [ ] **Step 3: Mutate, before the last review round** (a push dismisses approvals). One throwaway commit with all of these, then read which tests fail, then revert it:

| Broken line | Must fail |
|---|---|
| The arm answers empty for `HELD_BUILD` | the arm's refusal test |
| `readOnlyRefusal` ignores the publisher's command | `aPublisherThatCanPushIsRefusedEvenWithInputs` |
| `recover()` ignores the switch | the `off` test in `WorkVerifyWorkerTest` |
| `launchReadOnly` passes an empty callback | the `beforeUnit` test |
| `RunAckBudget` always uses a zero hold on the work lane | `anArmThatRunsDraftsAddsItsHoldToTheBuildLane` |

A mutant that does not compile proves nothing: fix it and run again.

---

### Task 9: Live proof

Local kind cluster only, with the worker from the chart, on `spire-test`. Never on `spired.dev`. It writes to a real ticket and uses a real seat or key, so **ask the operator first**.

- [ ] **Step 1:** Load images built from the branch. Install with `runWorker.enabled=true` and the new quota; read the self-check's pass in the log.
- [ ] **Step 2:** One labelled ticket on a `generated` build setup: the specification is posted; approve it; the plan is posted. Record the run ids, both pods of each run, the egress hosts and the model proxy's paths.
- [ ] **Step 3:** In a running unit pod, look only at the names of the agent's environment entries, and confirm that its model credential is the placeholder. Never print a value.
- [ ] **Step 4:** Approve the plan: the build fails `kubernetes_cannot_build` and no pod appears.
- [ ] **Step 5:** Start a Docker worker on the same database and broker, set the Kubernetes one to `off`, and run three builds: all three run on Docker and each verify gives a real result.
- [ ] **Step 6:** Delete the worker pod during a draft: the run says `worker_stopped` within the 60 s grace, and its pods go.
- [ ] **Step 7:** Write `docs/factory/M5-K8S-DRAFTS-ACCEPTANCE.md` with what was seen and what was not, update the "not live-proven" lines, and commit `Record the live proof of draft runs on Kubernetes`.
