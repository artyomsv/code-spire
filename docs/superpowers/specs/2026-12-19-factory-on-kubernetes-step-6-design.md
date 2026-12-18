# The factory on Kubernetes, step 6: a build that continues, and an item that is over

**Status:** draft, 2026-12-19; waits for the operator's decision 1 and for approval. Follows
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

1. **The work of an item that is over is kept for the retention (7 days) and then released.** [pending] No wire change,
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
- A stop inside a land fix writes it too: the fix's unpushed build is dropped, and Retry land uses the pushed head.

**A row that is never done.** A run that the worker retired by itself (superseded by a retry, or an empty step) keeps
`factory_run.ended_at` null, so a hold for it would be sent every 5 seconds for ever. This is so today after a takeover
of a stepped item, and this change would make it common. The drain stops sending a hold that the run worker has
answered: `work_run_hold_outbox` gets `acknowledged_at` (a migration), set when the run's result arrives or when the
hold has been sent for longer than a bound with no run left to end; the builder picks the smallest mechanism that the
run worker's existing answers allow, and says which in the pull request.

**What does not change.** The command, the wire, the run worker. Only the orchestrator, one migration and tests.

**Tests** (orchestrator, beside `WorkDeliveryIT.takeoverCancelsPendingDeliveryAndDurablyRequestsTheExactRunHold`): a
Stop at the verify gate writes the hold for the held run; a build that fails for good writes it; a gate that expires
writes it; a failed later step writes none; `awaiting_input` writes none; a readmitted item's new build is not held by
the old row; the drain stops for a run with no result to come.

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
- **Before any object** (`createHeld`): the previous run's anchor exists and is held, its claim exists and is not being
  deleted, and the leftovers of its verify attempts are removed (a verify pod left on the claim would keep the new pod
  Pending). If one fails, the run fails `CHECKPOINT_MISSING`-shaped, as on Docker when the volume is gone, with no
  object made.
- **Placement.** The claim is read by pod U, and pod U must be on pod P's node. So pod P also mounts the previous claim,
  read-only, in its seal container, and the scheduler puts P where that claim can be mounted. With a storage class that
  is not tied to a node nothing changes. No annotation is read and the Role does not grow.
- `RunRuntime.refusalOf(LaneWork.CONTINUED_BUILD)` is empty on this arm, and `kubernetes_cannot_continue_a_build` goes.
- **A land fix** mounts nothing foreign: it clones the delivered branch. It needed only the refusal lifted.
- **Nothing else is keyed on a first build:** park, verify, the permit and the release work on the run id and its
  binding. The run worker already retires the previous run when the new one is ready (`retireSuperseded`), so an item
  holds at most two handoff claims and one verify claim. The quota stays.

**Tests.** Mock: the pod's volumes and mounts for a continued build; no foreign mount outside init; the refusals; the
three checks before any object. kind (Calico and Cilium): a second build starts from a parked one, sees its commit, is
parked, verified and published; a start whose previous claim is gone fails with no object; a land-fix-shaped unit runs.
Each guard is broken once before the last review.

**Live proof.** On the local kind cluster with the stand-in agent: a check that fails, then Retry build, then a pull
request; a plan of two steps to one pull request. One node, so the placement is not proven there.

## Not in this change

Two build-lane workers on one run namespace. A release at once (decision 1). The sites of a verify.
