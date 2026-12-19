# The factory on Kubernetes, step 1: specification and plan runs

Status: design, approved by the operator 2026-12-17 after a builder check. Not built. Extends ADR-052 and
[the M5 design](2026-11-28-m5-kubernetes-review-runtime-design.md) (M5-FR-31 and M5-FR-32, then "later").

## Intent

The software factory runs on the Docker arm only. The operator wants the whole factory on Kubernetes, where harness
reviews already run. Step 1 runs the two read-only factory runs there: the specification and the plan.

They come first because they need nothing new in the network. Like a review, a draft run clones, runs an agent, and
prints one artifact. It pushes nothing, holds no write credential in its publisher, and is destroyed with its result.

## The whole path

| Step | Adds | Size |
|---|---|---|
| **1** | **Specification and plan runs (this document)** | **M** |
| 2 | A publisher pod and a disk per run, proved with `/fix`; the seam for a later object store | L |
| 3 | The agent's internet access as a setting | M to L |
| 4 | Held builds and publish after the gate | L |
| 5 | Verify, with its own internet setting | M to L |
| 6 | Plan steps, retry, land fix | M |
| 7 | Production: quota, disk, restart, node loss | M |
| 8 | S3 as a second store for held work (optional) | L |

Each step gets its own design. Decided by the operator on 2026-12-17, for the later steps:

- Held work can live on a cluster disk or in S3-type storage. Disk is the default. S3 is built last (step 8); step 2
  leaves the seam.
- Internet access is configurable, with both a host list and open internet possible.

Proposed to the operator, not objected to, to be confirmed in those designs: the publisher pod starts after the agent
ends; a deployment ceiling with a choice per repository, changed by an admin only; on Kubernetes every unit runs behind
the model proxy.

## Goals

- A ticket on a repository whose build setup says `generated` gets its specification and its plan from runs on
  Kubernetes, with every gate, comment, charge and Revise as on Docker.
- Builds, `/fix`, manual runs and land fixes are still refused by name, before any lease, unit or model call.
- A deployment can run a Docker worker and a Kubernetes worker together, and no build reaches the Kubernetes one.

## Non-goals

- No build, verify, publish or `PublicationRuntime` on Kubernetes. No PVC.
- No internet or package registry for a draft's agent. It reaches the model only, as a review does.
- No change to what a draft run does on Docker, except the shutdown answer below.
- No Claude Code drafts: it stays `harness_reviews_only`.

## How it works today

| Fact | Where |
|---|---|
| The arm refuses the whole build lane, drafts included | `RunDispatcher.execute`, `KubernetesRunRuntime.buildLaneRefusal` |
| The arm refuses a unit with no inputs; only reviews have inputs | `UnitRefusals.reviewsOnlyRefusal`; `inputsRefusal` then reads `inputs()` without a null check |
| The pod, the Secrets and the git paths already accept a unit without inputs | `UnitPod`, `UnitSecrets`, `GitSafeDirectories` |
| A draft's publisher is already `spire-publish-none`, which knows `--stay-until-term` | `RunUnitBuilder.builtReadOnly`, `ReadOnlyPublisherMain` |
| A draft is proxied only in mode `ALL`; the default is `REVIEWS` | `RunUnitBuilder.proxies`, `CredentialProxyMode` |
| A draft's unit names no fetch host, which the arm requires | `ForgeFetchHost.added` is called for reviews only |
| Docker and Kubernetes workers share the consumer group `spire-run-worker` on `cs.run-commands` | run worker `application.yml` |
| A stopping worker answers for reviews only | `RunRegistry.begin` is called by `ReviewRunDispatcher` only |

`deploy/README.md` advises a Docker worker for builds beside the Kubernetes one. With the shared group, Kafka may give
a build to the Kubernetes worker, which refuses it. Step 1 closes this.

## Approaches

**How the two workers share work**

| Approach | Trade-off |
|---|---|
| **A switch that stops a worker from reading the build lane (chosen)** | One setting, no wire change, no upgrade order. In a mixed deployment drafts run on Docker with the builds |
| A new topic for draft runs | Drafts could run on either arm. Needs a new channel on both sides, a dead-letter route and an upgrade order, and step 4 makes it useless |
| A separate consumer group for Kubernetes | Wrong: each worker would get every command, and a build would be both run and refused |

**How the arm recognises a unit it may run**

| Approach | Trade-off |
|---|---|
| **The publisher's command is `spire-publish-none` (chosen)** | It is the property that matters: this publisher cannot push, and it is the only one that can stay as a native sidecar |
| Drop the inputs check only | A pushing unit would pass the arm's own check, and only the dispatcher would stop it |
| A new kind field on `RunUnitSpec` | The spec is stored for held builds, so a new field needs a reading rule for old rows, for no gain here |

These are the author's calls. The operator approves them with this document.

## Design

### 1. The refusal is per kind of work

`RunRuntime.buildLaneRefusal()` becomes `Optional<String> refusalOf(LaneWork work)`. `LaneWork` is an enum in
`spire-runtime`: `DRAFT` (`ExecuteWorkDraftRun`), `PUSHING_RUN` (`ExecuteRun`: `/fix` and manual runs) and
`HELD_BUILD` (`ExecuteWorkRun`: builds, plan steps, land fixes). The default answer stays empty, so Docker refuses
nothing.

The Kubernetes arm answers empty for `DRAFT` and `kubernetes_cannot_build` for the other two. That name replaces
`kubernetes_reviews_only`, which is no longer true. `RunDispatcher` asks with the command's kind, `WorkRunWorker` with
`HELD_BUILD`. A verify still reports that it could not run, because no checkpoint can exist here.

### 2. The arm's own check

`UnitRefusals.reviewsOnlyRefusal` becomes a read-only check. A unit passes only when its publisher's argument list is
exactly `spire-publish-none`, with no entrypoint of its own, and it mounts no other run's volume.
Anything else is refused `kubernetes_cannot_build` before any object exists. `inputsRefusal` passes a unit without inputs. The other checks are unchanged, so a draft
that is not proxied is refused `kubernetes_requires_credential_proxy`.

The arm's test fixtures do not name that argument today (`ClusterUnits` puts the command in the entrypoint, `TestUnits`
says `publish`). They change to the shape `RunUnitBuilder` really makes, in the same task.

### 3. The draft's unit

`RunUnitBuilder.builtReadOnly` adds the forge as the fetch host, as `reviewUnit` does. Docker ignores it. The clone
stays complete, as on Docker.

### 4. The model proxy

The chart sets `SPIRE_RUN_CREDENTIAL_PROXY_MODE=ALL` on the run worker. The Kubernetes arm runs nothing unproxied, so
no other value helps there. The application default stays `REVIEWS`, so Docker does not change. A Kubernetes worker
that starts in another mode logs one warning that its specification and plan runs will be refused. It does not refuse
to start, because reviews still work in mode `REVIEWS`.

### 5. The build lane switch

`SPIRE_RUN_BUILD_LANE` is `on` (default) or `off`; any other value refuses startup. With `off` the worker does not
subscribe to `cs.run-commands`, so it takes no draft, build or verify. It also skips
`WorkVerifyWorker.recover`. It still serves reviews, cancels, sign-ins and
image questions. The chart value is `runWorker.buildLane`, default `on`.

| Deployment | Kubernetes worker's switch | Result |
|---|---|---|
| Kubernetes only | `on` | Drafts run; a build is refused by name |
| Docker and Kubernetes | `off` | Drafts and builds run on Docker; reviews on either |

**Why the sweep must stop too.** Every 5 seconds `recover` ends each `running` verify row that is not in its own memory as
"could not run", with no check of who owns it (`WorkVerifyStore.running`). In a mixed deployment on one database, the
Kubernetes worker does this today to a verify that the Docker worker is running. The switch fixes that case. Two Docker
workers have the same fault; step 7 adds an owner to the row.

In the chart the value is a quoted string. A bare `off` is YAML's `false`, so the template refuses anything but the
strings `on` and `off` and names the quotes in its message.

The channel's `enabled` attribute is the expected means. Read in the SmallRye source, not run: a disabled channel is
skipped and its method stays unconnected, with a warning. Quarkus build-time wiring was not checked, so
the first task of the plan is a test that the worker starts. With `off` the startup log
says so in one line, because with no other worker a build would wait in the queue with no refusal.

### 6. The ack budget

`RunAckBudget` gives the work lane no hold time while the arm refuses the whole lane. An arm that runs any kind on the
lane must count `unitHoldWindow()`. With the defaults the need is 3,780 s (1,800 wall clock, 1,620 hold, 60 drain,
300 allowance) and the channel allows 3,900 s, the same numbers the review lane passes with today.
A worker whose build lane is off skips the check for that channel.

### 7. A stopping worker answers for a draft

A draft calls `RunRegistry.begin` before its unit exists, and `launchReadOnly` passes `observer.beforeUnit()`, as a
review does. Without the second, a worker that stops between the two could still create a paid unit after it reported
the run. `ReviewRunShutdown` then stops its unit and
reports `WORKER_FAILED` with the `worker_stopped` detail at once, instead of a lost run after the 10-minute watchdog.
This holds on both arms. The item then fails its draft as any failed draft does today; a person readmits it. The detail
says "this run", not "this review". The class is renamed `ReadOnlyRunShutdown`. Builds still do not begin there: their
checkpoint may be held.

Two effects on Docker, both wanted: a stopping worker may wait, within its 45 s shutdown budget, for a finished draft to
report; and a draft that ends during the stop keeps its unit until the next watchdog sweep, as a review's does.

### 8. The chart's quota

The build lane runs one command at a time, so a worker may now hold two reviews, one draft, a sign-in and its
self-check. From the limits in `ContainerResources` and the figures in `deploy/README.md`:

| Key | Today | New |
|---|---|---|
| `pods` | 10 | 12 |
| `limits.cpu` | 12 | 16 |
| `limits.memory` | 12Gi | 17Gi |
| `requests.cpu` | 2 | 2 (about 1.7 needed) |
| `requests.memory` | 4Gi | 5Gi (about 4.7 needed) |

The Role, the policies and the self-check do not change.

## What an operator meets

- **Kubernetes only:** a ticket gets a specification and a plan, and both are paid for. After the plan is approved, the
  build fails with `kubernetes_cannot_build`. This is the state until step 4. `deploy/README.md` and the changelog
  fragment say it first, and advise a `generated` setup there only to try the feature.
- **A large repository:** the clone must finish in `SPIRE_RUN_K8S_INIT_TIMEOUT` (300 s; Docker allows 15 minutes) and
  fit the 2 GiB workspace. The ack budget leaves 120 s of room, and the init timeout counts twice in it, so it can rise
  by 60 s before the channel's maximum age must rise too. A failure is `CLONE_FAILED` or `SANDBOX_LOST`. Not solved here.
- **Mixed deployment, image questions:** both workers answer them from one group. The Kubernetes worker reads a registry,
  so an image that exists only on the Docker host is reported `IMAGE_UNAVAILABLE`, and the last answer wins. This happens
  today and is not solved here. Use images from a registry; `deploy/README.md` says so.
- **Upgrade,** three things an operator may have to do by hand:
  - A deployment that overrides the quota raises it.
  - One that sets `SPIRE_RUN_CREDENTIAL_PROXY_MODE` in `runWorker.extraEnv` removes it, because the chart now sets it and
    refuses a name set twice.
  - One that raised the init or start timeout, and only the review channel's maximum age with it, raises the build
    channel's maximum age too, or switches the build lane off. Otherwise the worker refuses to start and says why.

## Tests

CI runs all of them; nothing runs on the host.

| Proves | Kind of test |
|---|---|
| Each kind of command gets its own answer; a refused one takes no lease and makes no unit | `RunDispatcherBuildLaneTest`, `WorkRunWorkerBuildLaneTest` |
| A pushing or held publisher, or another run's mount, is refused even with inputs present | `UnitRefusalsTest` |
| A draft's unit has the fetch host, the proxy in mode `ALL`, and no write credential in its publisher or agent | `ReadOnlyRunUnitBuilderTest` |
| `off` starts the worker and reads no build command; reviews still run | a Dev Services test |
| `off` leaves another worker's running verify alone; `on` still ends a stranded one | `WorkVerifyWorkerTest` |
| The hold counts on the work lane when the arm runs drafts | `RunAckBudgetTest` |
| A stopping worker reports an open draft once and stops its unit; a stop before the unit exists creates none | the shutdown tests |
| A draft runs on a real cluster through the real launcher and builder and returns its artifact | a `@Tag("kind")` test beside `NewHarnessOnKindIT`, on Calico and Cilium |
| The chart renders mode `ALL`, the switch and the quota, and refuses a bad switch value | `deploy/helm/spire/tests/render.sh` |

Each new guard is checked by mutation: break the line, and exactly its test fails.

## Done when

1. CI is green, the kind jobs included.
2. Live on the local kind cluster with the chart's worker, on `spire-test`: one ticket gets a specification, then after
   its approval a plan, on a Codex seat or key behind the model proxy. The agent holds no credential, and the egress
   record names only the harness's declared hosts.
3. In the same setup, approving the plan fails the build with `kubernetes_cannot_build` and creates no pod.
4. With the switch `off` beside a Docker worker, three builds in a row all run on Docker and
   their verifies report a real result.
5. An acceptance record is written, and `docs/UNVERIFIED.md` lists what was not proven.

Point 2 is also the first live run of mode `ALL`. It proves short read-only runs only, not a long build.

## Documents to change

ADR-052 (an amendment), `docs/ROADMAP.md` (this work leaves "Waits for a reason"), `docs/factory/ROADMAP.md`,
`docs/factory/RUN-TOPOLOGY.md` §6B.3, `docs/factory/ARCHITECTURE.md`, `docs/factory/MODULES.md`, `docs/SECURITY.md`,
`docs/HISTORY.md` with its Upgrading part, `docs/UNVERIFIED.md`, `CLAUDE.md`, a changelog fragment, and
`deploy/README.md`, whose sentence that verify and land are refused `kubernetes_reviews_only` is wrong today. Also the
comment on `RunUnitBuilder.DISK_BYTES`, which says the Kubernetes workspace is in memory; it is on node disk.

## Left to the builder

Names of tests and private methods, the exact log texts, and how the pull requests are cut. One pull request is enough.
