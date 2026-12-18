# The factory on Kubernetes, step 5: verify

Date: 2026-12-18. Status: approved by the operator 2026-12-18, after a check against the code (the eight corrections are marked **[check]**); part 1 is built, and what the build changed is marked **[built]**. Decisions: ADR-046 (verify), ADR-052 (the Kubernetes unit).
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
  pod, re-uses builders tied to a run's unit, and an `emptyDir` that passes its limit evicts the pod.
- **C. The gate leaves a mirror of the base on the handoff claim.** Verify needs no forge then. Every held build pays
  for a whole history on a 2 GiB claim, and the gate stops being a pod that only reads what the agent left.

## The design

### Objects of one attempt

`<a>` is the first 8 hex digits of the attempt id's digest. All objects carry the unit's label and are owned by the anchor.

```
Claim  unit-<d>-verify-<a>            ReadWriteOnce, the size of the verify spec's disk (2 GiB), the run disk's class
Pod VP unit-<d>-verify-<a>-prepare    role=verify-prepare
  init       seal            the publisher pod's canaries (the worker's and the node's), DNS as the control
  container  prepare         publisher image, spire-verify-prepare; the pushing publisher's resources
                             mounts: handoff claim read-only, verify claim at /workspace, an emptyDir /tmp
                             environment: Secret unit-<d>-env-verify = the prepare environment and the
                             deployment's corporate environment (CA bundle, proxy)
  policy     …-prepare-policy   DNS, public addresses, the forge's blocks; no ingress
Pod VC unit-<d>-verify-<a>-checks     role=verify
  init       seal            the worker's canaries, the API server's and the node's; DNS as the control  [check]
  init       check-0 … check-(n-2)   the agent image, command /bin/sh -c, the line as its one argument
  container  check-(n-1)     the last check
                             each check: workingDir /workspace; the verify spec's limits (2 CPUs, 4 GiB)
                             mounts: verify claim at /workspace, a memory /tmp; no Secret, no handoff
                             environment: three plain git variables, see below  [check]
  policy     …-checks-policy    DNS only; no ingress
```

Both pods: no service account token, `restartPolicy: Never`, the restricted security context with the disk's group,
away from the control plane, `activeDeadlineSeconds` the time left of the verify's one time limit.

- **The checks are init containers and the last one is the pod's container.** The kubelet runs init containers in
  order and stops at the first that fails, which is "the first failure stops the rest". No container of the arm's own
  is needed.
- **The check pod's policy opens DNS only.** The seal must see a control that answers; a seal with no control would
  call an unreachable network closed. The cost is a DNS channel out of a pod that holds source and no credential. The
  publisher, sign-in, proxy and web pods use DNS as their control already.
- **[check] A check gets `GIT_CONFIG_COUNT=1`, `GIT_CONFIG_KEY_0=safe.directory`, `GIT_CONFIG_VALUE_0=/workspace`.** A
  claim's root belongs to root, so git refuses the clone as "dubious ownership" (measured for the unit pod). The arm
  sets them on the container; they cannot ride on the spec, whose guard refuses a name with `KEY` in it.
- **Sizes.** Pod VC counts as its largest container: 250m and 1 GiB requested, 2 CPUs and 4 GiB at the limit. A verify
  takes the build lane's slot, so it stands where a build's unit stood in the quota, and VP and VC never exist together.

### The order, and what each step proves

1. Refuse before any object: the handle is not the spec's run, the unit is not held, the binding differs, a pod of the
   build has not ended, a host mount is asked for, an image is not pinned. The cancel mark is never read: the watchdog
   marks every parked anchor.
2. Delete every verify object of the unit, by label and the Secret by name, then create the claim. An attempt never
   runs twice, so what is found is another attempt's leftover.
3. Create the prepare policy, the Secret and pod VP. **[check] Wait for its start with a bound of its own** (the start
   timeout and the seal deadline, the image-pull wait, a configuration error at once), capped by the time left: a pod
   that no node can take never reaches its own deadline, which counts from its start. Then wait for its end.
4. Read VP's exit code and its `prepared` line. Exit 3 is a missing checkpoint; exit 0 with a 40-hex head is
   prepared; anything else, a seal that failed and a pod that never started are "failed", not a timeout.
5. **[check] Delete the Secret by name.** A delete that the API server accepts, or a 404, is gone: the Role may not
   read a Secret. A transient fault is tried again for 10 s; any other answer ends the verify as failed, and pod VC is
   never made: the write token must not be in the namespace beside the agent's code. Then delete pod VP and its policy,
   and wait until neither is listed, at most 60 s.
6. Create the checks policy and pod VC. Wait for its start and its end as in step 3.
7. Read each check's exit code and times from the pod's status, and its tail from its log.
8. The worker calls `removeVerify`: the pods first, then both policies, the Secret and the claim, until no pod, policy
   or claim of the attempt is listed (claims are listed by label; the Role may not read one by name).

- **One time limit from the call's start** covers prepare and every check, as on Docker.
- **[check] On a timeout or a stop the statuses and the tails are read first, and the pod is deleted after.** A deleted
  pod has no log. The check that was running gets no exit code, never the 137 of its kill, and `timedOut` is true for
  a timeout. A pod that failed with `DeadlineExceeded` is a timeout whatever statuses it still shows.
- **`mayContinue` is asked every second** while a pod is awaited. False stops the pod, and the checks that ended so
  far are returned. Docker asks before each check; this is stricter.
- **[check] Tails** are read with `tailLines=200` and no byte limit, as a stream through the Docker arm's rolling tail
  (200 lines, 2000 characters a line, 64 KiB), which moves to `spire-runtime` so both arms share one bound. A byte
  limit on that call would keep the start of the output. Check output is the agent's text and is treated as hostile.
- **A check's duration** comes from the container's start and end, which Kubernetes gives in whole seconds.

### What a check can reach

Its pod has no Secret, no environment but three git settings, no service account token, no mount but the verify claim
and a memory `/tmp`, and a policy that opens DNS. It runs as the agent image's own user. The claim holds a clone of the repository and the
agent's commits: nothing the agent did not already have.

### A check that needs the internet (part 2, its own pull request)

- `VerifyUnitSpec` gets an optional web setting. The run worker copies it from the stored build's unit, so it is the
  setting that the item's approval covered.
- With a list or open, the attempt has one more pod, VW `unit-<d>-verify-<a>-web`, the same web proxy as a build's
  pod W, with its two policies: VC may open VW's port, and VW reaches DNS and public addresses (and the agent's blocks
  for a list). The checks get both spellings of `HTTP_PROXY` and `HTTPS_PROXY`, and `NO_PROXY=localhost,127.0.0.1,::1`.
- **[check] The build's web pod and its policies cannot be used as they are.** They are placed beside the unit's proxy
  pod, which a verify does not have, and they take their names, their peer and their deadline from a run's unit. Part 2
  gives them a pod name, a peer role and a deadline as parameters, places VW on pod VP's node (read before VP is
  deleted), gives VC an affinity to VW and the host name `spire-web` for VW's address, and uses the Secret
  `unit-<d>-env-web`, which every teardown already deletes.
- Off and "as installed" add nothing: closed, as part 1.
- **Docker does not change.** Its checks keep the bridge network. The documents say that the two arms differ.
- The sites a check asked for are in pod VW's log and are not stored: a verify result has no place for them.

### What changes around it

- **A permit removes a verify's leftovers first.** A verify pod left on another node holds the handoff claim, and the
  publisher pod would wait for the volume. `publishHeld` deletes the unit's verify objects, by label, before it writes
  the permit's mark; if that fails the permit is not marked and is tried again. A permit cannot meet a live verify of
  its own worker: a verify's result is stored after its removal. So this covers a removal that failed.
- **A cancel leaves a verify's pods**: it deletes the unit's pods by their five names. The worker that verifies has the
  run registered as executing, so its own watchdog leaves the unit alone.
- **[check] The Secret `…-env-verify` becomes a name every teardown knows** (a change in `UnitNames`), so cancel, park
  and release delete it. So two build-lane workers on one run namespace can end each other's prepare: a sibling's
  watchdog cancels the unit. That is not supported, and the documents say so.
- **Park and release** sweep pods and policies by the unit's label, and the anchor owns the claims, so neither needs
  a change.
- **The ack budget.** The verify's record waits for the time limit plus the removal. The lane's budget already holds
  the wall clock, the arm's hold and five minutes. **[built]** The arm's hold is never less than what a verify adds to
  its limit (three removals of 60 s and 10 s for the Secret), so the worker's startup check covers it.
- **The quota.** One more claim and its 2 GiB while a worker verifies: the default becomes 13 claims and 26 GiB. Pods,
  CPUs and memory stay.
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
- **kind (Calico and Cilium), the chart's Role:** two claims in one pod; the seal under the DNS-only policy; a check
  that reaches neither the worker's canary, the API server nor a public address; a check that runs `git status`; the
  time limit ending a sleeping check with its output kept; tails of init containers; a missing checkpoint; a permit
  after a verify.
  **[built]** The prepare program there is a stand-in in the test image. The real `spire-verify-prepare` refuses a
  remote that is not HTTPS on a public host, and the test cluster has no such forge; it is tested against a real git
  origin in `spire-publisher`, and its first run in a pod is the live proof. The stand-in fails unless its pod has the
  credential, a read-only handoff and DNS, so a prepared checkpoint proves the pod. A pod that no node can take is
  proven against the mock API server only: a limit does not stop the scheduler, and a missing image takes two minutes.
- **Live, local kind, a stand-in agent:** a ticket to a passed verify, a pushed branch and a pull request; a failed
  check with its tail on the gate; a missing tool; a worker restart during a verify; the run namespace before, during
  and after.

## Left to the builder

Class names, the split of the new code into classes under 300 lines, and the exact wording of refusals and log lines.
