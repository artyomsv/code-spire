# M5 Slice 4: The whole lane — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Prove that every kind of harness review runs on Kubernetes: a re-review, a reply, a fork and Claude Code; and
that a new harness and a second network plugin need no change in the Kubernetes arm.

**Architecture:** Reading the code found no missing production code: the run worker builds each kind of review as the
same read-only unit, and the Kubernetes arm does not know the kind. So this slice adds two proofs to CI (a fake harness
through the real launcher on kind, and the arm's tests on a kind cluster with Cilium) and one live proof. A defect that a
proof finds is fixed in this pull request, with a test that fails first.

**Tech Stack:** Java 25, fabric8 `kubernetes-client`, JUnit, Gradle test fixtures, kind with Calico and Cilium in
GitHub Actions, Helm.

**Spec:** `docs/superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md`, "Slices" row 4: M5-FR-27, FR-40,
FR-43 and M5-AC-8, 9, 10, 15, 24, 25. M5-AC-13 (a refused key) is still open from slice 2 and is done here too.

## Global Constraints

- **No builds, tests or linters on the host.** Every "run" step is: push, then `gh pr checks <n> --watch`; on red,
  `gh run view <run-id> --log-failed`. Never report a result you did not read in a CI log.
- Explicit types, no `var`; 4-space indent. Class ≤ 300 lines, method ≤ 30 lines, ≤ 3 parameters, no boolean flag
  parameter. A file already over 300 lines must not grow.
- No change under `spire-runtime-k8s/src/main` or `deploy/helm` to make the fake harness pass (M5-AC-25).
- No harness or vendor name in the arm, the chart or a policy. No harness module and runtime module may meet outside
  `spire-run-worker`.
- Test data uses `TEST-` names and `.example` hosts. Live pull requests carry `TEST:` in the title.
- Claude Code runs on an API key only, never on a subscription.
- Commits: imperative, first line ≤ 72 characters, `Part of artyomsv/code-spire#116`. Full issue references, no closing
  keyword, no mention of AI or tools.
- One pull request, not a draft, branch `feat/m5-slice4-whole-lane`. After each push that answers findings or red CI:
  `node "E:/Projects/Stukans/dotai/shared/skills/pr-review/scripts/pr-review.mjs" request-review --pr <n>`.
- A step marked **[OK]** touches a shared cluster or shared state. It waits for the operator's word.

## Review Focus

1. **A refused key on a harness nobody knows:** the run must say `CREDENTIAL_REJECTED` from the path that harness
   declared, not from a built-in list. → Task 2.
2. **A network plugin that treats node and API addresses in its own way** (Cilium does): the seal must still prove that
   the pod is closed, and allowed traffic must still pass. → Task 3.
3. **A re-review whose inputs are near their 352 KiB cap:** the files must reach the agent whole. The arm refuses above
   768 KiB, and CI proves 224 KiB only. → Task 2, step 4.
4. **A fork's head is fetched through the fetch proxy,** which closes after the fetch: a fork must not get a longer
   open window. → Task 4, check L5.
5. **A push while a reply runs:** the reply must go on, and the old review run must stop. → Task 4, check L4.

## Rulings

- **The fake harness's vendor is the existing stub image** (`spire-test-model-stub:TEST`), which prints the model
  proxy's own log lines. A real 401 needs a public TLS host, because the proxy pod's policy allows public addresses
  only. The real model proxy's 401 stays proven by its own tests and by live check L7.
- **The fake harness uses an existing `HarnessType` value.** `HarnessType` is a closed list in `spire-harness`; a real
  new harness adds one entry there, and nothing in the arm.
- **Cilium joins CI, as its own job.** Cilium is the plugin that DOKS uses. A job repeats for each pull request; a
  check by hand on DOKS is true for one day. The DOKS check (Task 5) stays, but small.
- **The live proof uses the kind cluster that slice 3 left** (`spire-slice3`), with the worker from the chart.

---

### Task 1: The four notes left by artyomsv/code-spire#549

**Files:**
- Modify: `spire-run-worker/src/main/java/dev/codespire/runworker/{RunObserver,ReviewRunShutdown,RunExecution}.java`
- Modify: `docs/architecture/sheets/04-run-worker.mjs` (then `node docs/architecture/build.mjs`)

**Interfaces:** Produces nothing that later tasks use.

- [ ] **Step 1: Correct three texts**
  - `RunObserver.agentEnded`: it is called right after the salvage, **before** the log readers and proxies are read.
  - `ReviewRunShutdown` class Javadoc: after a refused report the run's own thread stops the kept unit; it leaves only
    the lease alone.
  - Sheet 04, step 7: release leaves a kept review unit alone; step 8, after the report, stops it.
- [ ] **Step 2: Replace `RunExecution.close(RunLeaseKeeper keeper, boolean settles)`** by two methods,
  `closeSettled(RunLeaseKeeper keeper)` and `closeUnsettled(RunLeaseKeeper keeper)`. Both end with
  `keeper.stopKeptUnit()` and the registry's `forget`. No behaviour changes; `FinishedReviewAtStopTest` and
  `ReviewRunShutdownTest` stay green unchanged.
- [ ] **Step 3: Commit** `Correct the kept unit texts and split the close`, push, open the pull request
  `M5 slice 4: the whole review lane on Kubernetes` with this plan in it.

---

### Task 2: A fake harness runs on kind (M5-AC-25)

**Files:**
- Create: `spire-runtime-k8s/src/testFixtures/java/dev/codespire/runtime/k8s/KindRuntime.java`
- Move: `KindCluster.java` from `src/test` to `src/testFixtures`, same package
- Modify: `spire-runtime-k8s/build.gradle.kts` (`java-test-fixtures`), `ClusterUnits.java` (use `KindRuntime`)
- Create: `spire-run-worker/src/test/java/dev/codespire/runworker/{TestHarnessAdapter,NewHarnessOnKindIT}.java`
- Modify: `spire-run-worker/build.gradle.kts`, root `build.gradle.kts` (`testKubernetes`)
- Test: `KubernetesCreateIT.java` (step 4)

**Interfaces:**
- Produces: `public final class KindRuntime` with `static KubernetesRunRuntime in(String namespace)` (the config that
  `ClusterUnits.config(namespace)` holds today) and `static String newNamespace(String prefix)`,
  `static void deleteNamespace(String namespace)`.
- Produces: `final class TestHarnessAdapter implements HarnessAdapter`, with
  `static final String MODEL_CALL = "/TEST/model"` and a route
  `new CredentialRoute("https://api.test-vendor.example", Injection.BEARER, Set.of(MODEL_CALL), List.of(), Set.of(MODEL_CALL))`.

- [ ] **Step 1: Write the test** `NewHarnessOnKindIT`, tagged `kind`. It launches through the real `RunLauncher` and
  the real `RunUnitBuilder`, on `KindRuntime.in(namespace)`. Init is replaced, with the builder's `shaped`, by the shell
  fetch that only closes the fetch proxy, so the test needs no forge.

```java
@Test
void aHarnessTheArmHasNeverSeenRunsAsAUnit() {
    RunResult result = launch(TestHarnessAdapter.answering("TEST-answer"), LISTENING_MODEL_PROXY);

    RunReviewArtifact artifact = assertInstanceOf(RunReviewArtifact.class, result);
    assertEquals("TEST-answer", artifact.text().strip());
}

@Test
void itsRefusedKeyIsReadFromThePathItDeclared() {
    RunResult result = launch(TestHarnessAdapter.failing(), MODEL_STUB_401);

    RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, result);
    assertEquals(RunFailureCause.CREDENTIAL_REJECTED, failed.cause());
}

@Test
void a401OnAPathItDidNotDeclareIsNotARefusedKey() {
    RunResult result = launch(TestHarnessAdapter.failing().declaring("/TEST/other"), MODEL_STUB_401);

    assertNotEquals(RunFailureCause.CREDENTIAL_REJECTED, ((RunResult.RunFailed) result).cause());
}
```

  Use the real accessor names of `RunResult`; the assertions above are what must hold.
- [ ] **Step 2: Wire the tier.** In `spire-run-worker`: `test` excludes the tag `kind`; a new `Test` task `kindTest`
  includes only it, with `failOnNoDiscoveredTests = true` and `mustRunAfter(":spire-runtime-k8s:test")`, because the one
  CI node has no room for both at once. `testKubernetes` depends on `:spire-run-worker:kindTest` too.
- [ ] **Step 3: Implement `TestHarnessAdapter` and the fixtures.** The agent image is `spire-test-unit:TEST`; the
  command writes the answer where the agent image contract says, with the handoff's `DONE` file.
- [ ] **Step 4: Raise the input proof to the real cap.** In `KubernetesCreateIT`, the inputs test uses
  `HarnessReviewInputs.MAX_BYTES` worth of text (352 KiB, written as a constant in the test: the arm may not depend on
  `spire-contract`) and compares the SHA-256 that the agent prints with the one of the source.
- [ ] **Step 5: Push and read** `kubernetes arm`: the three new tests and the changed one are named as passed, and
  `service tests (workers, gateway)` does not run them.
- [ ] **Step 6: Break the guard.** One named commit `MUTATION: …` makes `RunLauncher` pass an empty set of model call
  paths. Expected: only `itsRefusedKeyIsReadFromThePathItDeclared` fails in `kubernetes arm`, besides the unit tests that
  already hold that line. Revert.
- [ ] **Step 7: Commit** `Run a harness the Kubernetes arm has never seen`.

---

### Task 3: The arm's tests pass on Cilium (M5-AC-24, the CI half)

**Files:**
- Modify: `.github/workflows/ci.yml` (job `kubernetes-cilium`, name `kubernetes arm, cilium`)
- Reuse: `.github/kind/policy.yaml` (its own CNI is off already)

- [ ] **Step 1: Add the job.** A copy of `kubernetes`, with Cilium in place of Calico, installed with its Helm chart at
  one pinned release (read the newest stable release on the day, write the version in the step), one operator replica,
  and `kubectl -n kube-system rollout status daemonset/cilium --timeout=300s`. It runs
  `./gradlew :spire-runtime-k8s:test`.
- [ ] **Step 2: Push and read the job.** Expected: every test that passes on Calico passes here. `ClusterEnforcesPolicyIT`,
  `NodeReachIT`, `FetchProxyIT` and `ClusterSelfCheckIT` are the ones that decide.
- [ ] **Step 3: If one fails, find the cause before any change** (superpowers:systematic-debugging). A fix in the arm
  must use standard `NetworkPolicy` only: no `CiliumNetworkPolicy`, no switch per plugin. If standard policy cannot do
  it, stop and ask the operator.
- [ ] **Step 4: Commit** `Run the Kubernetes arm's tests on Cilium`.

---

### Task 4: The live proof on kind (M5-AC-8, 9, 10, 13, 15)

**Files:**
- Create: `docs/factory/M5-SLICE4-ACCEPTANCE.md` (style: `M5-SLICE3-ACCEPTANCE.md`)

**Setup.** Cluster `spire-slice3`, the dev stack, `artyomsv/spire-test`. Put this branch's run worker image into the
cluster and roll it. Add the Claude Code agent image to the dev stack's orchestrator
(`SPIRE_FACTORY_AGENT_IMAGE_CLAUDE_CODE`). Before every `kubectl`: the context must be `kind-spire-slice3`. Save the
repository's settings before each change.

| Check | Do | Must see |
|---|---|---|
| L1, AC-8 | A first review on Codex with an **API key** | one charge row, kind `REVIEW`, equal to the usage that the run reported |
| L2, AC-9 | A second commit that fixes one finding | one `RECONCILE` run; the agent has `/inputs/prior-findings.md`; the fixed thread is closed, the others stay |
| L3, AC-10 | A reply in a finding thread | one `FOLLOWUP` run, one posted answer, one charge |
| L4 | A push while a reply **and** a review run | the review run ends `CANCELLED` and its pods go; the reply is posted |
| L5, AC-15 | The fork artyomsv/spire-test#106 on **Claude Code**, API key | a posted review; the egress record holds `api.anthropic.com` only |
| L6, AC-15 | The same with `SPIRE_RUN_CREDENTIAL_PROXY_MODE=OFF` on the test worker | refused `fork_requires_credential_proxy`; no object in the run namespace. Then set the mode back |
| L7, AC-13 | A made-up key `TEST-…`, with the other keys of its kind switched off for the check | `CREDENTIAL_REJECTED`; the key is marked. Then delete it and switch the others on |
| L8 | A re-review and a reply on Claude Code | as L2 and L3 |

- [ ] **Step 1:** Run L1 to L8. After each: the run row, the charge rows, `run_egress`, and the objects left in the
  run namespace.
- [ ] **Step 2:** A defect goes back to a failing test and a fix in this pull request, then its check runs again.
- [ ] **Step 3:** Write the record: what was done, what was seen with UTC times, what differed, what it does not cover.
- [ ] **Step 4:** Put the repository settings back to what slice 3 left. The test pull requests stay open.

---

### Task 5: The self-check on DOKS (M5-AC-24, the live half) **[OK]**

- [ ] **Step 1 [OK]: Ask the operator for the cluster and a time.** Nothing runs on DOKS before their word. Never the
  production cluster.
- [ ] **Step 2:** Install the chart (simple preset) in two new namespaces, `test-spire` and `test-spire-runs`, with no
  ingress, no repository, no key. Read the run worker's log: the self-check passes.
- [ ] **Step 3:** Delete `default-deny` in `test-spire-runs` and restart the worker: it refuses `default_deny_missing`.
- [ ] **Step 4:** `helm uninstall`, delete both namespaces and their volumes, and list what is left: nothing.
- [ ] **Step 5:** Write it into the acceptance record. A whole review on DOKS stays open in `docs/UNVERIFIED.md`.

---

### Task 6: Records

**Files:** `docs/UNVERIFIED.md` (slice 1, 2 and a new slice 4 entry), `docs/HISTORY.md`, `CLAUDE.md`,
`docs/factory/RUN-TOPOLOGY.md` §6B.3, the spec's slices table, `deploy/README.md` ("Tested on").

- [ ] **Step 1:** Remove only the claims that this slice proved, each with its proof. Add what it did not prove.
- [ ] **Step 2: Commit** `Record the live proof of the whole review lane`, push, `request-review`, wait for CI and mole.
- [ ] **Step 3:** Merge only on the operator's word.

## Not in this slice

A review that runs whole on DOKS; GitLab and Bitbucket forks; arm64; log rotation in a long run; two run workers; seat
sign-in in a cluster (slice 5's own live proof); factory builds on Kubernetes.
