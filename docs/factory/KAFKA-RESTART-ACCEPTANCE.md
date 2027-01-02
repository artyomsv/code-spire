# Live Kafka restart acceptance

For artyomsv/code-spire#749. **No live passes recorded here.** Copy the
[evidence sheet](KAFKA-RESTART-EVIDENCE.md) per configuration. The
[client probe](KAFKA-RESTART-BASELINE.md) cannot exercise service handlers.

**Operations** — On unverified installations keep restarting the orchestrator and
run worker after each broker restart using the normal drain procedure. Check fresh
receipts on all four services. Never reset offsets. No protected deployment, image,
probe or CI change or version pin is currently required. The cause remains unknown.

**Acceptance** — In an isolated test cluster only, omit that workaround. A manual
or automatic service restart fails the attempt even if everything subsequently arrives.

## Prepare one series

1. Use a disposable release, database, identity provider, sandbox forge and tracker,
   mock model and trusted stand-in harness. Restrict pushes and webhooks to scratch
   repositories. Disable automatic merging and paid calls. Use a single persistent
   broker, initially Redpanda v26.1.12. Record the actual broker binary and image
   digest, service revisions and images, Quarkus, SmallRye and loaded Kafka client
   per service. Compare with the reported client 4.2.1. Never infer it from the BOM.
2. Run `node --test tools/kafka-restart/inventory.test.mjs` at the tested revision.
   Resolve each row below against active profiles, environment and runtime overrides.
   Record effective topic, partitions, group and client IDs, isolation, enabled flag,
   schedules, ACLs, probe policy and instance ownership. Confirm independent reads
   are allowed. Warm up all groups, including latest-start readers, with known
   records and check their effects and commits before the first outage.
3. Use a GitHub sandbox with separate REVIEWER, FACTORY and ISSUE registrations,
   a bound source and eligible test labels. Prepare ordinary diff reviews, multiple
   review agents, a harness review, image catalogue refresh, disposable sign-in,
   [build store](S3-STORAGE-ACCEPTANCE.md), [queue](QUEUE-ACCEPTANCE.md) and
   [checked build](M4-VERIFY-ACCEPTANCE.md). Enable each optional path in at least
   one series. A configured connector with no exercised producer is untested.
   Run with `SPIRE_RUN_BUILD_LANE=on` (default) and repeat with an off worker.
   Off removes only its `run-commands-in` subscription. Keep another capable worker
   for builds and checks. Attribute receipts to the actual owner. Cover each
   per-process control and store broadcast group separately.
4. Synchronize clocks. Capture UTC and monotonic durations. Before, during and
   after each stop collect pod UID, container ID, restart count, JVM PID and start
   time for every replica. For example, sample `kubectl get pods -n "$NS" -o json`
   with the filter below and pair with JVM uptime/start metrics or process start
   ticks from the same container. Watch replacement events throughout. On Docker
   use container ID, StartedAt, RestartCount and process start time.

```sh
kubectl get pods -n "$NS" -o json | jq -r '
  .items[] | .metadata as $m | .status.containerStatuses[]? |
  [$m.name,$m.uid,.name,.containerID,.restartCount,.state.running.startedAt] | @tsv'
```

## Observe receipts

Start a read-only **tap** on the relevant partitions before each stimulus. Assign
directly at the saved end offsets with no commits or application group membership.
Use the receiving isolation level. Decode in memory and retain only synthetic IDs,
event type, timestamps and topic/partition/offset. Never export raw records, credentials,
codes, headers, transcript text, broker error text or environment dumps. For example,
on the two tap-only notification streams use a partition reader such as
`rpk topic consume "$TOPIC" -p "$PARTITION" -o "$START" -f '%p %o %v\n'`
piped directly to a local allowlist filter for the expected ID. Bound and stop readers.

Give every stimulus a fresh `kr-<series>-<attempt>-<phase>-<counter>` in the
scratch ticket, PR, branch or fixture slug. Map it to the actual generated marker in
the table, including instance and time window for scheduled sends. Never invent
fields on the wire. Capture the prior state, the new record and a timestamped
handler effect by read-only query, timeline, worker observation or sanitized
handler trace. Where another writer could produce the effect, isolate that writer
or trace the named handler with the exact ID and offset. For example, match
`work_item_delivery.delivery_id` for ISSUE, `run_worker.sequence` for status and
`harness_catalogue.asked_at` for the tapped image request. Sample transient updates
as they happen. A later heartbeat alone cannot prove an earlier one arrived.

An outgoing row needs the service's own send and its downstream receipt. An
incoming row needs the named Java handler's receipt. One chain can cover both
when IDs and offsets match. Only the two tap-only outputs lack a receiving
channel here. In particular, WorkActivityConsumer reads the original verified
delivery on `cs.repository-integration`. Also check RepositoryIngressConsumer
there, and both groups on `cs.events`. Broker acknowledgement, group state,
commit movement, polling, producer logs or health alone never qualify.

## Per-attempt inventory

Enabled is the base connector setting. Record effective values on the sheet.
The binding column names producer classes for outgoing and handlers for incoming.
For each row use a fresh post-recovery marker even if a waiting marker succeeded.

<!-- channels -->
| Service | Direction | Channel | Topic | Enabled | Java binding | Stimulus | Marker | Receipt |
|---|---|---|---|---|---|---|---|---|
| gateway | outgoing | work-integration-out | cs.work-integration | true | WorkIngressPublisher | Signed ISSUE label on eligible test ticket | ticket + deliveryId | WorkItemIntake reconciles that ticket into one item |
| gateway | outgoing | registry-out | cs.registry-integration | true | RepositorySnapshotPublisher | Create repo webhook registration | registrationId + revision | RepositorySnapshotConsumer advances repository_registration_bridge |
| gateway | outgoing | repository-out | cs.repository-integration | true | IntegrationPublisher | Signed REVIEWER open on new PR | deliveryId + PR | RepositoryIngressConsumer routes that PR to a new review |
| orchestrator | outgoing | forge-api-usage-out | cs.forge-api-usage | true | ForgeApiUsageFlush | Manual GitHub PR lookup, wait for flush | orchestrator instanceId + windowStart | ForgeApiUsageConsumer stores calls in forge_api_usage |
| orchestrator | outgoing | work-events-out | cs.work-events | true | WorkItemOutbox | Admit test ticket | item + eventId | Tap reads envelope matching work_item_outbox.effect_id |
| orchestrator | outgoing | repository-activity-out | cs.repository-activity | true | RepositoryIngressConsumer | Signed FACTORY comment on linked PR | repo + deliveryId | Tap reads RepositoryDelivery on cs.repository-activity |
| orchestrator | outgoing | repository-out | cs.repository-integration | true | RepositoryDeliveryEmitter | POST /api/reviews/register for separate sandbox PR | manual delivery UUID + PR | RepositoryIngressConsumer starts that PR's review |
| orchestrator | outgoing | commands-out | cs.commands | true | CommandsEmitter | Request diff review | reviewId + head | CommandDispatcher returns DiffFetched on cs.results |
| orchestrator | outgoing | agent-reviews-out | cs.agent-reviews | true | AgentReviewEmitter | Request configured multi-agent review | review round + agent | AgentReviewDispatcher returns AgentReviewGenerated |
| orchestrator | outgoing | events-out | cs.events | true | ReviewLifecycleService | Open eligible review | streamId + sequence | DomainEventSink appends ReviewRequested to domain timeline |
| orchestrator | outgoing | harness-image-commands-out | cs.harness-image-commands | true | HarnessCatalogues | Wait for configured image refresh | requestId | HarnessImageWorker answers Described with same ID |
| orchestrator | outgoing | harness-sign-in-commands-out | cs.harness-sign-in-commands | true | HarnessSignIns, SignInSweeps | Start disposable seat sign-in | signInId | HarnessSignInWorker sends progress or terminal result |
| orchestrator | outgoing | run-commands-out | cs.run-commands | true | RunCommandEmitter | Queue sandbox build | runId | RunDispatcher claims run and emits RunStarted |
| orchestrator | outgoing | review-runs-out | cs.review-runs | true | RunCommandEmitter | Request harness review | review runId | ReviewRunDispatcher launches review unit and emits RunStarted |
| orchestrator | outgoing | build-stores-out | cs.build-stores | true | BuildStoreBroadcast | Update sandbox build store | store UUID + revision | BuildStoresListener advances runworker.build_store on each worker |
| orchestrator | outgoing | run-control-out | cs.run-control | true | RunCommandEmitter | Cancel running dummy job, then permit separate build | runId or deliveryAttemptId | RunControlListener stops unit or claims permit on owner |
| orchestrator | incoming | forge-api-usage-in | cs.forge-api-usage | true | ForgeApiUsageConsumer | Exercise both GitHub clients in distinct windows | instanceId + windowStart | New forge_api_usage rows with positive calls for each |
| orchestrator | incoming | run-worker-status-in | cs.run-worker-status | true | RunWorkerStatusConsumer | Wait for next worker heartbeat | workerId + sequence | run_worker.sequence advances to that value |
| orchestrator | incoming | work-integration-in | cs.work-integration | true | WorkItemIntake | Signed ISSUE label, scanner quiet | ticket + deliveryId | New reconciled work item for that source and ticket |
| orchestrator | incoming | repository-activity-in | cs.repository-integration | true | WorkActivityConsumer | Signed FACTORY human comment on linked PR | item + deliveryId | New scm row in work_activity_receipt |
| orchestrator | incoming | repository-in | cs.repository-integration | true | RepositoryIngressConsumer | Signed FACTORY activity | repo + deliveryId | Forwarded envelope appears on cs.repository-activity |
| orchestrator | incoming | registry-in | cs.registry-integration | true | RepositorySnapshotConsumer | Add registration for sandbox repo | registrationId + revision | Matching repository_registration_bridge revision |
| orchestrator | incoming | integration-in | cs.integration | true | IntegrationSaga | Send legacy fixture below | synthetic slug + PR | RepositoryProvenanceMissing for that review and matching cs.dlq record |
| orchestrator | incoming | results-in | cs.results | true | ResultSaga | Complete test diff fetch | reviewId + head | DiffFetched appears in review result projection |
| orchestrator | incoming | harness-image-results-in | cs.harness-image-results | true | HarnessImageResults | Let test image description finish | requestId + image | Catalogue write for that answer in harness_catalogue |
| orchestrator | incoming | harness-sign-in-results-in | cs.harness-sign-in-results | true | HarnessSignInResults | Let dummy sign-in report Prompted | signInId | Matching session shows prompt state |
| orchestrator | incoming | run-verifications-in | cs.run-verifications | true | WorkVerifyResults | Pass trivial verification | runId + check attemptId | Check recorded as applied for that attempt |
| orchestrator | incoming | run-results-in | cs.run-results | true | RunResultSaga | Finish short run | runId + result type | Matching run result log and terminal state |
| orchestrator | incoming | run-events-in | cs.run-events | true | RunEventConsumer | Emit dummy transcript line | runId + sequence | Transcript shows that sequence before retention trim |
| orchestrator | incoming | events-in | cs.events | true | DomainEventSink | Request new review | streamId + sequence | New domain timeline entry for ReviewRequested |
| orchestrator | incoming | review-run-supersede-in | cs.events | true | ReviewRunSupersedeListener | Supersede slow harness review with new head | streamId + supersede sequence | review_run_superseded advances and CancelRun for old round only on cs.run-control |
| orchestrator | incoming | dlq-in | cs.dlq | true | DlqConsumer | Let legacy fixture dead-letter | DLQ partition + offset + timestamp | Matching dlq_entry ID stored |
| review-worker | incoming | commands-in | cs.commands | true | CommandDispatcher | Request diff for sandbox PR | reviewId + head | DiffFetched from diff worker on cs.results |
| review-worker | incoming | agent-reviews-in | cs.agent-reviews | true | AgentReviewDispatcher | Enable multiple review agents and request review | review round + agent | AgentReviewGenerated for that agent on cs.results |
| review-worker | outgoing | forge-api-usage-out | cs.forge-api-usage | true | ForgeApiUsageFlush | Fetch GitHub PR diff, wait for flush | review-worker instanceId + windowStart | ForgeApiUsageConsumer stores matching forge_api_usage calls |
| review-worker | outgoing | results-out | cs.results | true | ResultsEmitter | Return fetched diff | reviewId + head | ResultSaga appends DiffFetched to review projection |
| run-worker | incoming | run-control-in | cs.run-control | true | RunControlListener | Cancel live dummy and publish separate verified build | runId or deliveryAttemptId | Owner stops dummy and sends RunPublicationClaimed for build |
| run-worker | incoming | build-stores-in | cs.build-stores | true | BuildStoresListener | Rotate test store configuration | store UUID + revision | Each worker applies revision in runworker.build_store |
| run-worker | incoming | run-commands-in | cs.run-commands | ${spire.run.build-lane} | RunDispatcher | Release queued test build to free worker | runId | Claim and RunStarted from build unit |
| run-worker | incoming | review-runs-in | cs.review-runs | true | ReviewRunDispatcher | Start harness PR review | review runId | Review unit launches and RunStarted returns |
| run-worker | incoming | harness-sign-in-commands-in | cs.harness-sign-in-commands | true | HarnessSignInWorker | Start disposable sign-in | signInId | Worker reports session progress or completion |
| run-worker | incoming | harness-image-commands-in | cs.harness-image-commands | true | HarnessImageWorker | Wait for sandbox image query | requestId | Described returned on cs.harness-image-results |
| run-worker | outgoing | run-worker-status-out | cs.run-worker-status | true | RunWorkerStatusReporter | Wait one reporting interval | workerId + sequence | RunWorkerStatusConsumer persists that sequence |
| run-worker | outgoing | run-verifications-out | cs.run-verifications | true | RunVerificationReporter | Finish successful check | runId + check attemptId | WorkVerifyResults applies check to matching item |
| run-worker | outgoing | harness-image-results-out | cs.harness-image-results | true | HarnessImageWorker | Complete sandbox image query | requestId + image | HarnessImageResults updates matching catalogue observation |
| run-worker | outgoing | harness-sign-in-results-out | cs.harness-sign-in-results | true | HarnessSignInWorker | Let disposable sign-in report | signInId + step | HarnessSignInResults applies session update |
| run-worker | outgoing | run-results-out | cs.run-results | true | OwedResults, ReviewRunDispatcher, RunDispatcher, RunResultReporter | Finish dummy run | runId + result type | RunResultSaga logs type and updates run state |
| run-worker | outgoing | run-events-out | cs.run-events | true | RunTranscript | Write dummy transcript line | runId + sequence | RunEventConsumer stores corresponding transcript event |
<!-- end channels -->

### Error paths

Use an isolated producer with the real String key and JSON value. After assignment
send this valid legacy event to `cs.integration`, replacing the slug with the fresh
marker and using that marker as the key. No gateway output targets this topic.

```json
{"type":"PullRequestClosed","repo":{"workspace":"sandbox","slug":"kr-a-1-idle-1"},"prId":101,"reason":"DECLINED","found":null}
```

Expect the provenance rejection, no real close and a dead letter. Match its key and
source, then compute the stored ID with Java `UUID.nameUUIDFromBytes` on UTF-8
`dlq-entry:cs.dlq:<partition>:<offset>:<timestampMillis>` using **DLQ** coordinates.
Query only `dlq_entry.id`. For the separate connector error route, send a JSON
string scalar containing a fresh marker instead of a work object on
`cs.work-integration`. Expect WorkItemIntake mapping failure and tap the same key
on `cs.work-dlq`. Repeat on `cs.repository-integration` for WorkActivityConsumer,
also expecting RepositoryIngressConsumer's copy on `cs.dlq`. No declared worker
reads `cs.work-dlq`. Follow each failure with a valid delivery and check progress.
Use only synthetic values. Never inject commands, credentials or permits.

## Repeat without restarting services

1. Run three stops of **240, 330 and 420 seconds** on the same single node. For
   each, first reserve an idle partition (for example legacy ingress). Verify
   position equals end and no outstanding work. Leave it quiet through recovery.
   On a separate warmed input stage a durable waiting record. For example use the
   test rig's temporary broker connectivity gate on the orchestrator only, send
   a signed ISSUE via the gateway and confirm the exact record by tap before
   stopping the broker. Check committed offset and last observed position at or
   before that offset and no handler effect. Release the gate during downtime.
   Record this intervention and repeat with no gate as a control. A client-side
   retry buffer is insufficient. If delivery raced the stop, repeat with a new ID.
   Rotate the waiting and idle paths across attempts.
2. Stop only the broker (for Compose use `docker compose stop "$BROKER_SERVICE"`
   then `docker compose start "$BROKER_SERVICE"` after the measured interval).
   On Kubernetes use the isolated broker's normal stop/start with retained PVC.
   Record stop, unreachable, start and first successful broker read/write UTC,
   storage identity, cluster ID and surviving offsets. Keep applications polling.
   Record every five seconds from before the stop through recovery, including
   failed samples. Check both health URLs directly per instance, assignments,
   group generation, commits, position if available, readable end, fetch errors
   including `FENCED_LEADER_EPOCH`, retry log and process evidence.
3. At broker availability start a 120-second observation window for waiting
   receipt. Immediately send first traffic to the idle input. Send another
   distinct marker to the waiting partition and check both in order. Run every
   enabled row after **each** restart. Allow scheduled producers their configured
   interval (catalogue defaults to ten minutes) plus 120 seconds to emit.
   Measure each fresh receipt within 120 seconds of its record becoming readable.
   Use handler entry evidence for longer tasks and follow through to the specified
   effect within the configured task budget. Record late events as late. These
   are acceptance bounds, independent of health and the shorter permit deadline.
4. With a single eligible build slot occupied by a short stand-in, enqueue another
   build before the stop. Keep the first busy until recovery, then release it.
   Verify the queued item dispatches to a free partition owner, records a claim
   and actually launches. Capture queue time, free-slot report, dispatch partition,
   worker ID, unit and start times. Repeat with a slot already free after restart.
5. Run a separate sandbox build with a passing check after recovery. Correlate
   `RunWorkVerified`, applied `work_verify_effect`, `PublishWorkRun`, receiving
   RunControlListener and owner's `RunPublicationClaimed` by run, head and
   deliveryAttemptId. Capture issuedAt, expiresAt, worker receipt and claim UTC
   from a trace or bound the claim above by observing the matching claim response
   before expiry. The echoed permitIssuedAt is **not** claim time. Require receipt
   and claim before expiry (default 30 seconds), one expected sandbox publication,
   no `publication_permit_expired`. Check a separate cancel and verify no duplicate
   work, charge, publication or state regression on redelivery. Repeat the same
   signed ISSUE body to exercise deduplication.
6. In a separate drain variant hold work in hand across recovery and request
   [drain](DRAIN-ACCEPTANCE.md). Verify no rejoin, retry or backlog alarm for
   left build, review and sign-in command readers. Check fresh control cancel,
   store and image requests on the draining instance before it exits. Use a
   second worker for new work. Do not count this variant as full normal coverage.

## Interpret health and decide

Poll `/q/health/live` and `/q/health` every five seconds. On the orchestrator and
both workers look for **Kafka unread backlog**. Sampling runs every five seconds.
A stationary gap for ten seconds with confirmed readable data permits one retry
at the same next position. Look for `Kafka channel … refreshed … stationary fetch positions`.
The first positive independent read starts the one-minute clock. On the first
health request at or after 60 seconds of sustained confirmed backlog expect
HTTP 503 and DOWN on both, with service and e.g. `run-control-in/0/elapsedSeconds`.
A retry, failed subsequent probe or other traffic cannot defer it. Capture the
confirmation time if instrumented, otherwise mark the boundary unmeasured.
Delivery clears that partition. Catch-up, pause or reassignment ends the observation.
Check other failures separately, including readiness during drain.

Zero backlog, no assignment and outstanding delivery awaiting commit do not
qualify. Unavailable probes or delayed commits can delay detection. An epoch error
alone proves nothing. The gateway only sends. See [timing and blind spots](KAFKA-RESTART-BASELINE.md#unread-backlog-on-the-orchestrator-and-both-workers).
If no stall occurs, leave the live DOWN transition untested. Never prolong an
outage to force a backlog alarm.

Pass a configuration only with unchanged application processes, restart counts
and group identities, retained data, all enabled rows proven on every attempt,
both traffic patterns, queue and permit successes, correct observed health and
no skipped effects or duplicate side effects. Record a missed bound, restart,
lost record or wrong health transition as failure. Missing observations are
inconclusive. List disabled and untested variants separately. Preserve failures
before applying the operational workaround and clean up scratch resources.
