# M5 Slice 5: Codex Seat Sign-in on Kubernetes — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An operator signs a Codex seat in from the spired.dev dashboard, and a `TEST:` pull request on
`artyomsv/code-spire` is reviewed on that seat at cost 0, with `chatgpt.com` the only egress host and no token
in any log.

**Architecture:** A new `KubernetesSignInRuntime` in `spire-runtime-k8s` implements the existing `SignInRuntime`
port. A sign-in is one pod: a seal, a `courier` native sidecar, and the harness's sign-in command. The courier
encrypts the result file to a one-time public key from the worker and prints one line of ciphertext; the
worker decrypts it in memory. The pod's own NetworkPolicy (DNS and public 443) is created by the arm. The run
worker's composition root selects the arm; nothing else in the worker changes.

**Tech Stack:** Java 25, Quarkus 3.38.3, fabric8 `kubernetes-client`, JDK crypto (RSA-OAEP, AES-GCM), JUnit,
kind + Calico and kind + flannel in GitHub Actions.

**Spec:** `docs/superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md`, "Sign-in on Kubernetes",
M5-FR-33, M5-FR-39, M5-AC-21, M5-AC-22, "Slices" row 5. Also read `docs/factory/M5-SLICE2-ACCEPTANCE.md` and
`spire-runtime-docker/.../DockerSignInRuntime.java`, the reference arm.

## Global Constraints

- **No builds, tests or linters on the host.** Every "run the test" step is: commit, push, read CI with
  `gh pr checks <n> --watch`; on red, `gh run view <run-id> --log-failed`. Never report a result you did not
  read in a CI log.
- CI jobs: `fast tests`, `service tests + packaging`, `kubernetes arm` (kind + Calico), `kubernetes arm, no
  policy` (kind + flannel), `manifests.yml`.
- Tests and code are pushed together. **The mutation check is the proof a test bites:** break the production
  line, push, confirm exactly the named test fails, restore. One commit per mutation, message
  `MUTATION: <what>`, reverted in the next commit, listed in the PR body.
- Java 25, 4-space indent, explicit types, no `var`. A class ≤300 lines (tests too), a method ≤30 lines, ≤3
  parameters, no boolean flag parameter, no `Optional.get()`, structured log fields.
- `spire-runtime`, `spire-runtime-k8s` and `spire-secrets` stay framework-free. No harness or vendor name in
  `spire-runtime*` main sources.
- **No raw fabric8 text leaves the arm.** A `KubernetesClientException` becomes a named failure through
  `ApiServerFault`. Extend `ArmBoundaryTest` for every new public entry.
- **The chart's Role does not grow.** The sign-in pod needs only verbs the run worker has: `pods` (create,
  get, list, watch, delete), `pods/log` (get), `networkpolicies` (create, delete, list). No `pods/exec`, no
  read of Secrets. If a task finds it needs another verb, it stops and asks: that is the operator's decision.
- Standard APIs only: Pods, NetworkPolicy, native sidecars (Kubernetes ≥1.29). Nothing specific to one
  network plugin. A cluster that does not enforce policy fails the sign-in; it never runs one open.
- **A credential is never printed.** No test, log line or exception message may carry a sign-in file's text.
  Test data uses `TEST-` placeholders.
- Commits: imperative, first line ≤72 characters, a body for non-trivial changes, `Part of #391`. No closing
  keywords. No mention of AI or tools.
- **One pull request**, not a draft, opened in Task 1. Branch `feat/m5-slice5-seat-signin`. After each push
  that answers findings or red CI: `node "$HOME/.claude/skills/pr-review/scripts/pr-review.mjs" request-review --pr <n>`.
- A step marked **[OK]** changes a cluster, a release, another repository or production data. It waits for
  the operator's word.

## Review Focus

Failure modes the spec implies and no acceptance criterion names. Each has a test in its owning task.

1. **The worker restarts in the middle of a sign-in.** Its private key is gone. `result` answers empty, the
   pod is still found by `discover`, `destroy` removes it, and the pod's own deadline stops it meanwhile. No
   path returns a half-read credential. → Task 3.
2. **A redelivered Start, or two workers.** The second `start` gets `AlreadyClaimed` and deletes nothing of
   the first: not its pod, not its policy. → Task 3.
3. **The sign-in command writes nothing, a file that is too large, or a path that is not a regular file.**
   The courier prints a marker and no ciphertext; `result` answers empty. The courier follows no symbolic
   link. → Task 1.
4. **A cancel while the pod is still pulling its image.** `start` notices the pod is gone, throws, and leaves
   nothing: no pod, no policy, no key, no log-follower thread. → Task 3.
5. **Terminal colour codes around the link and the code.** The Docker arm strips them before a line leaves
   it; the Kubernetes arm must strip the same way, or the dashboard shows escapes and the code does not match.
   → Task 3.

## Rulings where the plan goes beyond or against the design

- **The sign-in pod's policy is created by the arm, per sign-in,** not shipped once by the chart. This is
  slice 2's ruling for the self-check: CI on kind then runs the same objects as production, and the chart
  does not change. The pod is created first (its name is the election); until its policy exists the
  namespace's `default-deny` holds it closed, and the seal waits for DNS.
- **The policy is owned by the pod.** No anchor ConfigMap: deleting the pod removes the policy.
- **The envelope format lives in `spire-secrets`,** used by the courier (publisher image) and by the arm.
  `spire-runtime-k8s` gains a dependency on `spire-secrets`. One definition, one round-trip test.
- **`start` blocks until the sign-in container runs, or fails and leaves nothing.** The design does not say.
  The worker's 60 s prompt wait starts after `start` returns, as on Docker.
- **`cancel` deletes the pod.** Docker stops and keeps the container. A wait on a pod that was deleted
  answers `Unobservable`, which the worker already reports as a failed sign-in.
- **M5-FR-39 is already met.** `ModelProxyEnvironment.of` hands a seat's access token and account id only
  (`RunUnitBuilderModelProxyTest`, lines 50–62), and `UnitSecrets.java:41-42` puts exactly that environment in
  `env-model`. Seat reviews ran on kind in slice 1. Nothing is built for it here; Task 6 proves it live.
- **No scratch-namespace step.** A sign-in pod is isolated and holds nothing until a person approves. The arm
  is proven on kind with the chart's Role; the first real sign-in is on spired.dev.
- **`RefusingSignInRuntime` is deleted.** Nothing uses it once Kubernetes has an arm.
- **Not built:** a corporate CA or proxy for the sign-in pod (an `EnterpriseEnvironment` other than `NONE` is
  refused), and extra allowed CIDRs.

## File structure

```
spire-secrets/src/main/java/dev/codespire/secrets/SealedEnvelope.java       new: seal to a public key, open with the private key
spire-publisher/src/main/java/dev/codespire/publisher/CourierMain.java, Courier.java   new: spire-courier
spire-publisher/docker/spire-courier.sh, spire-publisher/Dockerfile          new / modify
spire-runtime/src/main/java/dev/codespire/runtime/TerminalText.java          new: the ANSI strip, moved out of DockerSignInRuntime
spire-runtime/src/main/java/dev/codespire/runtime/SignInRuntime.java         modify: javadoc only
spire-runtime-docker/.../DockerSignInRuntime.java                            modify: use TerminalText
spire-runtime-k8s/build.gradle.kts                                           modify: implementation(project(":spire-secrets"))
spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/
  SignInNames.java            new: digest, pod name, labels, annotation
  SignInPod.java              new, pure: the pod and its policy
  SignInWatch.java            new: wait for start, wait for exit, read the courier's line
  KubernetesSignInRuntime.java   new, public: the SignInRuntime arm; holds the private keys in memory
spire-run-worker/src/main/java/dev/codespire/runworker/
  WorkerSignInRuntime.java    modify: Kubernetes -> KubernetesSignInRuntime
  RefusingSignInRuntime.java  delete (and its test)
```

---

### Task 1: The sealed envelope and the courier; open the pull request

**Files:**
- Create: `spire-secrets/src/main/java/dev/codespire/secrets/SealedEnvelope.java`
- Create: `spire-publisher/src/main/java/dev/codespire/publisher/Courier.java`, `CourierMain.java`, `spire-publisher/docker/spire-courier.sh`; modify `spire-publisher/Dockerfile` (one `COPY --chmod=755` line)
- Test: `spire-secrets/src/test/java/dev/codespire/secrets/SealedEnvelopeTest.java`, `spire-publisher/src/test/java/dev/codespire/publisher/CourierTest.java`

**Interfaces — produces:**

```java
public final class SealedEnvelope {
    public static final String PREFIX = "spire-sealed:v1:";       // then base64(wrapped key) ":" base64(iv) ":" base64(ciphertext)
    public static final String NONE = "spire-sealed:none";         // the unit wrote nothing usable
    public static final int MAX_PLAIN_BYTES = 32 * 1024;           // the line stays under the arm's 64 KiB line cap
    public static KeyPair newKeyPair();                            // RSA 3072
    public static String encodePublicKey(PublicKey key);           // base64 of the X.509 form, one argument-safe token
    public static PublicKey decodePublicKey(String encoded);
    public static String seal(byte[] plain, PublicKey to);         // AES-256-GCM, key wrapped RSA-OAEP SHA-256
    public static Optional<byte[]> open(String line, PrivateKey with);   // empty for NONE, a foreign line, or a failed check
}
```

```
spire-courier --file <absolute path> --public-key <encoded>
    Waits for TERM (as spire-publish-none --stay-until-term does). On TERM it reads <path> once:
    a regular file of 1 to 32768 bytes, not a symbolic link -> prints PREFIX line; anything else -> prints NONE.
    Exit 0 in both cases; exit 2 on bad arguments (before it waits). It prints nothing else, ever.
```

- [ ] **Step 1: Write the tests.**

```java
class SealedEnvelopeTest {
    @Test void whatIsSealedOpensWithTheMatchingKey() { /* TEST-credential bytes round-trip */ }
    @Test void anotherKeyOpensNothing() { /* Optional.empty(), no exception */ }
    @Test void aChangedCiphertextOpensNothing() { /* flip one base64 character */ }
    @Test void twoSealsOfTheSameBytesDiffer() { /* fresh key and iv each time */ }
    @Test void theLineOfTheLargestPlainIsUnderSixtyFourKibibytes() { assertTrue(seal(new byte[32 * 1024], key).length() < 64 * 1024); }
    @Test void aPlainOverTheBoundIsRefused() { assertThrows(IllegalArgumentException.class, ...); }
    @Test void noneAndAForeignLineOpenNothing() {}
    @Test void theLineNeverContainsThePlainText() { /* seal("TEST-credential-marker") has no "TEST-credential-marker" */ }
    @Test void thePublicKeyTokenHasNoSpaceAndRoundTrips() {}
}
class CourierTest {
    @Test void onTermItPrintsOneSealedLineOfTheFile() { /* opens to the file's bytes */ }
    @Test void aMissingFilePrintsNone() {}
    @Test void anEmptyFilePrintsNone() {}
    @Test void aFileOverTheBoundPrintsNone() {}
    @Test void aSymbolicLinkIsNotFollowed() { /* link -> a real file: NONE */ }
    @Test void aDirectoryPrintsNone() {}
    @Test void itPrintsNothingBeforeTerm() {}
    @Test void aRelativePathOrAnUnknownArgumentIsBadArguments() { /* exit 2 */ }
    @Test void aReadFailurePrintsNoneAndNeverTheExceptionText() {}
}
```

- [ ] **Step 2: Implement.** Shape `Courier` on `ReadOnlyPublisher`'s stay mode (a latch counted down by a
  shutdown hook). Read with `NOFOLLOW_LINKS` and check the attributes before reading.
- [ ] **Step 3: Commit, push, open the pull request** ("Sign a Codex seat in on Kubernetes: slice 5"; body:
  goal, spec path, `Part of #391`). Run `request-review`.
- [ ] **Step 4: Read CI.** Expected: `fast tests` green.
- [ ] **Step 5: Mutation-verify** (one commit each): follow links (`aSymbolicLinkIsNotFollowed`); skip the
  GCM tag check by returning the bytes on failure (`aChangedCiphertextOpensNothing`); reuse a fixed iv
  (`twoSealsOfTheSameBytesDiffer`).
- [ ] **Step 6: Commit** ("Add a sealed envelope and the sign-in courier").

---

### Task 2: The sign-in pod and its policy (pure)

**Files:**
- Create: `spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/SignInNames.java`, `SignInPod.java`
- Modify: `spire-runtime-k8s/build.gradle.kts`; `UnitPolicies.java` only to share its DNS rule and its public-address peer (package-private, no behaviour change)
- Test: `SignInNamesTest.java`, `SignInPodTest.java`

**Interfaces — produces:**

```java
final class SignInNames {
    static final String ROLE = "sign-in";                              // value of UnitNames.ROLE_LABEL
    static final String SIGN_IN_LABEL = "dev.codespire/sign-in";       // value: the digest
    static final String ID_ANNOTATION = "dev.codespire/sign-in-id";    // value: the unit id as given
    static String pod(String unitId);                                  // "signin-<16 hex of SHA-256(unitId)>"; also its policy's name
    static Map<String, String> labels(String unitId);
}
final class SignInPod {
    static final String SEAL = "seal";
    static final String COURIER = "courier";
    static final String SIGN_IN = "signin";
    static final String COURIER_COMMAND = "spire-courier";
    static Pod of(SignInUnitSpec spec, KubernetesRuntimeConfig config, String publicKey);
    static NetworkPolicy policy(String unitId, KubernetesRuntimeConfig config, OwnerReference pod);
    static Optional<String> refusal(SignInUnitSpec spec);              // why this arm cannot run it, or empty
}
```

The pod: `restartPolicy: Never`, no service account token, no service links, the restricted security
context, the preferred control-plane anti-affinity (`NodePlacement.awayFromControlPlane()`),
`terminationGracePeriodSeconds` 30, `activeDeadlineSeconds` = wall clock + unit start timeout + seal deadline
+ 60. Init containers in order: `seal` (`PodSupport.seal(canaries, config.dnsAddress(), config)` with the
worker's canaries and the node canary, as the proxy pod's), then `courier` as a native sidecar
(`restartPolicy: Always`, the publisher image, `--file <resultPath> --public-key <key>`). One container,
`signin`: the spec's image (pinned), the spec's command as `command`, the spec's CPU and memory as limits.
One volume, `result`: a memory-backed `emptyDir` with the spec's `diskBytes` as `sizeLimit`, mounted at the
parent directory of `resultPath`, writable in `signin` and read-only in `courier`.

The policy selects the pod's `dev.codespire/sign-in` label, has no ingress rule, and allows egress to cluster
DNS and to TCP 443 on public addresses (the same `except` list as the proxy pod's, the denied CIDRs
included; not port 80, not the extra allowed CIDRs).

Refusals: an image that is not pinned (`PodSupport.isPinned`); an `EnterpriseEnvironment` other than `NONE`;
a result path with no parent directory.

- [ ] **Step 1: Write the tests.**

```java
class SignInNamesTest {
    @Test void theNameIsLegalAndAtMostSixtyThreeCharactersForAnyId() { /* a UUID, a 200-character id, an id with ':' and '/' */ }
    @Test void twoIdsThatDifferInOneCharacterGetDifferentNames() {}
    @Test void theLabelIsTheDigestAndTheAnnotationIsTheId() {}
}
class SignInPodTest {
    @Test void initContainersAreSealThenCourier() {}
    @Test void theCourierIsANativeSidecarOnThePublisherImage() { /* restartPolicy Always; args --file /TEST/home/auth.json --public-key TEST-key */ }
    @Test void theSealHasTheWorkerAndNodeCanariesAndDnsAsControl() { /* never config.apiCanary() */ }
    @Test void theSignInContainerRunsTheSpecsCommandAndNothingOfTheArm() {}
    @Test void theResultVolumeIsMemoryBackedAndReadOnlyForTheCourier() { /* mounted at /TEST/home in both */ }
    @Test void noEnvironmentEntryCarriesAValue() { /* only the seal's node IP entry exists */ }
    @Test void thePodIsRestrictedHoldsNoTokenAndEveryContainerHasRequestsAndLimits() {}
    @Test void thePodStopsByItself() { /* activeDeadlineSeconds as above */ }
    @Test void thePolicyAllowsDnsAndPublicFourFourThreeOnly() { /* no ingress; no port 80; except holds PRIVATE_RANGES and the denied CIDRs */ }
    @Test void thePolicySelectsThisSignInOnlyAndIsOwnedByItsPod() {}
    @Test void anUnpinnedImageIsRefused() {}
    @Test void anEnterpriseEnvironmentIsRefused() {}
}
```

- [ ] **Step 2: Implement.** Add `PodManifestRulesTest`'s rules for this pod inside `SignInPodTest`; do not
  grow `PodManifestRulesTest`.
- [ ] **Step 3: Push; read CI.** Expected: `kubernetes arm` green.
- [ ] **Step 4: Mutation-verify:** put the courier before the seal (`initContainersAreSealThenCourier`); mount
  the result writable in the courier (`theResultVolumeIsMemoryBackedAndReadOnlyForTheCourier`); add port 80
  (`thePolicyAllowsDnsAndPublicFourFourThreeOnly`).
- [ ] **Step 5: Commit** ("Build the sign-in pod and its policy").

---

### Task 3: `KubernetesSignInRuntime`

**Files:**
- Create: `spire-runtime/src/main/java/dev/codespire/runtime/TerminalText.java`; modify `spire-runtime-docker/.../DockerSignInRuntime.java` to use it
- Create: `spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/SignInWatch.java`, `KubernetesSignInRuntime.java`
- Test: `spire-runtime/src/test/java/dev/codespire/runtime/TerminalTextTest.java`; `SignInRuntimeTest.java` (mock server), `KubernetesSignInRuntimeIT.java` (tag `kind`), `SignInOpenClusterIT.java` (tag `open-cluster`), `ArmBoundaryTest.java` (extend)

**Interfaces — produces:**

```java
public final class TerminalText { public static String strip(String line); }   // the pattern DockerSignInRuntime.LineCallback has today
public final class KubernetesSignInRuntime implements SignInRuntime {
    public KubernetesSignInRuntime(KubernetesClient client, KubernetesRuntimeConfig config);
}
```

**Behaviour, method by method:**

| Method | On Kubernetes |
|---|---|
| `type()` | `KUBERNETES` |
| `start(spec, lines)` | Refuse (`SignInPod.refusal`, `UnsupportedOperationException` with the reason). Make a key pair. Create the pod: a 409 is `AlreadyClaimed(existing, running)`, where running is "phase Pending or Running"; nothing of the existing unit is touched. Create the policy, owned by the pod. Wait until `signin` is running, bounded by the smaller of `unitStartTimeout + sealDeadline` and the spec's wall clock. A seal that failed is `network_policy_not_enforced` with the seal's line. On any failure after the pod was created: delete the pod, forget the key, throw a `RuntimeCallFailedException` (never fabric8's). On success: follow the `signin` container's log on a daemon thread, pass each line through `TerminalText.strip` to `lines`, and return `new Handle(spec.unitId(), SignInNames.pod(spec.unitId()))`. |
| `awaitExit(handle, within)` | `signin` terminated → `Observed(exit code)`. Time up → `StillRunning`. The pod is gone, or the API cannot be read after the retries `UnitSalvage` uses → `Unobservable(detail)`, code and reason only. |
| `result(handle, path)` | Wait up to 45 s for `courier` to end; read its log capped at 128 KiB; take the last line that starts with `spire-sealed:`; `SealedEnvelope.open` with this sign-in's key. No key in this process (a restarted worker) → empty. |
| `cancel(handle)` | Delete the pod, grace 5 s. A 404 is success. |
| `destroy(handle)` | Delete the pod (grace 0) and the policy by name; poll until the pod reads 404, at most 30 s; forget the key and stop the follower. `true` only when the 404 was read. |
| `find(unitId)` | The pod with this id's label whose annotation equals the id. |
| `discover(olderThan)` | Pods with role `sign-in` whose `creationTimestamp` is older; the unit id from the annotation. |

Keys live in a `ConcurrentHashMap<String, PrivateKey>` keyed by unit id and nowhere else.

- [ ] **Step 1: Write the tests.** The kind tests run the arm through a client that impersonates the chart's
  Role, as `ChartRoleIT` does. Their "sign-in command" is `spire-test-unit:TEST` with a shell script; the
  courier is the real `spire-publisher:TEST`.

```java
class TerminalTextTest {
    @Test void colourAndCursorCodesAreRemoved() { assertEquals("TEST-CODE-1234", strip("\u001b[1;32mTEST-CODE-1234\u001b[0m")); }
    @Test void aPlainLineIsUnchanged() {}
}
@EnableKubernetesMockClient(crud = true) class SignInRuntimeTest {
    @Test void aSecondStartForTheSameIdIsAlreadyClaimedAndTouchesNothing() { /* the first pod and its policy are still there */ }
    @Test void aPolicyThatCannotBeCreatedLeavesNoPod() {}
    @Test void aPodThatNeverStartsLeavesNothing() { /* unitStartTimeout 2 s -> RuntimeCallFailedException; no pod, no policy */ }
    @Test void aPodDeletedWhileStartWaitsLeavesNothing() { /* cancel during image pull */ }
    @Test void aNewRuntimeInstanceHasNoKeySoResultIsEmpty() { /* pod Succeeded with a real sealed line in the courier log */ }
    @Test void aNewRuntimeInstanceStillDiscoversAndDestroysThePod() {}
    @Test void discoverSkipsYoungPods() {}
    @Test void destroyIsTrueOnlyWhenThePodIsGone() { /* a delete the server refuses -> false */ }
    @Test void aWaitOnADeletedPodIsUnobservable() {}
    @Test void aWaitThatRunsOutIsStillRunning() {}
    @Test void anApiFailureCarriesCodeAndReasonOnly() {}
}
@Tag("kind") class KubernetesSignInRuntimeIT {
    @Test void aSignInPrintsItsPromptAndDeliversItsFile() {
        // script: echo the two TEST- prompt lines with colour codes; sleep 3; write "TEST-credential-marker" to the result path; exit 0
        // lines hold the stripped prompt; awaitExit == Observed(0); result == the file's bytes
    }
    @Test void theCouriersLogHoldsNoPlainText() { /* read the courier log before destroy: no "TEST-credential-marker", one spire-sealed:v1: line */ }
    @Test void aCommandThatWritesNothingHasNoResult() { /* exit 1 -> Observed(1); result empty */ }
    @Test void theSignInContainerReachesDnsButNoPrivateAddress() { /* script: nslookup works; nc to the canary, the API address and its node:10250 each BLOCKED */ }
    @Test void destroyRemovesThePodAndItsPolicy() {}
    @Test void cancelEndsARunningSignInAndTheWaitReturns() {}
    @Test void theCourierIsNeverRestarted() { /* restartCount 0 */ }
}
@Tag("open-cluster") class SignInOpenClusterIT {
    @Test void aClusterThatEnforcesNothingStartsNoSignIn() { /* start throws, detail starts network_policy_not_enforced; nothing is left */ }
}
```

- [ ] **Step 2: Implement.** `SignInWatch` holds the waits and the log reads so each class stays under 300
  lines. Reuse `ContainerReport` for the seal's line and `PodLogs.follow` for the stream.
- [ ] **Step 3: Push; read CI.** Expected: all jobs green; `DockerSignInRuntimeIT` unchanged.
- [ ] **Step 4: Mutation-verify:** delete the existing pod on a 409
  (`aSecondStartForTheSameIdIsAlreadyClaimedAndTouchesNothing`); skip the cleanup after a failed start
  (`aPodThatNeverStartsLeavesNothing`); return `true` from `destroy` without the read
  (`destroyIsTrueOnlyWhenThePodIsGone`); drop the strip (`aSignInPrintsItsPromptAndDeliversItsFile`); drop
  the seal from the pod (`aClusterThatEnforcesNothingStartsNoSignIn`).
- [ ] **Step 5: Commit** ("Run a harness sign-in as a pod").

---

### Task 4: Wire the run worker

**Files:**
- Modify: `spire-run-worker/.../WorkerSignInRuntime.java`, `WorkerRuntimes.java` (only if the client and the config are not yet reachable from a second producer)
- Delete: `spire-run-worker/.../RefusingSignInRuntime.java` and its test
- Modify: `spire-runtime/.../SignInRuntime.java` (javadoc), `spire-arch/.../CoreIsProviderNeutralTest.java` (the allowlist text for `WorkerSignInRuntime.java`, if it names the refusal)
- Test: `WorkerSignInRuntimeTest.java`

**Interfaces — consumes:** `new KubernetesSignInRuntime(KubernetesClient, KubernetesRuntimeConfig)`; the client
and `KubernetesRuntimeSettings.config()` exactly as `WorkerRuntimes` gets them for the run arm.

- [ ] **Step 1: Write the tests.**

```java
class WorkerSignInRuntimeTest {
    @Test void dockerSelectsTheDockerArm() {}
    @Test void kubernetesSelectsTheKubernetesArm() { assertEquals(RuntimeType.KUBERNETES, runtime.type()); assertInstanceOf(KubernetesSignInRuntime.class, runtime); }
    @Test void theKubernetesArmIsNotBuiltOnDocker() { /* no client is asked for */ }
    @Test void anUnknownRuntimeRefusesStartupNamingTheVariable() {}
}
```

- [ ] **Step 2: Implement.** `HarnessSignInWorker` does not change. In `SignInRuntime`'s javadoc replace "Only
  one arm implements it today" with both arms, and add to `result`: "the Kubernetes arm opens the result with
  a key held in this process only; after a restart it answers empty, and the sign-in is started again".
- [ ] **Step 3: Push; read CI.** Expected: `service tests + packaging` and `fast tests` green.
- [ ] **Step 4: Mutation-verify:** return the Docker arm for Kubernetes
  (`kubernetesSelectsTheKubernetesArm`).
- [ ] **Step 5: Commit** ("Select the sign-in arm for Kubernetes").

---

### Task 5: Documents

**Files (modify):** `docs/DECISIONS.md`, `docs/factory/RUN-TOPOLOGY.md`, `docs/SECURITY.md`,
`docs/UNVERIFIED.md`, `docs/HISTORY.md`, `docs/factory/MODULES.md`, `deploy/README.md`,
`docs/superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md` (amendments only), `CLAUDE.md`.

- [ ] **Step 1: ADR-052, amended** (dated): the sign-in pod, the courier and the envelope, the policy made by
  the arm, `cancel` deletes, the key held in memory.
- [ ] **Step 2: `RUN-TOPOLOGY.md` §6B.3:** the sign-in pod's picture and its policy.
- [ ] **Step 3: `SECURITY.md`:** a sign-in pod may reach any public address on 443 (it is trusted: no
  repository, no prompt); the result leaves the pod as ciphertext in a node log; the private key is in the run
  worker's memory for the sign-in's life; a worker restart loses the sign-in, not the credential's safety; the
  agent image's home directory is hidden under the result volume.
- [ ] **Step 4: `UNVERIFIED.md`,** a new entry "Seat sign-in on Kubernetes, slice 5": what CI read (kind,
  with a script in place of the vendor's tool); what no test establishes: the vendor's real device flow in a
  pod; a first sign-in on a node that must pull the agent image inside the 4-minute start window
  (`HarnessSignIns.START_WITHIN`); seat renewal by an orchestrator in a cluster; two run workers. Only what
  was read in CI.
- [ ] **Step 5:** `HISTORY.md` (the entry; "Upgrading": the publisher image must be the new one, for
  `spire-courier`), `MODULES.md`, `deploy/README.md` (remove "not available on Kubernetes yet"; "Sign a seat
  in": what the operator sees, and "the first try on a fresh node may time out; try again"), the design doc's
  sign-in section where the rulings above changed it, `CLAUDE.md` Status (rewrite, do not append).
- [ ] **Step 6: Push; read CI. Commit** ("Document seat sign-in on Kubernetes").

---

### Task 6: Live on spired.dev: sign-in, a seat review, and the refused key

After the pull request is merged (the operator's word). Every step that changes something is the operator's.

- [ ] **Step 1 [OK]:** Operator names the release version; the `v<version>` tag is pushed on their word. Read
  `gh run watch` on `release.yml` until green.
- [ ] **Step 2 [OK], in `stukans/monorepo`, `devops/apps/spired`:** set `VERSION`, run `./render.sh`, open the
  pull request; the operator merges and runs **Apps · Spired · deploy home**.
- [ ] **Step 3 (read):** `kubectl -n spired get deploy` → all five 1/1 at the new version; the run worker's
  log shows the self-check passed.
- [ ] **Step 4 [OK]: sign a seat in.** Operator opens Settings → Harness credentials on spired.dev and starts
  a Codex subscription sign-in. During it, read: `kubectl -n spired-runs get pods,networkpolicies -l dev.codespire/role=sign-in`
  → one pod, one policy; `kubectl -n spired-runs logs <pod> -c courier` → no line yet. The operator approves
  the code on the vendor's page. The dashboard shows the seat as signed in.
- [ ] **Step 5 (read):** right after: the same `get` → nothing left.
  `kubectl -n spired logs deploy/spire-run-worker --since=15m | grep -c -E "eyJ|refresh_token|access_token"` → 0.
  (M5-AC-21. The pod's own log cannot be read after it is gone; say so in the record. If the courier's log
  was read while the pod still existed, record that it held one `spire-sealed:v1:` line and no token.)
- [ ] **Step 6 [OK]: a seat review.** Operator sets `artyomsv/code-spire`'s "Review with" to Harness, Codex,
  paid by the subscription, and opens a `TEST:` pull request there.
- [ ] **Step 7 (read, during the run):** `kubectl -n spired-runs logs <proxy pod> -c model-proxy` → only the
  seat's declared routes (`/backend-api/codex/…`); copy the lines into the record. This also closes slice 2's
  uncaptured M5-AC-7.
- [ ] **Step 8 (read) [OK for the database read]:** the pull request has a posted review; the run is
  `succeeded`; its charge is cost 0, unmetered; `select host, port, allowed from orchestrator.run_egress
  where run_id = '<run id>'` → `chatgpt.com | 443 | allowed` only, no `auth.openai.com` (M5-AC-22, M5-FR-39).
- [ ] **Step 9 [OK], cheap: a seat that is off.** Operator switches the seat off and pushes one commit to
  the `TEST:` pull request. Read: the review is `refused`, an attention row `REVIEW_HARNESS_REFUSED` exists,
  and no pod was created. Operator switches the seat on again.
- [ ] **Step 10 [OK]: the refused key (slice 2's open M5-AC-13).** Operator adds an `openai` key with the
  value `TEST-invalid-key`, sets the repository to pay with it, and re-runs the review. Read: the run failed
  `CREDENTIAL_REJECTED`, and the key is marked in Settings → Harness credentials. Operator deletes that key
  and sets the repository back to the subscription.
- [ ] **Step 11 (read):** `kubectl -n spired-runs get pods,configmaps,networkpolicies -l dev.codespire/unit`
  and `-l dev.codespire/role=sign-in` → nothing.
- [ ] **Step 12 [OK]:** Ask the operator, then open a docs-only pull request with
  `docs/factory/M5-SLICE5-ACCEPTANCE.md` (style: `docs/factory/M5-SLICE2-ACCEPTANCE.md`), the
  `docs/UNVERIFIED.md` entries updated (slice 5; slice 2's M5-AC-7 and M5-AC-13 lines), and `CLAUDE.md`
  Status. Push; read CI; `request-review`.

---

## Acceptance map

| Criterion | Task |
|---|---|
| M5-FR-33 sign-in arm | 1–4 (CI); 6 steps 4–5 (live) |
| M5-FR-39 seat injection | met before this slice; 6 step 8 (live) |
| M5-AC-21 sign-in on spired.dev, no token in a log | 3 (`theCouriersLogHoldsNoPlainText`); 6 steps 4–5 |
| M5-AC-22 seat review at cost 0, `chatgpt.com` only | 6 steps 6–8 |
| M5-AC-7 model proxy log, live (slice 2, open) | 6 step 7 |
| M5-AC-13 refused key, live (slice 2, open) | 6 step 10 |

Not in this slice: `RECONCILE`, `FOLLOWUP`, forks, Claude Code and a second cluster on this arm (slice 4); a
corporate CA or proxy for the sign-in pod; a second run worker replica.
