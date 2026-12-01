# Seat sign-in progress and recovery: design

Operator decision 2026-12-01: build the proposal with all five changes from the review (Part 2). Where the two parts disagree, Part 2 wins.

## Part 1: proposal

## What happened live (2026-12-01, homelab k3s, run worker on Kubernetes, one replica)
- Operator started a Codex seat sign-in at 19:09Z. Pod `signin-<digest>` in `spired-runs` pulled
  `spire-agent-codex:0.2.2` (270 MB) cold in 1m51s.
- `HarnessSignInWorker.onCommand` (spire-run-worker) handles the whole sign-in inside the Kafka handler:
  start unit, wait for the prompt, emit Prompted, then `runtime.awaitExit` up to the approval deadline
  (MAX_WAIT 14 min). Only then `message.ack()`.
- Channel `harness-sign-in-commands-in` (spire-run-worker/src/main/resources/application.yml ~line 328)
  has the default throttled commit strategy, 60 s unprocessed-record-max-age. After 60 s SmallRye
  marked the channel failed, health DOWN, liveness probe killed the worker (exit 143). The worker's
  in-memory one-time RSA key (courier envelope) was lost.
- New worker got the redelivered Start: `runtime.start` -> `AlreadyClaimed` -> `adopt` logs
  "already held on this daemon; leaving it to its owner" and does nothing. Pod stuck until the
  30-min age sweep `destroyAbandonedUnits`. The UI showed nothing for the whole time ("Starting the
  sign-in. This takes a few seconds.").
- `destroyAbandonedUnits` ran at startup before the results emitter was ready (ERROR in log).
- Conclusion: ANY sign-in longer than 60 s (cold pull, or a person approving after a minute) kills the
  worker on Kubernetes. On Docker there is no liveness probe, so it was never seen.

## Proposed fix (one PR)
1. Ack on receipt. `onCommand` acks at once and runs `start`/`cancel` on a dedicated bounded executor
   (like RunDispatcher acks runs on receipt). The `running` claim map and the daemon label stay the
   idempotency. A lost record after a crash is already covered: the orchestrator re-sends an unclaimed
   Start every 30 s (HarnessSignIns.resendUnclaimed, RESEND_AFTER 45 s, START_WITHIN 4 min).
2. Progress events. New `HarnessSignInResult.Progress(signInId, step, at)` from the worker. Steps:
   ACCEPTED, CREATING_UNIT, PULLING_IMAGE (K8s: pod container waiting reason / Pulling event; Docker:
   pull in progress), SEALING (seal init container running), WAITING_FOR_CODE, then the existing
   Prompted, then COLLECTING. Orchestrator stores the step and its time on `harness_sign_in`
   (new migration), the UI sign-in panel shows a step list with elapsed times and a plain failure
   reason with "Start again". (The sign-in panel polls every 2 s today; keep that.)
3. Heartbeat. While a unit runs, the owning worker emits Progress (same step) every 20 s. The
   orchestrator's 30 s scheduler fails an open (PENDING with a step, or PROMPTED) row with no heartbeat
   for 90 s as `worker_lost` ("the run worker stopped; start again") and sends Cancel. Any worker's
   cancel path already discovers the unit by label and deletes it, so the orphan is removed by the
   restarted worker.
4. Small: `destroyAbandonedUnits` must not run before the emitter is ready (delay or startup guard).
   Cancel deletes a unit whose owner is dead (already the case via discover; to be proven).

## Live checks planned on spired.dev
cold start with progress; approval after > 2 min without restart; worker restart mid-sign-in ->
`worker_lost` within ~2 min and pod gone; Cancel -> pod gone; no approval -> EXPIRED.

## Part 2: review (binding)

Verdict: **sound with changes**. The diagnosis is right and ack-on-receipt is the right fix. The progress
steps as named are not observable, the heartbeat has three concrete false-positive / false-negative holes,
and two existing behaviours (silent failed start, Docker cancel that never removes) defeat the operator's
"ways to recover" goal unless the PR touches them.

Read-only review: nothing was built or run. Paths are relative to
`E:\Projects\Stukans\code-spire-worktrees\feat-software-factory`. Claims about SmallRye internals are from
the repository's own records and from memory of the connector, not from reading its source here; they are
marked.

---

## 1. Is the diagnosis right?

**Yes.**

- `HarnessSignInWorker.onCommand` returns `message.ack()` only after `start(...)` returns
  (`spire-run-worker/.../HarnessSignInWorker.java:98-113`). `start` holds the thread through
  `runtime.start` (:163), `awaitPrompt` (:191) and `runtime.awaitExit` up to the approval deadline (:221),
  then `collect` and `destroy` (:231, :255).
- The channel declares no `throttled.unprocessed-record-max-age.ms`
  (`spire-run-worker/src/main/resources/application.yml:328-345`), so the connector default applies.
  `RunAckBudget.DEFAULT_MAX_AGE_MS = 60_000L` records that default (`RunAckBudget.java:34`), and the other
  three channels were each raised from it after the same incident (`application.yml:246-253`, `:294-296`,
  `:322-324`; `docs/HISTORY.md:895-901`).
- The comment on the channel says it "must not share the ack budget of a path tuned for hour-long agent
  runs" (`application.yml:325-327`) and then gives it no budget at all. `RunAckBudget.check` covers
  `run-commands-in`, `review-runs-in` and `run-control-in` only (`RunAckBudget.java:90-106`).
- Timing matches: press 19:09Z, liveness `periodSeconds: 15` with the default failure threshold of 3
  (`deploy/helm/spire/templates/_helpers.tpl:173-178`), kill at 19:11:23, about 60 s + 45 s + one commit
  interval.

**It also hits a fast start with a slow person.** The ack is after `awaitExit`, so a warm node and an
approval after more than 60 s fails the channel the same way. Any real device flow is longer than 60 s:
on Kubernetes every sign-in kills the worker.

**One correction to the proposal's last line** ("On Docker there is no liveness probe, so it was never
seen"). No probe means no restart, but the channel still fails. As I recall the connector, a fatal
failure report closes the Kafka client, so after the first sign-in longer than 60 s a Docker worker stops
reading `cs.harness-sign-in-commands` until it is restarted; the sign-in in hand finishes (its thread is
already running) and the next one ends `sign_in_not_started` after six minutes. `deploy/compose.yml` has
no healthcheck on the run worker to show it. Not verified here; worth one line in the PR and a check of
the dev stack's log for the "too many messages without acknowledgement" failure after an earlier sign-in.

**A second cause sits behind the first.** The start window is 4 minutes from the press
(`HarnessSignIns.START_WITHIN`, `HarnessSignIns.java:147`), a worker opens a unit only if 60 s remain
(`HarnessSignInWorker.java:130`, `PROMPT_TIMEOUT` :45), and the arm's start limit is the smaller of 360 s
and the time to the prompt deadline (`KubernetesSignInRuntime.startLimit`, :177-181). A 1m51s pull fits.
A pull over about 3.5 minutes does not, and it fails silently (see 6a).

---

## 2. Is ack on receipt + own executor safe?

Safe in principle; the idempotency the proposal leans on is real. Six things to change.

**2a. Redelivery: fine.** The unit name is the claim (`KubernetesSignInRuntime.createPod`, :193-203, 409 →
`AlreadyClaimed`; `DockerSignInRuntime.java:99`, `:111-116`), `running.putIfAbsent` covers the same
process (:117), and `mayOpenAt` drops a stale Start (:130). A Start lost between the ack and the task is
re-sent every 30 s for a PENDING row older than 45 s until the window closes
(`HarnessSignIns.resendUnclaimed`, :163-195). Nothing new is needed.

**2b. Cancel must not share the Start pool.** Today each sign-in holds a thread for up to 14 minutes. A
bounded executor that also runs cancels puts a Cancel behind the Starts it cancels; that is the outage
`run-control-in` was split out to remove (`application.yml:221-223`). Run Start tasks on one executor and
Cancel on another (or a virtual thread per cancel). Do not run Cancel inline in the handler either:
`cancel` does a list (:322), a delete (:331) and an `emit` that waits up to `result-ack-seconds` = 30 s
(:361-365, `application.yml:184`), which can pass 60 s on a slow API server or broker and fail the channel
again through the same door.

**2c. The handler's own failure path still blocks.** The `catch` in `onCommand` calls `emit` (:107-110).
After the change the handler must do nothing but ack and submit; all emits happen on the task.

**2d. Executor sizing and rejection.** V78 allows one open sign-in per harness
(`V78__one_sign_in_per_harness.sql`), so real concurrency is the number of subscription harnesses (one
today). Replays under `auto.offset.reset: earliest` (`application.yml:340-342`) are dropped by `mayOpenAt`
in microseconds. A virtual thread per Start with a small semaphore (4) is enough, as `RunLauncher` already
does for streams (`RunLauncher.java:42-43`). A rejected Start must say nothing and rely on the re-send; a
rejected Cancel is lost for good, which is the reason for 2b.

**2e. Keep a threshold and a startup guard anyway.** "Acks on receipt" is true of `run-commands-in` and it
still declares one record per poll, no prefetch and a threshold, because the age is stamped when a record
is polled (`application.yml:277-296`, `RunAckBudget.java:15-28`). With a handler that returns in
milliseconds the prefetch matters less here, but give the channel an explicit threshold (5 minutes, the
`ACK_ALLOWANCE` floor used for control), add it to `RunAckBudget` and to
`MessagingChannelsAreDeclaredTest`, so deleting the line refuses startup. The operator asked for exactly
this ("like RunAckBudget", progress.md, Task 6).

**2f. Cancel ordering and the `cancelled` map: unchanged, with one existing defect.** Start and Cancel
share a key and a partition, and the map (:96, :137, :180, :329) covers the re-sent Start that arrives
after a Cancel. But `cancel` finds a foreign unit with `runtime.discover(Duration.ZERO)` (:322), and
`discover` is age-fenced: the interface says it hides a unit created in the current second and that
`find` exists for this question (`SignInRuntime.java:126-135`; Docker compares whole seconds,
`DockerSignInRuntime.java:293-297`). Use `runtime.find(signInId)`. Recovery now depends on this lookup.

**2g. Shutdown.** Today nothing happens on SIGTERM: the handler threads die, the pod and the row stay.
Add a shutdown step: stop taking Starts, then for each entry in `running` call `runtime.cancel` and
`runtime.destroy` and emit `Failed(worker_stopped)`. The key is lost with the process, so there is nothing
to save, and the operator hears at once instead of after the heartbeat window. Bounds:

- It covers a deploy, a drain and a liveness kill (exit 143 is SIGTERM; the live incident would have been
  reported by it). It does not cover an OOM kill or a lost node; the heartbeat does.
- The chart sets no `terminationGracePeriodSeconds` for the run worker (none found under
  `deploy/helm/spire`), so 30 s. One delete plus one emit fits; `destroy` waits up to 30 s for the pod to
  be gone (`KubernetesSignInRuntime.DESTROY_WAIT`, :42), so on shutdown delete and emit, do not wait.
- Emit before the messaging connector closes: observe `ShutdownEvent`, not `@PreDestroy`. Whether the
  emitter still delivers there is not established by any code in this repository; it needs a test or the
  live check, and the heartbeat is the backstop if it does not.
- A rolling update of a one-replica Deployment starts the new worker while the old one still runs its
  sign-in. The old one cancels on SIGTERM. That is correct but should be in deploy/README.md: a deploy
  ends an open sign-in.

---

## 3. Is the heartbeat sound?

The idea is right and I found no simpler design that is safe with two workers. What I looked at instead:

- **Fail on `AlreadyClaimed` when this worker has no key.** Wrong with two replicas: the other replica may
  hold the key and a live approval. `adopt` documents exactly this (`HarnessSignInWorker.java:293-309`),
  and after ack-on-receipt there is no redelivery to trigger it anyway.
- **Startup reconcile (destroy every sign-in pod found at start).** Wrong during a rolling update, when
  the old worker is alive, and with two replicas.
- **A heartbeat on the pod (annotation).** The Role has no `patch` on pods
  (`deploy/helm/spire/templates/run-worker-rbac.yaml:30-32`) and the self-check holds the Role to its
  exact verbs.
- **An owner reference to the worker pod.** Not allowed across namespaces.

So: **shutdown hook for the graceful case (immediate) + results-topic heartbeat for the hard case
(90 to 120 s)**. Changes the heartbeat needs:

**3a. Only the owner may heartbeat, and ownership starts at the create, not at the command.** The
proposal's first steps (ACCEPTED, CREATING_UNIT) are emitted before `runtime.start` has won the claim.
The orchestrator re-sends the Start every 30 s while the row is PENDING (`HarnessSignIns.java:175-194`);
with two workers the non-owner receives it, and if it emits ACCEPTED before it meets `AlreadyClaimed`
(:163-167) it (a) refreshes the heartbeat of a dead owner's row until the six-minute deadline and (b)
moves the step backwards on screen. Emit nothing before the unit exists. The arm reports steps through a
callback from inside `start`, after `createPod` succeeded.

**3b. Measure staleness on the orchestrator's clock, and not before it has caught up.** Store
`heartbeat_at = now()` on receipt, never the worker's `at`. After an orchestrator restart the scheduler
runs after 30 s (`delayed = "30s"`, :163) while the results consumer may still be waiting for its
partition or working through a backlog; every open row then looks 90 s stale and is failed falsely, and a
Cancel deletes a live sign-in. Compare against the later of `heartbeat_at` and this process's start time,
plus the threshold.

**3c. The results consumer is unordered** (`HarnessSignInResults.java:24-25`). A Progress applied after a
Prompted or after a later step must not move anything back, and one applied after a terminal state must
do nothing. Write Progress with `WHERE state IN ('PENDING','PROMPTED') AND (progress_at IS NULL OR
progress_at <= ?)`, touch only the step and heartbeat columns, never `state`. Or make this consumer
ordered; every branch is a short database write.

**3d. Mark the row before sending Cancel, with a guarded write.** `HarnessSignIns.cancel` sends first and
then writes `sign_in_cancelled` (:384-401). The worker-lost path must write `FAILED / worker_lost` with
`WHERE state IN ('PENDING','PROMPTED') AND heartbeat_at < ?` and send Cancel only if a row changed; the
worker's `Failed(CANCELLED)` answer then meets a closed row and changes nothing (`fail`, :363-370). A
heartbeat that lands between the read and the write must win.

**3e. The heartbeat must not be starved by its own emit.** `emit` blocks up to 30 s (:361-365). Run the
heartbeat on its own scheduled thread, not in the sign-in's task, and state the bound: a broker that
accepts nothing for 90 s ends an open sign-in. That is acceptable (the Completed would not have been
delivered either, :232-248) but it is a behaviour change worth one sentence in docs/UNVERIFIED.md.

**3f. PENDING rows waiting for a worker are safe as proposed**, provided "has a step" means "an owner
reported": a row with no step stays under `resendUnclaimed` and `UNCLAIMED_DEADLINE` (:153, :178). The
two rules do not overlap. A row whose owner died before the prompt is failed `worker_lost` by the
heartbeat rule before the six-minute `sign_in_not_started`, which is the better message. `resendUnclaimed`
keeps re-sending a PENDING row that has an owner; harmless (`putIfAbsent`, `AlreadyClaimed`), but skip
rows with a fresh heartbeat to cut the noise and an RSA key pair per re-send on the non-owner
(`KubernetesSignInRuntime.java:95`).

**3g. Cancel does not remove a dead owner's unit on Docker.** `DockerSignInRuntime.cancel` only stops the
container (:263-266); removal is the owner's `finally` (`HarnessSignInWorker.java:249-259`), and the owner
is dead. The stopped container stays until the 30-minute sweep (:55, :388-401). On Kubernetes `cancel`
deletes the pod and its owned policy goes with it (`KubernetesSignInRuntime.java:126-134`, :218-229). The
proposal's "the orphan is removed by the restarted worker" is true on one arm only. Fix in the worker: a
Cancel that finds a unit this process does not own calls `cancel` then `destroy`. A cancelled sign-in is
never collected (the row is closed first, 3d; `completed` ignores a closed row, :262-271), so nothing of
value is destroyed.

**3h. "Within about 2 minutes" is true for the row, not for the pod.** The row fails 90 to 120 s after
the last heartbeat (20 s beat, 90 s threshold, 30 s sweep). The pod goes when a worker reads the Cancel,
and a Kubernetes worker restart includes the cluster self-check (`runWorker.startupSeconds` 480 in the
chart). Say so in the acceptance text. It also means "Start again" right after `worker_lost` can itself
end `sign_in_not_started`: the new Start must be opened within 3 minutes of the press (:130) by a worker
that may still be starting.

**3i. Two workers on Docker hosts with separate daemons** cannot cancel each other's units; one worker in
the shared group gets the Cancel (`application.yml:331-332`). Existing limit, not made worse; name it.

---

## 4. Can the Kubernetes arm observe "pulling image" and "seal running"?

**"Seal running": yes. "Pulling image": no, not honestly.**

- The Role grants pods `create, delete, get, list, watch` and `pods/log` `get`; **no `events`**
  (`run-worker-rbac.yaml:24-41`). The startup self-check requires "the chart Role's verbs and no more",
  and `tests/render.sh` compares the verb set exactly (rbac comment, :12-13). Reading a `Pulling` event
  means a new rule in the chart, the self-check, `render.sh` and the rendered manifests. Not worth it.
- A container that is pulling shows `state.waiting.reason` `PodInitializing` or `ContainerCreating`, the
  same as one whose image is cached and whose sandbox or volumes are being set up. Only the failures have
  their own reasons (`ErrImagePull`, `ImagePullBackOff`, `InvalidImageName`,
  `UnitStartFailure.IMAGE_REASONS`, :31), and `SignInWatch.failIfStuck` already reads them (:249-252).
- What the existing 500 ms poll in `SignInWatch.awaitSignIn` (:57-75) already has in hand, at no extra API
  cost, since it reads the pod each round (:61):

| Step (honest name) | Read from the pod |
|---|---|
| Unit created | `createPod` returned (`KubernetesSignInRuntime.java:96`) |
| Placed on a node | `spec.nodeName` / the `PodScheduled` condition |
| Checking the network seal | init container `seal` state `running` |
| Seal passed | `seal` terminated with exit 0 (`UnitStart.exitOf`, used at :214) |
| Starting the sign-in tool (the node may be downloading its image) | `courier` started and `signin` state `waiting` |
| Waiting for the code | `signin` state `running` (`hasSignInStarted`, :258-266) |

  The pod layout makes the fifth row meaningful: `seal` and `courier` run from the publisher image and the
  agent image belongs to the `signin` container only (`SignInPod.java:84-85`, :154, :166-167), so "seal
  passed, sign-in container waiting" is where the 270 MB pull sits. Show the elapsed time and the words
  "may be downloading"; do not claim a pull.
- **Docker has no pull step at all.** `DockerSignInRuntime.start` calls `createContainerCmd` directly
  (:93-110); `pullImageCmd` exists only in `DockerRunRuntime` (:456). A missing image is an exception,
  dropped silently by the worker (:169-177), and the row ends `sign_in_not_started` after six minutes. The
  proposal's "Docker: pull in progress" describes code that does not exist. Docker's honest steps are
  "unit created" and "waiting for the code".
- Shape: add a step callback to `SignInRuntime.start` (or to `SignInUnitSpec`), called only after the unit
  exists (3a). The arm maps what it sees to a small neutral enum in `spire-runtime`; the worker maps that
  to the wire.

---

## 5. Contract and wire risks

**5a. An old orchestrator dead-letters every new event.** `HarnessSignInResultDeserializer` answers null
for a type it cannot read and logs ERROR (`HarnessSignInResultDeserializer.java:63-71`).
`HarnessSignInResults.onResult` then switches on null, and its catch dereferences `result` again (:27-39),
so the handler throws and the record goes to `cs.dlq` (`orchestrator application.yml:319-321`). With a
20 s heartbeat that is three DLQ rows and three ERROR lines per minute per open sign-in. **Roll the
orchestrator before the run worker**, write it in docs/HISTORY.md "Upgrading", and null-guard `onResult`
(ack and warn on a null payload) in the same PR so the next added subtype is harmless.

**5b. The other direction is safe.** A new orchestrator with an old worker sees no Progress: the row has
no step, the heartbeat rule never arms, behaviour is today's. This is why 3f's "armed only once an owner
reported" must hold; do not arm on PROMPTED alone, or an old worker's prompted rows are failed at 90 s.
(The proposal says "PENDING with a step, or PROMPTED": the second half breaks a mixed-version window and
must become "has a heartbeat".)

**5c. `ContractSchemaSnapshotTest` does not see this hierarchy.** Its roots are `IntegrationEvent`,
`DomainEvent`, `ActionCommand`, `RunCommand`, `RunResult`, `RunVerification`
(`ContractSchemaSnapshotTest.java:58-70`). `HarnessSignInResult` and `HarnessSignInCommand` are in neither
list, so a new subtype, or one missing its `@JsonSubTypes` entry (`HarnessSignInResult.java:17-22`), is
approved by nothing and fails only at runtime on the wire. Add both roots to `ROOTS` and `KAFKA_ROOTS`
and regenerate the golden in this PR.

**5d. The exhaustive switch is the compile-time net** (`HarnessSignInResults.java:29-33`): a new record in
the sealed interface fails compilation there. Good. The worker's serializer and the orchestrator's test
serializer (`spire-orchestrator/.../HarnessSignInResultSerializer.java`) are generic.

**5e. Make the step a String on the wire, not an enum.** An enum value added later is a deserialization
failure on the older side, which is 5a again. A String the UI maps, with a fallback sentence for an
unknown value, is the pattern `Failed.cause` already uses (`HarnessSignInResult.java:98-109`,
`HarnessSubscriptionSignIn.tsx:10-23`).

**5f. New reasons need their sentences.** `worker_lost` and `worker_stopped` must be added to `REASONS`
(`HarnessSubscriptionSignIn.tsx:10-20`) or they fall to the generic line. The view record
(`HarnessSignIns.View`, :64-65) and `HarnessSignInView` in `api.ts` gain the step and its time together.
Migration is V123 (latest is `V122__review_answering.sql`); nullable columns only, so the old orchestrator
keeps working against the new schema during the roll.

**5g. Volume.** A 14-minute sign-in is about 42 heartbeats on a topic read from `earliest`; negligible.

---

## 6. Missing for "verify the full process and the ways to recover"

**6a. A failed start is still silent, and this is the most likely next live failure.** Every exception from
`runtime.start` other than `AlreadyClaimed` is logged and dropped (`HarnessSignInWorker.java:169-177`), by
the PR #168 rule that a worker which does not own the unit cannot speak for the sign-in. On Kubernetes
that rule is too wide: once `createPod` returned, this worker owns the unit, and `ErrImagePull`, a seal
that did not hold (`policy_not_enforced`), `start_window_spent` or a courier restart are facts about this
sign-in (`SignInWatch.java:213-256`, `KubernetesSignInRuntime.java:99-105`). Today each of those gives the
operator six minutes of "Starting the sign-in" and then "no run worker showed a code", while the
orchestrator re-sends and the worker builds and tears down a pod every 30 s. Have the arm throw a typed
"owned start failed" with a reason token; the worker emits `Failed` with it; the UI has a sentence per
token. Pre-create failures stay silent as now. Without this the progress list shows steps and then
nothing.

**6b. A slow pull cannot succeed on the first try and nothing says so.** See section 1. With 6a the
operator at least reads "the image was still downloading; start again" (the node keeps the layers it
has). Raising `START_WITHIN` is a separate decision; do not fold it in.

**6c. The startup sweep.** `destroyAbandonedUnits` has no `delayed` (`HarnessSignInWorker.java:388-389`),
so it fires at start, before the emitter is usable (the ERROR in progress.md). Add a delay. With the
heartbeat in place, also reconsider `ABANDONED_AFTER` 30 minutes: it stays the last line for a unit whose
Cancel was never read.

**6d. The pod's own deadline leaves the name claimed.** `activeDeadlineSeconds` (`SignInPod.java:81`,
:93-96) ends the pod as Failed; it is not deleted, so it still holds the name until a Cancel or the sweep.
Fine; a different sign-in id never collides.

**6e. The UI text.** Replace "This takes a few seconds." (`HarnessSubscriptionSignIn.tsx:129`) with the
step list and elapsed time. Keep the 2 s poll (the documented exception in CLAUDE.md). The per-step times
come from the row, not from the browser clock.

**6f. Live checks to add to the plan's five:**

1. Approval after more than 2 minutes with no restart, **and read `/q/health/live` during it**; that, not
   the absence of a restart, is the direct proof of section 1.
2. Worker stopped with `kubectl delete pod` (SIGTERM): `worker_stopped` at once, pod gone.
3. Worker killed hard (`--grace-period=0 --force`, or a node drain without grace): `worker_lost` in 90 to
   120 s; note separately when the pod went.
4. **Orchestrator restarted during an open, healthy sign-in: the sign-in must survive** (3b). This is the
   false positive most likely to ship.
5. A wrong image tag: a named failure in under a minute (6a), not six minutes.
6. Cancel during the pull (before the prompt): pod gone, row cancelled, no later prompt.
7. Roll order: new orchestrator with the old worker for one sign-in (5b), then the worker.
8. Docker dev stack: one sign-in longer than 60 s, then a second one, to show the channel is alive (the
   correction in section 1).

**6g. Tests, by the project's own rules.** Mutation-check each new guard (owner-only heartbeat, the
start-time floor in the staleness rule, the guarded `worker_lost` write, the monotonic Progress write, the
null-payload guard, the `RunAckBudget` line). The orchestrator's sign-in fakes need every new method a
path reaches overridden (the saga-fake gotcha in CLAUDE.md). `HarnessSignInRetriesTest` is the place for
3b and 3d with a fixed clock.

**6h. Docs.** docs/UNVERIFIED.md, "Seat sign-in on Kubernetes, slice 5": the entry says a first sign-in on
a cold node "may need a second try"; after the live run it must say the first try killed the worker, and
after this PR list what is proven live and what stays against fakes (two workers, a broker outage of
90 s, the shutdown emit). CLAUDE.md's slice 5 bullet still says "not live-proven".

---

## Recommended shape of the PR (smallest that meets the goal)

1. Handler: ack and submit only. Starts on a small virtual-thread pool, cancels on their own. Explicit
   threshold on the channel, checked by `RunAckBudget`.
2. Arm: step callback after the unit exists; typed owned-start failure with a reason token.
3. Worker: emits Progress only as owner; heartbeat on its own thread; Failed on an owned start failure;
   `ShutdownEvent` cancels its units and emits `worker_stopped`; Cancel uses `find` and destroys a unit it
   does not own; sweep delayed.
4. Contract: `Progress(signInId, step: String, at)`; both sign-in roots added to the snapshot test.
5. Orchestrator: V123 (step, step time, heartbeat time); guarded Progress write; `worker_lost` rule armed
   only by a heartbeat, floored at process start, row first then Cancel; null-payload guard.
6. UI: step list with elapsed time, sentences for the new reasons.
7. Roll order orchestrator first, in docs/HISTORY.md.

If the PR must shrink: items 1, 2 (failure half), 3 (shutdown, find/destroy, sweep) and the explicit
threshold fix the incident and give named failures; Progress and the heartbeat can follow, at the cost of
an OOM-killed worker still leaving a row open until its own deadline.
