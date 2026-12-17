# The factory on Kubernetes, step 2: a publisher pod and a disk per run

Status: draft, waiting for the operator's approval. Not built. Follows
[step 1](2026-12-17-factory-on-kubernetes-step-1-design.md), which is live-proven; amends ADR-039 part 3 and ADR-052.

## Intent

The operator wants the whole factory on Kubernetes. Step 1 runs the jobs that only read. Step 2 runs the first job that
**pushes**: `/fix`, and the manual run, which uses the same command (`ExecuteRun`). It builds the two parts every later
build needs: a place for the agent's work that outlives the agent's pod, and a pod that may reach the forge.

## Goals

- `/fix` and a manual run work on a Kubernetes run worker, and push to the branch they push to on Docker.
- The agent never shares a pod, a network rule or a moment with the git write credential.
- The place where work is kept is behind one seam, so that S3 (step 8) is a second implementation and not a rewrite.

## Non-goals

- Held builds, land fixes, verify, plan steps: steps 4 to 6. They stay refused `kubernetes_cannot_build`.
- Internet access for the agent: step 3. Until then a fix on Kubernetes cannot download a dependency.
- S3, quota under load, two run workers, recovery of a half-done run: steps 7 and 8.

**Anti-goal:** a fix that fails after the agent was paid, for a reason that was known before it started.

## How it works today

- **Docker:** agent and publisher run at the same time and share the `handoff` volume. The agent's entrypoint writes a git
  bundle of `base..HEAD` at every checkpoint and `DONE` at the end. The publisher clones for itself, gates each bundle and
  pushes it. A gate refusal stops the agent.
- **Kubernetes:** the publisher is a native sidecar in the agent's pod U. A network policy selects whole pods, so that
  sidecar cannot have a way out that the agent does not have. `UnitRefusals` refuses a publisher that can push.

## Approaches

| | Good | Bad |
|---|---|---|
| **A. The publisher pod starts after the agent ends (chosen by the operator, 2026-12-17)** | no write credential in the cluster while the agent runs; one pod at a time uses the disk, so any node will do | a refused path is found only at the end; nothing is on the forge until then |
| B. The publisher pod runs beside the agent | a refusal stops the agent early; each checkpoint is on the forge at once | both pods must share a node; the credential is present while untrusted code runs |

Not considered further: a push through the proxy pod. It would put the write credential beside the agent's only network peer.

Held builds (step 4) wait for a check and an approval before they push, so B's early push would help `/fix` only.

## Design

### 1. What the arm runs

`LaneWork.PUSHING_RUN` is no longer refused; `HELD_BUILD` is. `UnitRefusals.readOnlyRefusal` becomes a check of the
publisher's command: `spire-publish-none` is read-only, `spire-publish` is a pushing unit, anything else, an entrypoint or a
mount of another run's volume is `kubernetes_cannot_build`. Every unit still needs the model proxy.

### 2. The disk

A pushing unit's `handoff` volume is a PersistentVolumeClaim, `unit-<digest>-handoff`: `ReadWriteOnce`, owned by the anchor,
labelled like the rest, created after the anchor and before the pods. `workspace` stays an `emptyDir`. A read-only unit is
unchanged and gets no claim.

- Size and class: `runWorker.runs.disk.size` (default `2Gi`, the `emptyDir` limit of today) and
  `runWorker.runs.disk.storageClass` (default empty: the cluster's default class), as `SPIRE_RUN_K8S_DISK_SIZE` and
  `SPIRE_RUN_K8S_DISK_STORAGE_CLASS`.
- Both pods that mount it set `fsGroup` 1001, the uid of the agent and the publisher images; a new disk is owned by root.
- The class should bind `WaitForFirstConsumer`. With `Immediate` the disk can be made in a zone the unit's node is not in, and
  the pod never schedules. The Role is namespaced and cannot read a StorageClass, so `deploy/README.md` says it and the start
  failure carries the scheduler's own message.

**The seam.** `HandoffStore` in `spire-runtime-k8s`: the objects to create for a run, the volume the writer mounts, the volume
the reader mounts, and the delete. One implementation, the disk. Nothing else in the arm knows what is behind it.

### 3. The publisher pod

Pod B, `unit-<digest>-publish`, made by the arm when pod U has ended:

1. init `spire-seal`, as in the sign-in pod: the private canaries must be closed before anything with a credential starts;
2. container `publisher`: `spire-publish --agent-ended`, with the handoff mounted read-only and `/tmp` as an `emptyDir`.

Its policy allows DNS and TCP 443 and 80 to public addresses and `extraAllowedCidrs`, like the proxy pod's. No ingress. It runs
only our code; what it reads from the agent is a bundle, which carries no hooks and no config (ADR-039 part 4).
`activeDeadlineSeconds` bounds it: start timeout, seal deadline and a new `SPIRE_RUN_K8S_PUBLISH_TIMEOUT` (300 s, Docker's
drain window).

**The credential.** The publisher's Secret is created with pod B, not with the unit, and deleted as soon as pod B ends. Until then
the write credential is only in the run worker's memory, in the unit spec the arm keeps per open run.

### 4. `--agent-ended`

A new argument of `spire-publish`. The agent is gone, with or without `DONE` (a wall clock leaves none), so nothing is waited for.

- **Every bundle is gated, in order, and only the last readable one is pushed.** The gate compares two trees, so the last
  bundle alone would hide a protected file that was added and then removed, and its commit would still reach the forge.
- A refusal pushes nothing. On Docker the checkpoints before the refused one are already on the forge; here they are not.
- No bundle: nothing is pushed, and the run ends as on Docker.

### 5. The order of a run

`create` as today, without a publisher in pod U. Then `salvage`:

| Pod U ended | Pod B |
|---|---|
| the agent exited, with any code | runs |
| the wall clock | runs, so committed work is pushed, as on Docker |
| cancelled, or its worker is stopping | does not run: somebody stopped this work |
| the cluster took the pod away | runs if the claim can be mounted; the result stays `SANDBOX_LOST` |

`attach(PUBLISHER)` is called while the agent runs, so for a pushing unit it waits until pod B runs, follows it, and returns at
once when the arm knows pod B will not come. `UnitOutcome` no longer expects a publisher status in pod U for a pushing unit; the
agent's exit and `DONE` are read from the agent's own status.

A pod B that does not start, or exits without an outcome, fails the run as `RUNTIME_UNAVAILABLE` with the named reason, and the
detail says that the agent's work was not pushed. `RunOutcomes` ranks a reported push or refusal as today.

`unitHoldWindow` grows by pod B's deadline for a pushing unit, so `RunAckBudget` still covers the worst case. The operator
meets this only if they raised a timeout: the worker then refuses to start and names the setting, as in step 1.

### 6. Stop, crash and cleanup

- **Cancel** deletes pod B with the others, and marks the anchor first, so a `salvage` about to make pod B sees it.
- **A worker that stops** leaves a build alone today, on Docker, because the unit finishes by itself. Here the unit cannot: nobody
  would make pod B. **A pushing run is therefore answered `worker_stopped` and its unit removed, as a read-only run is.**
- **A worker that dies** loses the write credential with its memory. The watchdog removes the unit and reports it lost. The work on the
  disk is not pushed. Step 4 stores what is needed to publish later, and step 7 covers the dead worker.
- **Destroy** deletes the claim too, and waits until it is gone. A claim in use is held by a finalizer until its pods are.

### 7. The chart

- The Role gains `create`, `delete` and `list` on `persistentvolumeclaims`. The self-check's list of required verbs gains the same.
- The quota gains `persistentvolumeclaims` (default 4) and `requests.storage` (default `8Gi`). Pod B runs after pod U has ended,
  and a finished pod does not count, so the pod and CPU numbers stay.

## What an operator meets

- `/fix` works on a Kubernetes-only deployment. A ticket's build is still refused.
- A worse case than Docker: a fix that touches a protected path is refused only after the whole run is paid.
- An upgrade needs the new chart (Role, quota), a publisher image with `--agent-ended`, and a StorageClass.
- `SPIRE_RUN_BUILD_LANE=off` beside a Docker worker keeps its meaning and its advice: the lane also carries held builds.

## Review focus

1. A cancel between the end of pod U and the creation of pod B: no pod B, no push.
2. A wall clock with three checkpoints and no `DONE`: the last is pushed, and `attach` returns.
3. A protected file added in checkpoint 2 and removed in 3: refused, nothing pushed.
4. A disk that never binds: the run fails with the scheduler's message before the agent is paid.
5. A worker stopped while pod B pushes: the answer must not say "not pushed" when the push was reported.

## Tests

- Pure tests for the new pod, policy, claim and refusals, on the module's existing fixtures.
- `PublisherMain` against a local bare repository: rows 2 and 3 above, an empty handoff, an unreadable last bundle.
- On kind, on Calico and Cilium: a pushing unit with a stand-in agent pushes to a git server in the cluster; pod U holds neither the
  write credential nor a way to that server; the claim is gone after destroy.
- The chart's render tests for the Role, the quota and the disk values.
- Mutations: the seal, the gate over every bundle, the cancel check before pod B, the late Secret.

## Done when

1. Every test above is green in CI.
2. Live on the local kind cluster: one `/fix` on `artyomsv/spire-test` pushes to its pull request; while its agent runs, no
   publisher Secret exists; one cancelled and one with the worker stopped push nothing.
3. Live in a test namespace of the home cluster: one `/fix` on that cluster's own disks. kind has one node and cannot show a disk
   that moves between nodes.

## Left to the builder

Class names, how the arm remembers a run's state between `create` and `salvage`, and how `attach` learns that pod B will not come.
