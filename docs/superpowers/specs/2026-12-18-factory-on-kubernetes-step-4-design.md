# The factory on Kubernetes, step 4: held builds

**Status:** design, 2026-12-18. Step 4 of the path in the [step 1 design](2026-12-17-factory-on-kubernetes-step-1-design.md).
It builds on the claim and the late publisher pod of [step 2](2026-12-17-factory-on-kubernetes-step-2-design.md).

## Intent

A work item's build (`ExecuteWorkRun`, `LaneWork.HELD_BUILD`) runs on a Kubernetes run worker. Today it is refused
`kubernetes_cannot_build`. A held build ends with a checkpoint, keeps its work, and pushes only when the orchestrator sends a
permit, which may be days later and after a worker restart.

## Goals

- The Kubernetes arm is a `PublicationRuntime`: `createHeld`, `publicationHeld`, `publishHeld`, `destroyHeld`.
- **While a build is held, the cluster holds none of its pods, Secrets or policies.** Only the anchor and the claim stay.
- The write credential is in the cluster only while a pod that needs it runs, and never while the agent runs.
- A held build survives a worker restart, and a permit that a new worker gets still publishes it.
- Work that can no longer be published is deleted after a set time, on both arms (operator decision, 2026-12-18).

## Not in this step

- **Verify** (step 5). `verifyHeld` answers that it could not run, as an arm with no checkpoint does today, so a build on
  Kubernetes stops at the verify gate `verify_could_not_run`. The orchestrator verifies every build and offers no "deliver
  unverified", so **no item reaches a pull request on Kubernetes until step 5** (operator decision: the full proof comes then).
- A build that starts from another run's checkpoint (plan steps after the first, Retry build) or from a delivered branch (land fixes): step 6. They are
  refused by name before a lease is taken.
- S3 (step 8). Production (step 7).

## Anti-goals

- A held build that a watchdog, a cancel of another kind or a worker restart silently makes unpublishable.
- A second publication of one permit, or a retry after a publisher whose end is not known.
- A change of behaviour for reviews, drafts and `/fix` on Kubernetes, or for anything on Docker but the retention below.

## Approaches

| Approach | Why not, or why |
|---|---|
| Keep pod U alive, sleeping, while held | A paid pod for days, a clone token and code in memory, and a node drain loses it |
| The gate inside pod U, beside the agent, as on Docker | A policy selects pods: the gate needs the forge and the agent's pod has none. Step 2 already decided this |
| **A gate pod after the agent, then park: delete everything but the anchor and the claim; a publisher pod on the permit** | **Chosen.** Reuses step 2's claim, pod shape and credential rule; a held build costs one small disk |
| Publish at once to a hidden ref on the forge, and move it on the permit | Changes what "held" means on the forge and what the gate proves; a different product |

## The life of a held build

```
createHeld   anchor (hold mark) -> claim (hold label) -> policies, Secrets, pods P (and W), U     as a /fix unit, no publisher
agent        works; writes bundles and DONE to /handoff on the claim; pod U ends
gate         pod G "unit-<d>-gate": seal, then spire-publish-held --agent-ended
             reads /handoff read-only, clones, gates each bundle, prints the checkpoint, pushes nothing
park         after the proxies' records are read: pods U, P, W, G, every Secret and every unit policy are deleted
             the anchor and the claim stay                                   -> RunWorkReady
   ... hours or days; workers may restart ...
publishHeld  permit id written on the anchor -> policy, Secret, pod B "unit-<d>-publish": spire-publish-permitted
             reads /handoff read-only, clones, checks the head against the checkpoint, pushes
destroyHeld  the anchor is deleted, and the claim with it
```

**The hold mark** is an annotation on the anchor, `dev.codespire/publication-hold: <binding>`, written when the anchor is
created, and a label on the claim. `publicationHeld` reads the anchor (`get` on ConfigMaps is in the Role). The Role does not
grow.

**What is kept** is the handoff alone. The permitted publisher clones for itself and applies the bundles, as on Docker
(`HeldUnitSuccessors.publication` mounts `/handoff` only), and verify will prepare from `/handoff` too. The workspace goes
with pod U.

**The gate** is the unit's late publisher: `RunRuntime.publish` runs it for a held unit, with the command and the pod name of
a gate. So `LatePublish` is late for a held build too on an arm with a publish window, and `HeldResults` reads the same
lines as on Docker. The gate holds the write credential, as the Docker held publisher does; its Secret is made after pod U
has ended and deleted when it ends. A gate after the agent cannot stop the agent at a refused path, as Docker's does; that
costs the agent's remaining time, nothing else.

`spire-publish-held` learns `--agent-ended`. It is **not** the path of `spire-publish --agent-ended`, which pushes
(`EndedHandoff.publish` calls `handleAll`). It keeps the mode `HELD` and its environment (`SPIRE_START_HEAD`,
`SPIRE_EMPTY_ALLOWED`, `SPIRE_MERGED_BASE_TIP`), refuses a handoff that is not mounted, does not wait for `DONE` (an agent
stopped at its wall clock never writes it), gates each bundle with `handle`, then `reportEmpty`, the step summary and
`finish`, as the held loop does today. A test holds that it never prints `pushed`.

**What "the gate said how it ended" means.** `LatePublish` treats a late publisher that ended without a push, a refusal, a
failure or "nothing to publish" as unknown, and makes the run `SALVAGE_FAILED`. A gate prints a checkpoint and never those.
So for a held wrapper a checkpoint line, or a gate failure, is the gate's answer, and `LatePublish.shaped` leaves the
result to `HeldResults`: a gate that never started, ended with no checkpoint or lost its log is `PUBLISHER_FAILED` (a gate
cannot have pushed), never `SALVAGE_FAILED`. `HeldObserver.mayPublish` answers false for a build that was cancelled or
revoked, so no gate pod with the write credential is made for it.

**Park** is a new step of the port, `PublicationRuntime.park(handle)`, called by the launcher after the proxies' records are
read and where an ordinary unit would be destroyed. Docker's is empty. It fails the build if an object stays: a held unit
with a Secret left is not "held".

**Publication.** `publishHeld` gets the stored unit spec and the permit's fresh credential as parameters, so it needs nothing
from the worker's memory: it rebuilds the unit's context from that spec and the anchor it reads (the owner's uid), and
makes the publisher's Secret only, although the stored spec still carries the other environments. It writes `dev.codespire/publication-permit: <permitId>` on the anchor **before** it makes the pod,
then makes the policy, the Secret and pod B. A repeated call with the same permit observes the pod that exists. `mayStart` is
asked before the mark and again after the pod is created, as Docker asks twice; a false second answer withdraws the pod. The
pod's whole life is bound as in step 2 (`SPIRE_RUN_K8S_PUBLISH_TIMEOUT`).

`WorkRunWorker.publishClaimed` retries a publication that was not salvaged and ends one that was, so each end is mapped:

| End on Kubernetes | Answer | Then |
|---|---|---|
| The pod was refused or never started, and its delete was accepted | not salvaged; the permit mark is cleared | the next recovery tries again |
| The claim is gone or lost, or pod B cannot be scheduled for its volume | salvaged, with a named failure | terminal |
| The pod ran and its log was read | salvaged, with what it printed | terminal |
| The pod is gone and the mark is there, or its end cannot be read | salvaged, "not known whether it was pushed" | terminal, never a second pod |

The permit arrives on the control channel and `publishHeld` blocks its handler. `RunAckBudget` gets a startup check that the
control channel's record age is at least the publish window plus the start timeout and the seal deadline.

## Rules that change

- **`UnitRefusals.pushes` becomes "writes to the claim"**: a pushing run or a held build. It decides the claim, no publisher
  Secret at create, no sidecar, the strict drop of the clone's Secret, the web pod's permission and the build refusal.
- **`publishHeld` never reads the cancel mark.** The watchdog stops every abandoned held unit at each sweep, and step 2's
  cancel marks the anchor; a publication that read the mark would find every parked build cancelled. Whether a held build
  may publish is the database's answer (`mayStart`: the claim, the cancel, the revocation). The mark stays, because it is
  what stops a create in progress and the gate. A cancel also deletes the gate pod and its Secret.
- **A cancel leaves a publication alone.** The arm's `cancel` deletes neither pod B nor its Secret when the anchor carries a
  permit; the pod's own deadline ends it. The watchdog stops every abandoned held unit with that call, so a worker that died
  during a publication would else have its pod B, and the log that says whether it pushed, deleted by the next sweep before
  recovery reads it. The rule is in the arm, not in the watchdog, so it also holds for an ended pod B that nobody read yet.
- **A failed `createHeld`** removes everything, the anchor and the claim too: nothing was built. Only the public `destroy`
  refuses a held unit.
- **`destroy` refuses a held unit**, as on Docker; only `destroyHeld` with the right binding removes it.
- **`cancelDiscoveredUnits`** (`RunControlListener`) today cancels a discovered unit when the arm is not a
  `PublicationRuntime`, or the unit is held. Kubernetes becomes one, and would stop cancelling reviews and `/fix` during their
  create. The rule becomes the arm's own answer, `RunRuntime.cancelsWhileCreating(handle)`: Kubernetes says yes for every
  unit, Docker for a held one, as now.
- **A build that starts from another run, or works on a delivered branch** (a later plan step, a retried build, a land fix)
  gets its own `LaneWork` value, `CONTINUED_BUILD`, refused by this arm as `kubernetes_cannot_continue_a_build` in
  `WorkRunWorker.refusal` before the lease, in place of a refusal at create.
- `AbandonedPublisher` reads pod B only. The gate has another name, so it is never taken for a publication.

## Work that can no longer be published

A held build that was stopped, failed, was superseded or was abandoned by a dead worker keeps its work today, for ever. On
Kubernetes each one holds a claim against a quota.

- Two new columns on `runworker.work_run`: `released_at`, and `start_from_run_id` in plain text (the execution is
  encrypted), written at the claim.
- A sweep of its own, every 10 minutes, at most 20 rows a turn, releases a row that is `finished`, not `release_pending`,
  has no `released_at`, was last changed more than `spire.run.held-retention` ago (`SPIRE_RUN_HELD_RETENTION`, default `7d`;
  `0` keeps for ever), and that no `building` row starts from. Nothing writes `updated_at` on a finished row, so it is the
  time the build ended.
- **`released_at` is set after `destroyHeld` ran on a unit this worker found, or when the worker's own arm held the unit
  and it is gone** (changed 2026-12-18, after the branch review). A row names the arm that holds its unit (`held_by`), and a
  worker of another arm skips the row and marks nothing. `releaseRetired` gets the same rule. A second host of the same
  arm on one database is not told apart: it records a unit it cannot see as gone. That was so before this step.
- A build that is `ready` and waits for a person, a later step or a retry is never touched: it has no final result.
- **A stopped item keeps its work for the retention too** (changed 2026-12-18, while the plan was written). The run worker
  gets one command, `HoldWorkRun`, for a Stop, a retired item and a takeover by a person, and cannot tell them apart; a
  taken-over item may be resumed (corrected 2026-12-19: a resume is a readmit, and its builds read no older run, so
  nothing starts from this work). To release a final Stop at once the orchestrator must
  say that it is final: a change of the contract, left for step 6. An item resumed later than the retention is refused
  `step_checkpoint_lost`, which the item page explains.
- A third column, `release_checked_at`: the sweep and the owed removals take the least recently checked rows first, so a row
  whose unit nobody can find does not starve the rows behind it.
- It applies to Docker too. An upgrade deletes the kept workspaces of builds that ended more than the retention ago.

## Quota and storage

- The default quota becomes 12 claims and 24 GiB (`runWorker.runs.quota`). A build waiting at a gate holds one claim, and a
  failed build holds one for the retention. `deploy/README.md` gives the rule: claims at least the builds that may wait or
  fail within the retention, plus the `/fix` runs at work. A full quota refuses `/fix` too.
- A claim on a node-local class is lost with its node, and holds last days. `deploy/README.md` says that builds want a
  network class. A permit for a claim that cannot be mounted ends with a named cause, not a retry loop.

## Failure behaviour

| What | Result |
|---|---|
| The gate pod never starts | `PUBLISHER_FAILED`; nothing was pushed (a gate cannot push); the unit stays held for the retention |
| The gate ends and says no checkpoint, or its log is gone | `PUBLISHER_FAILED`, as Docker's `HeldResults` |
| The worker dies while the agent or the gate works | `SALVAGE_FAILED` from the next worker's `recover`, never a rebuild, as on Docker; pods and Secrets are deleted, the claim kept |
| Park cannot delete an object | the build fails, named; the next sweep tries again |
| A revoke or a stop while parked | `CANCELLED`; there is no pod to stop |
| A revoke between the two `mayStart` reads | pod B withdrawn, `PUBLICATION_CANCELLED` |
| Pod B is gone and the anchor carries the permit | terminal, "not known whether it was pushed", never a second pod |
| The worker dies while pod B works | the next worker observes pod B by the permit mark and reads its end |
| The claim cannot be mounted | terminal, named |

## Tests

- Pure: the hold mark and the permit mark; park leaves the anchor and the claim only; each "writes to the claim" site; a
  cancel mark does not stop a publication; `destroy` refuses; the new `LaneWork` refusal.
- Publisher: `spire-publish-held --agent-ended` with and without `DONE`, with no handoff mounted.
- Run worker, with fakes: a held build on a late arm (gate lines become `RunWorkReady`); park is called after the records are
  read; watchdog sweeps over a parked unit leave it publishable; a cancel during a review's create on a `PublicationRuntime`
  arm; `recover` in each state; the retention sweep (older, younger, `ready`, `0`).
- The stored unit spec round trip with `web`, `fetchHosts` and `inputs`; the control channel's startup check; a watchdog
  sweep while pod B works; each publication end of the table; a sweep by a worker that cannot see the unit marks nothing; a
  row a `building` row starts from is kept.
- kind, Calico and Cilium, with the chart's Role: a held unit reaches its checkpoint; while parked the namespace holds no pod,
  Secret or unit policy; **a second runtime instance** publishes it with a permit; a repeated permit makes no second pod; a
  revoke; `destroyHeld` removes the claim.
- Chart: the quota.

## Live proof

On the local kind cluster, with the stand-in agent: a work item's build reaches ready; the namespace is empty but for the
anchor and the claim; the worker is restarted; the item stands at the verify gate `verify_could_not_run`; Stop is the only
answer there (Retry build starts from this run and is refused until step 6); with a short retention the sweep then deletes
the anchor and the claim. The
push of a permitted publisher is proven by the kind test, and by a ticket-to-pull-request run in step 5.

## Upgrade

- Roll the publisher image with the run worker: an old `spire-publish-held` ignores `--agent-ended` and waits for `DONE`
  until the pod's deadline. It never pushes.
- Run worker migration for `released_at`. A deployment that overrides the quota raises it.
- A Kubernetes worker with its build lane on now takes first builds; beside a Docker worker the advice
  `runWorker.buildLane: "off"` stands until step 6, because a later step or a retry would be refused here.

## Calls made here, not by the operator

The mark on the anchor; the handoff alone is kept; the gate's own pod name; the permit mark before the pod; a worker lost
while building abandons the run, as Docker does, although the stored spec would let the next worker run the gate; the
retention of 7 days as a setting; 12 claims; a stopped item keeps its work for the retention; an item resumed after the
retention has lost its checkpoints; the publication's protection in the arm's cancel; the third column.
