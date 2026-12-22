# Parallel factory builds: the path, and part 1 (more slots)

Status: design, approved by the operator 2026-12-22 (the safe stop stays in part 4). Not built. Extends ADR-050 (lanes), ADR-052 (Kubernetes).

## Intent

Harness reviews run several at a time and wait in a queue. Factory work (specifications, plans, builds, `/fix`, checks)
runs one at a time per run worker. More people will use the app, so this must grow: more work at once in one worker,
a fair queue, and more workers, on any Kubernetes node and with any storage the self-hosting user has.

## The path

| Part | Adds | Size |
|---|---|---|
| **1** | **Several factory runs at once in one run worker (this design)** | **S to M** |
| 2 | A queue in the orchestrator: work is sent only when a slot is free; checks and later steps first; fair between repositories; the place in the queue on screen | M |
| 3 | S3 as a second store for work that waits, chosen in the app | L |
| 4 | Several run workers that build, and a stop that lets running builds finish | L |

Each part gets its own design and is released on its own. Part 3 comes before part 4 because more builds fill the disk
quota first, and because a shared store lets several Docker hosts share work.

### Decided by the operator (2026-12-22), for part 3

- **Disk stays the default.** S3 is optional. An install that changes nothing behaves as today.
- **An admin selects the store in the app:** disk volume or S3. For S3 the admin gives the access key, the secret key
  and the path.
- **The app stores the keys encrypted.** They are never values of the deployment: no ConfigMap, Secret or environment variable.

### Proposed for part 3, to be settled in its design

- The form also needs the endpoint, the region and the bucket. "Path" is a prefix inside the bucket.
- The secret key is write-only: no API returns it. A Test button writes, reads and deletes one small object.
- With S3, a build still uses a disk while it works. After the agent has ended, the trusted gate pod encrypts the
  bundles and uploads them; then the disk is deleted. A failed upload keeps the disk, so no paid work is lost.
- No pod gets the S3 keys. A trusted pod gets a short-lived signed link to one object; the agent gets nothing.
- Each build records which store holds it, so a change of the setting never strands a build that waits.
- Open there: how work is deleted after a key change, and how a pod reaches a store on a private address.
- MinIO, which `docs/DATA-MODEL.md` names for self-hosting, is archived upstream. That design names another server.

## Part 1

### Goals

- One run worker runs up to N factory runs at once, N set by the operator. The rest wait in Kafka, in order of arrival.
- Reviews keep their own slots and never wait behind a build.
- N = 1 behaves as today. It is the default, so an upgrade changes no machine's load.

### Non-goals

- Priority, fairness and a visible queue (part 2). S3 (part 3). Two build workers on one run namespace (part 4).
- Limits per repository or person. A spend limit that counts running builds.

### How it works today

| Fact | Where |
|---|---|
| The build lane takes one record at a time | `RunDispatcher.onCommand`, `@Blocking(ordered = true)` |
| The review lane has a named pool with a limit | `ReviewRunDispatcher`, `smallrye.messaging.worker.review-runs.max-concurrency` |
| A publish permit and a cancel use another channel | `cs.run-control`, so delivery does not wait behind builds |
| Each run is claimed once in the database | `run_claim`; a repeated record starts nothing |
| Each build has a disk of its own; a check, a retry and a later step read the one before | `DiskHandoff`, a Docker volume per run |
| Live state is kept per run in concurrent maps | `RunRegistry`, `WorkRunWorker.active`, `WorkVerifyWorker.active` |
| A held build and a check do not test for a stopping worker | `WorkRunWorker.execute`, `WorkVerifyWorker.execute` |

### Approaches

| Approach | Trade-off |
|---|---|
| **A pool of N slots on the build lane (chosen for part 1)** | The review lane's proven pattern; no wire or database change. Order of arrival only, and one machine's limit |
| A queue in the orchestrator first | Fair and visible, but with one slot nothing runs faster. It is part 2 |
| More workers first | Grows furthest, but two workers end each other's checks today. It is part 4 |

The operator chose all three, in steps.

For where work waits between pods:

| Approach | Trade-off |
|---|---|
| Disk only | No new work, any storage class. Waiting builds fill the quota; node-local storage pins the next step and loses work with its node |
| **Disk while it works, S3 while it waits; disk only as the default (chosen, part 3)** | Any node, no disk while waiting. Needs an S3 store, and is large |
| One disk that every node mounts (ReadWriteMany) | Many clusters have none |
| S3 with no disk | The agent's closed pod would need a way out while untrusted code is in it |

### Design

1. **The slots.** `RunDispatcher.onCommand` becomes `@Blocking(value = "build-runs", ordered = false)`, with
   `smallrye.messaging.worker.build-runs.max-concurrency: ${SPIRE_RUN_BUILD_CONCURRENCY:1}`. A value under 1 refuses
   startup and names the variable. One slot takes any kind of factory run, a check included.
2. **The time budget does not change.** The channel still polls one record with no prefetch. At most one more record
   waits for a slot, for up to one run, which `RunAckBudget` already allows.
3. **A stopping worker takes no new work.** Held builds and checks test `RunRegistry.isStopping()` before the claim, as
   other runs do: not claimed and not acked, so the next worker gets the record.
4. **The stop of the pool.** A named pool brings a stop of its own (SmallRye `WorkerPoolRegistry.terminate`): it waits for its
   threads, 60 s by default, then interrupts them. That is the whole stop grace, and an interrupted build thread could
   record a false result. The rule is today's: a stop leaves a held build's unit alone and records nothing for it, and
   the read-only runs still get their 45 s. Set the pool's `shutdown-timeout` (milliseconds) to fit, and make an interrupted
   build or check write no result and remove nothing. The first task of the plan is a test of this, with N = 1 too.
5. **One user of a held build at a time.** A check, a retry and a later step use the same held disk. A land fix does not: it
   starts from the pull request's head and not from a checkpoint. Today one slot keeps them apart. With more slots a check that starts late, after the orchestrator gave up on it
   (`WorkVerifyDeadline`), can meet the retry of the same build. The worker therefore keeps them apart itself: a build that starts
   from run X first ends a live check of X and waits until its objects are gone; a check of X does not start while a
   build that starts from X is live, or once X is retired, and answers "could not run". `WorkVerifyWorker` and
   `work_run.start_from_run_id` hold what this needs. No message changes.
6. **The chart.** `runWorker.buildConcurrency`, default 1. The default quota already holds 2 reviews and 1 factory run and
   stays. The render checks every quota key against `reviewConcurrency + buildConcurrency` units, each with a web pod, plus
   one sign-in and the self-check, and at least 2 claims and twice the disk size per build slot. It fails and names the key to
   raise. When waiting builds fill the claims all the same, a new run fails with `quota_exceeded`, as today; it does not
   wait. Part 2 makes it wait. `deploy/README.md` gets a table: what to add to each quota key per
   slot, computed from `ContainerResources`, and that a waiting or failed build keeps its claim for `heldRetention`.
7. **Docker.** `deploy/README.md` and both `.env.example` files say what one slot needs: up to 2 CPUs and 4 GiB for the
   agent, plus its helper containers. Compose passes the variable through.
8. **The startup log** names both slot counts in one line.

### Storage on several nodes

No storage code changes in part 1. A build's pods use its disk one after another, so a disk that can move serves any node:
Longhorn, or a cloud's block storage within its zone. A node-local class keeps every later pod on one node. More
slots do not change that, because two builds that run at the same time never need one disk (design point 5). A full build whose pods change node has never been seen
live; part 1 proves it (below).

### What gets worse with more slots, and is accepted

- **A restart of the worker loses every running build,** not one. As today, each is reported about 10 minutes later as
  `SALVAGE_FAILED` with unknown usage, which is not retried by itself and can stop its item at `run_usage_unknown` for a
  person. `deploy/README.md` says to update the worker when no build runs. Part 4 fixes it.
- **A check's time limit also counts its wait for a slot** (`WorkVerifyDeadline`: the limit plus 15 minutes from the row's
  creation). More slots make the wait shorter, not zero. Part 2 fixes it, because it sends a check only to a free slot.
- **The spend limit does not count running builds,** so N builds can pass it by N runs instead of one.
- **Two `/fix` runs on one pull request can run together.** Both start from the head recorded when they were sent, so the
  second push is refused today too, and still is.

### Tests

CI runs them; nothing runs on the host.

| Proves | Kind |
|---|---|
| With N = 2, two builds are in hand together and a third starts only when one ends; with N = 1, never two | Dev Services test with a fake runtime that blocks |
| A build, a check, a draft and a `/fix` share the slots | the same |
| Reviews still start while every build slot is taken | the same |
| A redelivered command starts nothing while other builds run | the same |
| A cancel, and a permit for a waiting build, take effect while every slot is taken | the same |
| A stopping worker claims no held build and no check | unit |
| A stop during a build records no result, removes no unit, and ends within the grace; a review is still reported | Dev Services test, N = 1 and N = 2 |
| A late check and a retry of one held build never overlap, whichever starts first | the same |
| 0, a negative number and text refuse startup | unit |
| Two held builds run at once on a real cluster, and each is parked with its own bundles | `@Tag("kind")`, Calico and Cilium |
| The chart renders the value and refuses a quota that is too small | `deploy/helm/spire/tests/render.sh` |

Each new guard is checked by mutation: break the line, and exactly its test fails.

### Done when

1. CI is green, the kind jobs included.
2. Live on the local stack with N = 3 and a stand-in agent: three tickets build at the same time, a fourth waits, and all
   four reach a pull request. A review started meanwhile does not wait.
3. Live in a test namespace of the home cluster, on Longhorn, never in the production release: a build's agent, check and
   publisher pods run on at least two nodes, and it reaches a pull request. If the scheduler keeps one node, use a
   throwaway worker image that forces another one; that code is not merged.
4. An acceptance record exists, and `docs/UNVERIFIED.md` lists what was not proven.

### Documents to change

ADR-050 and ADR-052 (amendments), `docs/factory/RUN-TOPOLOGY.md` §6B, `docs/factory/ROADMAP.md` (the path; S3 is part 3),
`docs/HISTORY.md` with its Upgrading part, `docs/UNVERIFIED.md`, `deploy/README.md`, `.env.example`, `deploy/.env.example`,
`CLAUDE.md`, a changelog fragment, and the name and comment of
`MessagingChannelsAreDeclaredTest.executionStaysOnTheOrderedWorkChannel`.

### Left to the builder

Names of tests and private methods, exact log and error texts, and the per-slot quota numbers. Part 1 is more than one
pull request (epic artyomsv/code-spire#666): one user of a held build (artyomsv/code-spire#667), the slots and the stop
(artyomsv/code-spire#668), the settings and their documents (artyomsv/code-spire#669).

### The author's calls

Default 1 slot; one pool for every kind of factory run; no storage change in part 1; the safe stop in part 4; the order of
parts 3 and 4.
