# Single-broker restart baseline for artyomsv/code-spire#749

## Evidence on 2026-12-31

Local `master` and `origin/master` were both
`2860d2292b24430562032cbee1fee33d33801590`. The harness checked out that
commit detached and verified the clean tree. The wrapper stopped before
dependency resolution with `JDK missing`. This host also lacked Docker and
could not resolve the Gradle distribution host.

| Measurement | Baseline result |
| --- | --- |
| Gradle runtime, loaded Kafka client, SmallRye version | Missing |
| Redpanda v26.1.12 image ID and broker identity | Missing |
| Scheduled stopped intervals of 240, 330 and 420 seconds | All unrun |
| Initial and final marker offsets, commits and receipt | Missing |
| Polls, deliveries, position, end, group, assignment and fetch codes | Missing |
| Successful deliveries / attempted outages | 0 / 0, inconclusive |

The earlier branch observation in [drain acceptance](DRAIN-ACCEPTANCE.md)
used Kafka client 4.2.1. The client on this pin and any difference from
4.2.1 remain unknown. There is no baseline evidence for a cause or repair.
Keep the existing operational workaround.

## Run the experiment

Use an isolated Linux host with Git, Node 22, a JDK 25 on PATH, a local
Docker daemon, free loopback port 34992 and access to the pinned commit,
Gradle distribution, dependencies and container registry. Allow at least
17 minutes for stopped time alone. From the repository root run

```sh
node tools/kafka-restart/run.mjs
```

The first line gives the unique JSON Lines report path in the current
directory. Keep it even on failure. The command exits nonzero for any
unsuccessful attempt, setup failure or unconfirmed cleanup. It clones the
local repository into temporary storage and checks out the pin, regardless
of the working branch. The external Gradle init script exports the
orchestrator main runtime classpath with its project dependencies. The
wrapper has 20 minutes. The fixture compiles separately with that classpath
and adds only its own classes. Check the `runtime` jar names and the loaded
`started.client` jar before comparing results. No Kafka version is forced.

The probe uses the Kafka client directly. It follows the orchestrator's
SmallRye `work-integration-in` channel for string values, group subscription
and earliest reset. It uses a private topic and group, disables auto commit,
polls for up to 500 ms and commits each receipt synchronously on the polling
thread. This isolates client fetch behavior. It does not exercise SmallRye
acknowledgement timing, dead lettering, Quarkus health or service handlers.

Each trial creates a single Redpanda v26.1.12 node with an anonymous data
volume, node ID 0 and a fixed advertised loopback endpoint. The runner
keeps the same JVM, group, container and volume across successful attempts.
It stops only after a distinct `TEST-N-before` marker on partition 0 has
been acknowledged by the producer, received, and independently confirmed
committed at its offset plus one with a stable assignment. Docker stop
and start each have 30 seconds. The stopped interval starts at stop
completion. Compare `stoppedMs` with `recoveryMs`, which includes startup
and the Kafka metadata readiness check via `rpk cluster info` (90 seconds).
Then the producer sends `TEST-N-after` to partition 0. A failure ends
the trial and the next scheduled attempt starts independently. Cleanup
removes the temporary checkout and runs Docker removal with volumes.
After a hard interruption check the exact `creating.name` in the report
and remove only that disposable container with `docker rm -fv NAME`.

## Read the report

- Use UTC `time` and JVM `at` timestamps. Match each `published.offset`
  and marker to `received`. Allow 30 seconds for publication, 60 seconds
  for receipt after acknowledgement and 30 more for commit and stable
  state after observed delivery. A final diagnostic sample has up to
  17 seconds. A receipt first observed there is classified separately.
- `poll` reports cumulative counts and local assignment roughly every
  five seconds and on delivery. `snapshot` pairs the latest poll
  (`observed`) with independent Admin queries for group state, members
  assigned to partition 0, committed next offset and log end. The reads
  are not atomic. During the stop only local observations are expected.
  Treat absent fields and `missing` as unavailable, never zero.
- `fetch` reports recognized Kafka error names from fetch logs. When
  `started.fetchLogging` is false the logging bridge was unverified.
  Even with logging available, an empty list only means no matching code
  was captured. No raw Kafka log messages are exported.
- Count `after-unread` only when publication was acknowledged, the end
  passed that offset, position and commit still equal it, polls continue
  and one stable member owns the partition. A `before-` failure prevents
  the outage. Publication failures, incomplete measurements, late receipt
  and unconfirmed commits are separate outcomes. Preserve all attempts
  and record actual timings, image ID, runtime versions, per-attempt
  outcomes and any fetch codes here before drawing conclusions.

Run the runner tests without Docker or Java using
`node --test tools/kafka-restart/*.test.mjs`. They use a simulated clock
and broker observations. They cannot establish live delivery.

## Version matrix on 2026-12-31

Run from the repository root with the prerequisites above. Reserve at
least 66 minutes for stopped time alone. The default command still runs
only the master row.

```sh
node --test tools/kafka-restart/*.test.mjs
node tools/kafka-restart/run.mjs --matrix
```

The [matrix report](kafka-restart-2026-12-31.jsonl) records exit-one setup
failures for all four rows. The shared checkout of master
`2860d2292b24430562032cbee1fee33d33801590` passed the clean-tree check.
Its Gradle 9.9.4 wrapper stopped with `JDK missing` before resolving the
enforced Quarkus 3.38.3 platform. Docker was also absent. The table shows
requested versions. Effective Kafka and SmallRye versions, differences
from master, image IDs, broker versions and compatibility remain unknown.

| Pair | Redpanda | Kafka client | 240 s | 330 s | 420 s | Successes / stops |
| --- | --- | --- | --- | --- | --- | --- |
| master | v26.1.12 | platform | unrun | unrun | unrun | 0 / 0 |
| reported | v26.1.12 | 4.2.1 | unrun | unrun | unrun | 0 / 0 |
| alternate-broker | v26.1.11 | 4.2.1 | unrun | unrun | unrun | 0 / 0 |
| alternate-client | v26.1.12 | 4.2.0 | unrun | unrun | unrun | 0 / 0 |
| Total | | | | | | 0 / 0 |

All twelve slots lack measured stopped time, first delivery latency and
fetch error sequences. No outage passed or failed. The earlier
[drain acceptance](DRAIN-ACCEPTANCE.md) associated three restarts with
stalls on the testing branch. The first-fetch `FENCED_LEADER_EPOCH`
reported for two channels on the third outage in artyomsv/code-spire#749
is a lead. This run is **inconclusive**. A clean series could miss an
intermittent stall, and an isolated epoch error could precede recovery.
Even a difference in rates between pairs would need repeatable evidence
linking fetch behavior to unread offsets before attributing a cause.
There is no basis here for a version change or retiring the workaround.

### Compare a completed run

- Compare each adjacent patch alternative with `reported`. Keep the
  independent master series even if its client is already 4.2.1. Each
  row uses the same probe, settings, schedule and deadlines above.
- `master-runtime.jars` lists the shared resolved jars. The external
  Gradle task resolves a differing client alone, without transitives or
  the platform constraint. Only its jar replaces the original in the
  probe classpath. Compare `runtime.baseline`, `runtime.expected` and
  `runtime.jars` with `started.client` and `started.version`. The latter
  two come from the loaded consumer class location and Kafka version
  resource. Each image tag is pulled once and run by ID. Compare
  `image.imageId` with `container.imageId` and `container.binary`.
  Mismatches prevent the workload from starting.
- Group JSONL events by `pair`. Each `summary.attempts` entry gives the
  outcome, actual `stoppedMs`, and `firstDeliveryMs` from immediately
  before sending the after marker to its first receipt on the JVM
  monotonic clock. Receipt can precede the producer acknowledgement.
  Compare ordered `fetch` codes, including repeats, with timestamped
  events before and after restart on both successes and failures.
  A null value means unavailable. Check `started.fetchLogging` before
  interpreting an empty sequence. Keep setup failures, partial trials
  and unrun slots visible alongside the count of completed stops.

## Candidate recovery and comparison on 2026-12-31

The version trials gave no basis for a dependency change. All four builds
declare the enforced Quarkus 3.38.3 platform and `quarkus-messaging-kafka`.
The root advisory overrides include compression libraries and leave the
Kafka client and connector under platform management. The configuration
review counted these channels in the main application YAML files, before
optional lanes are disabled or deployment settings applied.

| Service | Inputs | Outputs | Settings preserved |
| --- | ---: | ---: | --- |
| Orchestrator | 16 | 13 | Per-channel groups, earliest/latest resets, DLQ and ignore strategies, throttled DLQ commits, all-replica acknowledgements on run commands and control |
| Review worker | 2 | 2 | Commands start at latest, agent reviews at earliest, bounded polling and existing result and usage producers |
| Run worker | 6 | 6 | Per-process control group, latest on control and build stores, earliest on work lanes, existing queue and acknowledgement budgets |
| Gateway | 0 | 3 | All three producers use `acks: all`. No consumer intervention applies here. |

No producer retries, outbox, resend rules, acknowledgement strategies or
offset reset policies changed. To inspect the effective connector and
client versions in each service, run from the repository root on JDK 25.

```sh
for service in orchestrator gateway review-worker run-worker; do
  ./gradlew ":spire-$service:dependencyInsight" --configuration runtimeClasspath --dependency kafka
done
```

The three services with inputs compile the same sources from
`kafka/src/main/java`. Every five seconds, `FetchMonitor` schedules at
most one pending check per SmallRye reader on its polling thread.
`FetchRecovery` asks for the end offsets of assigned, unpaused partitions
with a 250 ms timeout and reads positions without waiting. A missing
sample cannot cause a seek. With an end above the same position for ten
seconds it calls Kafka's `seek(partition, position)` once, using the
numeric next fetch position so the client can establish a fresh fetch
without supplying a stale leader epoch. No error code is required.
A change of member or generation, loss of the partition, pause, progress
or catching up discards the observation. A run-worker leave excludes
the channel both when scheduling and on the polling thread.

The position already includes records in SmallRye's hands. Reading from
the last commit could duplicate those records. The retry itself issues no second consumer, join,
commit, queue flush or acknowledgement. A pending ack alone
creates no position gap. An offset gap can include skipped offsets or
backpressure, so this retry alone cannot diagnose a deliverable stall.
The independent liveness check below verifies availability. It may also fail to clear stale broker or
client metadata. Only a new receipt establishes recovery.

### Repeat the comparison

Use the same prerequisites, isolated port and clean pin as above. Keep
each JSONL file separately.

```sh
node tools/kafka-restart/run.mjs
node tools/kafka-restart/run.mjs --repair
node tools/kafka-restart/run.mjs --backlog
```

The second command adds the production recovery class to the baseline
probe on the pinned runtime. The repair event records its Git blob ID.
The third also pauses the partition before publishing a queued marker,
keeps polling through the stop and releases after readiness. Kafka can
drop a pause on reassignment. Check receipt timestamps against restart
and release. Both modes require one receipt per published marker in
order at consecutive offsets plus the final committed boundary. Check
`refresh` events to distinguish an intervention from spontaneous delivery.
The probe does not start Quarkus or run a service handler.

A check normally takes action 10–15 seconds after data becomes visible,
plus scheduling, polling and lookup delays. Compare `firstDeliveryMs`
and `withinPermit` for the fresh marker with the default 30,000 ms.
A receipt at the deadline is too late. A successful transport trial may
still miss this budget. A broker outage, group rejoin, delayed samples,
handler queueing and the push can exhaust the permit. Its clock still
starts at approval. The timing flag measures only send to receipt.

### Evidence and remaining checks

[Both repair reports](kafka-recovery-2026-12-31.jsonl) stopped at JDK
setup, the same as baseline. Each has 0 stops and 0 successes. All six
outage slots are unrun. No versions resolved, no delivery or timing was
measured and no cause was established. Docker and its socket were absent.
The dependency reports and Gradle suites also stopped before compilation.
On a JDK 25 and Docker host run the four suites.

```sh
./gradlew :spire-orchestrator:test :spire-gateway:test :spire-review-worker:test :spire-run-worker:test
```

- `FetchRecoveryTest` injects empty polls until the exact position is
  reissued. This verifies the decision under a simulated fault. It cannot
  establish which fault occurred on Redpanda. `FetchMonitorTest` checks
  isolation of blocked readers and exclusion of retired channels.
- `LeaveGroupTest` holds the actual connector between polls, queues data,
  advances the sample clock and checks fresh receipt and redelivery from
  the first missing ack after leave. Also require `LeaveGroupPartitionsTest`
  and `LivenessAfterALeaveTest`.
- `RunDispatcherTest` counts launches and result emissions on duplicate
  commands. `AgentReviewWorkerClaimTest` counts paid calls on replay.
  `FactoryRunProjectionTest` checks terminal status, branch and completion
  time after duplicate finish and stale start.
- `RepositorySnapshotPublisherTest` injects an acknowledgement failure
  and checks the retried registration through the real gateway producer
  and a downstream consumer. `GitHubWebhookTest` and `GitHubWorkWebhookTest`
  cover repository and work deliveries. These connector tests do not
  simulate a multi-minute live service outage.

No protected change or broker upgrade is required by this candidate.
Keep the [operational workaround](RUN-TOPOLOGY.md) until live service
delivery, process continuity and publication within budget are confirmed.

## Unread backlog on the orchestrator and both workers

Check both `/q/health/live` and `/q/health`. The **Kafka unread backlog** check
reports DOWN (HTTP 503) on the first request at or after **one minute**
of confirmed unread work on any active partition. Its data includes
`service` and entries such as `commands-in/0/elapsedSeconds`. An idle
input contributes no failure. A different health check can still fail.
Keep restarting the orchestrator and run worker after broker restarts
until live acceptance establishes recovery for your configuration.
The isolated [service acceptance procedure](KAFKA-RESTART-ACCEPTANCE.md)
requires unchanged processes. Use its [evidence sheet](KAFKA-RESTART-EVIDENCE.md)
to record handler receipts even when health is UP.

On the run worker, check the channel against the drain state. A worker with
`SPIRE_RUN_BUILD_LANE=off` has no `run-commands-in` reader. During drain,
each intentional leave immediately excludes that channel from cached backlog
health and fetch retries. A pending availability result cannot restore it.
The worker still watches `run-control-in`, `build-stores-in` and
`harness-image-commands-in`. For example, `run-control-in/0/elapsedSeconds`
at 60 means a confirmed record has waited a minute on partition 0. Check for
the expected cancel or permit at the handler. Delivery clears that entry.
If only aggregate health remains DOWN, inspect readiness and the other checks.
A connector failure on close can still appear in readiness.

Every five seconds the existing polling-thread sample compares the next
read position with the isolation-aware end. For a gap, one asynchronous
probe per reader at a time uses the same broker and isolation level with
manual assignment, byte deserializers, no group and no commits. It reads
end offsets with a one-second timeout and polls for up to two seconds in
250 ms slices. Allow extra time for client setup and scheduling. It must
see a record, including a tombstone. Reaching the sampled end through
offset holes clears the gap. An empty poll alone proves nothing.

The timer starts on that first positive probe, even after hours of idle
time. Health reads only cached state and the monotonic clock. Delivery
to SmallRye clears the partition immediately. The sampler discards old
observations on pause, loss of assignment, member or generation change,
catch-up or a changed position. A failed observation preserves the timer.
Empty polls, commits, heartbeats, fetch errors, retries and delivery on
other inputs cannot postpone DOWN. Before confirmation, unavailable
broker reads can delay detection indefinitely.

The Kafka interceptor tracks the last record handed to SmallRye per
partition. Until the throttled commit passes that offset, treat it as
potentially buffered or awaiting acknowledgement and suppress both
recovery and timing there. This covers the review worker's 30-minute
default acknowledgement budget and the orchestrator's unbounded DLQ
storage retry. The run worker keeps its acknowledgement age limits of
105 minutes for builds, 65 for reviews, 30 for control and 5 for sign-in
at shipped settings. A waiting permit behind an outstanding record on
that partition can therefore miss its deadline without a backlog alarm.
Delayed commits can also delay detection. Keep unique
Kafka client IDs and the interceptor on each incoming channel. The
independent probe needs topic read access and adds connections and
fetch traffic during gaps.

The reported outages lasted four to seven minutes. There are no measured
post-restart latency percentiles from the matrix. One minute allows
twelve sample intervals for short disruptions and a retry, independent
of handler budgets. The retry still targets ten seconds of stationary
offsets, once readability is confirmed in these services. With prompt
samples that is roughly 10–15 seconds from arrival, leaving part of
the 30-second permit window. Slow probes, assignment, processing or
a failed retry can exhaust that window. Liveness is too late to save
such a permit. The baseline repair probe measures the seek alone.
