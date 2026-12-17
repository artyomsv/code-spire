# The factory on Kubernetes, step 2: a publisher pod and a disk per run

Status: design, approved by the operator 2026-12-17 after a builder check. Not built. Follows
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

**Anti-goal:** a fix that fails after the agent was paid, for a reason that was known before it started. The publisher image, the
forge and the clone are proven before the agent starts, because the init container uses all three. One reason stays: a
write token that the forge refuses. Docker finds that after the agent too; testing it earlier would need the credential earlier.

## How it works today

- **Docker:** agent and publisher run at the same time and share the `handoff` volume. The agent's entrypoint writes a git
  bundle of `base..HEAD` at every checkpoint and `DONE` at the end. The publisher clones for itself, gates each bundle and
  pushes it. A gate refusal stops the agent.
- **Kubernetes:** the publisher is a native sidecar in the agent's pod U. A network policy selects whole pods, so that
  sidecar cannot have a way out that the agent does not have. `UnitRefusals` refuses a publisher that can push.

## Approaches

| | Good | Bad |
|---|---|---|
| **A. The publisher pod starts after the agent ends (chosen by the operator, 2026-12-17)** | no write credential in the cluster while the agent runs (corrected in review: the clone's Secret holds the same token until the agent has started); one pod at a time uses the disk, so a network disk may follow to another node | a refused path is found only at the end; nothing is on the forge until then |
| B. The publisher pod runs beside the agent | a refusal stops the agent early; each checkpoint is on the forge at once | both pods must share a node; the credential is present while untrusted code runs |

Not considered further: a push through the proxy pod. It would put the write credential beside the agent's only network peer.

Held builds (step 4) wait for a check and an approval before they push, so B's early push would help `/fix` only.

## Design

### 1. What the arm runs

`LaneWork.PUSHING_RUN` is no longer refused; `HELD_BUILD` is. `UnitRefusals.readOnlyRefusal` becomes a check of the
publisher's command: `spire-publish-none` is read-only, `spire-publish` is a pushing unit, anything else, an entrypoint or a
mount of another run's volume is `kubernetes_cannot_build`. Every unit still needs the model proxy.

`RunUnitBuilder.builtRun` adds the forge's host for the fetch proxy (`ForgeFetchHost`), as drafts and reviews do; without it
every fix is refused `kubernetes_requires_fetch_host`.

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

### 3. Publishing is a step of its own in the port

`RunRuntime` gains `publish(handle, lines)`, called by `RunLauncher` after `salvage`, and `publishWindow()`, the longest it may take.
The default is an arm that published beside the agent: `publish` does nothing and the window is zero, so Docker is unchanged.

| Order in `RunLauncher` | Why there |
|---|---|
| 1. `salvage` waits for pod U, as today | the agent's exit decides as today |
| 2. `agentEnded()` takes the run's one answer | a worker that stops later does not replace a push by `worker_stopped` |
| 3. the egress and model proxy records are read | a later refusal or stop cannot lose them |
| 4. `publish` makes pod B, follows its log, and returns how it ended | a refusal line has no agent left to stop, so it stops nothing |
| 5. the result is decided, then `destroy` | |

`attach(PUBLISHER)` is not called for such a unit. If the follow breaks, `publish` reads pod B's whole log again before it returns.

When pod B is made:

| Pod U ended | Pod B |
|---|---|
| the agent exited, with any code | runs |
| the wall clock | runs, so committed work is pushed, as on Docker |
| cancelled, or answered by a stopping worker | does not run: somebody stopped this work |
| the cluster took the pod away | runs, if the disk can be mounted in time. With a local disk on a lost node it cannot |

### 4. The publisher pod

Pod B, `unit-<digest>-publish`:

1. init `spire-seal`, as in the sign-in pod: the private canaries must be closed before anything with a credential starts;
2. container `publisher`: `spire-publish --agent-ended`, the handoff mounted read-only, `/tmp` as an `emptyDir` of the unit's disk size.

Its policy allows DNS and TCP 443 and 80 to public addresses and `extraAllowedCidrs`, like the proxy pod's. No ingress. It runs
only our code; what it reads from the agent is a bundle, which carries no hooks and no config (ADR-039 part 4).

**Its size and time are not the sidecar's.** It clones the whole repository, checks every bundle and pushes, after the agent and not
beside it. So: limits 1 CPU and 2 GiB (the sidecar has 0.5 and 512 MiB), and `SPIRE_RUN_K8S_PUBLISH_TIMEOUT` 600 s, on top of the
start timeout and the seal deadline. Both are estimates; the live proof measures them.

**The credential.** The publisher's Secret is made with pod B, not with the unit, and deleted when pod B ends. Until then the write
credential is only in the run worker's memory.

**`--agent-ended`** is a new argument of `spire-publish`. Nothing is waited for, with or without `DONE`.

- **Every bundle is gated, in order, and only the last readable one is pushed.** The gate compares two trees, so the last
  bundle alone would hide a protected file that was added and then removed, and its commit would still reach the forge.
- A refusal pushes nothing. On Docker the checkpoints before the refused one are already on the forge; here they are not.
- No bundle: it prints a new line, `nothing_to_publish`. Today it prints nothing, which looks the same as a lost log.

### 5. Results and time

| Pod B | The run |
|---|---|
| pushed, refused, or the forge said no | as today, whatever happened to pod U: a push ranks above a lost sandbox |
| `nothing_to_publish` | as a run with no bundle today |
| did not start, or no outcome line was read | `SALVAGE_FAILED`: charged, not retried. The detail names the reason, and says "not pushed" when the publisher never started, "unknown whether it was pushed" otherwise |

`SALVAGE_FAILED` exists, so no migration. `RUNTIME_UNAVAILABLE` would be wrong: it means nothing was bought, and it is retried.

**The ack budget.** The build lane adds `publishWindow()` (960 s) when the arm runs pushing runs; the review lane does not. The need is
then 4740 s, over today's 3900 s, so `run-commands-in`'s record age becomes 5400 s in `application.yml`. Docker gets the longer age too;
it only delays the report of a stuck consumer. An operator who set that age by hand must raise it, or the worker refuses to start.

### 6. Stop, crash and cleanup

- **Cancel** marks the anchor, then deletes pods U, P and B and every Secret. `publish` reads the mark before it makes the Secret and
  again after it made pod B, while the seal still runs, and removes both if it is set. A cancel after the publisher started may
  come too late: the push is then reported, not hidden.
- **A worker that stops while the agent runs** leaves a build alone on Docker, because that unit finishes by itself. Here nobody would
  make pod B. So on an arm with a `publishWindow` a pushing run begins in the registry, and is answered `worker_stopped` and
  removed, as a read-only run is.
- **A worker that stops or dies while pod B runs** leaves pod B alone. It holds what it needs and ends by itself. The watchdog of the
  next worker waits while pod B runs, then reads its log and reports the push, the refusal or `SALVAGE_FAILED`.
- **A worker that dies while the agent runs** loses the write credential with its memory. The watchdog removes the unit and reports
  it lost; the work is gone. Step 4 stores what is needed to publish later.
- **Destroy** deletes the claim too, and waits until it is gone. **After a failed publish the work is gone as well,** and the detail
  says so. Keeping it for a person is step 4's question.

### 7. The chart

- The Role gains `create`, `delete` and `list` on `persistentvolumeclaims`. The self-check's list of required verbs gains the same.
- The quota gains `persistentvolumeclaims` (default 4) and `requests.storage` (default `8Gi`). Pod B runs after pod U has ended,
  a finished pod does not count, and pod B is smaller, so the pod, CPU and memory numbers stay.

## What an operator meets

- `/fix` works on a Kubernetes-only deployment. A ticket's build is still refused.
- A worse case than Docker: a fix that touches a protected path is refused only after the whole run is paid.
- A cancelled fix pushes nothing, and a fix whose worker stops or dies while the agent runs is lost. Ask for it again.
- An upgrade needs the new chart (Role, quota), a publisher image with `--agent-ended`, and a StorageClass. A cluster with two
  default classes, like the home cluster, should name one.
- `SPIRE_RUN_BUILD_LANE=off` beside a Docker worker keeps its meaning and its advice: the lane also carries held builds.

## Review focus

1. A cancel between the end of pod U and the creation of pod B: no pod B, no push.
2. A wall clock with three checkpoints and no `DONE`: the last is pushed, and `attach` returns.
3. A protected file added in checkpoint 2 and removed in 3: refused, nothing pushed.
4. A disk that never binds: the run fails with the scheduler's message before the agent is paid.
5. A worker stopped or killed while pod B pushes: the push is reported once, by this worker or the next one.
6. A fix with no change: `nothing_to_publish`, not a failure.

## Tests

- Pure tests for the new pod, policy, claim and refusals, on the module's existing fixtures.
- `PublisherMain` against a local bare repository: rows 2 and 3 above, an empty handoff, an unreadable last bundle.
- On kind, on Calico and Cilium: a pushing unit with a stand-in agent pushes to a git server in the cluster; pod U holds neither the
  write credential nor a way to that server; the claim is gone after destroy.
- The chart's render tests for the Role, the quota and the disk values.
- With fakes: the order in section 3, a stop and a cancel at each point of it, a log follow that breaks, the watchdog's three reports,
  and the ack budget at the shipped defaults.
- Mutations: the seal, the gate over every bundle, both cancel checks, the late Secret, `agentEnded()` before `publish`.

## Done when

1. Every test above is green in CI.
2. Live on the local kind cluster: one `/fix` on `artyomsv/spire-test` pushes to its pull request; while its agent runs, no
   publisher Secret exists; one cancelled and one with the worker stopped push nothing.
3. Live in a test namespace of the home cluster, on its `longhorn` class (a network disk, which binds `Immediate`): one `/fix` whose
   publisher pod is made to run on another node. kind has one node and cannot show this.
4. The record names pod B's time and memory on that repository.

## Left to the builder

Class names, the type that `publish` returns, and how the arm keeps a run's publisher spec between `create` and `publish`.
