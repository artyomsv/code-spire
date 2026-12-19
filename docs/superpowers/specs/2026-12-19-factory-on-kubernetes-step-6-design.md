# The factory on Kubernetes, step 6: a build that continues, and an item that is over

**Status:** checked against the code on 2026-12-19 (2 critical and 6 important corrections, all applied below); approved by
the operator on 2026-12-19. Follows
[step 4](2026-12-18-factory-on-kubernetes-step-4-design.md) and [step 5](2026-12-18-factory-on-kubernetes-step-5-design.md).
Two pull requests into `feat/factory-on-k8s`: A, `feat/item-over-hold`; B, `feat/k8s-continued-builds`.

## Intent

Two things a Kubernetes run worker cannot do yet, and one thing no run worker is told.

- A build that starts from another build's checkpoint is refused `kubernetes_cannot_continue_a_build`: a later plan
  step, and "Retry build" after a failed or unverified check. A land fix is refused with them, although it starts from
  the delivered branch and from no checkpoint.
- When an operator stops an item at a gate, or its build fails for good, the run worker is told nothing. The held build
  stays `ready`, keeps its workspace (a claim on Kubernetes, a volume on Docker) and is never released until the ticket
  is closed (found by step 4's live proof).

## Operator decisions

1. **The work of an item that is over is kept for the retention (7 days) and then released.** No wire change,
   and any roll order works. The other choice, a release at once, needs a new field on a command and an order of upgrade.

## Calls made here

- Pull request A comes first: it is small, it has no Kubernetes code, and it changes Docker too.
- The land fix is in pull request B: only its refusal goes.
- No new placement code: the pod that mounts the old claim is placed by the scheduler where the claim is.

## Pull request A: an item that is over tells the run worker

**What exists.** `WorkItemStore.projectExecution` writes a row in `work_run_hold_outbox` for each run of the item on a
takeover, a retired item, a merge or a close by hand. `WorkRunHolds` sends `HoldWorkRun` until the run has ended. The
run worker writes a revocation, cancels a build that runs, and ends a `ready` build with a cancelled result; the
retention then releases its workspace.

**The change.** The same row is written when the item's new status is `stopped`, `failed` or `not_eligible`. The rule
is by status and not by milestone, because one milestone can leave the item able to go on:

- From `stopped`, `failed` and `not_eligible` only a readmit moves the item, and a readmit starts a new generation
  whose builds have new run ids and never start from an older generation's run.
- Not sent for `waiting_approval` (a failed later step or a lost checkpoint opens the verify gate, and Retry build starts
  from the held run), `awaiting_input` and `capability_unavailable` (a recheck continues the same generation).
- A stop inside a land fix writes it too: the stop event comes first, the fix's unpushed build is dropped, and Retry
  land uses the pushed head.
- One more case, by milestone: `LAND_HANDED` with the reason `land_fix_stopped`. A fix also stops on
  `capability_unavailable` and on `awaiting_input/run_usage_unknown`, which the status rule does not see, and its
  unpushed build is dropped there too.
- The rule fires on every event that leaves the item in such a status. The row is written once for each run
  (`ON CONFLICT DO NOTHING`), and a hold for a finished run changes nothing.
- The rule and its INSERT live in a small class of their own, apart from the block for a takeover, a merge and a
  close: that block also refuses delivery and land rows, which a stop must not do twice, and
  `WorkItemStore.projectExecution` is far over the method limit already.

**A row that is never done.** A run that the worker retired by itself (superseded by a retry or a later step, or an
empty step) sends nothing, so its `factory_run` row stays `awaiting_delivery` with no end time, and a hold for it is
sent every 5 seconds for ever. This is so today for every merged or closed item that had a retry or a step, and this
change would make it more common. No signal exists for such a run, so the drain stops by time:
`WorkRunHolds` sends a hold while the run has not ended and (its status is not `awaiting_delivery`, or the row is
younger than `spire.work-hold-resend-seconds`, default 3600; the compose files and the chart do not pass it). A build that still runs keeps the endless resend. A
run at `awaiting_delivery` has no compute, and it cannot be published: a publication needs a permit, and the item's
delivery row is refused. The window does not drop a hold that was never sent (`last_sent_at` is null): an outage of
the orchestrator or the broker longer than the window still ends with one send (review of the pull request). Limit:
if no run worker reads the hold in the window, that build stays ready; a takeover, a retired item, a merge or a close
writes its row again and starts the window again, and a stop by itself does not. No migration.

**What an operator sees change** (Docker too): the build of a stopped item shows Cancelled and no longer "awaiting
delivery", and its workspace goes after the retention. An item stopped before the upgrade gets no hold.

**What does not change.** The command, the wire, the run worker, the database. Only the orchestrator and its tests.
The run worker's `HeldRetention` says that a resumed item's retry starts from the old work, and so does the step 4
design; that is false in code (a resume is a readmit, and a new generation reads no older run), and both texts are
corrected.

**Tests** (orchestrator, beside `WorkDeliveryIT.takeoverCancelsPendingDeliveryAndDurablyRequestsTheExactRunHold`): a
Stop at the verify gate writes the hold for the held run; a build that fails for good writes it; an item that
waits at the verify gate writes none; a fix whose verify is stopped writes it; a handed fix writes it whatever stopped
it; the drain stops for an `awaiting_delivery`
run after the window and never for a run that builds.

## Pull request B: a build that starts from a checkpoint, on Kubernetes

**What a continued build is** (unchanged, from the Docker arm): its `ExecuteRun` names `startFromRunId` and
`startFromHead`; its init container gets `SPIRE_CHECKPOINT_HEAD`, `SPIRE_CHECKPOINT_DIR=/checkpoint` and the mount
`Mount.ofRun(previous, "handoff", "/checkpoint")`, read-only; init clones the base and imports the previous run's
bundles. One handoff holds the whole chain, because every bundle is `base..head`.

**On the Kubernetes arm.**

- `UnitPod`: a mount with `run() != null` is a volume of its own, `checkpoint`, built by
  `HandoffStore.reader(thatRun, "checkpoint")`, and mounted read-only in the `fetch` init container only. Today the pod
  names volumes by the mount's volume alone, so the foreign mount would become this unit's own new claim.
- `UnitRefusals`: a foreign mount is allowed only in init, only read-only, only of the volume `handoff`, and only one.
  Any other is refused as today. The agent, the publisher and the gate never mount it.
- **Is the checkpoint there?** Today the run worker asks only whether the previous unit is discovered, and on this arm
  an anchor with no claim, or with a claim that is being deleted, is discovered. `PublicationRuntime` gets one method,
  `checkpointReadable(RunHandle)`: by default the unit is discovered; on this arm the anchor is held and the claim is
  listed (the Role has `list`, not `get`) with no deletion time. The run worker's two existing decisions use it, so the
  arms behave alike: a plan step whose checkpoint is gone fails `CHECKPOINT_MISSING` and the orchestrator opens the
  verify gate; a retry whose checkpoint is gone starts from the base. The runtime never fails a retry for it.
- **A backstop before any object** (a class of its own, called by `createHeld`): the same check once more, and a refusal
  that makes no object if it fails, since the claim can go between the two.
- **Placement.** The claim is read by pod U, and pod U must be on pod P's node. So pod P also mounts the previous claim,
  read-only, in its seal container and in no other (never the model proxy, the egress proxy or the fetch proxy), and
  the scheduler puts P where that claim can be mounted. P has no `fsGroup`, so nothing on the old disk changes. The
  claim is `ReadWriteOnce`, which allows two pods on one node. The previous run is read from the unit's init mounts,
  with no new parameter. P now waits for a volume; a proxy pod that waits for it too long fails the start with the pod's
state and not with the claim's name (not built; docs/UNVERIFIED.md). With a storage class that is not
  tied to a node nothing changes. No annotation is read and the Role does not grow. docs/SECURITY.md says that a proxy
  pod may mount a checkpoint that none of its proxies can read.
- `RunRuntime.refusalOf(LaneWork.CONTINUED_BUILD)` is empty on this arm, and `kubernetes_cannot_continue_a_build` goes.
- **A land fix** mounts nothing foreign: it clones the delivered branch. It needed only the refusal lifted.
- **Nothing else is keyed on a first build:** park, verify, the permit and the release work on the run id and its
  binding. The run worker already retires the previous run when the new one is ready (`retireSuperseded`), so an item
  holds at most two handoff claims and one verify claim. The quota stays.

- **Also changed:** `UnitRefusals.buildRefusal` and `mountsAnotherRunsVolume`, `ArmBoundaryTest`, and the texts that
  name the refusal (docs/SECURITY.md, RUN-TOPOLOGY.md, DECISIONS.md, deploy/README.md). `WorkRunWorker`, `WorkRunStore`
  and `RunUnitBuilder` are at their size limit, so new code goes to new classes.

**Tests.** Mock: the pod's volumes and mounts for a continued build; the foreign mount in `fetch` and in P's seal only;
the refusals; `checkpointReadable` for a held anchor, a missing claim and a claim in deletion; the backstop makes no
object. Run worker: a step with an unreadable checkpoint is `CHECKPOINT_MISSING`, a retry starts from the base. kind
(Calico and Cilium; the cluster tests have no git origin, so they show the mount and not the import): a second unit's
fetch reads at `/checkpoint` the file that the first unit's agent left and cannot write there, then is parked and,
after the first is released, published; a start whose previous claim is gone makes no object. A land fix is a held
unit with no mount of another run, which the arm cannot tell from a first build, so it has no cluster test of its own. Each guard
is broken once before the last review.

**Live proof.** On the local kind cluster with the stand-in agent: a check that fails, then Retry build, then a pull
request; a plan of two steps to one pull request (the real import of a checkpoint is proven here and nowhere else);
a Stop at the verify gate ends the build. One node, so the placement is not proven there. A land fix and its verify
are tried live if a refused merge can be made on `spire-test`; if not, they stay in docs/UNVERIFIED.md.

## Not in this change

Two build-lane workers on one run namespace. A release at once (decision 1). The sites of a verify.
