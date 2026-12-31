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
