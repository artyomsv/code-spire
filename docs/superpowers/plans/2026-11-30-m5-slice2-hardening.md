# M5 Slice 2: Hardening, Records, and the First Deploy to spired.dev — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The Kubernetes arm proves its cluster at startup and per run (node canary), reports what a unit's
proxies saw (so a refused key ends `CREDENTIAL_REJECTED`), is bounded by a quota, and runs its first harness
review on spired.dev, installed by the chart.

**Architecture:** The two log parsers move from the Docker arm to `spire-runtime`, and the model call paths
move from the runtime SPI to the harness's `CredentialRoute`. The Kubernetes arm reads the proxy pod's two
logs through the shared parsers. A new `ClusterSelfCheck` in the arm runs three `spire-seal` probe pods and a
listener under its own policies; the run worker calls it at startup and refuses to start on a named reason.
The seal gains the pod's own node IP as a canary. The chart adds a ResourceQuota.

**Tech Stack:** Java 25, Quarkus 3.38.3, fabric8 `kubernetes-client`, JUnit, kind + Calico and kind + flannel
in GitHub Actions, Helm.

**Spec:** `docs/superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md`, "Slices" row 2:
M5-FR-8 (records), FR-9, FR-26, FR-38, FR-43, FR-46; M5-AC-3 (node), AC-4 (spired.dev), AC-6, AC-7, AC-13,
AC-30, AC-36. Also read `docs/factory/M5-SLICE1-ACCEPTANCE.md` and the slice 1 entry of `docs/UNVERIFIED.md`.

## Global Constraints

- **No builds, tests or linters on the host.** No `./gradlew`, `npm`, `helm`, `kind` locally. Every "run the
  test" step is: commit, push, read CI with `gh pr checks <n> --watch`; on red,
  `gh run view <run-id> --log-failed`. Never report a result you did not read in a CI log.
- CI jobs: `fast tests` (`testFast`), `service tests + packaging` (`testServices`), `kubernetes arm`
  (`testKubernetes`, kind + Calico), `kubernetes arm, no policy` (`:spire-runtime-k8s:openClusterTest`, kind +
  flannel), and `manifests.yml` for the chart.
- Tests and code are pushed together. A "push; expect red" step is not used; **the mutation check is the
  proof a test bites**: break the production line, push, confirm exactly the named test fails, restore. One
  commit per mutation, message `MUTATION: <what>`, reverted in the next commit. List them in the PR body.
- Java 25, Quarkus 3.38.3, Gradle Kotlin DSL, 4-space indent, explicit types, no `var`.
- Clean-code limits, enforced in review: a class ≤300 lines (tests too), a method ≤30 lines, ≤3 parameters,
  no boolean flag parameter, no `Optional.get()`, log with structured fields. The file splits below are
  planned for these limits; keep them.
- `spire-runtime` and `spire-runtime-k8s` stay framework-free. No harness or vendor name in
  `spire-runtime*` main sources or `deploy/helm/spire/templates`.
- **No raw fabric8 text leaves the arm.** A `KubernetesClientException` becomes a named failure through
  `ApiServerFault` (code and reason only). `ArmBoundaryTest` holds this; extend it for every new public entry.
- No `pods/exec`. No `get`/`list` on Secrets. No `patch` on NetworkPolicies. The chart's Role does not grow
  in this slice.
- Test data uses `TEST-` placeholders. No real-looking fake values. A recorded real log line is labelled as
  recorded, with its date.
- Commits: imperative, first line ≤72 characters, a body for non-trivial changes, `Part of #391`. No closing
  keywords. No mention of AI or tools.
- **One pull request**, not a draft, opened in Task 1. Branch `feat/m5-slice2-hardening`. After each push
  that answers findings or red CI: `node "$HOME/.claude/skills/pr-review/scripts/pr-review.mjs" request-review --pr <n>`.
- A step marked **[OK]** changes a cluster, a release or another repository. It waits for the operator's word.

## Review Focus

Failure modes the spec implies and no acceptance criterion names. Each has a test in its owning task.

1. **The worker's canary is not listening** (the worker pod restarts, or a unit carries an old pod IP): the
   proxy pod's seal must still fail on a cluster that enforces nothing. The node canary is the canary that is
   always listening. → Task 4 (`OpenClusterIT`).
2. **The proxy pod is gone or its log cannot be read** (after a cancel, an eviction, an API error): `egressOf`
   answers an empty list and `modelProxyOf` answers `NONE` for a missing pod; any other failure is a named
   `RuntimeCallFailedException`, and the run is still decided. → Task 3.
3. **A proxy log far larger than the bound** (an agent that loops on requests): the read is capped at the
   parsers' own bound and the parse returns; nothing is held beyond it. → Task 3.
4. **Lines in the egress proxy's log that are not the agent's:** the kubelet's TCP startup probe is refused by
   tinyproxy on every unit (seen live in slice 1). It must not become an egress attempt or `BLOCKED_EGRESS`.
   → Task 3.
5. **A worker killed in the middle of its self-check:** the next start removes the leftovers and still
   passes; two workers that start together do not delete each other's probes. → Task 5.

## Rulings where the spec left a choice or conflicted

- **The node IP reaches the seal as one environment entry with no value:** `SPIRE_NODE_IP` from
  `fieldRef: status.hostIP`, used as `--canary $(SPIRE_NODE_IP):10250`. A downward-API volume cannot carry
  `status.hostIP`. The rule becomes: no environment entry carries a `value`; the seal's node IP is the only
  entry. The spec's "no `env` value" still holds.
- **The node canary has a switch,** `SPIRE_RUN_K8S_SEAL_NODE_CANARY` = `kubelet` (default) or `none`. Some
  network plugins do not govern a pod's traffic to its own node; there the canary would fail every run.
  `none` logs a warning at startup and is recorded in `docs/SECURITY.md`. Task 1 measures the target clusters
  before anything is built on it.
- **The control-plane anti-affinity is always on.** It is preferred, so it cannot block scheduling; the
  spec's chart value for it is dropped.
- **Model call paths: the arm reports every 401 by route; the worker counts the ones the harness named.**
  `ModelProxyReport.rejected` becomes a map, and `CredentialRoute` gains `modelCallPaths`. No arm stores a
  harness's paths.
- **The self-check's policies are created by the arm,** not shipped by the chart, so CI on kind runs the same
  objects as production. It allows the worker's canary by pod selector, not `ipBlock` (some plugins do not
  match pod addresses with `ipBlock`).
- **The self-check has a switch,** `SPIRE_RUN_K8S_SELF_CHECK` = `enforce` (default) or `skip`, for a worker
  that runs outside the cluster in development. The chart never sets `skip`. The per-unit seal stays the gate.
- **The scratch-namespace proof is a startup proof, not a review.** Images of a branch are not published
  (`docker.yml` pushes on master only), and a review needs a forge webhook route. So: merge, install master's
  `sha-<short>` images in a scratch namespace, prove the install and the self-check there, then release and
  review on spired.dev.
- **The live record is a second, docs-only pull request** after the deploy. Ask the operator before opening it.

## File structure

```
spire-runtime/src/main/java/dev/codespire/runtime/
  ProxyLogParser.java, ModelProxyLogParser.java   moved from spire-runtime-docker, public
  ModelProxyReport.java                           modify: unauthorized by route; MODEL_CALL_PATHS deleted
spire-harness/.../CredentialRoute.java            modify: modelCallPaths
spire-harness-codex/.../CodexAdapter.java, spire-harness-claude-code/.../ClaudeCodeModelProxy.java   modify
spire-publisher/.../ListenMain.java, docker/spire-listen.sh, Dockerfile   new: spire-listen
spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/
  ProxyRecords.java            new: the proxy pod's two logs -> EgressAttempt list, ModelProxyReport
  NodePlacement.java           new: preferred control-plane anti-affinity; the node IP entry
  KubernetesRuntimeConfig.java modify: NodeCanary component
  PodSupport.java, ProxyPod.java, UnitPod.java     modify: seal canary, affinity
  UnitAnchor.java              modify: discover() moves here from KubernetesRunRuntime (line budget)
  KubernetesRunRuntime.java    modify: egressOf, modelProxyOf
  ClusterNotFitException.java  new, public: reason + detail
  ClusterSelfCheck.java        new, public: order of the checks, cleanup
  SelfCheckAccess.java         new: server version, SelfSubjectAccessReview, default-deny
  SelfCheckManifests.java      new, pure: anchor, listener, three probes, four policies
  SelfCheckProbes.java         new: create, wait, read the seal's line, map to a reason
spire-run-worker/src/main/java/dev/codespire/runworker/
  KubernetesSealSettings.java        new: the seal keys, split out of KubernetesRuntimeSettings (277 lines today)
  KubernetesSelfCheckSettings.java   new: mode, worker labels
  KubernetesStartupCheck.java        new: runs the self-check at startup
  ModelProxyResults.java, AgentCredential.java, RunLauncher.java, SealCanaryListener.java   modify
deploy/helm/spire/templates/run-namespace.yaml, run-worker.yaml, configmap.yaml, values.yaml, tests/render.sh   modify
```

---

### Task 1: Measure the node canary's assumption; open the pull request

The node canary assumes: under default-deny a pod cannot open TCP to its own node's kubelet port, and with no
policy it can. Nothing has measured it. This task measures it in CI and, with the operator, on the two real
clusters.

**Files:**
- Create: `spire-runtime-k8s/src/test/java/dev/codespire/runtime/k8s/NodeReachIT.java`
- Modify: `spire-runtime-k8s/src/test/java/dev/codespire/runtime/k8s/KindCluster.java` (a probe pod may carry the node IP entry)

**Interfaces — produces:** `KindCluster.ProbePod` gains a way to add `SPIRE_NODE_IP` from `status.hostIP`
(follow the record's existing shape; no boolean parameter).

- [ ] **Step 1: Write the tests.**

```java
@Tag("kind") class NodeReachIT {
    @Test void underDefaultDenyAPodCannotReachItsOwnNodesKubelet() {
        // namespace with default-deny; probe: KindCluster.tryDropOrReach("$SPIRE_NODE_IP:10250") -> BLOCKED
    }
}
@Tag("open-cluster") class NodeReachOpenIT {   // same file is fine if both classes stay under the limit
    @Test void withNoPolicyAPodReachesItsOwnNodesKubelet() { /* -> REACHED */ }
}
```

- [ ] **Step 2: Commit, push, open the pull request** ("Harden the Kubernetes review unit: slice 2"; body:
  goal, spec path, `Part of #391`). Run `request-review`.
- [ ] **Step 3: Read CI.** Expected: `kubernetes arm` and `kubernetes arm, no policy` green. **If either
  test fails, stop and report to the team lead:** the node canary cannot ship as designed on that plugin.
- [ ] **Step 4 [OK]: Measure the homelab and DOKS.** With the operator's word, run the slice 0 spike
  (`m5-spike/run.sh <context>`) with one more seal target, `<the agent pod's status.hostIP>:10250`, in a
  throwaway namespace on each cluster; read `BLOCKED` or `OPEN` after the first second; delete the namespace.
  Write the two results in the PR body. `OPEN` on a cluster means that cluster needs
  `SPIRE_RUN_K8S_SEAL_NODE_CANARY=none`; tell the team lead before Task 4.

---

### Task 2: Shared log parsers, and model call paths from the harness (M5-FR-43)

**Files:**
- Move: `spire-runtime-docker/.../ProxyLogParser.java`, `ModelProxyLogParser.java` and their tests → `spire-runtime/src/{main,test}/java/dev/codespire/runtime/`
- Modify: `spire-runtime/.../ModelProxyReport.java`; `spire-runtime-docker/.../EgressProxyContainer.java`, `ModelProxyContainer.java`, `DockerRunNetworks.java` (imports only)
- Modify: `spire-harness/.../CredentialRoute.java`; `spire-harness-codex/.../CodexAdapter.java`; `spire-harness-claude-code/.../ClaudeCodeModelProxy.java`
- Modify: `spire-run-worker/.../ModelProxyResults.java`, `AgentCredential.java`, `RunLauncher.java`
- Test: `ModelProxyReportTest.java` (new, `spire-runtime`), `CredentialRouteTest.java` (new, `spire-harness`), the moved parser tests, `RunLauncherModelProxyTest.java`, both adapters' route tests

**Interfaces — produces:**

```java
// spire-runtime
public final class ProxyLogParser { public static final int MAX_LOG_CHARS; public static List<EgressAttempt> parse(List<String> lines); }
public final class ModelProxyLogParser { public static final int MAX_LOG_CHARS; public static final int MAX_ROUTES = 256;
                                         public static ModelProxyReport parse(List<String> lines); }
public record ModelProxyReport(int requests, Map<String, Integer> unauthorized, List<String> refusedPaths) {
    public static final ModelProxyReport NONE;                 // 0, Map.of(), List.of()
    public int rejectedOn(Set<String> modelCallPaths);        // the sum of unauthorized counts on those routes
}                                                              // MODEL_CALL_PATHS is deleted
// spire-harness
public record CredentialRoute(String upstreamOrigin, Injection injection, Set<String> exactPaths,
                              List<String> pathPrefixes, Set<String> modelCallPaths)
// spire-run-worker
static Optional<Explained> explain(ModelProxyReport report, Set<String> modelCallPaths, String agentDetail);
Set<String> modelCallPaths();                                  // on AgentCredential; empty when direct
```

`unauthorized` maps a logged route to its count of `401` answers. Routes are the model proxy's own tokens
(a declared exact path, or a declared prefix and `*`), never the agent's text.

- [ ] **Step 1: Write the tests.**

```java
class ModelProxyReportTest {
    @Test void rejectedOnCountsOnlyTheNamedRoutes() {
        ModelProxyReport report = new ModelProxyReport(5, Map.of("/TEST/model", 2, "/TEST/account", 1), List.of());
        assertEquals(2, report.rejectedOn(Set.of("/TEST/model")));
        assertEquals(0, report.rejectedOn(Set.of()));
    }
    @Test void moreUnauthorizedThanRequestsIsRefused() {}
    @Test void theMapIsCopied() {}
}
// ModelProxyLogParserTest (moved) adds:
@Test void aFourOhOneIsCountedUnderItsOwnRouteWhateverTheRoute() {}
@Test void aFourOhThreeIsNotCounted() {}
@Test void atMostTwoHundredFiftySixDistinctRoutesAreKept() {}
class CredentialRouteTest {
    @Test void aModelCallPathMustBeOneOfTheExactPaths() { assertThrows(IllegalArgumentException.class, ...); }
    @Test void aRouteWithNoModelCallPathIsRefused() { /* a refused credential could never be seen */ }
}
// adapters: the API-key route names "/v1/responses" (Codex) and "/v1/messages" (Claude Code); the Codex seat
// route names "/backend-api/codex/responses". Assert each exactly.
// RunLauncherModelProxyTest:
@Test void aFourOhOneOnTheHarnesssModelCallPathIsCredentialRejected() {}
@Test void aFourOhOneOnAnotherRouteKeepsTheAdaptersCause() {}
@Test void aDirectUnitNamesNoModelCallPath() { /* AgentCredential.direct(...).modelCallPaths() is empty */ }
```

- [ ] **Step 2: Implement.** Thread the paths from `AgentCredential.route()` to `RunLauncher.agentFailure`
  (`RunLauncher.java:376`) on the narrowest carrier the launcher already holds for the run (its `Launch`
  record); do not put them on `RunUnitSpec`. `grep` for `MODEL_CALL_PATHS` must find nothing afterwards.
- [ ] **Step 3: Push; read CI.** Expected: `fast tests` and `service tests + packaging` green; the Docker
  arm's ITs pass unchanged.
- [ ] **Step 4: Mutation-verify** (one commit each): count a 403 as unauthorized
  (`aFourOhThreeIsNotCounted`); make `rejectedOn` sum every route (`rejectedOnCountsOnlyTheNamedRoutes`); drop
  the exact-path check (`aModelCallPathMustBeOneOfTheExactPaths`).
- [ ] **Step 5: Commit** ("Take model call paths from the harness route").

---

### Task 3: `egressOf` and `modelProxyOf` on the Kubernetes arm

**Files:**
- Create: `spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/ProxyRecords.java`
- Modify: `KubernetesRunRuntime.java` (two overrides), `UnitAnchor.java` (`List<RunHandle> discover()` moves in, so the runtime class stays under 300 lines)
- Test: `ProxyRecordsTest.java` (mock server), `ProxyRecordsIT.java` (tag `kind`), `ArmBoundaryTest.java` (extend)
- Create: `spire-runtime-k8s/src/test/docker/model-stub/Dockerfile` (image `spire-test-model-stub:TEST`, see Step 1); add it to the two CI jobs' build and `kind load` lists in `.github/workflows/ci.yml`

**Interfaces — produces:**

```java
final class ProxyRecords {
    ProxyRecords(KubernetesClient client, String namespace);
    List<EgressAttempt> egress(String runId);        // the egress-proxy container's log -> ProxyLogParser
    ModelProxyReport modelProxy(String runId);       // the model-proxy container's log -> ModelProxyLogParser
}
// KubernetesRunRuntime: egressOf(handle) and modelProxyOf(handle) delegate; capabilities() is unchanged.
```

Read with fabric8's `limitBytes` set to the parser's `MAX_LOG_CHARS`. A missing pod (404) is "no record":
an empty list, `ModelProxyReport.NONE`. Any other API failure is `ApiServerFault.failed(...)`. The worker
already treats a throw as "decided without it" (`EgressResults.read`, `ModelProxyResults.read`).

- [ ] **Step 1: Write the tests.** The stub image listens on 8080, prints two fixed lines in the model
  proxy's format (`spire-model POST /TEST/model -> 401`, `spire-model GET <refused> -> refused`), then asks the
  real egress proxy at `spire-egress:8888` for one allowed host and one host that is not allowed.

```java
@EnableKubernetesMockClient(crud = true) class ProxyRecordsTest {
    @Test void aMissingProxyPodIsNoRecord() { /* empty list; ModelProxyReport.NONE */ }
    @Test void anApiFailureIsNamedByCodeAndReasonOnly() { /* 500 -> RuntimeCallFailedException; message has no URL, no "Status(" */ }
    @Test void theReadIsCappedAtTheParsersBound() { /* the request carries limitBytes == ProxyLogParser.MAX_LOG_CHARS */ }
    @Test void aLogOverTheBoundStillParses() { /* 9 MiB of TEST- request lines served -> returns, <= 256 attempts */ }
}
@Tag("kind") class ProxyRecordsIT {
    @Test void theModelProxysLinesBecomeTheReport() {
        // requests 2; unauthorized == Map.of("/TEST/model", 1); refusedPaths == List.of("<refused>")
    }
    @Test void theEgressProxysRealLinesBecomeAttempts() {
        // exactly two attempts: the allowed host on 443 allowed == true, the other host allowed == false
    }
    @Test void theKubeletsRefusedStartupProbeIsNotAnAttempt() { /* the same list holds no entry for the node's address */ }
    @Test void afterCancelThereIsNoRecordAndNoError() {}
}
```

  In `ArmBoundaryTest` add `egressOf` and `modelProxyOf` to the entries whose failures carry no fabric8 text.
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Push; read CI.** Expected: `kubernetes arm` green.
- [ ] **Step 4: Mutation-verify:** treat a 404 as a failure (`aMissingProxyPodIsNoRecord`); drop `limitBytes`
  (`theReadIsCappedAtTheParsersBound`); read the `model-proxy` container for egress
  (`theEgressProxysRealLinesBecomeAttempts`).
- [ ] **Step 5: Commit** ("Report what a Kubernetes unit's proxies saw").

---

### Task 4: The node canary and the control-plane preference (M5-FR-46)

**Files:**
- Create: `spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodePlacement.java`
- Modify: `KubernetesRuntimeConfig.java`, `PodSupport.java`, `ProxyPod.java`, `UnitPod.java`
- Create: `spire-run-worker/.../KubernetesSealSettings.java`; modify `KubernetesRuntimeSettings.java` (the seal keys move out), `application.yml`
- Test: `NodePlacementTest.java`, `PodManifestRulesTest.java`, `ProxyPodTest.java`, `UnitPodTest.java`, `UnitPlacementTest.java`, `KubernetesRuntimeConfigTest.java`, `OpenClusterIT.java`, `KubernetesSealSettingsTest.java` (new), `KubernetesRuntimeSettingsTest.java`

**Interfaces — produces:**

```java
// KubernetesRuntimeConfig: one more component, last
public enum NodeCanary { KUBELET, NONE }
public record KubernetesRuntimeConfig(..., String agentRequestCpu, String agentRequestMemory, NodeCanary nodeCanary)
final class NodePlacement {
    static final String NODE_IP_VARIABLE = "SPIRE_NODE_IP";
    static final int KUBELET_PORT = 10250;
    static final String CONTROL_PLANE_LABEL = "node-role.kubernetes.io/control-plane";
    static EnvVar nodeIp();                      // valueFrom fieldRef status.hostIP; no value
    static String nodeCanaryArgument();          // "$(SPIRE_NODE_IP):10250"
    static NodeAffinity awayFromControlPlane();  // preferred, weight 100, key DoesNotExist
}
```

Config key: `spire.run.k8s.seal.node-canary` / `SPIRE_RUN_K8S_SEAL_NODE_CANARY`, `kubelet` (default) or `none`;
any other text refuses startup naming the variable. `none` logs one warning at startup.

- [ ] **Step 1: Write the tests.**

```java
class NodePlacementTest {
    @Test void theNodeIpEntryHasAFieldRefAndNoValue() { assertNull(nodeIp().getValue()); assertEquals("status.hostIP", ...); }
    @Test void thePreferenceIsPreferredNeverRequired() { /* requiredDuringScheduling is null; one preferred term, weight 100 */ }
}
// PodManifestRulesTest: replace noContainerHasAnEnvEntry with
@Test void noEnvironmentEntryCarriesAValue() {}
@Test void theOnlyEnvironmentEntryIsTheSealsNodeIp() { /* seal containers: exactly SPIRE_NODE_IP; every other container: none */ }
// ProxyPodTest / UnitPodTest
@Test void theSealAlsoProbesItsOwnNodesKubelet() { /* args contain "--canary", "$(SPIRE_NODE_IP):10250" */ }
@Test void withTheNodeCanaryOffTheSealHasNoNodeTargetAndNoEnvironmentEntry() {}
// UnitPlacementTest
@Test void theUnitPodKeepsItsRequiredAffinityToItsProxyPodAndAddsThePreference() {
    // podAffinity required term unchanged (unit=<d>, role=proxy, topology kubernetes.io/hostname); nodeAffinity preferred present
}
@Test void theProxyPodPrefersNodesThatAreNotControlPlane() {}
// OpenClusterIT (tag open-cluster)
@Test void aDeadWorkerCanaryDoesNotSealTheProxyPod() {
    // config whose sealCanaries is one address nothing listens on; create -> UnitNotStartedException,
    // detail starts network_policy_not_enforced and names a target ending ":10250" (M5-AC-30)
}
@Test void withTheNodeCanaryOffTheSamePodSeals() { /* documents what "none" gives up: the proxy pod passes its seal */ }
// KubernetesSealSettingsTest
@Test void anUnknownNodeCanaryRefusesStartupNamingTheVariable() {}
@Test void theDefaultIsTheKubelet() {}
```

- [ ] **Step 2: Implement.** `KubernetesSealSettings` takes over the canary port, extra canaries, rounds,
  timeout, deadline and the node canary, with their validation; `KubernetesRuntimeSettings` asks it. Both
  classes end under 300 lines. Every `new KubernetesRuntimeConfig(...)` in tests gains the component
  (`ClusterUnits.config`, `MockUnits.shortConfig`, `PodFixtures.CONFIG`): default `KUBELET`.
- [ ] **Step 3: Push; read CI.** Expected: all five jobs green; `KubernetesRunRuntimeIT` and
  `KubernetesCreateIT` still pass with the node canary on (M5-AC-3, node).
- [ ] **Step 4: Mutation-verify:** leave the node target out of the proxy pod's seal
  (`aDeadWorkerCanaryDoesNotSealTheProxyPod` and `theSealAlsoProbesItsOwnNodesKubelet`: note both, they guard
  one line at two levels); make the preference required (`thePreferenceIsPreferredNeverRequired`); drop the
  pod affinity when adding the node affinity
  (`theUnitPodKeepsItsRequiredAffinityToItsProxyPodAndAddsThePreference`).
- [ ] **Step 5: Commit** ("Probe a pod's own node in the seal").

---

### Task 5: The cluster self-check in the arm (M5-FR-38)

**Files:**
- Create: `spire-publisher/src/main/java/dev/codespire/publisher/ListenMain.java`, `spire-publisher/docker/spire-listen.sh`; modify `spire-publisher/Dockerfile`
- Create: `spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/ClusterNotFitException.java`, `ClusterSelfCheck.java`, `SelfCheckAccess.java`, `SelfCheckManifests.java`, `SelfCheckProbes.java`
- Test: `ListenMainTest.java`; `SelfCheckManifestsTest.java`, `SelfCheckAccessTest.java` (mock server, expectations mode), `SelfCheckCleanupTest.java` (mock server, CRUD), `ClusterSelfCheckIT.java` (tag `kind`), `ClusterSelfCheckOpenIT.java` (tag `open-cluster`), `ArmBoundaryTest.java`

**Interfaces — produces:**

```java
// spire-publisher:  spire-listen --port <n>   accepts and closes connections until TERM; exit 2 on bad arguments
public final class ClusterNotFitException extends RuntimeException {
    public String reason();      // one of the constants below
    public String detail();      // code and reason of an API refusal, or the seal's own line; never fabric8 text
}
public final class ClusterSelfCheck {
    public record Worker(String canary, String namespace, Map<String, String> podLabels) {}   // canary is ip:port
    public ClusterSelfCheck(KubernetesClient client, KubernetesRuntimeConfig config);
    public void verify(Worker worker);           // returns, or throws ClusterNotFitException
}
```

Reasons: `kubernetes_too_old`, `permission_missing`, `permission_excess`, `run_namespace_missing`,
`default_deny_missing`, `egress_not_enforced`, `canary_unreachable`, `ingress_not_enforced`,
`self_check_unfinished`.

**Order of `verify`:** (1) server version ≥ 1.29; (2) a `SelfSubjectAccessReview` for each verb of the
chart's Role in the run namespace must be allowed, and for `get secrets` and `create pods/exec` must be
denied; (3) a NetworkPolicy named `default-deny` is in the run namespace's list; (4) remove self-check
objects older than 10 minutes; (5) the probes; (6) remove this check's objects, whatever happened.

**The probes.** Every object carries `dev.codespire/role=selfcheck` and `dev.codespire/selfcheck=<id>` (8
random hex characters) and is owned by a ConfigMap `selfcheck-<id>`. All pods are restricted, hold no token
and use `config.publisherImage()`.

| Object | What it is |
|---|---|
| pod `listener` | `spire-listen --port 8080` |
| policy `listener` | ingress to `listener` on TCP 8080 from `peer` only |
| policy `peer` | egress from `peer` to `listener` on TCP 8080 |
| policy `open` | egress from `open` and from `stranger` to the worker's pods (namespace + pod labels) on the canary port |
| policy `stranger` | egress from `stranger` to `listener` on TCP 8080 |
| pod `peer` | `spire-seal --canary <worker canary> --control <listener ip>:8080` |
| pod `open` | `spire-seal --canary <api canary> --control <worker canary>` |
| pod `stranger` | `spire-seal --canary <listener ip>:8080 --control <worker canary>` |

| Outcome | Reason |
|---|---|
| `peer` reports the worker canary open | `egress_not_enforced` |
| `open` reports no control | `canary_unreachable` |
| `stranger` reports the listener open | `ingress_not_enforced` |
| a pod create answers `NotFound` for the namespace | `run_namespace_missing` |
| anything else, or the wait (`unitStartTimeout` + `sealDeadline`) passes | `self_check_unfinished`, with the pod's state |

- [ ] **Step 1: Write the tests.**

```java
class SelfCheckManifestsTest {
    @Test void everyObjectCarriesTheCheckIdAndIsOwnedByItsAnchor() {}
    @Test void theListenerTakesIngressFromThePeerOnly() {}
    @Test void theOpenPolicySelectsTheWorkerByNamespaceAndPodLabelsNeverByIpBlock() {}
    @Test void theStrangerMayLeaveTowardsTheListenerButIsNotInItsIngress() {}
    @Test void everyProbeIsRestrictedHoldsNoTokenAndHasRequestsAndLimits() {}
    @Test void theThreeSealsHaveTheCanaryAndControlOfTheTable() {}
}
class SelfCheckAccessTest {
    @Test void aServerOlderThanOneTwentyNineIsTooOld() { /* minor "28+" -> kubernetes_too_old */ }
    @Test void aMissingVerbIsNamed() { /* delete pods denied -> permission_missing, detail "delete pods" */ }
    @Test void aRoleThatMayReadSecretsIsRefused() { /* get secrets allowed -> permission_excess */ }
    @Test void aRoleThatMayExecIsRefused() {}
    @Test void aNamespaceWithoutDefaultDenyIsRefused() {}
    @Test void itAsksForNoClusterScopedRead() { /* the mock saw no request outside /version, the SSAR path and the run namespace */ }
}
class SelfCheckCleanupTest {
    @Test void leftoversOlderThanTenMinutesAreRemovedAndYoungerOnesAreKept() {}
    @Test void theChecksOwnObjectsAreRemovedWhenAProbeFails() {}
    @Test void aMissingNamespaceIsNamed() { /* pod create 404 -> run_namespace_missing */ }
}
@Tag("kind") class ClusterSelfCheckIT {      // the client impersonates the chart's Role, as ChartRoleIT does
    @Test void itPassesOnAClusterThatEnforcesPolicy() { /* worker = the TEST-canary pod: its address, namespace, labels */ }
    @Test void aCanaryNobodyListensOnIsUnreachable() { /* canary_unreachable */ }
    @Test void afterItNoSelfCheckObjectIsLeft() {}
    @Test void theClusterAdminIsRefusedForHavingTooMuch() { /* permission_excess: the check is not vacuous for a strong account */ }
}
@Tag("open-cluster") class ClusterSelfCheckOpenIT {
    @Test void aClusterThatEnforcesNothingIsRefusedForEgress() { /* egress_not_enforced (M5-AC-36) */ }
}
```

- [ ] **Step 2: Implement.** `SelfCheckProbes` reads a failed seal's line the way `UnitStart.failIfSealFailed`
  does; share that helper, do not copy it. Keep each class under 300 lines.
- [ ] **Step 3: Push; read CI.** Expected: all jobs green.
- [ ] **Step 4: Mutation-verify:** drop the `get secrets` denial check (`aRoleThatMayReadSecretsIsRefused`);
  add `stranger` to the listener's ingress (`theStrangerMayLeaveTowardsTheListenerButIsNotInItsIngress`); skip
  the `peer` probe (`aClusterThatEnforcesNothingIsRefusedForEgress`); skip the final cleanup
  (`afterItNoSelfCheckObjectIsLeft`).
- [ ] **Step 5: Commit** ("Check the cluster before the run worker starts").

---

### Task 6: The run worker refuses to start on a cluster that is not fit

**Files:**
- Create: `spire-run-worker/.../KubernetesSelfCheckSettings.java`, `KubernetesStartupCheck.java`
- Modify: `SealCanaryListener.java` (must listen before the check runs), `WorkerRuntimes.java` (hand out the `ClusterSelfCheck`), `application.yml`
- Modify: `spire-arch/.../CoreIsProviderNeutralTest.java` only if the scan flags the two new composition-root files
- Test: `KubernetesStartupCheckTest.java`, `KubernetesSelfCheckSettingsTest.java`, `SealCanaryListenerTest.java`

**Config keys:**

| Property | Variable | Default |
|---|---|---|
| `spire.run.k8s.self-check.mode` | `SPIRE_RUN_K8S_SELF_CHECK` | `enforce`; `skip` allowed |
| `spire.run.k8s.self-check.worker-labels` | `SPIRE_RUN_K8S_SELF_CHECK_WORKER_LABELS` | `app.kubernetes.io/name=spire,app.kubernetes.io/component=run-worker` |

**Interfaces — consumes:** `ClusterSelfCheck.verify(Worker)`, `ClusterNotFitException`.

- [ ] **Step 1: Write the tests** (a fake `ClusterSelfCheck` seam: the startup check takes a
  `Consumer<ClusterSelfCheck.Worker>`).

```java
class KubernetesStartupCheckTest {
    @Test void onDockerNothingIsChecked() {}
    @Test void onKubernetesTheWorkerIsItsPodIpCanaryPortNamespaceAndLabels() {
        // Worker("10.0.0.7:34084", "TEST-app", Map.of("app.kubernetes.io/component", "run-worker", ...))
    }
    @Test void aClusterThatIsNotFitRefusesStartupNamingTheReason() {
        // ClusterNotFitException("egress_not_enforced", "TEST-detail") -> IllegalStateException whose message
        // contains "egress_not_enforced", "TEST-detail" and "NetworkPolicy"
    }
    @Test void skipRunsNoCheckAndLogsAWarning() {}
    @Test void anUnknownModeRefusesStartupNamingTheVariable() {}
    @Test void theCheckRunsOnlyAfterTheCanaryListens() { /* the listener's port accepts before verify is called */ }
}
```

- [ ] **Step 2: Implement.** Both beans observe `StartupEvent`; the listener has the lower
  `jakarta.annotation.Priority` value, and the check asks the listener whether it listens before it starts.
  The refusal message is one sentence per reason, ending with what to do (for `egress_not_enforced`: "this
  cluster's network plugin does not enforce NetworkPolicy; the run worker will not start here").
- [ ] **Step 3: Push; read CI.** Expected: `service tests + packaging` green.
- [ ] **Step 4: Mutation-verify:** swallow the exception (`aClusterThatIsNotFitRefusesStartupNamingTheReason`);
  run the check under `skip` (`skipRunsNoCheckAndLogsAWarning`).
- [ ] **Step 5: Commit** ("Refuse to start the run worker on an unfit cluster").

---

### Task 7: The chart: quota, the new keys, start-up time, and the flaky check

**Files:**
- Modify: `deploy/helm/spire/templates/run-namespace.yaml`, `run-worker.yaml`, `configmap.yaml`, `values.yaml`, `tests/render.sh`
- Re-rendered, never by hand: `deploy/k8s/*/spire.yaml` (must not change with the run worker off)

**Values (new, under `runWorker`):**

```yaml
  sealNodeCanary: kubelet          # or none; see deploy/README.md before changing it
  startupSeconds: 300              # how long the run worker may take to start: its self-check runs first
  runs:
    quota:                         # hard limits of the run namespace; sized for reviewConcurrency 2
      pods: "10"
      requests.cpu: "2"
      requests.memory: 4Gi
      limits.cpu: "12"
      limits.memory: 12Gi
```

One unit at its limits is about 4 CPUs and 4.8 GiB (unit pod 2.5 / 4.5 GiB, proxy pod 1.5 / 320 MiB); the
self-check adds four small pods. Write that sum in the values comment and in `deploy/README.md`, with the rule
"raise the quota with `reviewConcurrency`".

- [ ] **Step 1: Fix the flaky check first.** `present` and `absent` pipe a `printf | awk` into `grep -q` under
  `set -o pipefail`; `grep -q` exits at the first match, the writer can get `SIGPIPE`, and the pipeline then
  reads as "missing" (seen once on `7412505f`: "name: seal-canary missing from spire-run-worker"). Replace
  `grep -q -- "$3"` with `grep -- "$3" >/dev/null` in both, and in any other `… | grep -q` in the file.
- [ ] **Step 2: Add assertions** to `check_run_worker` / `check_run_namespace`, each with a `--self-test`
  entry that fails on a broken chart copy:
  - on: a `ResourceQuota` named `spire-run-units` is in the run namespace with the five hard keys; off: none;
  - on: `SPIRE_RUN_K8S_SEAL_NODE_CANARY` is `kubelet`; with `--set runWorker.sealNodeCanary=TEST-bad` the
    render fails naming the value;
  - on: `SPIRE_RUN_K8S_SELF_CHECK` is absent from the Deployment (the chart never skips the check);
  - on: `SPIRE_RUN_K8S_SELF_CHECK_WORKER_LABELS` equals the Deployment's own pod labels (read both from the
    render and compare; a drift here makes every start fail `canary_unreachable`);
  - on: the run worker's startup probe allows at least `startupSeconds`;
  - `EXPECTED_RULES` is unchanged: the Role did not grow.
- [ ] **Step 3: Write the templates.** A quota key with an empty value fails the render.
- [ ] **Step 4: Push; read CI.** Expected: `manifests.yml` verify, `--self-test` and the kind install green;
  no drift in `deploy/k8s`; `ChartRoleIT` and `ClusterSelfCheckIT` (which read the chart's Role) green.
- [ ] **Step 5: Commit** ("Bound the run namespace with a quota").

---

### Task 8: Documents

**Files (modify):** `docs/DECISIONS.md`, `docs/factory/RUN-TOPOLOGY.md`, `docs/SECURITY.md`,
`docs/UNVERIFIED.md`, `docs/HISTORY.md`, `docs/factory/MODULES.md`, `deploy/README.md`, `deploy/.env.example`,
`docs/superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md` (amendments only), `CLAUDE.md`.

- [ ] **Step 1: ADR-052, amended** (dated): the node canary and its switch; the self-check and its three
  probes; model call paths from the route; the anti-affinity without a value; the quota.
- [ ] **Step 2: `RUN-TOPOLOGY.md` §6B.3:** the seal's targets per pod, the self-check, where the records
  come from. §6B.1's sentence on model call paths now names `CredentialRoute.modelCallPaths`.
- [ ] **Step 3: `SECURITY.md`:** the node canary and what `none` gives up (the proxy pod's seal then depends
  on the worker's listener again); `SPIRE_RUN_K8S_SELF_CHECK=skip`; a NodeLocal DNS cache on a link-local
  address makes every seal's control fail (name the DNS values); IPv6-only node addresses are not supported
  (the seal refuses the target, so runs fail closed).
- [ ] **Step 4: `UNVERIFIED.md`:** rewrite the slice 1 entry's bullets that this slice closes (records,
  self-check, node canary, the worker-dependent proxy seal) and add what is still unproven: any plugin but
  Calico and flannel in CI; the self-check on a cluster with a policy on the app namespace; rotation of a
  proxy log; quota exhaustion under load. Only what was read in CI.
- [ ] **Step 5: `HISTORY.md`** (milestone entry; "Upgrading": the publisher image must be the new one, for
  `spire-listen`; a third-party `CredentialRoute` needs `modelCallPaths`), `MODULES.md`, `deploy/README.md`
  (the new keys, the quota sum, "the run worker refuses to start: reasons and fixes" as a table),
  `.env.example`, the design doc's RBAC, seal and slices text where this plan's rulings changed them,
  `CLAUDE.md` Status (rewrite, do not append).
- [ ] **Step 6: Push; read CI. Commit** ("Document the slice 2 hardening").

---

### Task 9: Live, part 1: the first chart install, in a homelab scratch namespace

After the slice pull request is merged (the operator's word). This proves what slice 1 never did: the chart
install, the in-cluster ServiceAccount and Role, the downward-API pod IP, the in-cluster canary, and the
self-check and node canary on k3s with kube-router. It is a startup proof, not a review.

- [ ] **Step 1 (read):** `gh run list --workflow docker.yml --branch master --limit 1` is green; note the
  `sha-<short>` tag.
- [ ] **Step 2 [OK]:** Operator creates namespace `spired-m5-scratch` and the Secret the `simple` preset
  needs (`deploy/README.md`, "Install on any cluster"), with new throwaway values.
- [ ] **Step 3 [OK]:** `helm upgrade --install spire deploy/helm/spire -n spired-m5-scratch -f deploy/helm/spire/values-simple.yaml
  --set image.tag=sha-<short> --set runWorker.enabled=true --set runWorker.runs.namespace=spired-m5-scratch-runs
  --set ingress.enabled=false`
- [ ] **Step 4 (read):** `kubectl -n spired-m5-scratch get pods` → `spire-run-worker` is `Running` and ready.
  `kubectl -n spired-m5-scratch logs deploy/spire-run-worker | grep -i "self-check"` → it passed; no refusal.
- [ ] **Step 5 (read):** `kubectl -n spired-m5-scratch-runs get pods,configmaps,networkpolicies -l dev.codespire/role=selfcheck`
  → nothing left. `kubectl -n spired-m5-scratch-runs get resourcequota,networkpolicy` → `spire-run-units`,
  `default-deny`.
- [ ] **Step 6 (read):** `kubectl auth can-i --as=system:serviceaccount:spired-m5-scratch:spire-run-worker`
  for: `get secrets -n spired-m5-scratch-runs` → no; `create pods/exec -n spired-m5-scratch-runs` → no;
  `create pods -n spired-m5-scratch` → no; `get nodes` → no; `create pods -n spired-m5-scratch-runs` → yes.
- [ ] **Step 7 [OK], the negative:** `kubectl -n spired-m5-scratch-runs delete networkpolicy default-deny`,
  then `kubectl -n spired-m5-scratch rollout restart deploy/spire-run-worker`. Read the new pod's log: it
  refuses to start and names `default_deny_missing`. Then `helm upgrade` again (Step 3) to restore it, and
  read that the worker starts.
- [ ] **Step 8 [OK]:** `helm uninstall spire -n spired-m5-scratch`;
  `kubectl delete namespace spired-m5-scratch spired-m5-scratch-runs`.
- [ ] **Step 9:** If any read failed, stop; fix forward in a new pull request (ask the operator first) before
  Task 10.

---

### Task 10: Live, part 2: release, deploy to spired.dev, the first review

Payment is an API key (seat sign-in is slice 5). Every step that changes something is the operator's.

- [ ] **Step 1 [OK]:** Operator names the release version and pushes the `v<version>` tag. Read
  `gh run watch` on `release.yml` until green.
- [ ] **Step 2 [OK]:** Operator adds a client `spire-run-worker` to realm `spired` on the production identity
  provider, and its secret to `spire-secrets` in namespace `spired` as `SPIRE_OIDC_RUN_WORKER_SECRET`.
- [ ] **Step 3 [OK], in `stukans/monorepo`, `devops/apps/spired`:** set `VERSION`; in `values-home.yaml` set
  `runWorker.enabled: true`, `runWorker.runs.namespace: spired-runs`, and
  `factory.agentImages.codex: ghcr.io/artyomsv/spire-agent-codex:<version>`; run `./render.sh`. **Before the
  pull request, read `kustomization.yaml`:** if it sets `namespace: spired` for every object, the run
  namespace's objects (Namespace, Role, RoleBinding, `default-deny`, the quota) would be moved; they must
  keep `spired-runs`. Update the README there (the run worker is now installed). Open the monorepo pull
  request; the operator merges.
- [ ] **Step 4 [OK]:** Operator runs the workflow **Apps · Spired · deploy home**.
- [ ] **Step 5 (read):** `kubectl -n spired get deploy` → `spire-run-worker` 1/1 at the new version; its log
  shows the self-check passed (M5-AC-36, live). `kubectl -n spired-runs get resourcequota,networkpolicy`.
  The other four deployments are healthy and an API review of any repository still posts.
- [ ] **Step 6 [OK]:** Operator adds an `openai` API key under Settings → Harness credentials, and sets one
  test repository's "Review with" to Harness, Codex. Then opens a `TEST:` pull request there.
- [ ] **Step 7 (read, during the run):** `kubectl -n spired-runs get pods -l dev.codespire/unit -o wide` →
  two pods on one node, not a control-plane node. `kubectl -n spired-runs get pod <unit pod> -o jsonpath='{.spec.initContainers[0].args}'`
  → holds `$(SPIRE_NODE_IP):10250`; the pod reached `Running`, so the node canary was blocked (M5-AC-3, node).
- [ ] **Step 8 (read):** the pull request has a posted review; the run is `succeeded` (M5-AC-4).
- [ ] **Step 9 (read) [OK for the database read]:** the run's egress record holds only `api.openai.com` on
  443, allowed (M5-AC-6): the run detail page, or `select host, port, allowed from orchestrator.run_egress
  where run_id = '<run id>'` by the operator. `kubectl -n spired-runs logs <proxy pod> -c model-proxy` (before
  the unit is destroyed, or from a second run) names only `/v1/responses` and `/v1/models` (M5-AC-7).
- [ ] **Step 10 [OK]:** Operator adds a second key with the value `TEST-invalid-key`, makes it the only
  enabled one, and re-runs the review. Read: the run failed `CREDENTIAL_REJECTED`, and the key is marked in
  Settings → Harness credentials (M5-AC-13). Operator removes that key and enables the real one.
- [ ] **Step 11 (read):** after the runs, `kubectl -n spired-runs get pods,configmaps,networkpolicies -l dev.codespire/unit`
  → nothing.
- [ ] **Step 12 [OK]:** Ask the operator, then open a docs-only pull request in this repository with
  `docs/factory/M5-SLICE2-ACCEPTANCE.md` (style: `docs/factory/M5-SLICE1-ACCEPTANCE.md`: links, run ids, what
  each read showed, what was not captured), the `docs/UNVERIFIED.md` entry updated to what is now live, and
  `CLAUDE.md` Status. Push; read CI; `request-review`.

---

## Acceptance map

| Criterion | Task |
|---|---|
| M5-AC-3, the node part | 1, 4 (CI); 10 step 7 (live) |
| M5-AC-4 on spired.dev | 10 step 8 |
| M5-AC-6 egress record | 3 (CI); 10 step 9 |
| M5-AC-7 model proxy paths | 3 (CI); 10 step 9 |
| M5-AC-13 refused key | 2, 3 (CI); 10 step 10 |
| M5-AC-30 node canary answers | 4 |
| M5-AC-36 self-check | 5, 6 (CI); 9 steps 4 and 7; 10 step 5 |
| M5-FR-26 quota | 7 |
| M5-FR-43 model call paths | 2 |

Carried from the slice 1 ledger and placed: the worker-dependent proxy seal (Task 4); records and the
unmarked refused key (Tasks 2, 3); the flaky manifests check (Task 7); the NodeLocal DNS note (Task 8); the
first real chart install (Task 9). Not in this slice: `RECONCILE`, `FOLLOWUP`, forks, Claude Code, a second
cluster (slice 4); sign-in (slice 5).
