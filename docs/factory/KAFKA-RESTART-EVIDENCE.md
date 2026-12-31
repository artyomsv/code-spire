# Kafka restart evidence sheet

Copy for each [acceptance series](KAFKA-RESTART-ACCEPTANCE.md). Start every
result as **untested**. Use UTC with milliseconds and sanitized evidence links.

## Series

- Date, operator, series ID, cluster, isolation and clock uncertainty —
- Revision, broker binary, digest, cluster ID, volume, retention and ACLs —
- Stand-ins, sandbox bindings, enabled review modes, store, runtime, build lanes —
- Probe settings, capture tools, timing bounds, deviations from reported pair —
- Disabled features, untested configurations and reason —

| Service / replica | Image digest / SHA | Quarkus / SmallRye / loaded Kafka | Profile, overrides and schedules |
|---|---|---|---|
| gateway | | | |
| orchestrator | | | |
| review-worker | | | |
| run-worker | | | |

## Attempts

| ID / variant | Target seconds | Stop / unreachable / start / writable UTC | Actual downtime | Volume / retained offset proof | Result and evidence |
|---|---|---|---|---|---|
| A | 240 | | | | |
| B | 330 | | | | |
| C | 420 | | | | |

Repeat the following sections per attempt, including controls and failed attempts.

### Continuity and sampling

| UTC / phase | Replica | Pod UID / container ID | PID / JVM start | Restart count | Events link |
|---|---|---|---|---|---|
| | | | | | |

| UTC | Service / channel / partition | Group, member, generation, owner | Commit / position / readable end | Pause / outstanding / probe / retry / fetch code | /q/health/live and /q/health HTTP, status, check data |
|---|---|---|---|---|---|
| | | | | | |

### Channel receipts

Copy every inventory row by service, direction and channel. Repeat for each
phase, broadcast recipient and distinct producer tested. Explain any omissions.

| Service / direction / channel | Effective enabled, topic, group, client, isolation | Phase / stimulus / marker and generated IDs | Send / readable UTC, partition, offset | Handler or tap, receipt UTC, latency, effect and evidence | Verdict |
|---|---|---|---|---|---|
| | | | | | |

### Outcomes

- Gate and release times, waiting offsets and order, first traffic after idle —
- Queue ID, run, free slot, partition, dispatch, claim, owner, unit start —
- Check attempt, head, run, deliveryAttemptId, issue / receipt / claim / expiry, margin, publication count —
- Cancel, error routes, replay and side effects, drain leaves and active receipts —
- First confirmation, retry, DOWN, recovery, readiness and unknown timings —
- Failures, missing evidence, workaround time after test, cleanup —
- Series totals by configuration (passed / attempted / scheduled), remaining gaps and decision —
