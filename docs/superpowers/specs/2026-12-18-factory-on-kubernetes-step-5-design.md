# The factory on Kubernetes, step 5: verify

Date: 2026-12-18. Status: for approval. Decisions: ADR-046 (verify), ADR-052 (the Kubernetes unit).
Before it: [step 4, held builds](2026-12-18-factory-on-kubernetes-step-4-design.md).

## Why

A work item's build on Kubernetes ends parked: an anchor and a claim with the agent's bundles. Verify there answers
"could not run", so every item stops at the verify gate. With verify, a passed build is delivered: the first ticket
to a pull request on Kubernetes.

## What the operator decided (2026-12-18)

1. **Checks have no network by default. The repository's setting "What it may open" (step 3) applies to them too.**
2. **The permit's lifetime is fixed first, as its own change** (PR artyomsv/code-spire#591): 30 seconds do not hold a
   publisher pod's start.
3. **A verify attempt gets a disk of its own**, so the pod with the forge credential and the pod that runs the checks
   are two pods.

## What exists (read in the code, 2026-12-18)

- The run worker builds a `VerifyUnitSpec` from the stored build (`HeldUnitSuccessors.verifyUnit`): a prepare
  container (publisher image, `spire-verify-prepare`, the handoff read-only, a new volume at `/workspace`, the read
  credential in its environment) and one container per check (the build's agent image, `/bin/sh -c <line>`, no
  environment, only the new volume).
- **Prepare needs the forge.** A bundle holds `base..head`, so prepare clones the base with the read credential and
  then imports the bundles. The read credential is the machine token, which can push.
- On Docker the checks have the default bridge network. Nobody chose that; `npm install` works there by accident.
- `VerifyRun` is what a runtime observes: prepared or not, and per check an exit code, a duration and a bounded tail.
  `VerifyOutcomes` in the run worker turns it into passed, failed or unverified. That stays as it is.
- The worker calls `removeVerify` in a `finally`, and again from its recovery for a verify whose worker died.
- A verify takes the build lane's one slot, so one worker runs one verify at a time.

## Approaches

- **A. Two pods and a claim for each attempt (chosen).** The credential and the agent's code never share a pod, a
  network policy or a volume mount at the same time. Costs one claim for the minutes of a verify.
- **B. One pod: a fetch init container behind a fetch proxy that closes, then the checks.** No claim. It needs a proxy
  pod, re-uses builders tied to a run's unit, and an `emptyDir` that passes its limit evicts the pod where a claim
  answers "disk full".
- **C. The gate leaves a mirror of the base on the handoff claim.** Verify needs no forge then. Every held build pays
  for a whole history on a 2 GiB claim, and the gate stops being a pod that only reads what the agent left.

## The design

### Objects of one attempt

`<a>` is the first 8 hex digits of the attempt id's digest. All objects carry the unit's label and are owned by the anchor.

```
Claim  unit-<d>-verify-<a>            ReadWriteOnce, the size of the verify spec's disk (2 GiB), the run disk's class
Pod VP unit-<d>-verify-<a>-prepare    role=verify-prepare
  init       seal            canaries closed, DNS as the control
  container  prepare         publisher image, spire-verify-prepare
                             mounts: handoff claim read-only, verify claim at /workspace, an emptyDir /tmp
                             environment: Secret unit-<d>-env-verify
  policy     …-prepare-policy   DNS, public addresses, the forge's blocks; no ingress
Pod VC unit-<d>-verify-<a>-checks     role=verify
  init       seal            canaries closed, DNS as the control
  init       check-0 … check-(n-2)   the agent image, /bin/sh -c <line>, in /workspace
  container  check-(n-1)     the last check
                             mounts: verify claim at /workspace, a memory /tmp; no Secret, no environment, no handoff
  policy     …-checks-policy    DNS only; no ingress
```

Both pods: no service account token, `restartPolicy: Never`, the restricted security context with the disk's group,
away from the control plane, `activeDeadlineSeconds` the time left of the verify's one time limit.

- **The checks are init containers and the last one is the pod's container.** The kubelet runs init containers in
  order and stops at the first that fails, which is "the first failure stops the rest". No container of the arm's own
  is needed.
- **The check pod's policy opens DNS only.** The seal must see a control that answers; a seal with no control would
  call an unreachable network closed. The cost is a DNS channel out of a pod that holds source and no credential.

### The order, and what each step proves

1. Refuse before any object: the unit is not held, the binding differs, a host mount is asked for, an image is not pinned.
2. Delete by name what an earlier try of this attempt left (as `removeVerify`), then create the claim.
3. Create the prepare policy, the Secret and pod VP. Wait for its end, to the time limit.
4. Read VP's exit code and its `prepared` line. Exit 3 is a missing checkpoint; exit 0 with a 40-hex head is
   prepared; anything else, a seal that failed and a pod that never started are "failed".
5. **Delete the Secret, pod VP and its policy, and wait until none is listed.** If the Secret's delete is refused, the
   verify ends as failed and pod VC is never made: the write token must not be in the namespace beside the agent's code.
6. Create the checks policy and pod VC. Wait for its end, to the time limit.
7. Read each check's exit code and times from the pod's status, and its last 200 lines from its log.
8. The worker calls `removeVerify`: both pods, both policies, the Secret and the claim, by name, until none is listed.

- **One time limit from the call's start** covers prepare and every check, as on Docker. A pod that passes it is
  deleted, and the verify is `timedOut`.
- **`mayContinue` is asked every second** while a pod is awaited. False deletes the pod, and the checks that ended so
  far are returned. Docker asks before each check; this is stricter.
- **Tails** are the last 200 lines, 2000 characters a line, 64 KiB: the Docker arm's bound, moved to `spire-runtime` so
  both arms share it. Check output is the agent's text and is treated as hostile, as today.
- **A check's duration** comes from the container's start and end, which Kubernetes gives in whole seconds.

### What a check can reach

Its pod has no Secret, no environment, no service account token, no mount but the verify claim and a memory `/tmp`,
and a policy that opens DNS. It runs as the agent image's own user. The claim holds a clone of the repository and the
agent's commits: nothing the agent did not already have.

### A check that needs the internet (part 2, its own pull request)

- `VerifyUnitSpec` gets an optional web setting. The run worker copies it from the stored build's unit, so it is the
  setting that the item's approval covered.
- With a list or open, the attempt has one more pod, VW `unit-<d>-verify-<a>-web`, the same web proxy as a build's
  pod W, with its two policies: VC may open VW's port, and VW reaches DNS and public addresses (and the agent's blocks
  for a list). The checks get `HTTPS_PROXY`, `HTTP_PROXY` and `NO_PROXY` from the arm.
- Off and "as installed" add nothing: closed, as part 1.
- **Docker does not change.** Its checks keep the bridge network. The documents say that the two arms differ.
- The sites a check asked for are in pod VW's log and are not stored: a verify result has no place for them.

### What changes around it

- **A permit removes a verify's leftovers first.** A verify pod that a dead worker left holds the handoff claim, and a
  publisher pod on another node would wait for the volume. `publishHeld` deletes the unit's verify objects before it
  writes the permit's mark.
- **A cancel leaves a verify's pods**, as it leaves a permit's publisher: the watchdog cancels every abandoned held
  unit at each sweep. The verifying worker's own poll stops them. A cancel does delete the Secret `…-env-verify`,
  which every teardown knows by name; so two build-lane workers on one run namespace can end each other's prepare.
  That is not supported, and the documents say so.
- **Park and release** sweep pods and policies by the unit's label, and the anchor owns the claims, so neither needs
  a change.
- **The ack budget.** The verify's record waits for the time limit plus the removal. The lane's budget already holds
  the wall clock, the arm's hold and five minutes; a test pins that a verify fits.
- **The quota.** One more claim and its 2 GiB for each worker that verifies: the default becomes 14 claims and 28 GiB.
  A full quota fails the create, and the verify is "could not run" with the answer in the worker's log.
- **The Role** needs no new verb.
- **Storage.** Pod VP mounts two ReadWriteOnce claims. A class that binds `WaitForFirstConsumer` places both on the
  pod's node; an `Immediate` class can make them on two nodes, and the pod then never starts. The deployment guide
  already asks for the first.

## After a verify

- **Passed:** the orchestrator delivers. Its permit reaches `publishHeld`, pod B pushes the head, and the orchestrator
  opens the pull request. Nothing there is new code; it is step 4's publication, reached for the first time.
- **Failed or unverified:** the verify gate. Retry build is refused on this arm until step 6; Stop works.

## Not in this step

- Retry build, later plan steps and land fixes (step 6).
- Telling the run worker that an item is over (step 6; found by step 4's live proof).
- A change of Docker's verify.
- An owner on a verify row, for two build-lane workers.

## How it is proven

- **Mock API server:** the Docker verify tests, mirrored (order, first failure stops, the command as typed, tails,
  the time limit, a missing checkpoint, a stop); and the new guards: no check pod while the prepare Secret or policy
  is listed, a check pod with no Secret, token or handoff, `removeVerify` twice and from names alone, a permit that
  removes a leftover, a cancel that leaves the pods, a refused create.
- **kind (Calico and Cilium), the chart's Role:** the real `spire-verify-prepare` against a git origin and a real
  bundle; two claims in one pod; the seal under the DNS-only policy; a check that reaches neither the forge, the
  worker's canary nor a public address; the time limit killing a sleeping check; tails of init containers.
- **Live, local kind, a stand-in agent:** a ticket to a passed verify, a pushed branch and a pull request; a failed
  check with its tail on the gate; a missing tool; a worker restart during a verify; the run namespace before, during
  and after.

## Left to the builder

Class names, the split of the new code into classes under 300 lines, and the exact wording of refusals and log lines.
