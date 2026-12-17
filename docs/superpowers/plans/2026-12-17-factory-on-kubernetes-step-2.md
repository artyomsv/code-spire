# The factory on Kubernetes, step 2: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** `/fix` and a manual run work on a Kubernetes run worker: the agent's work is kept on a disk, and a publisher pod made after
the agent ended pushes it.

**Architecture:** publishing becomes its own step in the `RunRuntime` port. The Kubernetes arm keeps the handoff on a claim behind
`HandoffStore` and makes pod B in `publish`. The Docker arm is unchanged.

**Tech stack:** Java 25, fabric8, JGit, Quarkus, Helm, kind in CI.

**Spec:** docs/superpowers/specs/2026-12-17-factory-on-kubernetes-step-2-design.md

## Global constraints

- No build, test or linter on this host. Push to the pull request into `feat/factory-on-k8s` and read CI. A red test is seen in the
  mutation commit of task 8, not per step.
- Java class and test class at most 300 lines, method at most 30. Core modules name no arm (`CoreIsProviderNeutralTest`).
- `HELD_BUILD` stays `kubernetes_cannot_build`. The Docker arm's behaviour does not change.
- Values: disk `2Gi`; claim quota 4 and `8Gi`; publish timeout 600 s; publisher limits 1 CPU and 2 GiB; `fsGroup` 1001;
  `run-commands-in` record age 5400000 ms.
- Documents change in the same commit as the behaviour they describe. One changelog fragment.

## Review focus

The six lines of the design's section of that name. Owners: 1 → tasks 5 and 6; 2, 3 and 6 → task 1; 4 → task 4; 5 → tasks 6 and 7.

---

### Task 1: `spire-publish --agent-ended`

**Files:** modify `spire-publisher/.../PublisherMain.java`, `PublishCycle.java`, `OutcomeWriter.java`; create `EndedHandoff.java`,
test `EndedHandoffTest.java`; modify `spire-run-worker/.../PublisherOutcome.java` and its test.

**Produces:** the argument `--agent-ended`; the outcome line `nothing_to_publish`; `PublisherOutcome.nothingToPublish()` and
`PublisherOutcome.reported()` (true once any outcome line was read).

- [ ] Tests, against a local bare repository: three bundles and no `DONE` push the head of the third, once; a protected file added in
  the second and removed in the third is refused and the remote branch does not exist; an unreadable last bundle pushes the one
  before it and reports `BUNDLE_UNREADABLE`; an empty handoff prints `nothing_to_publish` and exits 0.
- [ ] Gate every bundle in order, remember the last readable head, push once. Without the argument nothing changes.
- [ ] Commit.

### Task 2: the port and the launcher

**Files:** modify `spire-runtime/.../RunRuntime.java`; create `PublishEnd.java` there; modify `spire-run-worker/.../RunLauncher.java`,
`RunOutcomes.java`, `RunDispatcher.java`, `RunAckBudget.java`, `application.yml`; create `LatePublish.java` and tests
`LatePublishTest`, `RunAckBudgetPublishTest`.

**Produces:** `default Duration publishWindow()` (zero); `default PublishEnd publish(RunHandle, Consumer<String>)`
(`PublishEnd.beside()`); `PublishEnd` = `beside | ended | notStarted(reason) | unread(reason)`.

- [ ] Tests with fakes: the order salvage, `agentEnded`, records, publish, destroy; no `attach(PUBLISHER)` when the window is not
  zero; a refusal line stops nothing; `notStarted` and `unread` are `SALVAGE_FAILED` with usage and their detail; a reported push wins
  over a vanished sandbox; a pushing run is open in the registry only when the window is not zero; the shipped age passes with
  the cluster arm's defaults and 3900 s does not.
- [ ] Implement, and commit.

### Task 3: the disk and its seam

**Files:** create `spire-runtime-k8s/.../HandoffStore.java`, `DiskHandoff.java`, test `DiskHandoffTest`; modify
`KubernetesRuntimeConfig`, `KubernetesRuntimeSettings`, `UnitNames`, `UnitTeardown`.

**Produces:** `HandoffStore.create(runId, anchor)`, `writerVolume(runId)`, `readerVolume(runId)`, `delete(runId)`.

- [ ] Tests: the claim's name, mode, size, class, labels and owner; an empty class leaves the field out; destroy waits for the claim.
- [ ] Implement, and commit.

### Task 4: pod U of a pushing unit

**Files:** modify `UnitRefusals`, `UnitPod`, `UnitSecrets`, `UnitOutcome`, `KubernetesRunRuntime`, `RunUnitBuilder`.

- [ ] Tests: `spire-publish` is accepted and any other pushing command refused; pod U has no publisher container, mounts the claim and
  sets `fsGroup`; no publisher Secret is made; the agent's exit decides without a publisher status; `builtRun` names the fetch host;
  an unbound claim fails the start with the scheduler's message.
- [ ] Implement, and commit.

### Task 5: pod B

**Files:** create `PublisherPod`, `PublishStep`, tests of both; modify `UnitPolicies`, `ContainerResources`, `UnitTeardown`, `FinishedLog`,
`KubernetesRunRuntime`.

- [ ] Tests: seal first; read-only handoff; the policy's two rules; the Secret made with the pod and deleted after it; a mark read
  before the Secret and one read after the pod each leave neither; a broken follow reads the whole log again; each `PublishEnd`.
- [ ] Implement, and commit.

### Task 6: stop and watchdog

**Files:** modify `OrphanWatchdog`, `UnitSalvage`; tests beside theirs.

- [ ] Tests: a running pod B is left for a later sweep; an ended one gives its push, its refusal or `SALVAGE_FAILED`; a worker stopped
  while pod B runs does not delete it.
- [ ] Implement, and commit.

### Task 7: the chart, the self-check and the cluster test

**Files:** modify `values.yaml`, `templates/run-worker.yaml`, `run-worker-rbac.yaml`, `run-namespace.yaml`, `tests/render.sh`,
`SelfCheckAccess`; create `PushingRunOnKindIT` (`@Tag("kind")`).

- [ ] The cluster test: a stand-in agent commits; pod B pushes to a git server in the cluster; pod U holds no write credential and cannot
  reach the server; nothing is left after destroy.
- [ ] Implement, and commit.

### Task 8: documents, CI, review, mutations

- [ ] ADR-039 and ADR-052 amendments, RUN-TOPOLOGY, SECURITY, deploy/README.md, HISTORY with Upgrading, UNVERIFIED, CLAUDE.md, ROADMAP,
  sheets 04, 05 and 16, the changelog fragment.
- [ ] A fresh whole-branch review, then the pull request. Every job green, and the new cluster test seen as run.
- [ ] One commit that breaks the seal, the gate over every bundle, both cancel checks, the late Secret and `agentEnded()` before
  `publish`; each turns a test red; revert.

### Task 9: the live proof

- [ ] The design's "Done when" 2 to 4. Record it in `docs/factory/M5-K8S-FIX-ACCEPTANCE.md`.
