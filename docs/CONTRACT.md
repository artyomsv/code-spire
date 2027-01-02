# Domain Contract (`spire-contract`)

## Work-item channels and policy (M3, ADR-043/045)

On publication failure, `RunFailed.cause=PUSH_REJECTED` carries only `INTERNAL`, `ACCESS`, `POLICY` or
`UNKNOWN` in `detail`. None authorizes a build retry. The worker preserves measured usage and ignores
subsequent finish errors. A moved branch, transport failure and local gate remain separate outcomes.

Signed issue delivery produces `WorkSourceDelivery` on `cs.work-integration`, keyed by the
stable `WorkItemIds` digest. Its coordinates bind the registration, repository, source, SCM
origin and external scope; a webhook hint is not proof of complete current-label history.
`WorkItemIntake` and the scanner fetch the current issue and bounded audit evidence through
the explicitly selected source account. Unknown attribution grants nothing, even with an
otherwise allowed actor hint. Actor membership and missing identity have separate reasons.
A ticket whose current labels map to no profile and that has no item gets none (artyomsv/code-spire#638).
A read that the tracker refused for its rate limit is `tracker_rate_limited` and carries the time of the
reset (`WorkSourceException.retryAt`, `Fetch.Unavailable.retryAt`): preparation, the draft start and the
draft dispatch wait for it, at most six times in a row and 65 minutes each, before it counts as a failure. A draft
dispatch then stops the item with `tracker_rate_limit_persisted`; the other two back off, and never try again before the reset.
A build that waits to be sent and a delivery wait too when the ticket or its bound texts cannot be read (`WorkUnreadTicket`,
artyomsv/code-spire#825). The next read is due after a minute or at the bounded rate-limit reset.
For each attempt the first transient failure starts a two-hour wait. The latest failed read measures the gap to the next one.
If that gap is at least three hours, the new failure starts a fresh two-hour wait. A cached check changes neither time.
During continuous failures the deadline stays fixed even if the reason changes or the reset falls later. A conclusive
read clears the wait. At expiry the build or delivery is refused with the latest failure reason.
The item then stops with it, or is handed over as after every refusal
(`review_fix_publication_failed` for a review fix). A permit that is out is not taken back for a missing answer. What is known refuses at
once, also during an outage: a changed policy, a source that is off, a removed label, and a bound text that the tracker gave and that is not
the approved one.
An item that waits as `tracker_unavailable`, `tracker_rate_limited` or `tracker_changed_during_read` goes on after the next
good read of its ticket by the scan, as a recheck would move it. A label history longer than 20 pages or 2000 events is
`label_audit_too_long`, which another read does not change, so the scan does not repeat it.

`WorkItemLifecycle` is the sole work-event decider. `WorkItemEvent` is stored and decoded as
its own type, outside the review `DomainEvent` and `IntegrationEvent` hierarchies. One JTA
transaction appends its encrypted envelope, updates bookkeeping, deduplicates delivery and
enqueues the encrypted notification. The outbox publishes the stable envelope ID on
`cs.work-events` and marks it published only after broker acknowledgement; delivery is at least
once. Work ingress failures use `cs.work-dlq`. Review history does not consume work events.

Profiles have immutable versions and an operator-defined unique precedence. Every eligible
current label contributes a component-wise restriction; the repository ceiling and the full
mode vector retained at admission also bound later decisions. Only "Raise limits" (below) widens an admitted
item, and only its six numbers and its repairs. The selected profile name is a
display choice, not the whole effective policy. Events retain applied/ignored evidence and the
source, account, repository and policy revisions. Humans register fetched specification and plan
references; their versions bind later decisions. Dashboard answers, explicit tracker commands
and supported current native PR approvals enter `ResolveGate`. Accepted answers persist `GATE_RESOLVED`.
A comment activity on `cs.work-integration` carries `answer` (a complete command), `command` (`word`, and `bare` when the
comment is `/approve` or `/reject` alone) and `occurredAt`, never the text. `command` is absent from an older gateway: a complete
command still works, and any other comment is recorded. `unrestricted` is true only when the adapter knows that every reader of the
ticket can read the comment; false or absent, the command keeps its effect and its receipt and gets no reply. A refused command queues a `reply` row in `work_tracker_outbox`
with the id of its comment, and `WorkSource.reply` posts it only while that comment is still open to every reader of the ticket
(docs/factory/AUTONOMY.md, "Comments and commands on the ticket").
VERIFY runs since M4 slice 1 (ADR-046), and LAND on GitHub since M4 slice 2 (ADR-048, below);
manual artifact acceptance does not invent an executor completion. Tracker status never supplies workflow status.

`ExecuteWorkRun` uses `cs.run-commands` and yields a durable `RunWorkReady` checkpoint without
publishing. `PublishWorkRun` on `cs.run-control` carries the exact current delivery permit;
only the trusted publisher resumes. `HoldWorkRun` uses that same control topic and durably revokes
the exact run binding before stopping compute. The revocation survives restart and orphan salvage
independently of M1 cancellation. Ordinary `ExecuteRun` and standalone /fix retain their automatic
publication path. Readiness and terminal results use `cs.run-results`; transcript facts remain
on `cs.run-events` and do not become work-item domain events.

The worker acknowledges a committed review publication claim with
`RunPublicationClaimed(runId, deliveryAttemptId, permitIssuedAt)`. The acknowledgement carries no charge.
Repeated commands can repeat it. Only a match against the locked publishing attempt and its
permit issue time stops redelivery. A returned pre-upgrade repair can renew on the same
delivery, checkpoint, lease and merge base.
A terminal `RunFailed.unpublishedAttemptId` identifies a delivery proven unclaimed, refused before
writing or rejected with the original head observed. A missing field supplies no such evidence.

A review repair whose last internal refusal left the reviewed head unchanged emits
`RunPublicationParked(runId, work, deliveryAttemptId, head, reviewedHead, available)` on
`cs.run-results`. Readiness already accounted for usage. The delivery attempt ends and the run
stays in `awaiting_delivery`. A later report of lost storage withdraws availability for that attempt.
Deploy consumers that recognize this result before producers send it.

`RunWorkReady.stepSummary` (M4 slice 8) is the `StepSummary(decisions, alternativesRejected, deviations, deviationsIncomplete)` a build's
agent wrote to `$SPIRE_STEP_SUMMARY`, reported by the publisher as a `step_summary` line. The step's prompt
(`StepPrompts.SUMMARY_INSTRUCTIONS`) names the variable, this JSON shape and these limits. The run worker parses it
leniently (unknown fields and non-text items skipped; a value that is not a JSON object is no summary), keeps at
most 20 items per list, cuts an item over 500 characters on a character boundary with an ellipsis, strips control
characters and scrubs every credential the run was given. The record refuses anything over those caps. Null means
no summary, never an empty one, and a ready written before the field existed reads as null; the six-component
constructor carries none, and `withStepSummary` rebuilds with it. A held build that failed or that the gate refused
carries it too (`RunFailed.stepSummary`, `RunFinished.stepSummary`, artyomsv/code-spire#694), null when there is none.
`deviationsIncomplete` is true when the deviations
were not read whole: no list, an item that is not text, more than 20 items, a field written twice, or text after the
object. It is false in a summary written before
the field existed. Only a check repair acts on it.

A plan built step by step (M4 slice 3, §6.6, A2) adds three wire components. `ExecuteWorkRun.checkpointRequired`
(`requiringCheckpoint()`, refused without `startFromRunId`) marks a later step's start: the run worker never replaces
it with the base, and a start whose held unit is gone fails before any launch as `CHECKPOINT_MISSING` (one released
after that check fails the launch instead).
`ExecuteWorkRun.emptyAllowed` (`allowingEmpty()`) marks every plan step outside a land fix: only its held publisher is
given `SPIRE_EMPTY_ALLOWED=1`. Both are false on every other build and on a command decoded from before them, and every
wither carries both.
`RunWorkReady.empty` (`withEmpty`, §6.7, A3) says the held publisher, started from the base, saw no bundle at all after
`DONE` and reported `checkpoint {head: <base>, changed: [], empty: true}`; it does so only with `SPIRE_EMPTY_ALLOWED=1`
and no `SPIRE_START_HEAD`, and the run worker turns it into a ready only for an `emptyAllowed` command with no start
head, otherwise today's `PUBLISHER_FAILED "no observed checkpoint"`. A run started from a checkpoint always bundles its
start (amendment 3), so one that wrote no bundle holds nothing: it fails so, and the run it started from, which holds
the chain, is kept. The record refuses `empty` with a `startFromHead` other than `head`; a ready decoded from before the
field is not empty. An empty ready holds no bundle, so the run worker retires its own unit, never the run it started
from, and releases its workspace once the ready is stored. The orchestrator refuses an `empty` ready for an item without
a cursor, a finished cursor, a land fix, a head other than the step's start, or a `startFromHead`:
`phase_evidence_mismatch` on the run effect, and the build fails as a failed run does (a composed item
`failed / phase_failed`, a land fix `land_fix_run_failed`, a later step the verify gate). It judges an empty ready only
while the build attempt it names is current and open: one replayed after its completion committed is answered as
already applied, and its step's summary is still recorded.
`RunWorkReady.startFromHead` (`withStartFromHead`) is the head the build started from after any base fallback, null
for a build from the base. The held publisher is told the same head as `SPIRE_START_HEAD` and refuses a checkpoint that
does not descend from it as `START_NOT_DESCENDED`; the orchestrator refuses a plan step's ready whose `startFromHead`
is not the required start it recorded with the dispatch claim, `phase_evidence_mismatch` on the run effect, and fails
the step as a failed run does: the verify gate opens on the chain's head, `UNVERIFIED / step_run_failed`.

**When a check is over.** `VerifyWork.expiresAt` is the moment after which the orchestrator reports the check as `verify_could_not_run`: its time limit plus 15 minutes from the claim, stored as
`work_verify_effect.expires_at`. A run worker does not begin a check past it. Null, from an older orchestrator, means that the time of the message counts (`VerifyWait`).
That report counts only for the send that was read: a check that was given back and sent again has another `expires_at`, and stays.

**The images of its checks.** `VerifyWork.images` has one `CheckImage` for each command, as the preparation bound them, and is empty when no check has tools. Null, from an older
orchestrator, means the same. `VerifyWork.registry` is a `SealedImageRegistry(id, revision, connection)`: the selected registry, encrypted with the AAD `run-registry:<runId>`. It is there only when a
check has tools, and null when none is selected or its saved login cannot be read. Every wither keeps both. The run worker saves the command with `withRegistry(null)`.
An older run worker ignores these fields and would run the check in the agent image. Two things prevent that. First, a check with tools is sent with `timeoutSeconds` = 9223372036854775807
(the largest `long`), and its real limit is in `toolsTimeoutSeconds` (`forImageMakers()`, the last change before the send). Every version of the run worker refuses a limit over its
`spire.run.max-wall-clock-seconds` before it makes a container, so an older one that gets the check answers `verify_could_not_run`. Everything reads the limit with `limitSeconds()`, never `timeoutSeconds`.
A newer worker refuses the large number too when the other field is not there. A check without tools has none of the three fields in its JSON, as before. Second, the slot of a check with tools is one of a worker whose `run_worker.tool_images` is set (`SlotNeeds`). While those are
full the check waits, and the rows behind it go on. When workers at work can read its build and none of them can make an image, or when no worker ever reported, nothing is sent, and the result is stored as `UNVERIFIED` with the reason `check_image_unavailable`. That reason also means
that an image could not be made or pulled. An administrator may accept it. An orchestrator from before it cannot read it.
An answer that the orchestrator makes itself, this one and `no_checks_declared`, is stored only while the check is still `pending`. When another orchestrator has sent the check meanwhile, that answer is dropped, and the run worker's answer counts.

**Where a finished build is kept** (artyomsv/code-spire#674, ADR-053). Null in each field means the disk of the run worker's arm, so an
older command, an older stored spec and an older result keep their meaning. `ExecuteWorkRun.store` is the store that the
finished build is to go to; `startStore` is the store of the build it starts from, which can be another one.
`VerifyWork.store` and `PublishWorkRun.store` are the store that has the build, whatever is selected by then. Each is a
`SealedBuildStore(id, revision, connection)`: `connection` holds the address and both keys, encrypted with the AAD
`run-store:<runId>`, so a run worker that never saw a `BuildStoresCurrent` can still work. Every wither of these commands keeps them,
with one exception: `ExecuteWorkRun.withExecution` drops `startStore` when the new execution starts from the base. No service saves
a command with its stores: each row keeps `withStore(null)` or `withoutStores()`, so a deleted store leaves no copy of its keys.
`RunWorkReady.heldIn` is `HeldIn(kind, storeId, host, why)`: `DISK` or `STORE`. `why` is one word for why the build is on a
disk although a store was asked for: a cause of the upload such as `unreachable` or `address_refused`, or `bundle_not_proved`, `store_unreadable`, `no_report`, `not_confirmed`, `wrong_size` or `not_supported`. The orchestrator adds
`keys_unreadable` itself when it could not open the saved keys and sent no store. A ready of a plan step that committed nothing
(`empty`) names no place. `host` says which hosts can read the build (`HostPlace`): `<arm>:<name>` is one host, and the arm alone is each host of
that arm. On a disk it is the host that made the build. In a build store it is the arm on Docker, and still the run namespace on Kubernetes, because
the anchor of the unit stays there. Null, from an older worker, means that nobody said it. A value that no host can have is stored as null.
`RunWorkStoreUnavailable(runId, attemptId, permitIssuedAt, cause)` on `cs.run-results` is no outcome. Nothing was pushed under this permit. Either the
run worker asked the store before it claimed the permit and got no answer, or it claimed the permit and the publisher could not read the
store before any push (artyomsv/code-spire#683; on Docker artyomsv/code-spire#675). `cause` is then null, as in every message of an older run worker. Or the
run worker could not make the publisher ready, and `cause` is `publisher_not_ready` (artyomsv/code-spire#676): on Kubernetes an old network policy did not go in
time, or the API server did not make the policy in time; on both arms the publisher of the last permit could not be removed, or one was made and never started. It is `fault_before_the_claim` when the permit lost time before a publisher was asked for: the runtime or the database gave no answer, or the permit waited for the permits before it (the log of the run worker names a fault, and a wait that took too long, but not a shorter one or one that a stop ended). Either that left too little of the permit for a publisher, or a drained or stopping worker gave it back after that, and then the permit can have most of its life left.
The cause `publisher_image_pull` means Docker needs the publisher image before it can claim a permit for a stored build.
It uses the existing optional string field. An absent or null cause still reports a store outage. Every non-null cause,
including one unknown to the receiver, leaves store health unchanged.

Docker offers the optional `PublisherImages` runtime capability. Local inspection distinguishes a missing image from
a daemon fault. Fetch checks again, pulls only a missing image with the usual registry credentials and ten-minute
timeout, then checks the exact reference on the same daemon. Both operations take only the image reference and
return fixed outcomes. Neither creates a container or authorizes publication.

The run worker's `PublisherPulls` coordinator reserves a deadline in the same transaction as the image decline.
Only after commit can it join or start a background fetch. Concurrent deliveries on one worker share a fetch
for the same runtime and exact image. The fetch has no permit and cannot publish. The worker checks the held
publisher's exact image on the publishing daemon after confirming the stored object and finding no usable
disk. It returns each eligible permit while the image is absent and the pull is pending. Each decline stays
in the worker outbox until broker acknowledgement and bars that issuance even after the image arrives.

The owner of a committed claim, including a worker recovering an unstarted publication, can choose where to
read, issue a store link and start a publisher for the approved head. Docker uses the local image after
preflight. If a whole disk lets a fresh request skip preflight, Docker can still pull the image when the
publisher prefers a complete HTTPS object and the disk is still whole after claim. If the disk disappeared,
Docker requires a local image. A missing image during creation returns a claim only if its start
mark is still absent. Recovery observes a possible earlier push even if the image tag has gone. A lost started
publisher still yields `PUBLICATION_UNKNOWN`. Disk publication, review repairs and the publisher's handling
of a missing store object retain their existing paths.

While the image stays absent, one failed fetch is the limit for that run, delivery attempt and image.
The worker database keeps a fingerprint of the reference, a pull ID, a deadline and a fixed failure code.
A new permit, restart or change of host cannot reset the deadline. Rejected scheduling or interruption counts
as the failure. If the worker disappears or loses the result, the next lookup at or after eleven minutes from
reservation counts it as a timeout. This allows one minute beyond Docker's ten-minute pull timeout. A late
completion cannot change that decision. Image inspection before claim is read-only. After claiming, the worker
confirms local presence before clearing the matching pull generation. If that generation cannot be cleared,
the worker checks that the same permit issuance is still claimed on this host before preparing a publisher.
A daemon fault is distinct from absence.
A refused or failed claim leaves the saved failure intact.
The first successful claimant for that delivery checks absence again. If the claim commit reply was lost,
recovery must take ownership of the committed claim before acting. Only the owner of that exact unstarted
publication can record `PUBLISHER_FAILED` with `pushed=false`. The detail gives a fixed pull outcome and
advises checking image availability and registry access. The result preserves the original usage and payer.
The usual failed-build retention period applies before release and object deletion.
A replacement claim retires other attempts, and finishing or parking clears the run's pull state.

Only a delivery in `publishing` with the same run ID, attempt UUID and exact permit `issuedAt` returns to `pending`.
Duplicate or late reports cannot postpone the retry, withdraw a newer permit or reopen a completed delivery.
After one minute the same attempt can receive a fresh permit. An image pull uses the existing `publisher_not_ready`
reason, as do other publisher readiness faults. There is no store warning or probe before reissue and other builds
can still use the store. A missing or null cause sets `build_store_unavailable`. For the cause `held_elsewhere` it has no reason: the next look, one minute later, says whether that host is away. It never cancels the run. The first permit of
a delivery is sent without a question to the store, because only the run worker knows whether the build is still on its disk. After
a message without a cause the orchestrator asks the store before it sends another permit. Only an arm that frees disks sends it; both arms do. The run worker
records the permit as declined, so a second copy of it publishes nothing, and repeats the report until the broker has it. For a permit that was
claimed, the report goes out as soon as the row says so. The publisher's pod and the mark of the permit are removed after it. A next permit that comes
before that is done waits up to 30 s, and is then declined in the same way.
`RunWorkHeldElsewhere(runId, attemptId, heldRunId, place, expiresAt, dispatchedAt, placeOrder)` on `cs.run-results` is no outcome either (artyomsv/code-spire#680). A run worker got work that needs the finished
build `heldRunId`, and only another host can read that build. `place` says which (`HostPlace`). The work is a check (`runId` is the build, `attemptId` the check) or a build that starts from
`heldRunId`. The worker claimed nothing, started nothing and never listed the work in its status. It acknowledges the command only after the broker has this answer; when it drains or stops first, the
command stays for the next worker. A command that was claimed before is never given back. Another arm, another run namespace and another Docker host without the build in a build store give it back. So does a
Docker host when the disk of the build is still on the other host and the store does not say that it has the whole object. After that disk was dropped, a missing object is a lost build. The orchestrator writes `place` on the run of
`heldRunId`, unless no host can have that name, and puts the work back in the line with its old age: the check is `pending` again, and so is the build, with the same run id. A message that finds the run at work or
ended changes only the place. A run worker also sends the message unasked, from its cleanup, for a finished build whose end the broker has: `runId` and `heldRunId` are the build, and `attemptId` is the build's own. It changes only the place. `place` is the worker's own host when the disk of the build is there and no store has it, or when the host has a new name. It is the arm alone when a store has the build, but the host again while a permit that went back with `held_elsewhere` is on record and the disk is there; of any other build it says nothing. It says each place once after a start, once more after the disk was dropped, and at each cleanup for a build whose row names another host. A permit goes to every run worker, so there the message says only where the build is. The worker sends it once for each build, and then the permit back with the cause `held_elsewhere`; later permits of
that build it leaves to the host that has it, also when it is drained, stops, or had a fault. A host that got a new name gives nothing back that its own runtime still has. A worker that stops while it asks the store sends no place. A step that a person cancelled is not given
back: the worker that has it answers `CANCELLED`. `expiresAt` is the end that the command of a check had, null for all else. The orchestrator puts a check back only when it still has that end, so a second copy of the message
does not touch a check that was sent again. A build has the same guard: `ExecuteWorkRun.dispatchedAt` is the moment of its send (`factory_run.started_at`), the answer repeats it, and the orchestrator puts the build back only when the run still has it. What the broker says about a send changes the build's row (`work_run_effect.dispatched_at`) under the same condition. It is null when an older version made
the command or the answer, which then counts for any send. `placeOrder` says how late the worker looked: a place with a lower number than the known one, or with none while one is known, changes nothing. A worker of another arm gives no number once the disk was dropped: then each host of the build's arm may read it, and the workers of that arm say so with a number. A database fault is no answer: the worker keeps the command and looks again. While a build waits to be sent again, `POST /api/runs/{runId}/cancel` takes its cancel (202), and `steer` answers 409. An orchestrator that does not know this message drops it.

**Which file goes to the store.** Two containers of the publisher image share the work, because only one of them has a clone
to prove a bundle with and only the other one has the link:

- The gate of a held build (`spire-publish-held`) with `SPIRE_STORE_WANTED=1` rebuilds the checkpoint's head from one bundle in a
  repository that has only the forge's objects. It prints `{"event":"store_bundle","head":…,"sha256":…}`, or `store_failed` with
  the cause `bundle_not_proved`. Neither changes the result of the build.
- `spire-handoff-store` uploads exactly the file with that SHA-256. It gets no forge credential. The Docker arm runs it after the agent and the gate have ended
  (artyomsv/code-spire#675).

On Kubernetes one container does both: the gate runs there after the agent (`--agent-ended`), and gets the link in its own Secret. It
proves the bundle and uploads it after its checkpoint lines, and prints `{"event":"stored","bytes":…}` or `store_failed`. Its exit
code is the one of the check. Without a link it proves nothing.
It prints the step summary first and, for a build, once more after the last checkpoint, because a log that is full loses its first part.
A gate that runs after the agent and has no build to report prints `{"event":"nothing_to_publish"}`. So a log without a checkpoint, a refusal, a
failure or this line is a log that was lost. When the gate's end or its answer cannot be read, the run worker has the
gate run once more, without a link and without a key (`PublicationRuntime.gateAgain`). The lines of the second one count and those of the first do
not. The build then stays on its disk, and `why` is the cause that the first gate gave or `no_report`. There is no third gate, and never a second
publisher that pushes.

**Who reads the object** (artyomsv/code-spire#683; on Docker artyomsv/code-spire#675). `spire-clone` for a build that starts from another one, `spire-verify-prepare` for a
check, and `spire-publish-permitted` for a permit. Each gets a link, the data key and a budget, and writes the bundle to its own temporary
directory. The publisher ends its read early enough to push inside the permit. When it could not read the store it says
`STORE_UNAVAILABLE` before any push and exits with 1. When the object is gone (404) it says `CHECKPOINT_MISSING` and exits with 3. The run
worker decides by the cause and not by the exit code.

Their environment is made for each container by the run worker. An operator sets none of it:

| Variable | Read by | Meaning |
|---|---|---|
| `SPIRE_STORE_WANTED` | the held gate | `1`: name the bundle that may go to the store |
| `SPIRE_STORE_BUNDLE` | `spire-handoff-store` | the SHA-256 from `store_bundle` |
| `SPIRE_STORE_PUT_URL` | `spire-handoff-store`, and the held gate on Kubernetes | a signed link to write one object. A secret |
| `SPIRE_STORE_GET_URL` | `spire-clone`, `spire-verify-prepare`, `spire-publish-permitted` | a signed link to read one object. A secret. Without it the bundles are read from the disk |
| `SPIRE_STORE_ADDRESS` | `spire-clone` | the address of the store, looked up and checked by the run worker, because the clone can look up no name. It is checked again. On Docker it is set too |
| `SPIRE_STORE_KEY` | all that read or write the object | the data key of this one build. A secret |
| `SPIRE_STORE_RUN` | all that read or write the object | the run whose work the object is |
| `SPIRE_STORE_BUDGET_SECONDS` | all that read or write the object | whole seconds for the copy, the encryption and the transfer together, for the held gate from its own start; 600 when it is not set |
| `SPIRE_STORE_UNTIL_EPOCH_SECONDS` | the held gate on Kubernetes | the moment when its work for the store must have ended, in seconds since 1970. The earlier of the two limits counts |

A transfer that fails for any cause but a 404 is `STORE_UNAVAILABLE`; a 404 is `CHECKPOINT_MISSING`. A link with `http` is
followed only to a private address. It never goes through a proxy as a plain request. With `SPIRE_STORE_ADDRESS` it goes through the
clone's proxy as a tunnel to that address (`CONNECT`), so the
request line of the `CONNECT`, which is what the proxy logs, has the address and the port only. The tunnel then carries the signed request in clear text: the proxy and
the network between the pods and the store could read it. A link with `https` goes through the proxy of the
container if there is one. Without one it goes to an address that was checked, and never to loopback or a link-local address.

`ExecuteWorkDraftRun(runId, execution, draft)` (M4 slice 3) is a specification or plan run, also on
`cs.run-commands`. `draft` is a `WorkDraftBinding(workItemId, generation, attemptId, kind, provisionalDigest)`:
`kind` is `SPEC` or `PLAN`, and the digest (64 hex) binds the setup revision, the ticket and the kind instead of
a preparation binding, since none exists until both drafts are approved. The command refuses a checkpoint start, an
existing branch, and any branch but `spire/draft-<attemptId>`, the clone's local name. The worker takes the
ordinary execute claim and lease and launches a read-only unit: its publisher runs `spire-publish-none` with the
handoff and no write credential. The result is `RunWorkArtifact(runId, draft, text, repositoryChanged, tokenUsage,
activeWallSeconds)`, the artifact file scrubbed of every credential the run was given, at most 32 KiB of UTF-8;
`repositoryChanged` is a warning that the agent committed, and those commits are discarded with the unit. A run
that hands over no artifact, an empty one, or one the publisher refused fails as `ARTIFACT_MISSING` (not
retryable, usage charged; orchestrator V97 widens the `failure_cause` CHECK). The unit is destroyed once the result
is decided and never enters the held store. The orchestrator projects `RunWorkArtifact` as `succeeded` with no
pushed ref, charges it under the run's kind, and neither proposes it nor hands it to the work-run inbox.
**What may be sent** (artyomsv/code-spire#671). `FactoryQueue` looks at every waiting draft, build and check each
`spire.work-run-interval`, in the order of `FactoryOrder`: a check, a build that continues an item (a later step, a retry,
a land fix, a review fix), a first build, a draft; then the repository with the fewest in use; then the oldest. A row
moves up one rank for each 30 minutes it has waited. A row counts for its repository only when it took a slot. A build that starts from an earlier one stays
`pending` while the build store that has the earlier one gives no answer (`WorkRetryStores`), and the rows behind it are sent. The claim
counts and reads the waiting rows again under a lock, so a row that another orchestrator's work or a newer check moved back takes no slot. The first claim that finds
no slot for its row ends the sending of that pass, so nothing goes out of order.

The pass handles checks marked as having no commands before it reads the queue. After sending, it examines checks
still in the pass’s order and those collected as passed over for lack of a suitable slot. A check whose claim stopped
the pass has already left the order and waits until the next pass. Settlement never sends work. It locks the item and attempt,
refuses stale checks and answers checks without commands. For checks with tools it compares the current command and build
hosts with the workers seen at the start of the pass. Checks wait for a busy eligible worker. When a check can wait, settlement
does not count open runs again. Before answering `check_image_unavailable` it always confirms the lack of an eligible
worker with a fresh count. Without a snapshot it uses current counts when needed.

The claim of each row asks `FactorySlots` for a free slot after its own
row and item checks. Each worker's slots are counted apart
(`SlotCount`; the table is in docs/factory/RUN-TOPOLOGY.md §6B): a run that a worker at work lists counts against that worker until it leaves the list, or until workers seen later have all its partitions, and a run on its way
counts against the worker at work that reads its partition (`dispatched_partition`) now, or against the total when no worker at work reads it or it went by its key. Capacity is the sum of the slots of the workers seen in the last 90 s; while one of them reads a partition, one that reads none gives no slots. In use are the runs that are
`queued`, `running` or `dispatch_uncertain` and not reviews, each one that no worker at work lists for at most `spire.factory-slot-hold-limit` (90 min) from its
agent's start or else its own, the builds at `awaiting_delivery` whose item has not gone on yet (their attempt is `started` and
`ready_processed` is false), each for at most 2 minutes from `work_ready_at`, because the row of their check comes with it, and the checks that are `sent` or `uncertain`, which their deadline ends. No worker ever seen: no limit.
A check with no commands needs no slot. A waiting row stays `pending` and nothing about the wait is written to it.
**What the screens show of it** (artyomsv/code-spire#672). `FactoryQueueView` runs `FactoryOrder.of` over all waiting rows and
the counts of `FactorySlots`, read as `FactoryQueue` reads them before it sends. `GET /api/factory-queue` (viewer, admin)
returns `{slots, inUse, waiting, workers: [{arm, slots, seenAt}]}`: `slots` is null when no worker ever reported, `waiting`
is every row in the line, and `workers` are those that `slots` is the sum of: seen in the last 90 s, with slots, and with a partition while any worker has one. Each answer is one database snapshot
(`ReadSnapshot`): the counts, the rows and the workers, and for the items the page, their histories and their builds. An
item's names, land row, preparation health and settings are read a moment later. A row of the list or of a search is made from the item's newest event:
`events`, `people` and `operators` are empty, `land`, `refusalDecision`, `pullRequest`, `pullRequestState`, `automaticRetry` and `pushes` are null,
`pushObservedAfterStop` is false, and `limitStop` is set only for a review that was handed over at a limit. The item's page has them all.
`profile`, in both, is what the ticket's labels select now, else the profile that the item was admitted with. `GET /api/work-items` (each row) and
`GET /api/work-items/{id}` have `title`, the ticket's title as it was last observed, from the same snapshot; it is null until then,
when it cannot be decrypted, when the source's account or its token has changed since, while the source, its repository or its account is
switched off, and from the moment the tracker refuses that account the ticket or its repository until the account has seen that ticket again: a read of it, or a list
that names it, which began after the refusal. A refusal is noticed when the tracker is read, and a refused ticket makes that client ask the ticket list once: each scan pass
reads 3 tickets again that its list left out, hidden ones and items with no title too: first the ones never checked, then the ones checked longest ago (`WorkTitleRecheck`); a list of changes leaves out the unchanged ones too. The list then shows `issueKey`; the item's page shows
the title that `GET /api/work-items/{id}/tracker` reads, and `issueKey` when that read gives none (artyomsv/code-spire#643).
Both also have `costs.runs`, the runs of all attempts in the order they started, each with `runId`, `kind`, `cost`, `listCost`, `paid` (`costMillicents` and `seatCost`: the known part of its cost, with the calls that have no price counted; the item's cost is their sum), `status`, `generation` (from the attempt the run is linked to), `stepIndex` (the plan step it was
dispatched for, from 0; null for a run of no plan step), `startedAt`, `endedAt` (null while it has not ended, a finished build that waits for its delivery included) and `failure` (the cause in words, null
without one).
`POST /api/work-items/search` searches the whole list (artyomsv/code-spire#644) for the same roles and with the same answer as `GET /api/work-items`. Its JSON body is
`{q, status, repo, offset, limit}`: the last four are those of the `GET`, in the same form. It changes nothing. It is a `POST` because the words can quote a
ticket and web servers log the address of a request. It keeps the items whose `issueKey`, shown `title`, or one of whose
label names has the text anywhere, in either letter case. The text is plain: `%`, `_` and `.*` are ordinary characters. Several words are one text,
not a list. A `#` in front is left out for `issueKey` only, so `#42` finds ticket 42. White space around `q` is removed; when more than 200 characters (UTF-16
code units) are left it is a 400, and when none are left it is no search. `total`
counts what was found. An item that the list leaves out (artyomsv/code-spire#638) is in neither the search nor its counts. `counts` ignores the search, as on `GET /api/reviews`: it says how many items each filter holds in that repository.
The label names are all those of the ticket when it was last observed, also of labels that no policy maps. They are stored and hidden as the title is, so an item
whose `title` is null for a reason of access is found by its number only. The answer does not give them.
A found item whose newest event cannot be read, or lacks something that the row needs, keeps its place on the page and in `total`: it has what its row knows, the `reason` `history_unreadable`, no
`events` and no policy, gate or progress. The `GET` fails on a page with such an item. An older event that cannot be read changes neither; only the item's page needs it. Four searches run at the same time; one more waits up to 3 seconds and
is then a 503 with `Retry-After` and a sentence. The list and the item have `queue: {position, waiting, reason}`. `position` counts from 1 over every kind and repository.
`reason` is `no_run_worker` when workers are known and give no slot, `held_on_another_host` when workers give slots and none of them can read the build of
the row (artyomsv/code-spire#680), else `waiting_for_slot`; it is derived at each read. A row that waits for its host, or a check with tools that waits for a worker that can make its images, takes no slot from the rows behind it. The wait has a limit, `SPIRE_FACTORY_HOST_WAIT`
(60 minutes from the pass that first found the host away; a time in which no worker gives a slot sets it back to zero). After it a check ends `UNVERIFIED` with `verify_could_not_run`. A plan step that needs the step before it becomes `refused` with `host_away`. With verify on, the verify gate opens
with `step_run_failed`; with verify off there is no gate, and the build phase fails with `phase_failed`. Just before a wait ends it is looked at again under the lock of its item: a host that is back keeps its work. Any other build starts from the base, and a hold for the build that it leaves goes to the run workers. When no worker gives a slot, nothing ends. A delivery gets no permit while no
worker at work can read its build (`build_host_away`); it waits without a limit, and slots do not count for it. `queue` is
null when the item has no waiting row, when no worker ever reported, and when the item's first row is one of those at the
front of the line that find a free slot. A position counts the rows ahead as sent and still at work, so it is a forecast: a run that ends, new work or a longer wait can
move it. The change feed: a pass compares slots, slots in use, the number of waiting rows and the places, as it finds them and
as it leaves them, with the last ones it saw, and sends one `work_item_changed` `'*'` when they differ (`FactoryQueueNotices`). The first
pass after a start always sends one. While no worker is known, a change of the counts alone sends nothing. A view or a notice
that fails is logged and stops no work; the next pass sends the notice that is still owed.
`WorkPrepareDispatcher` dispatches a specification run from its `work_prepare_effect` row (slice 6): it reads the
ticket and the head of the setup's base branch, claims the row `pending → uncertain` under the item lock, and sends;
an uncertain send is never repeated, only M2's dispatch resolution re-arms it. A read that did not answer (a tracker
outage, a forge error on the branch head) leaves the row `pending` with a doubling backoff from 30 seconds; the fifth
in a row stops the item with that read's reason. The ticket is quoted with per-section caps (title 1 KiB, body 32 KiB,
labels 4 KiB), cut on a character boundary with the cut named, so a long ticket never exceeds the 64 Ki-character
dispatch limit. `WorkDraftResults` accepts a
`RunWorkArtifact` only for the row's item, generation, attempt, kind and provisional digest (otherwise the row notes
`draft_binding_mismatch` and the result is neither projected nor charged), and claims a draft run's `RunFailed` too,
so no draft result reaches the work-run inbox or a pull request proposal. A plan run (slice 7) is dispatched the same
way, from the approved specification as stored (never the ticket read again) and at the commit the specification read.

`ExecuteReviewRun(runId, execution, review, inputs)` (harness reviews, step 4, ADR-050) is a harness review run, on its own
topic `cs.review-runs`, keyed by run ID. `review` is a `ReviewRunBinding(reviewId, kind, prId, commit, callSlot, round)`:
`kind` is `REVIEW`, `RECONCILE` or `FOLLOWUP`, `commit` the head the run reads and `callSlot` the review's call slot
its charge is recorded under, and `round` the review round the call was decided in (`ReviewRuns.currentRun`, the count
of `ReviewRequested` in the review's stream; a reply carries the current round); every component is required, and `prId`
and `round` are positive. The command refuses a checkpoint
start and an existing branch. `inputs` (step 6) are the files the agent reads read-only at `/inputs`; a command
sent before step 6 has none and reads as `HarnessReviewInputs.NONE`. The execution's `protectedBranch` is the pull request's target branch (step 5): the run
worker's init receives it as `SPIRE_FETCH_BRANCH` and keeps it under `refs/spire-base/<target>` for the agent to diff
against and to read the repository's rules from, and a review whose row names no
target branch is refused before funding (`review_run_target_unavailable`). Its credentials are the execution's, sealed with the run's AAD and redacted from
`toString`. The run ID is deterministic: subject `review-<prId>-<commit12>-<slotDigest>` (8 hex of SHA-256 over
`kind|callSlot`), attempt 1, so a redelivered dispatch is dropped by the worker's execute claim. The run-worker's
review lane (`review-runs-in`, group `spire-run-worker-reviews`, offset reset `earliest`, a bounded pool of its own) takes the execute and
cancel claims and launches the read-only unit; its agent and its publisher both receive `SPIRE_ARTIFACT_MAX_BYTES=262144`
(the agent image would otherwise cut the answer at its own 32 KiB), and the publisher writes
the artifact as ordered parts of at most 8 KiB each, so an escaped line stays under the 64 KiB outcome line cap.
The result is `RunReviewArtifact(runId, review, text, overCap, tokenUsage, activeWallSeconds, egress)` on
`cs.run-results`: `text` is at most 256 KiB of UTF-8 and is null exactly when `overCap` is set, so an over-cap answer
is still charged as a degraded review rather than lost. An agent that hands over nothing fails as `ARTIFACT_MISSING`.
The orchestrator stores the binding on the run's row (V107: `review_id`, `kind`, `review_call_slot`, `review_pr_id`,
`base_commit`), refuses an artifact whose binding is not the row's, projects it as `succeeded` with no pushed ref,
and charges the run once, under `CallRefs.of(reviewId, callSlot, kind)` with the paying credential's
`credential_ref` (unmetered on a seat); `RunCharges` skips the three review kinds. The result then goes to the
review-run port and no further: no draft inbox, no work-run inbox, no pull request proposal. Since step 5 the port
(`HarnessReviewResults`) turns a `REVIEW` run's answer of the review's current round into a `ReviewGenerated` (parsed by
`FindingsParser`; an over-cap answer is a degraded review) and a `RunFailed` into a `ReviewFailed` (retry budget 1,
never `credentialRejected`), and hands either to `ResultSaga.acceptHarnessOutcome`, which takes the existing outcome
path behind the stale-run guard without charging again. An ended round's result is dropped, and `FOLLOWUP` results
are only logged until step 7. Since step 6 a `REVIEW` or `RECONCILE` answer is not parsed in the orchestrator: the port
sends it to the review worker as `FinishHarnessReview` (null text for an over-cap answer), the worker answers
`HarnessReviewGenerated` on `cs.results`, and `HarnessReviewResults.acceptGenerated` applies it under the review's round
lock as a `ReviewGenerated` with no `reconcileUsage`. The run's start passes through the worker too: `ContextAssembled` sends
`PrepareHarnessReview`, and the worker's `HarnessReviewPrepared` is dispatched by `HarnessReviewLaunch` with its
`inputs`. A `RunFailed` still becomes a `ReviewFailed` from `cs.run-results`. A supersede ends a review
round, not a commit (a forced re-run keeps the commit): `ReviewSuperseded` cancels the live review runs of the round it
ended, counted from the review's stream at the supersede's position, and a closed pull request cancels every live review
run, both with `CancelRun` on `cs.run-control`, never `CancelReview` (ADR-013). The row is admitted under an advisory
lock per review that the cancellation shares, and refused as `review_run_cancelled` when `review_status.pr_state` is not
`OPEN` or V108's `review_run_superseded` has ended the call's round or a later one, so a cancellation during funding is
never lost and a later round on a head seen before is still admitted.

**The cancel of one run** (artyomsv/code-spire#678). `POST /api/runs/{runId}/cancel`, and a review fix that takes the place of a `/fix`, store the cancel in `run_cancel` before
anything is sent, and 202 says that it is stored. `RunCancels` sends `CancelRun` at once, soon again after `RunStarted` arrives (another thread sends it, before the ones that wait, so the results of other runs do not wait for the control topic), and every 30 s while the run waits or works, for a day at
most. A run at `awaiting_delivery` gets only a cancel that the broker never took. The end of the run ends it. A `CancelRun` twice is the same as once: the run's transcript says it one time, and only a sandbox that could
not be stopped is named each time. A run id that was cancelled stays cancelled at the worker. A reason of more than 2,000 characters is a 400. A cancel that the broker refuses, or does not answer for, goes behind the others that wait (`next_try_at`), so it holds no other one back.

**Model proxy image lookup.** Before unit creation, a failed lookup returns
`RunFailed.cause=IMAGE_UNAVAILABLE`. The detail names `SPIRE_RUN_CREDENTIAL_PROXY_IMAGE` and
a category (`HTTP`, `ACCESS`, `NOT_FOUND`, `TRANSPORT`, `TIMEOUT`, `INVALID_DATA`, `DIGEST`,
`SIZE`, `REDIRECT`, `INTERRUPTED` or `UNKNOWN`). It includes the HTTP status when available.
An unclassified runtime exception gives `UNKNOWN` without a status. Only a direct registry
404 for the requested manifest gives `NOT_FOUND`. The detail is for operators. Consumers
should use the cause for policy decisions.

On Kubernetes each registry GET has at most three attempts for timeouts, connection loss
(including a broken body), HTTP 429 or 5xx. The worker holds the factory slot throughout
the check. One 90-second deadline covers all requests, bodies and waits. Each attempt,
including its body, has at most 30 seconds or the time left, whichever is shorter.
The lookup allows two seconds of sleep in total. Missing or malformed `Retry-After` uses
250 ms before the second attempt and 750 ms before the third. A valid seconds value or
HTTP date replaces that delay. Past dates allow an immediate retry. If the full delay
exceeds the sleep budget or reaches the deadline, the worker reports the fault immediately.
Cancellation and interruption end the lookup.

**The vendor's request id.** The model proxy writes `spire-request <route> <status> id=<id>` for an answer that carries
`x-request-id`, `openai-request-id` or `request-id` (the first of them; `[A-Za-z0-9_-]{1,128}`, never a value holding
the credential). The run worker keeps the last id of each route, and the detail of a run its agent failed ends with the
last one on a model call, `; last model request: <id>`. An old run worker ignores the line.

**What is known of a failure, in parts (artyomsv/code-spire#626).** `RunFailed.facts` is `RunFailureFacts(code, message,
sessionId, requestId, pushed, beforeStart)`: the error code and the message as the harness reported them, the harness's session, the
request id above, and whether a commit of the run reached the forge. Each part is null when nobody recorded it, and
`pushed` is null for "not known": a publisher whose end was not seen is never "nothing was pushed". A publisher that failed
says on its `failed` line whether it had pushed before (`pushedBefore`); a line without the field is "not known".
`beforeStart` is true when the worker refused the run before it made anything for it, and null when nobody said so, an older worker for example. Only a cancelled `/fix` with
true is left out of its two caps (`factory_run.cancelled_before_start`). `detail`
is the older summary of the same failure, cut and joined for a person: a consumer reads `facts` and never a fact out of
`detail`. The run worker removes control characters from each part, then the run's credentials; from the code and the
message it also removes what looks like another credential, an email address, or the query of an address (`FailureText`).
The record then bounds them (code 120, message 1,000, each id 200 characters; a longer id is dropped, not cut). The message is the
vendor's text and is not trusted. A worker from before this field sends none, and the orchestrator stores them as JSON in
`factory_run.failure_facts` (V178). `GET /api/runs/{id}` serves them as `failure`, with the cause's title
(`RunFailureCause.title`), which is made at each read, so an old row has it too. A review
run also has `reviewRound`, and the review page shows the failure only when it equals the review's `runRound`: a re-run
keeps the commit and can be refused before it starts a run. That page asks for its newest run with
`GET /api/runs?reviewId=…&kind=REVIEW,RECONCILE&limit=1`: `kind` takes one kind or several with commas between them, and
one unknown kind refuses the request. The publisher of an ordinary run that
ends with no bundle prints `{"event":"nothing_to_publish"}` beside its agent as well as after it.

**Review prompt safety refusals.** For harness `REVIEW` and `RECONCILE` runs, `RunFailed.cause` can carry
`PROMPT_SAFETY_REFUSED` when the vendor's safety filter rejects the review prompt.
Codex requires the last completed model call to return HTTP 400 with a message fingerprint
matching the last reported error. A later account check has no effect. A later successful model
call rules out confirmation. A capped or timed-out log still supplies request counts but cannot
confirm a refusal. An unconfirmed refusal remains an agent failure even before
any output, so it cannot trigger a no-response restart. Like `AGENT_FAILED`, a confirmed refusal
has `retryable=false` and `agentMayHaveSpent=true` because earlier calls may have incurred charges.
The shared transient failure policy excludes this cause. The existing rules for scrubbing `facts` and
`detail` apply even when the vendor supplies no error code.

For this cause, `HarnessReviewResults` includes the contract description, manual recovery
instructions and any scrubbed detail in `ReviewFailed.error`. The review page shows that error
even if it cannot load the linked run. To try again, comment `/review` on the pull request
or select **Re-run** on the review page as an administrator. The page shows a restart time
only when the current review's `restart.state` is `scheduled`.

The saga uses the cause alone to offer a restart before recording terminal failure at
`harness-review`. There is no quick retry. With failed-review restarts enabled and room in
the configured maximum and time window, scheduling consumes one allowance shared by
`REVIEW` and `RECONCILE` for that review ID and commit (V219). Cancellation and manual
Re-run preserve that record. The first eligible sweep at or after the due time requests
`RestartReview{commit,round}` for the failed round. Acceptance advances the round with
trigger `auto-restart`. Each paid call uses its sending round's call slot. A redelivered
failure keeps that slot and cannot fail the new round.

The Codex adapter checks the last vendor error on a failed execution, including the message
inside a vendor error envelope. It requires the specific usage policy refusal. Agent output
quoting that message has no effect. The worker uses the review binding for both trusted and
fork commands. Credential rejection, rate limits and blocked egress still take precedence.
For builds, `/fix`, generated drafts and `FOLLOWUP`, the same refusal keeps the original wire
cause of `HARNESS_EXIT_NONZERO` after output or `NO_MODEL_RESPONSE` before output.

**A vendor limit on a run's credential (PR #485, 2026-12-02).** The model proxy writes one more log line kind,
`spire-limit <route> <status> at=<epochSeconds> [<name>=<number> ...]`: for every 429, and for another status only when
it carries `x-codex-*` numbers that differ from the last line written. A pair is `retry-after`, `retry-after-ms` or an
`x-codex-*` header, with a plain-number value; at most 16 pairs; no token, account id or body is ever in it. The run
worker counts 429s from that line's status and keeps the last line. `RunCredentialObserved(runId, observedAt,
numbers)` is sent once, before the terminal result, with the same run id as key. The run worker waits for the broker's
answer to it, for `SPIRE_RUN_RESULT_ACK_SECONDS` at most, and only then sends the result. When that wait ends with no answer, the
numbers can still arrive behind the result. It holds at most 16 numbers, names
`[a-z0-9-]{1,64}`, values finite and not negative. An old orchestrator drops it as an unknown type, and an old run
worker ignores the log line, so every upgrade order is safe. `RunFailureCause.CREDENTIAL_RATE_LIMITED` (not retryable by
the worker; V126 adds it to the closed set) is set only when the agent failed and a 429 was seen on a model call path;
a 401 still wins. The orchestrator stores the numbers on the pool member (newer report wins), rests a **seat** until
`SeatLimitReset` gives (a used-up `x-codex` window, then `retry-after-ms`, then `retry-after`, then the default 900 s;
only a time after now and within 8 days) and does not rest an API key. A harness review whose run hit the limit is
`refused` with the reset time, not `failed`; a reply writes `FollowUpRefused`. When no seat is free, funding refuses
with `subscription_resting` (and the time) instead of `subscription_unavailable`, and never falls back to a key. Header
names are recalled, not measured (docs/UNVERIFIED.md).

API keys and budgets (V159, 2026-12-22). The id of the pool key travels with each call of the API path; it is not a
secret. `LlmCredential.keyId` names the key the command carries. The worker puts it on the call's `ModelUsage.paidBy`,
stores the usage with the outcome, and so sends it on every event that is charged, a replay included: the charge names
the key that paid, although the round uses another one by now. A failed call has no usage, so `ReviewFailed.llmKeyId`
names its key. All three are null from an older service, and the orchestrator then takes the key recorded for the round
(`review_key_use`), so the services roll in either order. The run travels the same way (`ModelUsage.run`): it is the
review run that sent the call, it is stored with the outcome, and the charge's identity is built from it, so a result
delivered again after a Re-run adds no second charge. It is null for a reply and from an older worker or an older stored
outcome; then the run on the event counts (`ReviewGenerated.run`), and without that the current run. A harness run names its payer on `ExecuteRun.payer`
(`HarnessPayer`: the pool member's id and the version of its secret), and the run worker returns it as `payer` on
`RunStarted` and on every result that is charged (`RunWorkReady`, `RunFinished`, `RunFailed`, `RunWorkArtifact`,
`RunReviewArtifact`). A dispatch that is sent again with the same pair keeps it on the run's row; with another pair the row
names nobody until the first result that says which command ran, and the row is filled before that result is charged. A
later result changes nothing, and neither does it repair a charge that was written with no key. It is null from an older
service, and on a run the watchdog reports, which has no command to read it from. When a call finds only keys over their budget, a review
ends `refused` with `key_budget_reached` and the reset date, a manual run is refused with 409, and a work item stops
with the reason `key_budget_reached:<yyyy-mm-dd>`. A provider with no usable key ends a review `refused` too.
When keys are left that only wait for a check at the provider's new address (below), the reason is `key_address_changed`
in all of these places.

**Build storage** (ADR-053; admin only, reads included). `GET /api/settings/build-store` gives `kind` (`DISK` or `S3`),
`endpoint`, `region`, `bucket`, `path`, `pathStyle`, `accessKeyEnd` (the last four characters; null on disk, for a key
shorter than eight characters and for one that cannot be read), `secretSet` (whether the saved keys can be read), `revision`
and `earlier`: the places that were selected before, each with `id`, `endpoint`, `bucket`, `path`, `pathStyle`, `accessKeyEnd`,
`secretSet`, `waitingBuilds` (builds of work items that have not ended), `newestKeptAt` (when the newest build ever kept
there finished, or null) and `newestSentAt` (when the last run ended that may have left an object there, or null). An upload that
was not confirmed, or whose run failed, is in the last one only. `DELETE …/{id}` deletes an earlier place and its keys: 409 with a sentence while it is selected or
`waitingBuilds` is above 0, 404 when there is no such place. `PUT` takes the same place with `accessKey`, `secretKey` (write-only) and the
`revision` that was read; an older one is 409 and changes nothing. Both keys empty means the saved ones: those of
the same place when it was saved before, else those of the selected place for another path in its bucket. They must have been
saved with the same `pathStyle`, because it decides the host that is called. Else 400. `POST …/test` takes the same body
(`revision` is needed only for the saved keys, and an older one is 409), saves nothing,
writes, reads and deletes one small object, asks for one that does not exist, and answers `ok` and `cause`: `unreachable`,
`tls`, `access_denied`, `no_such_bucket`, `region_mismatch`, `cannot_tell_missing`, `address_refused` or `other`. The
text of the store is never in an answer. A run worker puts an encrypted copy of each finished build in the
selected place, reads it from there and frees the disk of the build. A build that could not be stored stays on its disk.

**Image registries** (admin only, reads included; the page is `/settings/image-registries`; design
docs/superpowers/specs/2026-12-30-verify-tool-blocks-design.md). Where the app saves the images that it makes for
checks. A save of the build setup and its options ask whether a selected registry has a usable login ("Tools of a check", below). `GET /api/settings/image-registries` gives a list, by address and path. Each row has `id`,
`address` (the host, with its port), `path` (may be empty), `username`, `secretSet` (false when the saved secret cannot be read
or the saved address is not usable: type the values again), `selected` and `revision`. No answer holds a secret. These calls answer the whole list:

- `POST` adds a registry: `address`, `path`, `username`, `secret` (write-only). The first one is selected.
- `PUT …/{id}` takes the same fields and the `revision` that was read. An empty `secret` means the saved one, and only while
  the address, the path and the user name are the saved ones.
- `PUT …/{id}/selected` (no body) selects this one in place of the other. It does not raise `revision`.
- `DELETE …/{id}?revision=<n>` deletes the login, with the `revision` that was read. Images stay in the registry. After a delete of the selected one, none is selected.

`https://` in front, one slash at the end of the address and one at each end of the path are taken off, and so is the port 443 of Docker Hub. A refusal is
`{"reason": …}`: 400 `registry_address_invalid`, `registry_not_https`, `registry_address_has_path`,
`registry_path_invalid`, `registry_path_required` (Docker Hub with no path: it keeps each image under an account), `registry_username_invalid` (empty, with a colon or a control character, or above 255 characters),
`registry_secret_required` or `registry_revision_required`; 404 `registry_unknown`; 409 `registry_changed` (an older
revision in an edit or a delete) or `registry_exists` (another row has this address and path).

Older installations could save both `docker.io/x` and `docker.io:443/x`. These now have the same address
and path. An edit that keeps that pair on either row returns 409 `registry_exists` and leaves both rows
unchanged. The page marks Address. To keep one login, an admin can confirm deletion of the other row
and retry the edit. If the deleted row was selected, select the remaining row to save images there.
If an edit would move a login to an occupied address and path, the page asks the admin to correct the address or path.
For a new entry, the page suggests editing the saved registry or choosing another path.

`POST …/test` takes the fields of an add, saves nothing in the app, writes a tiny image with a tag of its own to the registry, reads it
back and asks for its deletion. Only the deletion asks for the right to delete, and a refusal of it does not change the answer. With an empty `secret` it needs the `id` of a row, and uses the secret of that row by the rule of an edit. It answers
`{"ok": …, "cause": …}`. `cause` is null, or `unreachable`, `refused_login`, `refused_write`, `forbidden_address`, `timed_out`
(30 seconds for the write and the read) or `stopped`. The answer can come 3 seconds later, because the call waits that long for a deletion. The text of the registry is never in an answer.

**Tools of a check** (`GET` and `PUT /api/repositories/{id}/factory/build`, same design). `verifyTools` has one list of tool ids for
each of `verifyCommands`, in the same order. An empty list is the agent image of the build. A blank command is dropped with its tools. A
save without the field (or with null) keeps the stored tools while the commands stay the same. A refusal is 400 with one of these reasons:

- `verify_tools_mismatch`: another number of lists than of commands, blank ones counted.
- `verify_tools_invalid`: a text that cannot be a tool id. It is not repeated.
- `verify_tools:<number of the check>:<reason>`, with `tool_unknown:<id>`, `tool_kind_twice:<KIND>` or `tool_needs:<name>:<KIND>` (the short name of the tool).
- `verify_tools_required`: other commands and no `verifyTools`, while a check has tools.
- `image_registry_required`: tools, and `checkImages` below is `REGISTRY_REQUIRED`.

Each answer, also that of a save, has `toolNames`: the short name of each of these tools by its id, for example `{"jdk21": "JDK 21"}`. An id that this
release does not know is not in it, and a screen then shows the id.

`GET …/factory/build/options` adds `tools` (`id`, `name`, the full version as `label`, `group`, `kind`, `needs`, `fault`; never an image) and `checkImages`:

| `checkImages` | Means |
|---|---|
| `READY` | the images of checks can be made |
| `REGISTRY_REQUIRED` | a run worker at work needs a registry, and none is selected or its saved login cannot be read |
| `NO_WORKER` | no run worker that takes builds now can make one: none is up, or each is of an older version. A save is still possible |

A preparation binds the images by digest (`WorkPreparation.checkImages`, one for each command, empty when no check has tools). They are part
of its binding only when set, so an approval without tools keeps its hash. For a prepared ticket, the plan decision box and dialog explain that approval
covers those exact tools and a later app update leaves them unchanged.

For a factory-written (`generated`) plan without a preparation, both views show the current build setup. When a check has
accepted tools, both explain that registration locks in the tool versions supplied by the app running at that time.
An app update while the page is open can therefore change which versions the ticket gets.
Neither view makes a promise about versions when tools are refused or no check uses tools.

A setup with a tool that this release does not know prepares
nothing: the reason is `verify_tools:<number>:tool_unknown:<id>`, in the sweep, a hand registration (400), the registration of an approved
plan (`plan / awaiting_input`) and **Back to plan**. The check never runs in the agent image instead.

`GET /api/work-items/{id}/draft` has `checks`, a list of `{command, tools}`: the check commands of the build setup now, each with its tool
ids. The plan decision shows them, because nothing is bound before the approval. It has no digests, and it is not for display
when `setupChanged` is true. `toolNames` has the names of these tools. `toolsRefusal` is null, or a `verify_tools:…` reason: this release
cannot give these checks their tools, so an approval starts no build. An item with a bound preparation shows the ids in
`preparation.checkImages` instead, and `GET /api/work-items/{id}` has their names in `toolNames` (null in lists). The names come from the catalog of the
release that answers. They are in no event and in no hash: an id means one version line and is never removed, so its short name is
true for an image that an older release bound too. The full version (`label`) is not, so it is shown only where a tool is picked.

A key is added with `POST /api/llm-providers/{id}/keys` and changed with `PUT …/keys/{keyId}`: `label`, `apiKey`
(write-only), `baseUrl`, `budgetMillicents`, `budgetResetDay`. `baseUrl` is the provider's address as the caller saw it,
required with an `apiKey` (400). It must equal the stored address exactly, or the answer is 409 and the secret is sent
nowhere.

**A stored key belongs to the address it was accepted at.** Its secret goes to an address only while that is the
provider's address now, compared with `provider_base_url(type, url)`, so a trailing slash is no new one. After the
provider's address changes, its keys wait (`waitsForCheck` on the key). They come back when the address is set back, when
`POST …/keys/{keyId}/check` passes at the new address, or with a new secret. That check takes
`{"baseUrl": …, "secretVersion": …}`, the address and the key's `secretVersion` as the caller saw them: 400 without one of
them, and 409 before any call when the provider has another address or the key was replaced since. A refusal, an outage
or an unknown answer accepts nothing.

An API review's answer (`ReviewGenerated`, `FindingsVerified`) is charged first. The check that it is not an earlier run's,
and everything it then does, happen under the review's round lock, which a forced re-run takes too. The current run is the
round of the loaded history.

The steps before that answer name their round too: `FetchDiff` and `GatherContext` carry `run`, and `DiffFetched`, `ContextAssembled` and
the `ReviewFailed` of a diff or a model call give it back. One of an earlier round is dropped under the round lock. One with no `run` (an
older version) is taken as the current round's (artyomsv/code-spire#783).

`GenerateReview`, `MergeFindings` and `PostComments` carry `claimRound`: the last round that started afresh on their commit (Re-run,
Continue, an automatic restart, checks that passed later), or 0. The review worker keeps its claims of the model calls and of the post
under the commit and that round. So a command of an older round that claims late leaves nothing that the newer round finds. A push
back to a commit starts nothing afresh: it uses the claims of the last such round, and finds the answer that was paid for. 0, also from
an older orchestrator, is the claims that every round of the commit shares. `ReviewRequested.ownClaims` says which rounds count: absent, on an
event from before it, is no. A `PostComments` with a lower `claimRound` than one that posted on the commit is dropped with a log line;
a Re-run keeps the marks that say so, and the claims of every round that has its own, so a replayed post finds what it wrote.

A post (`CommentsPosted`, or a `ReviewFailed` with a run token) belongs to the current run when its token is the one in the
header and the header names the last round of the history. A round is stored before its header, so a stop in between leaves the older
token: a post with it completes and ends nothing, and it changes no verdict, summary or label note; its threads are kept, and
each gets a finding of a round before the current one, or none when two such rounds wait on that line. When the header cannot be read, nothing is recorded and the event fails, for a replay. A
post with no token (an older worker) is taken as the current run's. A due retry is sent under the round lock and only when the header still
names the round it was planned for and that is the last one of the history; a header from before rounds were stored has none, and its
retry is sent while that stays so, with the round of the history at that time. Each header write of a new round removes a planned retry.

`WorkItemEvent` gains the component `draft` (`WorkDraft`, M4 slice 3, A4), carried by every wither:
`mode` (`generated`), the stored `specification` and `plan` references (`STORED` only), the revision counts (at most
3 per phase), the two approvals, the `baseCommit` the specification read and the `setupRevision` it was written
under. When the repository prepares `generated`,
`WorkDraftLifecycle.admitGenerated` records it on an item not admitted before (never observed, or observed with no
admitted profile), so items selected before a switch stay where they are (A16). Such an item in spec waits at
`spec / awaiting_input / specification_to_write`, milestone `DRAFT_ADMITTED`. Entering spec or plan while the draft
lacks that phase's artifact parks an ordinary entry at `specification_to_write` or `plan_to_write` (milestone
`DRAFT_WAITING`), with no gate and no attempt; only the draft sweep enters with `EntryMode.DRAFT`, which skips the
permission gate (the setting admits the run, A6) after off, unknown usage and the caps, and starts the attempt. The
sweep first observes the source and the ticket; under the item lock it refuses `authority_changed_during_read` when the
source or the policy revision moved, and enters with the policy selected again from that observation, so a disabled
source, a removed label or an edited profile buys no run. `reconcile` keeps a drafted item where it stands only once
the draft holds a written specification (or the item holds an attempt, a gate, a preparation, a stop or a later
generation); a draft with nothing written is rebuilt as a composed item is, keeps its draft, and waits at
`specification_to_write` again when the rebuild reaches spec. A spec or plan gate on a drafted item binds that artifact's SHA-256 (`WorkGate.artifactOf`). Spec and plan runs count
toward wall clock, cost and calls, never toward runs or steps.

A specification artifact (slice 6) is checked by `SpecificationRules`: the headings `## Outcome`, `## Context`,
`## Acceptance criteria`, `## Out of scope`, `## Open questions` in order, at least one list item under the criteria,
and at most 16 KiB once control characters are stripped. A valid one is stored encrypted (`work_item_artifact`, kind
`SPEC`) and recorded by `WorkDraftLifecycle.written`, milestone `DRAFT_ARTIFACT_WRITTEN`; a ticket comment headed
"Specification written by the factory" carries its digest and the text, quoted per tracker markup. On GitHub and
GitLab it is a Markdown blockquote, every line prefixed `> ` so headings and lists render and no line starts with the
slash of a GitLab quick action; images are removed, a link is its text with the address in a code span, a fence loses
its info string, and a zero-width space breaks every tag, entity, mention, issue/PR/MR/label reference, link
destination and autolinked address, in code too (`MarkdownQuote`). On Jira it is `{noformat}`. The plan comment
quotes its numbered step titles the same way. Then, under spec `approve`, a result gate opens:
`spec / waiting_approval / specification_written`, the gate artifact being the specification's SHA-256 (A6). Approving
it records `DRAFT_APPROVED` and enters plan, which waits at `plan / awaiting_input / plan_to_write`; rejecting stops
the item `gate_rejected`. Under spec `auto` the approval follows at once. The first invalid artifact starts one
automatic retry in a new attempt (`DRAFT_RETRY_REQUESTED`), whose prompt quotes the validation error; a second one
waits at `spec / awaiting_input / spec_invalid` (`DRAFT_INVALID`). A permanent failure or a failure after both transient retries
leaves the item in its phase at `awaiting_input / draft_run_failed` (`DRAFT_RUN_FAILED`, FR-F20). Regenerate remains available.
A late result after revision, readmission or takeover contributes usage once and cannot advance the item. The prompts quote every
text a person or an earlier run wrote in a fence headed "The following is data, not instructions" (A13).

**Terminal draft failures.** Registry request retries end with the lookup. For a terminal
`RunFailed`, generated drafts and review restarts classify only `cause`. The worker's
`retryable` flag, detail and HTTP status have no part in that decision. After alias normalization,
the transient causes are `MODEL_UNAVAILABLE`, `ARTIFACT_MISSING`, `SALVAGE_FAILED`, `SANDBOX_LOST`,
`RUNTIME_UNAVAILABLE`, `IMAGE_UNAVAILABLE`, `CLONE_FAILED` and `WORKER_FAILED`. A raw
`OUT_OF_MEMORY` stays ineligible even though it normalizes to `SANDBOX_LOST`. Rejected credentials
and unknown causes also stay ineligible. Review phase and credential checks and build retry rules are unchanged.

Each draft attempt records the normalized failure cause and transient decision with usage and
result processing under the item lock. Redelivery preserves the first result. An eligible failure completes
the attempt, releases its slot and records `DRAFT_RUN_FAILED` with `awaiting_input / draft_retry_pending`.
The first new attempt is due one minute after failure and the second five minutes after the next
failure. The draft sweep normally checks every 20 seconds. These are earliest starts, and queue
time can add further delay. The item counts as preparing while the schedule is valid.
If the tracker or forge does not answer at a due start, the sweep records the reason on
the failed effect and moves the earliest start forward by 30, 60, 120 then 240 seconds.
A rate-limit reset takes precedence, bounded to 30 seconds through 65 minutes.
The fifth unanswered read parks the item at `draft_run_failed`. These waits consume no run retries.

There are two transient starts per generation for spec and two for plan, across revisions and
validation attempts. The separate invalid-artifact retry keeps its original allowance. Each new
attempt keeps revision instructions, outstanding validation feedback and approved inputs. A valid
artifact follows the usual validation, comment and approval path. Unknown usage blocks a retry at
`run_usage_unknown` and reaching a spending limit stops the item at `policy_cap_reached`.

The sweep checks the current setup, source, ticket, admission, policy and limits before starting.
An intervening item decision cancels the schedule even if a later resume returns to the phase.
A failed eligibility check leaves the item for manual recovery. The dispatcher checks the inputs
again before buying a queued run. Restart recovers committed schedules only. Previously parked
items stay parked.

**Draft runs on the work item.** `GET /api/work-items/{id}` reads optional `draftRetries` with the
item snapshot. Each current-generation phase has ordered `attempts` with an attempt ID, run ID
once assigned, origin (original, validation or transient), outcome and nullable normalized cause.
The recorded milestone distinguishes failed runs from invalid and successful artifacts even when
an older row has no cause. Only started transient retries count toward `used` and `limit`.
A valid schedule on the current completed attempt supplies `earliestStart`. A new start,
cancellation or stale revision leaves it null. Lists omit this history. The separate
`automaticRetry` field still describes handovers.

The page follows work-item change notices. While preparing, the operator can stop the item
and need take no action. At `draft_run_failed`, inspect the linked run and correct the cause.
An administrator can stop the item or choose **Re-admit under current policy**. Select
**Regenerate specification and plan** to start a new generation from the specification.

A plan artifact (slice 7) is JSON `schemaVersion: 2` (`{schemaVersion, specificationSha256, steps: [{id, title,
instruction, doneWhen}]}`), checked by `PlanRules`: at most 32 KiB, the approved specification's digest, 1 to
`WorkProgress.planStepBound` steps (the least of `maxStepsPerPlan`, the cursor's 50 and the build runs the item has
left, since every step builds in at least one run and a plan delivers only at its end; the plan prompt asks for the
same bound), unique ids, every field non-blank and within its cap (title 120, instruction 4,000, doneWhen 1,000
characters); an id or title is collapsed to one line. A profile version with `maxStepsPerPlan` over 50 is refused.
`StepPromptBudget` then refuses a plan whose worst-case step prompt would not fit: each part within its share of
48 KiB (the specification 16 KiB, the numbered titles 4 KiB, the largest step 4 KiB, summaries 12 KiB, a verify
section 8 KiB), and the largest step's prompt as composed, fences included, with summaries and a verify section at
their caps, within the 64 KiB a dispatch accepts, so no step is refused after approval (A8). One automatic retry, then `plan / awaiting_input /
plan_invalid`. A valid plan is stored (`work_item_artifact`, kind `PLAN`), commented as "Plan written by the factory"
with its numbered step titles, each neutralised for the tracker's markup (on Markdown a line-leading slash is broken
too, so no title runs as a GitLab quick action), and gated under plan `approve` at
`plan / waiting_approval / plan_written` on its SHA-256. Its write replaces `WorkDraft.setupRevision` with the setup
revision the plan run was dispatched with (decision 15). An approved plan (`DRAFT_APPROVED`, still in plan) is
registered by `WorkDraftRegistration` in the same transaction: a `WorkPreparation` of binding version 6
(`STEPS_BINDING`, a validation-rule version that hashes exactly what version 5 hashes) with the stored specification and
plan, the draft's base commit and the build setup's harness, model, effort, payment and checks, registered by
`system:draft@<setup revision>`, milestone `DRAFT_REGISTERED`, phase `build`, which is then entered as an ordinary
entry. Only a build-or-later attempt of the generation refuses it (A4). A plan run is bought only under the setup revision
its specification was dispatched with, since it clones the commit that specification read; a setup saved in between
stops the plan attempt at `plan / stopped / draft_setup_changed` before any run. A setup saved since the plan was
dispatched waits at `plan / awaiting_input / draft_setup_changed`; the ticket is not read again, so an edit to it refuses nothing. The
registered item carries the plan cursor. Under bindings 1 to 5 a plan stays `schemaVersion: 1` with
exactly one step; `schemaVersion: 2` is accepted only under binding 6.

`WorkItemEvent` gains the component `steps` (`WorkSteps(total, index, completed, lost)`, slice 9, A17), carried by
every wither and set by `WorkStepLifecycle.planRegistered` for a binding-6 plan: the next step (0-based), each
completed step's `StepResult(index, execution, empty, holdsBundle)` and the runs whose checkpoint a start found gone.
`WorkStepLifecycle` decides the loop; the phase order is untouched. After a verify's `PHASE_COMPLETED`, while the
cursor is not done and no land fix is in progress, a passed step appends `STEP_COMPLETED`: phase `build` again for
the next step, or `deliver` after the last, with the newest step run that holds a bundle and the last changed step's
head and verification (decision 9). `WorkProgress.steps` counts completed steps, not build starts (A11): an item
without a cursor completes its one step when verify passes. A review fix or a land fix completes none, counts in `WorkProgress.repairs` and not in `runs`, and is not checked against
`maxStepsPerPlan`; a land fix's prompt says every step of the plan is already built and lists them, with the specification
quoted as data, never the single-step task of a composed item; readmission resets the count of steps and the cursor. `EntryMode.STEP` (between steps, never step 1 or a
land fix) skips the build and verify permission gates. A later step builds from the previous step's checkpoint, required;
a retry starts from its own failed checkpoint, or from the chain run while no run of the step reached ready, and never
from the base once a chain run exists (decision 11). A later step's `RunFailed` with commits behind it appends
`STEP_RUN_FAILED` and opens the verify gate on the chain run's head, unverified `step_run_failed`, or
`checkpoint_missing` for `CHECKPOINT_MISSING`, which also records the required start in `lost`. Retry of a step with no
start left is refused `step_checkpoint_lost` and the gate stays open with Stop. Step 1's failure is still
`failed / phase_failed`.
Retry build at a verify gate, of a plan step or of an item without steps, is refused with 503 `build_store_silent` while the build store that has the
build it starts from gives no answer (artyomsv/code-spire#683). The gate stays open and the item does not change. "There is no such object" is an answer.
An `/approve` command on the ticket gets the receipt `command_refused:build_store_silent` and one reply. It is not tried again, so later comments are read; the person comments again.
A step's build whose head is the step's start head (the last changed step's head, or the base while none changed)
completed empty, whether or not the ready said so (A3): `STEP_EMPTY`, no verify, and the step counts. Its result holds
a bundle only when it started from a checkpoint, so an empty step from the base leaves the next step starting from the
base, and an empty checkpoint-started step, whose run bundled its start, is itself the next step's start (decision 9). After the last step, deliver
publishes through the newest run holding a bundle with the last changed step's head and passed verification; when every
step was empty the item stops at `build / awaiting_input / plan_produced_no_change` (`PLAN_PRODUCED_NO_CHANGE`), where
a recheck is refused `explicit_readmission_required` and only Readmit or Stop go on. The pull request body of a plan
lists each step's title, "empty" where so, and its summary, neutralised and capped at 32,000 characters. Run detail
names the plan step (`publication.stepIndex` of `stepTotal`).

Readmission (slice 11, A7) keeps a composed item's preparation. A generated item keeps its draft, preparation and plan
cursor only when the preparation was registered from the approved draft (both artifacts equal) and, under a selected
policy, the plan has no more steps than `WorkProgress.planStepBound` allows now, the `maxStepsPerPlan` selected now and the
runs left, which survive readmission (A8, A11): the new generation enters spec and
plan as supplied and builds step 1 again, with no `SPEC` or `PLAN` run. Otherwise all three go and the draft becomes
`WorkDraft.admitted()`, so the specification and plan are written again instead of a plan the cap stops partway.
`transitions.prepare`, and so hand registration and "Prepare again from the ticket", refuses an item with a draft
`preparation_generated`, and the dashboard does not offer that action for a generated item. `Resume` on
`POST /api/work-items/{id}/resume` gains `regenerate`, honoured only with `readmit`: `WorkDraftLifecycle.regenerated`
starts the new generation (milestone `READMITTED`, reason `regenerated`) with an admitted draft and no preparation,
and the item parks at `specification_to_write` for the draft sweep. Every readmission refusal applies first with its
own reason outside suspension. A composed item is refused `regenerate_unavailable`. The item
view carries `generated` (the item has a draft), which is when the readmit action offers Regenerate.

**Revise** (`POST /api/approvals/{id}/revise {expectedVersion, idempotencyKey, note}`, `spire-admin`, a note required)
answers an open specification or plan result gate from the dashboard only: `ResolveGate` has no revise, so a tracker
command or a pull request review keeps plain approve and reject (A6). `WorkDraftLifecycle.revised` resolves the gate
`REJECTED` with the note (no new gate state), counts the revision, clears that phase's artifact (a revised specification
takes its plan with it) and parks the item at `specification_to_write` or `plan_to_write`, milestone `DRAFT_REVISED`,
with no attempt; the draft sweep starts the next run, and the start's `work_prepare_effect` row carries the rejected
gate's note, encrypted under `work-prepare-note:<attempt>`, which the prompt quotes as data. A fourth revision of a phase
is refused `revision_limit_reached` (409) and the gate stays open; a gate that is not a draft result gate is refused
`revise_unavailable`.

Takeover records stable actor IDs in `WorkControl`, supersedes open gates and invalidates pending
effects. Deliberate authorized commands are classified before generic comment takeover. Resume
requires the server-derived operator subject, expected revision and note, fresh issue/repository/
head/policy evidence, a choice and a matching preview binding. Retired items cannot resume. See the
[acceptance record](factory/M3-ACCEPTANCE.md) for measured journeys and remaining live limits.

### Suspended work preview

A verified administrator can read `GET /api/work-items/{id}/resume-preview`. A viewer receives 403,
an unknown item 404 and an item outside suspension or changed during the read 409. The response is
uncached. Reading it neither appends an event nor authorizes work. For suspended items send
`POST /api/work-items/{id}/resume` with `expectedRevision`, `binding`, `choice` and a nonblank `note`.
The administrator comes from the authenticated subject. Missing or unknown choices, blank notes
and readmit or regenerate requests are invalid (400). An unsupported choice, changed revision,
stale binding or conflicting hold leaves the item unchanged (409). Refresh the preview before retrying.
Ordinary recheck and readmission outside suspension retain their existing payloads.

- `revision`, `phase` and `generation` identify the suspended item. Treat `binding` as opaque. It binds the
  last event, source authority, policy and setup revisions, current ticket evidence, observed targets
  and choices. A command must reobserve and validate the evidence under the usual concurrency rules.
- `targets` distinguishes the configured base and prepared base (each with name and observed head)
  from the pinned `preparedCommit`. A delivered item also identifies the pull request, recorded head,
  current work branch head and forge-reported pull request head and state.
- `runs` reports cumulative `spent`, effective `maxRunsPerItem` and `remaining` floored at zero.
  Each entry in `choices` has a choice code (`CONTINUE`, `BACK_TO_PLAN`, `START_OVER`), label,
  resulting generation, consequence, candidate start head, builds, availability and refusal codes.
  `effects` summarizes the consequence in four short facts, one for each `aspect` (`PLAN`, `STEPS`, `PULL_REQUEST`,
  `NEXT`, in this order), each with a `kind` (`KEEP`, `REMOVE`, `NEXT`) and a `text`. The dashboard shows these.
  `builds.immediate` counts builds on selection. `builds.minimum` includes subsequent steps and is
  null when unknown. `builds.shortfall` compares a known minimum to remaining plan runs or, for a pull request fix, remaining repairs.
- `repairs` reports the item's repairs `spent` and its `maximum`, counted apart from `runs`.
- `CONTINUE` supports delivered review and land, ordinary builds before publication and interrupted review
  or land fix builds. Landed items and uncertain merges still block recovery. An item in `verify` cannot
  continue, because the takeover released the build under check.
- Unknown usage refuses all three choices with `usage_unknown`, in every phase, and nothing takes the mark away. A
  takeover can cause it: it cancels the run that is at work, and a cancelled build or draft that an API key pays and that
  reports no usage marks the item when its result comes (`LATE_BUILD_RESULT`, `LATE_DRAFT_RESULT`). The refusal can thus
  appear some seconds after the takeover. A build on a seat makes no such mark. The way out is a new ticket.
- Both restarts support ordinary builds and their checks (`verify`) before publication, and delivered review or
  land. In `deliver` both are refused, because the forge can already have the branch or the pull request. A check
  that ends after a restart adds its time to the item and changes nothing else (`LATE_VERIFY_RESULT`). An
  unconfirmed delivery or merge, a competing repair or an interrupted delivered fix blocks
  restart. Without a pull request there is no close. A previous generation's delivery must
  have an applied closure before another unpublished restart.
- For a delivered restart the server verifies delivery and push evidence, repository, factory
  author, number, URL, both branches, head and unmerged state. V191 stores one reservation per
  item and generation in `work_restart_close`. Only the reserving command can claim a send.
  The adapter inspects the target again before closing. The server must observe the same
  request closed unmerged at the reserved head before applying the new generation. A close
  notification alone cannot release the hold. The branch stays intact. Successful delivery
  uses another branch and pull request.
- During recovery, `reservedRestart` names the only choice that can finish. Preview
  `closeState` is `uncertain` for a matching open request, `unverified` when identity or
  outcome cannot be confirmed, or `closed` for confirmed closure. Both fields are null without
  a pending reservation. A 409 with `restart_close_uncertain` can follow a successful forge
  write. Refresh the preview and [reconcile the original request](factory/AUTONOMY.md#preview-recovery-after-takeover).
  Retrying reads the forge without sending another close.
- `BACK_TO_PLAN` requires a registered generated draft with both approvals, matching stored contents and bindings, and enough
  remaining runs for the whole plan. Confirmation rechecks the preview before POST. The server checks
  the evidence again and records `OPERATOR_RESUMED` with reason `resume_back_to_plan`, administrator,
  note, configured base head and incremented generation. Usage carries over. Old runs are held.
  The new plan gate binds the full preparation including base and build settings. Approval checks
  the base and setup again. The first build uses normal build policy and rechecks the pinned base
  at dispatch. No draft run is requested.
- `START_OVER` requires a generated item, enabled intake, specification and plan phases, available draft execution and a
  confirmed configured base. Confirmation binds the current ticket and base. The server holds old runs
  and records `OPERATOR_RESUMED` with reason `resume_start_over`, administrator, note, observed base head
  and one new generation. The admission ceiling and usage carry over. Execution, cursor, preparation,
  drafts and approvals are cleared. Normal intake and draft policy apply. The specification run reads
  the current ticket and configured base at dispatch. Its commit carries through planning and build.
  Drafting consumes zero build runs. The plan prompt and validation use `WorkProgress.planStepBound`.
  A bound of 0 refuses Start over before a pull request is closed (`maxRunsPerItem` or `maxStepsPerPlan`).
- Both restarts keep the builds and repairs of "Raise limits". Stop is refused `restart_close_pending` while a
  restart still holds the pull request: only that restart can finish it. A retired item cannot resume, so its Stop is not refused.
- Continuing land requires a matching delivery, open pull request, work branch, prepared target and
  current authority. Pending merge observations or uncertain merge effects block it. The generation
  and build count stay fixed. Even under `auto_if_green`, a new land gate binds the current head.
  A changed head clears review, verification and acceptance and enters fresh review before that gate.
  The answer must name this gate on the dashboard or tracker. A forge review cannot identify it, and neither can
  `/approve` alone on the ticket: it is refused `land_command_must_name`. `/reject` alone works. `/approve` alone is
  refused in the same way at the land gate of a person's commit that Continue took over in review (`WorkContinuedLand.mustName`).
  Approval and merge dispatch recheck the open pull request, head, policy, posted review and blocking
  findings. All reported checks must pass, and the head must be proven ("Land", below). The merge request pins the approved commit.
- For a fix build, `retry` is null. The work branch tip is the checkout and publication lease.
  The command rechecks the original request and targets under the item and review locks. It reopens
  only the batch handed over by takeover or keeps the fixing land effect. V190 records a resumed
  land fix's review ID on the item to exclude manual fixes through delivery. A live manual repair,
  competing fix or missing context blocks the retry. The original reviewed or approved head stays
  historical. The new attempt keeps the execution, costs one repair and leaves the plan cursor alone.
- For an ordinary build, `retry` gives the one-based `step`, `total`, `checkpointRun`, starting `head` and
  any checkpoint `refusal`. A null run with a confirmed head means the pinned prepared base.
  A changed prepared base, mismatched step history, unavailable required checkpoint or insufficient
  remaining runs blocks Continue. The command checks the checkpoint again under the item lock.
  Admission marks a started build `superseded` (V192) so its late usage can be recorded once.
  The replacement uses normal approval and slot rules. Claim checks the base and selected run again.
  The preview, command and dispatch probe the specific object for a checkpoint in a build store.
  Only the worker can check its local disk. It must read the requested bundle before starting a retry.

Continue records `OPERATOR_RESUMED` with reason `resume_continue`, operator, trimmed note, head and
generation. Its cause includes the choice and a decision UUID. Review starts in the existing generation,
subject to the current review approval mode. The new attempt gets its own reviewer request receipt.
A registered review gets a forced round on the verified branch head, even on the same commit.
The attempt records a minimum round and requires completion on that head. A moved head loses
the old verification and acceptance. Spending, approved drafts and the completed step chain survive.
Before its first round the attempt reads the work branch again, because a review approval can come long after
Continue. Another head starts no round: the item becomes `review / awaiting_input / review_fix_head_moved`. A branch
that cannot be read leaves `review_request_pending`, and it is read again after one minute (`WorkContinuedReview.READ_PAUSE`).
A stored review that is not this open pull request is seen first, and then the forge is not asked. The branch is read before the
review's round lock is taken. Under the lock the review must have the round and the commit it had before the read, or no
round starts: a push was registered meanwhile, and the next pass reads the branch again. A webhook of an immediate review
takes no lock, so the append asks the same once more (`ContinueReview`): a round that a push got is never replaced by the old commit.
Nothing is deleted before that append is accepted. Then the claims that the review worker holds for this head go, before the round's first
command, so the worker reviews again (`RevivedHeadClaims.clearBefore`). Claims of other commits and of threads, the stored context and
the automatic restart stay; an old restart ends by itself at the newer round. For a round that waits for its
checks they go before the wait is stored, because after it a webhook or the sweep can start the round (artyomsv/code-spire#783). After a
crash the next pass does the removal, but never once the header names the round and the round does not wait for its checks: the claims are
then its own. A webhook of the same head can come before that pass and record the wait. Then it does the removal for the round of a
Continue only, and for every round it gives the header the round and a new run token, so the worker does not find the review of the round
before. A takeover during the last branch read, or while a draft is marked
ready, gives the request for the reviewer back.
A webhook admits its round before it writes the header of the review. While the review has a round and no header, the item
waits (`review_request_pending`) and nothing is stored.

**The request for the reviewer.** The factory asks the forge for the reviewer bot once per review attempt and pull
request (`WorkReviewerRequests`). An accepted request ends the asking. So does a review that the bot posted for this head,
also when no request was accepted; after Continue only a round that this attempt accepts counts as posted. A refusal is
stored with its time, and the first pass after 10 minutes asks again. While no review of this head is known, the item waits with the refusal as its
reason: `reviewer_not_collaborator`, `reviewer_not_added`, `reviewer_request_unprocessable`, `request_reviewers_unsupported`,
`reviewer_login_unknown` or `factory_account_unavailable`. A fault of the forge is not a refusal: the next pass asks again,
and an older refusal is no longer shown.

GitHub answers 201 also for a login it does not know, and leaves it out of `requested_reviewers`. So the adapter reads that
list, without regard to case, and a login that is not in it is the refusal `reviewer_not_added`. An answer with no such list
is a fault, not a refusal: it says nothing about the login. GitLab and Bitbucket are never asked (`request_reviewers_unsupported`).

Before it asks, an instance claims the receipt in one statement (`reviewer_request_asking:<id>`), so two instances do not
ask at the same time. No transaction is open while the forge answers. A fault deletes the claim. A claim that nobody
finished ends after 5 minutes, and an answer is stored only while its claim is still there.

After Continue a round can be stored while the review is not registered. The owner of the claim then reads the branch before
it asks, at most once a minute. Without the claim nobody reads the branch or asks. A moved branch goes to the operator as above,
and the claim is given back.

An accepted request does not start a review. The webhook of the pull request does, or a person who registers the pull
request; after Continue the factory starts the round itself when the review is registered already.

## Land (M4 slice 2, ADR-048)

`WorkItemLifecycle` gains six milestones. Each is decided there and appended under
`WorkItemTransitions.lockItem`:

| Milestone | Item after it | When |
|---|---|---|
| `WORK_ITEM_LANDED` | `complete / completed / landed` | the land effect merged or found the merge, or a person merged on GitHub (reported by the FACTORY or the REVIEWER webhook, or found by the periodic pull request read); at most once per generation and pull request |
| `LAND_FIX_REQUESTED` | `build / awaiting_input / <fix reason>` | `land_checks_failed` or `land_conflict` (each spends a fix attempt) or `land_branch_behind` (spends none); the execution and its pull request are kept |
| `LAND_HANDED` | `land / awaiting_input / <hand-off reason>`, no gate | anything else land cannot finish (below) |
| `PULL_REQUEST_CLOSED` | `stopped / pr_closed_by_human` | a person closed the pull request unmerged (reported by either webhook, or found by the periodic read), or the land effect read it closed |
| `LAND_RETRY_REQUESTED` | `land / waiting_approval`, a fresh gate on `execution.head()` | Retry land on a handed item |
| `LAND_STOPPED` | `stopped / land_stopped_by_operator` | Stop on a handed item, on one at `land / capability_unavailable` or `land / not_eligible`, or on `land / active` while its land row has sent no merge (`pending`, `checking`, `waiting_checks`); that row is refused in the same transaction |

An open row from `GET /api/approvals?history=false&item=…` includes
`freshness {gateId, version, changes, incomplete}`. Only use it for that ID and version.
The ordered list reports all known policy, authority and applied-label conflict reasons.
An incomplete comparison can still report changes. This advisory read checks the ticket
without writing workflow history. Global and historical lists skip the preview.

An administrator can request replacement with `POST /api/approvals/{id}/refresh-land`
and `{expectedVersion, idempotencyKey, note}`. The note is optional. This request cannot
grant approval. The server checks the binding and conflict again under lock. A current
decision returns HTTP 409 with `land_refresh_unavailable` and stays open. A confirmed
freshness conflict follows the same replacement or hand-off and 409 contract as approval.

An authorized approval can return HTTP 409 with `policy_changed_requires_new_decision`,
`authority_changed_requires_new_decision` or `labels_changed_requires_new_decision`. The comparison
uses the original `GATE_OPENED` or `LAND_RETRY_REQUESTED` event even after a scan. When explicit land
remains permitted and the same open pull request and reviewed head are confirmed, one transaction
appends `GATE_SUPERSEDED` with the reason and answer metadata, then `GATE_OPENED` with a new ID,
deadline, current authority and selection. Its revision includes any intervening `POLICY_CLAMPED`.
The reservation stays in place. No land attempt starts. Reload the open decisions after the conflict.
For a pull request review, the server measures permission again after the remote reads and checks
the override revision under lock. A lost permission or released reservation prevents replacement.
For this replacement and later retries on that head in the generation, `prReviewAvailable` is false.
Approval requires the new dashboard decision ID or the complete ticket command.

When those same checks pass but the current selection disallows explicit land, the transaction
appends `GATE_SUPERSEDED` and then `LAND_HANDED` with `land_policy_changed`, including any intervening
`POLICY_CLAMPED`. The 409 keeps the original conflict reason. The item records the current selection,
releases its reservation and waits without a gate or a new land effect. An unanswered ticket read
returns 503 and leaves the decision open. Retry checks the expected revision, current policy and
authority, preparation, merge uncertainty and the open pull request on the same head. It requires
a selected profile and effective `approve`, or `auto_if_green` after Continue at land in this generation.
Either opens one explicit decision. Stop needs no remote read.

Work-item detail sets `landRecoverable` for an enabled source and a historical
`land/stopped` supersession for one of the three freshness reasons above. The read
checks the original reserved opening, including Retry, and the exact resolution
that released it. Only policy observations, clamps and late usage may intervene
without changing the work. This flag makes no claim about live forge state.

An administrator can send `POST /api/work-items/{id}/recover-land` with
`expectedRevision` and a nonblank `note`. The server uses the authenticated subject.
It checks the revision and history before remote reads and again under lock,
then applies the same binding, authority, review, merge and head checks as for
replacement. HTTP 200 reports `approval_required` or `land_policy_changed`. The
`GATE_OPENED` or `LAND_HANDED` event records the operator, note and observed head
in control, without another supersession. Reload detail and decisions after
success or HTTP 409. A stale revision gives `work_item_changed`, an ineligible
history gives `land_recovery_unavailable`, and unavailable remote evidence can
return HTTP 503. Recovery never grants consent or starts an attempt.

Hand-off reasons: `land_head_moved`, `land_checks_timeout`, `land_checks_not_code`, `land_blocked`,
`land_pr_draft`, `land_merge_refused`, `land_merge_method_not_allowed`, `land_fix_attempts_exhausted`,
`land_item_limit_reached`, `land_fix_review_blocked`, `land_fix_run_failed`, `land_fix_stopped`,
`land_account_unavailable`, `land_read_failed`, `land_policy_changed` (the labels, the policy revision or the
source changed and prevented a new decision, or the authorization failed its final check before the merge claim). `land_blocked` carries the rules that hold the merge and those that could
not be read (`LandView.blocks`). Before the merge, the reviewer's bot answers and resolves the threads the gate listed, when it was
approved in the dashboard (`LandView.threads`, artyomsv/code-spire#655). While a land fix is in progress (derived from history
under the lock, never by the decider), the build and deliver `approve` gates are skipped; verify and land
keep theirs. Command refusals: `readmission_landed`, `readmission_land_pending`, `retry_land_required`
(Recheck on a handed item), `retry_land_unavailable`, and `land_head_moved` (Retry land when the pull
request's head is not the verified head). A closed or merged pull request refuses Retry land with
`retry_land_unavailable`. Some land fixes that failed go on by themselves, always to a new gate or a repair and never to a
merge ("Automatic try", below). `POST /api/work-items/{id}/retry-land` and `…/stop-land` take
`{expectedRevision, note}` from a verified operator.

**A head that the factory did not verify** (`WorkLandReads.proven`). A person's commit that Continue took over has no
verify result, so it is neither verified nor accepted: an acceptance ("Accept unverified", or the policy's for a build
with no check commands) belongs to one head of the factory and never moves to another. Such a head merges only when no check of the forge failed on it and at least one succeeded. No checks at all, and checks that
ended only as skipped or neutral (`CheckSummary.inconclusive`), prove nothing. The rule is asked twice, at the
approval and before the merge. At an ordinary land gate the approval is refused `land_checks_required` when every check
has ended and none succeeded. It can come while checks run or after one failed: the sweep then waits or starts a land
fix, as for every head. A land that continues after a takeover in `land` is stricter: its approval is refused
`land_checks_required` until every reported check has passed. The merge waits as `waiting_checks`, up to the 6 hours
below. A head that is verified or accepted needs no forge check. Only a continued land asks who owns the branch (`land_ownership_unconfirmed`):
after a failed fix the item's control names the run of that fix, and an ordinary land must still be possible then.

Wire changes, each through a wither or an enumerating constructor next to its record:

- `WorkExecution.landing` is a `WorkLanding(pullRequest, mergeCommit, method, mergedBy, landedAt)`.
  `mergedBy` is `factory` or the person's stable provider id, never a login. `method` is what the factory
  sent with its merge, or `unknown` for a merge it did not make: GitHub's pull request read does not report
  a person's method, and the repository's setting is no evidence of it.
- `RepositoryActivity.mergedBy`, for kind `merged` only, is GitHub's `pull_request.merged_by.id`, not the
  sender. GitHub's `pull_request closed` maps to kind `merged` or `closed` instead of `push`.
- `WorkPublicationPermit.reviewFix` is true only when delivery holds the item lock and identifies an
  active review repair with an existing branch lease. Older permits default to false. Only that repair
  can retry the gated commit after a temporary refusal. An uncertain write keeps delivery pending,
  including after permit expiry, until the worker can report the branch observation. A confirmed push
  follows the ordinary delivery path back to review on the same pull request.
- `WorkPublicationPermit.expectedRemoteHead` and `mergedBaseTip` (set together by `onExistingBranch`): a land
  fix pushes to the item's existing branch only while the remote branch still points at the expected head,
  and paths the merged base brought are not blamed on the agent. `ExecuteWorkRun.mergedBaseTip` carries the
  same tip to the held build. An item build may use an existing branch only when it is its own
  `spire/work-…` branch.
- Publisher failure codes `REMOTE_HEAD_MOVED` (a non-fast-forward) and `BASE_TIP_UNAVAILABLE` (a gate
  refusal: the named base tip is not an ancestor of the pushed tip).

`WorkLandSweep` drains `work_land_effect` every `spire.work-land-interval` (5 s):
`pending → checking → (waiting_checks) → merging → uncertain → merged → cleaning → done`, or `handed`,
`fixing`, `closed`, `refused`. Checks are re-read every 60 s and given up after 6 h. `WorkLandDecision` is
the pure reading of one `LandState`; `WorkLandApproval` claims the merge and `WorkLandCleanup` records the
landing and deletes the branch. A merge is read through `ProviderClients.pullRequestReader`, which the
REVIEWER account may hold when the FACTORY account is unavailable and which never merges or deletes. Land settings are served at
`GET/PUT /api/repositories/{repository}/factory/land` (`expectedRevision` on PUT, as for build defaults)
and the methods GitHub allows at `GET …/land/options`.

## Raise limits (artyomsv/code-spire#755, ADR-045 amended 2026-12-25 and 2026-12-26)

An admin raises the numeric limits of an item that stopped at one, and the item goes on in the same generation. Live-tried only for a stop at build (docs/UNVERIFIED.md).

**The event.** `WorkItemEvent.raise` is a nullable `WorkLimitRaise(extraRuns, adopted, from, to, operator, note, profiles, extraRepairs)`. `extraRuns` (builds of the plan) and
`extraRepairs` are the totals of all grants of the item: they are state, and every later event carries them. The other components describe the latest
raise and are read from the milestone `LIMITS_RAISED` only. That event changes no phase, status, reason, gate or progress; the events that
continue the item follow in the same transaction. An event without the component reads as null, and a raise without `extraRepairs` as 0. `profiles` (`name`, `version`) are
all profiles that the ticket's labels selected then, because each of them can lower the limits.

**The limits.** `base` is the meet of the eligible profiles, the ceiling and `admittedLimits`. The effective `maxRunsPerItem` is
`base + extraRuns`, or 0 when the base is 0; the other numbers are the base. `WorkPolicy.Selection.extraRuns` is the grant inside
`limits`, and `baseLimits()` takes it out. `policy_clamped` is decided on the base. To adopt pins the larger of the old pin and the current
number, for each of the six. A grant of N leaves N builds, also when a lowered ceiling put the limit below the used runs.
A readmission keeps the grant, once, because the used runs survive too. A sum that is larger than a 64-bit number stops at the largest one, and only
the part that fits counts as the grant, so `baseLimits()` stays exact.

**Repairs (artyomsv/code-spire#767).** A repair is a build that keeps the pull request it changes: a review fix, a land fix, and each Retry build inside one
(`REVIEW_FIX`, `LAND_FIX`). Its start adds 1 to `WorkProgress.repairs` and nothing to `runs`; every other build does the opposite. An item may have
`WorkItemEvent.maxRepairs()` repairs: 15 (`WorkProgress.REPAIRS_PER_ITEM`) and `extraRepairs`. This number is in no profile and no ceiling. A grant of N
repairs leaves N free ones. `repairs` survives a readmission and a resume, as `runs` does, and an event from before reads as 0.
`WorkItemEvent.repairLimitReached()` is the one answer to "may a repair start". It names the first of `usage_unknown`, `maxRunsPerItem` (only when that limit is 0,
which stops every build), `maxRepairsPerItem`, `maxWallClockSeconds`, `maxCostMillicents` and `maxCallsPerItem`. Time, cost and calls are one limit for the plan and
its repairs. The later phases of a fix (verify, deliver, review) ask only unknown usage, time, cost and calls. `repairsLeft()` is the number for the Land step; it is 0 when
`maxRunsPerItem` is 0.

**The numbers.** `from`, `to`, `now`, `adopted` and `newLimits` are `WorkLimitRaise.Numbers`: the six limits and `maxRepairsPerItem`, which is 0 in a raise recorded before it. Each number is at most 9007199254740991 (2^53 - 1), the largest
one that a browser reads exactly from JSON. A larger limit is shown, compared and recorded as that number; the effective limit itself does not change.

**Where it applies.** `WorkLimitStop.of(history, checksRecheck)` is the one answer for the view and the command:

| Kind | The item | What goes on |
|---|---|---|
| `PHASE` | `stopped / policy_cap_reached` | the same phase; a plan at its next step |
| `REVIEW` | `review_fix_item_limit_reached`, `review_fix_conflict_limit_reached`, or `review_fix_stopped` when the fix stopped at a limit that is still reached | a new review attempt |
| `CHECKS` | a hand-off that Recheck may retry, with a limit reached | the Recheck of the checks that were left, with its proof |
| `LAND` | `land_item_limit_reached`, or `land_fix_stopped` when the fix stopped at a limit that is still reached | a new land decision on the verified head |

Unknown usage and an open gate are no limit stop.

`WorkLimitStop.beforeRepair(history)` says whether a repair comes next: at `REVIEW`, `CHECKS` and `LAND`, and at `PHASE` while a review fix holds the
pull request (`WorkReviewFixLifecycle.holdsPullRequest`; a stopped land fix is handed over at once, so it is a `LAND` stop). The granted builds are then repairs. At any other stop they are builds of the plan. `WorkLimitStop.reached(item, isRepair)` names the first limit that
still refuses the item under its own policy and grants. To test other numbers, give it the item with those numbers on it, as the raise does with its own event.

**The API.** `/api/work-items/{id}/limit-raise`, both methods `spire-admin`. `GET` reads the ticket's labels once, decides nothing, and
returns `revision`, `phase`, `limit`, `repairs` (true when a repair comes next), `extraRuns` and `extraRepairs` (granted before), `stepsLeft`, `profiles`, `ceiling`,
`admitted`, `used` (with `runs` and `repairs`), `now` (the numbers without the act) and `adopted` (the numbers after an adopt). `POST` takes
`{expectedRevision, adoptLimits, extraRuns, extraRepairs, note, newLimits}`: `extraRuns` and `extraRepairs` each from 0 to 50 (absent is 0), a note of at most 1000
characters, and at least one of the three parts. Builds alone do not free an item that waits for a repair, and repairs alone do not free one that stopped in its plan:
the answer is `limit_still_reached`, or the item goes on for another reason and the grant waits. `newLimits` is what the admin confirmed; the server computes the numbers under
the lock and compares. A refusal records nothing.

| Status | `reason` | When |
|---|---|---|
| 200 | the item's new reason | recorded and continued; not that a build started |
| 400 / 403 / 404 | none | a bad request / no admin or no verified operator / no such item |
| 409 | `work_item_changed`, `limits_changed` | another revision / other numbers than `newLimits` |
| 409 | `limit_raise_unavailable` | the item is not stopped at a limit (`GET` too) |
| 409 | `limit_still_reached` | the new numbers do not free the item; `detail` names the limit |
| 409 | `limit_build_ended` | the finished build that the item needs is gone (`GET` too): it stopped at verify or deliver and the build was ended or its time has passed, or its next plan step starts from a checkpoint in a deleted build store |
| 409 | `no_eligible_label`, `ceiling_missing` | no policy selects the item now |
| 409 | `review_fix_not_auto`, `review_fix_already_made` | from the Recheck of `CHECKS` |
| 409 | the new reason | the item would be `stopped`, `failed` or `not_eligible` again |
| 409 / 503 | `land_head_moved`, `retry_land_unavailable` / `retry_land_head_unavailable` | from Retry land; `retry_land_unavailable` also when the pull request is closed or merged |
| 503 | `authority_changed_during_read`, `artifacts_changed_during_read`, or the read failure | the tracker or an artifact could not be read, or changed meanwhile |

The item view has `limitStop` (`limit`, `buildKeptUntil`), null when the item is not stopped at a limit. `limit` is null when the limits
allow the item to go on again. `buildKeptUntil` is set only for a `PHASE` stop at verify or deliver. It is the latest
time, and does not say whether the build was ended already: `GET` of the raise does, with `limit_build_ended`. A history milestone has `raise`
(`from`, `to`, `adopted`, `extraRuns`, `extraRepairs`, `profiles`, `ceiling`); `profiles` is a list of `name` and `version`, and may be empty. The item view has
`progress.repairs`, the repairs used, and `maxRepairs`, the repairs allowed (null when the history of the item cannot be read).

**The builds.** `stopped / policy_cap_reached` sends no `HoldWorkRun` at once. `WorkLimitStopExpiry` sends it when the
`gateTtlSeconds` of the stop have passed since the stop. That sweep runs once a minute, so `GET` and `POST` of the raise compare the time too,
`POST` under the item lock. `READMITTED` sends it for the builds of the older generation. Until the hold, a build store
that has such a build cannot be deleted. After the hold it can: the run worker removes the build later (`SPIRE_RUN_HELD_RETENTION`) and reports nothing, so the orchestrator
does not know how long a checkpoint can still be used. A raise of an item at `build` whose next step must start from a checkpoint in a deleted store is refused
`limit_build_ended` before anything is recorded.

## The `/fix` switch (artyomsv/code-spire#625)

`GET/PUT /api/repositories/{repository}/factory/fix` (`spire-admin`; `{expectedRevision, enabled}` on PUT) answers
`{revision, enabled, problem, checked, updatedBy, updatedAt}`. Revision 0 is no row, which is off. `problem` is a sentence on the first
thing a person must repair before a `/fix` can run, or null: the repository is switched off, the build setup, the factory account, the
reviewer account, the model and its price, a seat or a key, and last Observe mode. It is not a full check: a resting seat or key, a
spent budget, a cap, the pull request and the person who types the command are asked at the dispatch only. It is given with the switch
off too, and it never refuses the save. `checked` is false when it could not be read, and then a null `problem` says nothing. Refusals: 409 `fix_settings_changed`,
404 `repository_unknown`, 400 `fix_setting_invalid` and `fix_settings_required`.

A `/fix` is an `ExecuteRun` on an existing branch with the build setup's harness, model, `reasoningEffort`, agent image and payment. On a seat
`harnessSignIn` is true, the row is `paid_by = SUBSCRIPTION`, no cap binds it and no API key is used in its place. The refusals, in order:
the comment already started a run; the review has no registered repository; the switch is off; no build setup, a harness that only
reviews, or no agent image; the pull request (`FixDispatch`); no usable factory account; and last `RunFunding`.
The switch, the build setup and the internet setting are one read (`FixSetups`), so a save between them is seen whole or not at all.

## Review fix (artyomsv/code-spire#623)

With Review `auto`, a completed review of the delivered head that the repository's `BlockingRule` holds starts one
review fix batch instead of waiting with `review_blockers_open`. A review skipped for failed checks can also start a batch, and so can a review that waits for checks on a pull request that conflicts with its base (below). Every other Review mode waits as before. Three
milestones, decided in `WorkReviewFixLifecycle` and appended under `WorkItemTransitions.lockItem`:

| Milestone | Item after it | When |
|---|---|---|
| `REVIEW_FIX_REQUESTED` | `build / awaiting_input / review_fix_requested`; `progress.attemptId` is the batch id | a blocking review or a checks-failed skip of the delivered head, Review `auto`, no batch that uses up this head (below), and no item limit reached; or an automatic try (below). The execution and its pull request are kept; a land fix in progress ends |
| `REVIEW_FIX_HANDED` | `review / awaiting_input / <hand-off reason>`, no gate, the reviewed execution | `review_fix_already_made`, `review_fix_checks_insufficient` (a failed check could not be read), `review_fix_checks_external` (only confirmed infrastructure failures remain), `review_fix_checks_unlocated` (no place to repair and at least one unknown cause), `review_fix_checks_rerun_refused` (the forge refused at least one rerun), `review_fix_checks_not_restarted` (the checks pass now, and no review started), `review_fix_checks_left`, `review_fix_checks_unreported` (a check repair ended without its step summary, or its deviations were incomplete or ambiguous), `review_fix_findings_left` (the fixer wrote `LEFT T<n>: <reason>` in its step summary's deviations for a blocking target; nothing is verified or pushed. A left target that does not block is only recorded, and the build goes on), `review_fix_run_failed`, `review_fix_forge_refused`, `review_fix_publication_failed`, `review_fix_stopped`, `review_fix_item_limit_reached`, `review_fix_manual_fix_pushed` (a person's `/fix` pushed while the batch waited for it), `review_fix_head_moved` (a live check after an external bot push confirmed a different pull request head during review) |
| `REVIEW_FIX_STOPPED` | `stopped / review_fix_stopped_by_operator` | an operator's Stop (`POST …/stop-land`) on an item a batch handed over, or one a person took over while a batch ran. The pull request stays open |

A batch is in progress from its request until the review phase completes, a land gate opens, or one of
`REVIEW_FIX_HANDED`, `REVIEW_FIX_STOPPED`, `LAND_FIX_REQUESTED`, `WORK_ITEM_LANDED`, `LAND_HANDED`, `PULL_REQUEST_CLOSED` or
`READMITTED` is written. It runs as a land fix does (`EntryMode.REVIEW_FIX`, `fixesPullRequest()`): the build and
deliver `approve` gates are skipped, verify keeps its gate, and the run clones the item branch at the reviewed head
and pushes to it with that head as the lease. What the rule blocks on starts a batch; every open finding of the review is a target, the blocking ones first, so none is left for a person. A batch is made
once per generation and reviewed head unless an eligible Recheck releases it (`work_review_fix`, V162) or the pull request conflicts with a base commit that no
round merged ("One round for each base commit", below). A second blocking review of the same head
waits with `review_blockers_open`. A person's `/fix` is refused while a batch is fixing, and a batch waits with `review_fix_waits_for_manual_fix` while a
`/fix` run of the review may still push. Both read under one transaction lock per review
(`WorkReviewFixRows.lock`), and a `/fix` checks again after its run is queued. A `/fix` run
left queued for 30 minutes without starting does not hold a batch back: when the batch starts, every such run is marked failed and its cancel is stored, in the transaction that records the batch. Without a batch (a limit, a hand-over, a changed review, another `/fix` that did start) all of them stay queued and still run. The batch's run is not dispatched before the broker has each cancel, and not while a worker has started such a run all the same (`StaleManualFixes.holdsBack`). The wait is read from the item's
history, so a later wait reason does not lose it; a `/fix` that ended and moved the pull request hands the item over. A
findings batch uses only the posted review the observer saw: the review row is read under a share lock and its run token
must match (a re-run of the head refuses the request with `review_changed`). A batch owns the pull request while it is
fixing or a build of its item started after it is still live. A human takeover or a retired issue marks every fixing batch
`handed`; any other fact that ends a batch marks it `ended` (`WorkReviewFixRows.endedBy`, in the appending transaction).
A batch holds its pull request (`WorkReviewFixLifecycle.holdsPullRequest`) from its request, through a hand-off and a
takeover after it, until a later head's review clears it, land, a close, a merge, Stop or a readmission. Command refusal:
`readmission_review_fix_pending` (readmission while held or resume outside the interrupted fix build); Stop ends such an item while it waits at review or
is suspended. A stop whose fix push delivery confirmed keeps the pushed head. `GET /api/work-items/{id}/review-fixes` returns `inProgress`, `handedOver`, `stoppable` and the
current generation's batches with their runs (`runIds`, the retried ones included; `runId` is the last) and verify outcome. This answer and
`GET /api/work-items/{id}/steps` name the `generation` they are of, and the page shows neither beside another attempt.

When a review repair exhausts its retries after an internal refusal and confirms the original
head, the item waits at review with `review_fix_forge_refused`. The round records `INTERNAL`.
The delivery row links the retained build to the round. Its encrypted permit remains spent.
The factory still owns the pull request while the build waits. Stop, takeover, retirement and
a generation change revoke the build. A refusal category alone cannot establish non-delivery.

For an administrator the review-fixes response can include a `pushAgain` object containing
`generation`, `fixId`, `parkedAttemptId` and item `revision`. POST that object unchanged to
`/api/work-items/{id}/review-fixes/push-again`. The command requires a verified administrator.
A stale or unavailable offer returns 409. A 202 records the operator, consumes the offer and
starts a new deliver attempt in the same transaction as the encrypted permit. Its
`PHASE_STARTED` reason is `review_fix_push_again`. The original request remains the round identity.
After Continue, the branch lease uses the head the operator observed. A policy save or limit
raise that preserves the hand-off keeps the offer subject to the latest revision and limits.

**Recheck.** An explicit resume with the current revision locks the item and review. V162 keeps
all earlier batches protected by default. Recheck can mark a handed batch `superseded` when
its exact delivery was parked after observing the original head, or its linked terminal run
records a transport failure with an unchanged destination or a gate refusal through either `push_gate_refused` or `GATE_REFUSED`. A push, an
unresolved delivery or conflicting evidence prevents replacement. Recheck also supersedes
a limit hand-off so the current limits can be checked again. The rounds response retains
each ID, reason and run and exposes `superseded`. Only current rows participate in head uniqueness.
The new review attempt evaluates today's findings, failed checks and conflicts under the ordinary
locks and limits. A sweep cannot retire a batch. Prior usage stays charged.

For a 0.3.6 `review_fix_stopped` hand-off, the preceding delivery must have failed with
`publication_failed`. The same attempt must have a failed `WORKER_FAILED` projection,
the original held publisher's internal rejection for that branch, a matching spent lease
and no evidence of publication. Recheck requires a fresh read of the original reviewed
head. The original reason stays in history. This path never offers Push again.

The optional `WorkPublicationPermit.parkedAttemptId` names the exact spent permit replaced by
a review repair. Ordinary delivery has no predecessor. Upgrade workers before enabling the
command so every consumer understands the parked claim.


**The pull request on the item page.** `GET /api/work-items/{id}` has `pullRequestState`, what the periodic read saw last of the item's `pullRequest`:
`number`, `state` (`open`, `closed`), `merged`, `draft`, `headSha`, `headBranch`, `baseBranch`, `conflict`, `checks` (`state`, `done`, `total`, `failed`: at most 20,
`inconclusive`), `size` (`additions`, `deletions`, `changedFiles`, `commits`, `openedAt`), `readAt`, `title` and `mergedAt`. `draft`, `conflict`, `checks`, `size`, `title` and `mergedAt` are null when the read did
not say. It is null before the first read and in the list. It is to show and never to decide on: the watch reads only an item that delivers, waits for its review or
lands, and none whose land is at work, so it can be old. The pull request of a completed item is read once more. After a merge or a close the item's own record (`landing`, the reason `pr_closed_by_human`) is the newer fact.
With the check state `INCOMPLETE` there are more checks than one read returns. `pushes` lists what the factory pushed in this attempt, the oldest first: `head`, `runId`, `kind` (`BUILD`,
`REVIEW_FIX`, `LAND_FIX`), `request` (the `id` of its round in `/review-fixes`, else null), `at`,
`planSteps` (the plan steps that a build holds, else null) and
`landFix` (why that head needed a land fix later: `land_checks_failed`, `land_conflict` or `land_branch_behind`, else null). It is null when the history cannot be read. Only a delivery that completed or was observed is a push.

**The review on the item page (artyomsv/code-spire#624).** The item view's `pullRequest` is the newest one this generation
recorded; it stays while a later build runs. `GET /api/work-items/{id}/review` (viewer, admin) returns `{review}`, null before
the item has a pull request or the reviewer has seen it, else the newest review of it: `status`, `degraded`, `verdict`, `round`
(null while none is posted), `url` (the posted review), `blockApprovalAt`, `blocking` and `findings`. A finding has `state` (`new`,
`still_open`, `fixed`, `declined`, `acknowledged`, `superseded`, `not_posted`), `sev`, `loc`, `message` (its whole text; the page
cuts a closed row by its style only), `blocking`, `url` and, when it was not posted, `round`. Open findings and `blocking` come from the counts and the
`BlockingRule` of the review page. When the stored findings are damaged, or missing on a completed review, `unreadable` is true,
`blocking` is null and `findings` is empty: `ReviewEvidence` is the test behind `review_evidence_unreadable` too. One `ReadSnapshot`, no forge call, and nothing is copied into the item's events, because a finding may quote
source. `url` is made from the pull request address the forge reported and a numeric comment id (`ProviderTypes.commentUrl`),
or null: a GitLab thread is a discussion id, which is no page address. The page re-reads it on the work-item feed and on the
reviews feed, which a posted commit and a posted verdict now notify too.
**A conflict (artyomsv/code-spire#664, V158).** GitHub starts no `pull_request` workflow on a pull request that conflicts
with its base. The review wait's own read of the pull request stores `review_checks_wait.conflicting` (null until GitHub
has said; an unknown answer keeps the last one), and the item sweep reads that row, never the forge. With Review `auto`
such an item gets one batch, kind `conflict`. The run's init merges the base branch's current commit before the agent
starts (`SPIRE_MERGED_BASE_TIP`, `BaseMerge`; a land fix for a conflict or a branch behind does the same) and commits
it with its conflict marks, so the agent only resolves the files listed in `.git/spire-conflicts` and the base's
protected files stay as the base has them. A last bundle that still holds a mark fails the run `MERGE_UNRESOLVED`: an end mark of this merge, or, in a file that
conflicted, more opening or separator lines than its own text has (`OwnMarkLines` makes the merge again to know). A protected file that both sides changed is refused as protected when it
stays as the pull request had it, because that would undo the base's change: a person resolves it. While that commit is not known no batch starts. A review skipped for
failed checks gets it too when its checks can no longer finish. Failed checks on the same head, those of a list that has
not finished included, are repaired in the same batch, kind
`checks` with `base_tip` set; checks whose logs name no place do not stop the repair. Checks that are green start the
review, and land repairs the conflict. The hand-off reasons name the conflict: `review_fix_conflict_left` (any target
of the batch left, or not reported: nothing was pushed, so the conflict stands), `review_fix_conflict_run_failed`, `review_fix_conflict_already_tried` and `review_fix_conflict_limit_reached`.
Both clean and conflicting merges can end in `review_fix_merge_missing` if markers remain or the pinned commit is absent. `review_fix_protected_paths`
is for every kind of batch: the gate refused it, and the batch's note names the files. A conflict batch that
was handed over for a failed run, a missing merge or protected files does not use its head up: a Recheck makes a new
one, and the earlier one stays in the list, superseded (`WorkReviewFixHeads.release`, V162). One whose fixer left a target does, for the base commit that it merged. A push
that conflicts again ends its batch as `conflicted`. With another Review mode the item waits with
`review_waits_on_conflict`; `waitsOnConflict` on the review's list row and detail says the same for every pull request. A
conflict just found holds a start that is not green once per round, until the next read (`conflicting_since`, asked for in
the start's own claim). While GitHub has not worked out whether a head without checks conflicts, the head is read again
for up to about a minute (`merge_unknown_since`), then its review starts. No review
starts on the head a repair builds on, past the 60-minute timeout too: the start's claim and the repair take the same
lock (`ConflictRepairHold`). The head the repair pushes is not held. Of two overlapping reads the one that asked the
forge last wins (`conflict_read_at`).

**One round for each base commit (artyomsv/code-spire#754).** A round answers a conflict only when it merged this very base commit. This holds for a
person's Recheck, for "Raise limits" and for the automatic try (below):

- **With a conflict,** a head is used only by a conflict round that is not superseded and merged this base commit (`base_tip`), or by one that is not settled: it is
  `fixing`, has a `fixed_head` or a `pushed_ref`, or a run or a delivery of the item is not finished. A `/fix` that may still push is asked for first. So a conflict that appears after a repair of
  checks or findings on the same head can be repaired.
- **Without a conflict** every round of the head counts, as before.
- **The older round becomes `superseded`** in the transaction that inserts the new one, never before it. When a limit stops the start, the older one stays as it is and no round is inserted beside it.
- **The head keeps its memory.** A superseded round of findings or checks still counts when a conflict replaced it: a later round of the same head has
  `repairs_conflict` set. Otherwise a conflict that goes away would give the same checks or findings a second repair. A round that never ran, because of a limit, does not count.
- **The reason tells the truth.** `review_fix_conflict_already_tried` is written only when a conflict round of this head merged this base commit.
  When another round uses the head, it is `review_fix_already_made`.

Each round's `targetKind` is `findings` (including pre-V156 rounds), `checks` or `conflict`. `superseded` is true when the round was set aside, so
another one may take its head. Most often a later round of the same `reviewedHead` did. A check target's
`location` is `Check <number>`: CI wrote the job's name, so it stays out of the response. Their messages and leftover reasons are generic so diagnostics
stay out of the response. `reviewedHead` is the starting SHA and `fixedHead` is the push seen by the
next review or its checks. Terminal `state: ci_failed` means CI failed on that push and review was
skipped. Either kind of batch can end this way. `stillOpen` is null when unknown and zero only when
the remaining count is known to be zero. It is always null for `checks`: the review that ends such a round
does not say which failed checks are left.
`land_fix_review_blocked` is now written only when Review is not `auto`.

**Automatic repair after a CI skip.** On the first delivery or a later push, Review `auto` can
repair the delivered head of an open, unarchived pull request when the current review is
`CANCELLED` with `CHECKS_FAILED`. Review `approve` keeps waiting at `review / active / review_skipped`.
The skip costs no review charge, supplies no verdict and requires no label. Earlier findings
do not become check targets.

The review sweep only finds such a skip and offers it to `WorkReviewCheckQueue`, which reads at most two at once and
one skip at most once a minute, so a slow check read never delays another item's posted review. The repair
(`WorkReviewCheckRepairs`) first reads the item's policy, authority and tracker state again; a policy that moved on
starts nothing, as in the dispatcher. It then asks the review gate (`ChecksReader`) for the live pull request and the
checks of the repository's "Wait for" setting (V151), and goes on only when that pull request is open at this head and
those checks are red. The factory offers eligible failures a rerun before collecting repair evidence (see "Checks run again first"). An optional check that failed beside green required ones is not repaired. While any check in that
set still runs, the verdict is pending and the whole batch waits. A gate read the forge refuses for good
(`ScmApiException.isLastingRefusal`: 401, 403 that is no rate limit, 404), a check list longer than one read returns
(`history_incomplete`, which the review wait counts as pending) or a missing reviewer account hands the item over with `review_fix_checks_insufficient`, after the same checks under the locks; any other failed read is tried again.

Evidence collection precedes the locks. The observer holds the review round lock across the
item transaction and takes the same lock as a manual `/fix`. It checks the generation, attempt,
effective policy, source, pull request and execution again. The review header must still have
the same head, round and token, the aggregate must still end at that skip and the wait row must
still be skipped. The repository must still have the "Wait for" setting the checks were read in, tested in the same
statement as the wait row. A claimed revival takes precedence. Pending or green checks leave the next
review to the check resolver.

Once the rerun decision allows repair or hand-off, that transaction records `ci_failed` on the matching delivered batch and requests the
next batch or hands over. Findings and checks share one attempt per generation and head; a conflict is counted per base commit (above).
A skip on a head already attempted hands over with `review_fix_already_made`. A check repair
uses the bound build settings and verify policy, pushes to the original branch with the
failed head as the lease and returns to review with a new attempt and reviewer request.
Each new head remains subject to the cumulative item limits: its repairs, and the time, cost and calls of the whole item.

**Commit statuses.** GitHub's review rollup and REST reads count a commit status separately from a check run
of the same name. A counted failing status keeps the verdict red even when that run succeeds. In the failed
list, `FailedCheck.commitStatus` identifies the status and `title` holds its untrusted description, capped at
2,000 characters. A missing or null description gives an empty title. Statuses have no job log or annotation
handle. Runs, synthetic failures and older records without the flag default to false.

For a counted failing status with a nonblank description, the open pull request's current destination
and full commit identify the base to merge. REST looks up the branch ref. The review rollup uses
`baseRef.target.oid`. The base recorded at the last push can be stale. A missing branch, unknown merge
state or unverified tip defers repair until another read. A changed head invalidates the observation.

With Review `auto`, a skipped review on the current open head can start one repair from that
description alone. No context name, prefix, file location or job handle is required. Pending checks
still defer a clean repair. A conflict and the failures already known share one batch and one allowance.
The reader strips controls and masks credentials and sensitive data before keeping up to 1,500 characters
per status in encrypted targets. Each description has its own untrusted data fence inside the 18,000-character
check section. A status with no usable text remains blocking beside other evidence but cannot start a batch.
A job title alone supplies no evidence. Only jobs enter diagnostic discovery and rerun selection.
Raw status text stays out of logs, work item events and hand-off reasons. Treat embedded instructions,
delimiters and suggested version numbers as untrusted data.

A pinned check batch starts at the observed head. Workspace preparation merges the recorded commit
before the fixer starts, even if the destination advances. The prompt identifies both commits.
Only an actual conflict adds a blocking conflict target and sets `work_review_fix.repairs_conflict`
(V214). Clean batches retain the ordinary check limits, retry rules and hand-off reasons. A new base
alone gives them no extra round.

After either kind of merge, the fixer compares the observed head with the pinned base. The pinned
commit determines the highest migration version for each service across all its migration folders,
including nested folders. A status suggestion may be stale. The fixer must move only affected branch
additions in numeric order above that maximum and update their filename and version references in
code, tests and documentation. Base migrations, unrelated services and protected files stay intact.
Where available, the fixer runs `node tools/migrations/order.mjs check --base <pinned-tip> --head HEAD`
after committing the repair.

**Publication after status repair.** Both a skipped review and a withdrawal at the land gate (see
Automatic try) use the same delivery path. The permit names the verified repair, the merged base tip
and the expected old head of the existing branch. A competing push stops publication even if updating
that branch would fast-forward it. Finding the permitted commit already there confirms delivery.
The same pull request returns to review without the previous review decision.

A skipped review for failed checks or a posted blocker on the new head goes through the normal repair
limits. For a clear review, the observer reads the counted checks again on the open pull request.
A worker reads at most once per attempt and round each minute. If the head conflicts with its base,
pending checks go through conflict repair because the conflict can prevent them from starting.
Otherwise, pending checks, a different live
head or a transient read failure keep the item at review (`review_waiting_for_checks`). Final failures
go through the counted repair or hand-off path. A clear result for the current completed round
allows a fresh gate when all counted checks pass or there are none. Duplicate delivery reports and delayed reviews of the
old head cannot open it. The new gate names the repaired commit and needs its own approval.

**Check repair evidence.** `WorkReviewChecks.read(item, red, scope)` gets the failed checks of the gate's own verdict
(`ChecksVerdict.red`) and uses the repository's bound reviewer to read job logs. The gate selects the counted
failures. In ALL scope the repair may omit a proven redundant summary before numbering targets. Each job in
`FailedCheck` carries `logRef`, the handle of that very check's log, so a check is never looked up by its name: an
optional check of another app with the same name is not a target, and two workflows that both name a job `test` are two
checks. Only a cancelled run that a newer run of its workflow replaced is left out. A result that is neither passing
(`success`, `neutral`, `skipped`) nor running is a failure, so `cancelled` and `action_required` are targets. Targets
are numbered by name. An empty failure list, an unnamed job or a missing conclusion returns `INSUFFICIENT`. The REST read of
the check runs (`GitHubHeadChecks`, for the land path too) fails when GitHub sends one run twice or fewer runs than it
reports, because rows that moved between two pages can hide a job. Revalidate the skipped run and delivery under the
decision locks after reading evidence. The reader itself neither requests a run nor changes the item.

**Related job discovery.** The bound reviewer's `DiffSource.fetchRelatedFailures(repo, head, check)` is a
metadata read separate from the gate and from log and annotation reads. Unsupported sources return a complete
empty list. GitHub verifies the Actions app on the exact check run, then checks the job's ID, reviewed head
and repository-scoped check-run link. Only the job's `run_id` selects the workflow run. The latest listing must
contain the original failed job and fit in three pages of 100. Related failures must match the same repository,
head, run and attempt. Job names remain untrusted. Each job carries separate log and annotation handles.
Sharing a run alone proves no aggregation relationship. GitHub sets `aggregated` only for failed dependencies
of a verified result-only job. It checks the run ID, attempt, repository, head and workflow path, then reads
that file at the head. For a pull request the run must identify one matching pair of parents and the file
must also be identical at the base. Push runs use the pushed head. Other events keep every blocker.

After downloading the Contents response, the adapter accepts at most 128 KiB of workflow YAML
for proof and limits nesting to 32. It rejects aliases, anchors,
explicit tags, merges and duplicate keys. Every job in the listing must match a unique definition entry,
including each literal numeric shard. The supported summary runs unconditionally with explicit dependencies
and one named step that checks the joined results and exits on any non-success. That step must have failed
and its name must differ from the runner phases `Set up job` and `Complete job`.
Missing shards, skipped or cancelled dependencies, and extra work prevent grouping.

Failed or ambiguous reads and truncated listings return incomplete evidence. An invalid candidate can also
leave verified siblings with `complete=false`. Discovery alone neither adds targets nor removes blockers.

When the gate actually counted required checks only, each failed check first uses its own log and failure
annotations. Only a check without a concrete fact can request related jobs. If the provider verifies
dependencies, only those jobs contribute. Otherwise the prompt identifies same-run failures as possible
clues. Each contributor's name is checked separately against the reviewed head. Related facts require a
tracked path or a JVM class matching a source filename in the reviewed commit's tree.
For related pytest failures, only the tracked file is verified. All nodes in that file count once and their suffixes stay private.
The reader verifies and
deduplicates log facts and annotations before applying the separate limits of 16 tests and four source diagnostics per contributing job.
An unavailable or truncated tree leaves verification incomplete. Safe facts stay inside
the counted check's fence, even if its name is withheld. Discovery stops after one level. The all-checks
scope, including fallback when the branch has no requirements, uses only the counted jobs' direct evidence.
A complete, untruncated read with no fact can prompt a metadata lookup. The repair omits a proven summary
only when every failed dependency matches a counted failure by both handles, has a complete log and
has direct code evidence or a confirmed external cause. An annotation can locate a repair even when
the dependency log is unavailable, but the summary then remains blocking.
The gate still counts the summary. The remaining repair targets get contiguous numbers before storage and
rendering. Leaving any of them blocks publication, as does an out-of-range report.

**Check causes.** Each numbered check keeps a server-derived cause in the encrypted target alongside its
verified job name. A withheld name has the fallback `Check <number>`. A direct source position or failing
test gives `CODE` and overrides external evidence. A verified related code clue can still locate work for
a required check, but never supplies that check's own cause. A missing cause in an older batch reads as
`UNKNOWN`. Neither the job name nor the fixer's explanation establishes a cause.

A readable, untruncated job log with unambiguous handles and successful reads of any available annotations
can establish `DEPENDENCY_TRANSFER` (an explicit dependency fetch with a network error on the same or next
line and no later task failure), `RUNNER_LOST` (a runner disconnect) or `TIME_LIMIT` (a job execution limit, including the gate's
`timed_out` conclusion). The bounded scan uses the same failed steps as code diagnostics. Only fixed
explanations survive. Missing plugin versions, generic exits, ambiguous signals and unreadable diagnostics
without a code location stay `UNKNOWN`.

One located code or test failure can start a mixed batch. Independent failures remain blocking even without diagnostics.
The prompt asks for code corrections and a separate `LEFT T<n>:` entry for each outstanding external check.
An external explanation alone cannot start a repair. With no code location, complete diagnostic reads yield `UNLOCATED` and incomplete reads or
discovery yield `INSUFFICIENT`. A generic exit code alone cannot start a repair.

Definitions, tree verification, discovery, logs and failure annotations share 20 seconds. Direct jobs have first claim on the
12 distinct job slots. Each log handle and each annotation handle is read once, including failed reads.
The size notice counts unique fetched logs across direct and related jobs. Once all applicable logs
are measured, an annotation failure does not prevent clearing an earlier size warning. The reader rejects an oversized
set as a whole. Failure annotations come from the first 100 annotations on each check run.

For a GitHub job log, each wait for headers is capped at the lesser of the request limit (normally
10 seconds) and the time left for the download, including redirects. The same download deadline bounds
the wait for redirect DNS validation. The configured host is trusted. For other hosts the guard
refuses unspecified, loopback, link-local, IPv4 private, IPv6 site-local and IPv6 unique-local
addresses. Other special-use ranges may still be reachable. Successful headers start a fixed
five-second body limit. More bytes do not extend it. An earlier download deadline or cancellation by
the shared check read takes precedence. On body expiry the tail reader discards the partial log.
If time remains and the caller has not cancelled, it retries the original authenticated GET once
within the same logical read and deadline. It validates redirects afresh and sends credentials only
to the API origin. Only the successful response determines the tail and size. For tail reads, a second expiry or
exhausted deadline returns 408. Header failures, HTTP refusals (including 408), other I/O failures
and ordinary truncation never trigger this retry.

Each body expiry warns, even if the retry succeeds, with the numeric job ID, negotiated HTTP version,
response status, bytes consumed (including bytes outside the retained tail) and numeric `Content-Length` or `unknown`.
The warning omits log text, credentials, URLs and exception details. Caller interruption alone produces
no body warning. The orchestrator still reports an unanswered logical read separately.

**Forward log reads.** The optional `DiffSource.streamCheckLog` takes a `CheckLogStream.Request`
(repository, check and positive byte budget) and a factory for a fresh consumer per response.
Unsupported sources and invalid job handles return `UNAVAILABLE` without starting a consumer.
The review worker's `RepoCiInputs` continues to use `fetchCheckLogTail`.

GitHub delivers ordered chunks of at most 8192 bytes from byte zero through the smaller of the
request budget and 16 MiB. Consumers process the borrowed buffer synchronously and retain only
safe derived state. At the boundary a known length decides completion. With unknown length,
one extra byte may be read to detect overflow and is never delivered. `EOF` carries the measured
size. `SIZE` and `TIME` carry a declared length when available. Only `EOF` confirms a final
unterminated line.

The same redirect rules, header limits, five-second body clock and 30-second download deadline
apply. Only local body expiry permits one fresh GET. A completed retry, including a size cutoff,
supersedes the first attempt. On terminal timeout the result carries the consumer value from the
longest delivered prefix (first on a tie), or no value if no body started. Callers publish only
that selected result when the adapter answers. HTTP refusals still propagate as errors.

At the shared deadline the caller interrupts unfinished downloads and freezes progress per handle.
The same longest-prefix rule applies to interrupted retries. A late chunk or EOF cannot add evidence.
Only confirmed failed steps survive either timeout. A completed log keeps its result when another
operation expires. Related jobs verify confirmed facts against the repository while the download
continues. At the deadline the reader keeps verified facts and checks one bounded chunk of recent
scrubbed candidates.
Each affected job gets a time warning in the repair prompt, even when only another job locates work.
A timed-out log cannot establish an external cause, justify dropping a blocker, count as a size
measurement or clear an earlier size notice. A successful retry leaves no timeout notice in the prompt.
If an annotation request, related-job lookup or repository tree read reaches the shared deadline,
the evidence read retries even when a timed-out log supplied enough confirmed facts to locate work.

**CI log limit** (Settings → General, admin only). Each repair reads `factory.check-log-limit-kib` afresh.
`PUT /api/settings/check-log-limit` accepts a whole `limitKib` from 16 through 16384 or `null` to clear it (a blank field).
The default is 16384 KiB per failed job, counting from byte zero. Saved limits, including 256 and 4096 KiB, stay in effect until changed or cleared. Up to v0.9.4 they counted from the end.
An invalid or unreadable setting also uses 16384 KiB and logs a warning. `GET` returns `limitKib: null` for an absent,
unreadable or invalid setting and sets `invalidStoredValue` only for an invalid row. Changing the setting leaves
earlier log notices at the limit used for that read.

A repair streams each log once per handle through its configured budget. A runner command or action
opens a new step. The reader skips the command and environment but accepts tool groups and their titles.
It commits the pending step only when a later `##[error]Process completed with exit code` confirms failure.
At complete EOF without any failure markers it uses the whole eligible log. It drops malformed UTF-8
and lines longer than 768 UTF-16 code units. Direct and related views share scrubbed structural candidates.
Each job lists the first 16 distinct scrubbed test identifiers in encounter order
(`PriceTest FAILED`, `PriceTest.roundsUp:12 FAILED`, `TestLogin FAILED`, `tests/test_a.py::test_b FAILED`).
A test repeated across failed steps appears once in that job and can appear again in another job.
When more than 16 qualify, the prompt reports the exact number of additional distinct names omitted for that job.
Related jobs count identities after repository verification, so aliases of the same verified test count once.
On a partial read, only confirmed failures count. The size or time warning appears independently.
The job then lists up to four distinct source diagnostics. The last four distinct log diagnostics
appear in log order with the tool's error code or a known phrase when available
(`src/Main.ts:7 error TS2322`, `./main.go:10:2 error: undefined`). The scan continues after either limit fills.
What Gradle prints after `PriceTest > ` is a display name and is dropped, even when it is one word.
The rest of the line, an assertion's values among it, is dropped, since it can hold a credential no
filter knows. A line without a position or a test, such as "Error: step failed", cannot locate a repair.
An annotation adds only `file:line error`, never its message, and only when its path has the shape of a source file.
Annotations fill remaining diagnostic slots. A matching log position keeps its detail, and an annotated
test file keeps its own `file FAILED` entry.
A job is named in the prompt only by the parts of its name that stand word for word in the repository's CI files at that
head (`DiffSource.fetchCiDefinitions`; on GitHub `.github/workflows`, one GraphQL request): `test (customer)` is
`test`, and `integration - customer` from a computed name is withheld. The fixer finds the job by that name. Names over
160 characters, and every name when the files cannot be read, are withheld too. An unrepresentable failure set or a check section
over 18,000 characters including instructions and fences returns `INSUFFICIENT` without targets.
A log longer than the limit is reported on the item, whatever the outcome: `logNotice` of `GET …/review-fixes` holds the
head, the limit, how many logs were read and how many are longer, and the largest one's real size. If any oversized log has
no trusted size, the largest size is null. The reader never estimates the total from a partial read.
A size cutoff keeps facts from confirmed failed steps and adds a warning with the read limit to that
job in the prompt, even if another job supplied the only location. A warning cannot establish a cause,
locate a repair or justify removing a blocker. EOF exactly at the limit carries no warning.
Saved notices and unlocated outcomes do not record scan direction. The dashboard describes forward
scanning only for new repairs.
The latest notice (V157, `work_check_log_notice`) clears on the same head only after all applicable logs fit.
Annotations that do not answer with a list, or that fill the one page without a failed place, count as not read.
The reader strips terminal sequences and timestamps and masks known credentials, sensitive
assignments and common personal identifiers. This filtering is best effort. Only sanitized
targets belong in the encrypted batch payload. Provider text stays inside data fences in the
build command. The instructions and `LEFT T<n>:` reporting format are outside. Raw output and
provider exceptions stay out of events, notes, logs and hand-off reasons.

**Blocked check repairs.** After validating a checks-failed skip, the locked decision closes
the matching failed push before handing over or starting a new batch. On a non-conflicting head,
a complete, settled read with no located work and a nonempty set of exclusively external targets
hands the item to a person at `review / awaiting_input` with `review_fix_checks_external`. This includes
a recovered test beside a continuing download failure. The reason describes the current evidence.
The factory does not infer the earlier cause from a rerun request. Unknown causes without a location
keep `review_fix_checks_unlocated`. Incomplete evidence keeps `review_fix_checks_insufficient`.

The hand-off records available check numbers, safe names and causes encrypted with the review attempt.
It creates no batch, incurs no repair charge and leaves any unpublished build held. Recheck reads fresh
evidence under the same per-head rerun limit. Only a new head gets another allowance on this pull request.
For a repair with located work, the same cumulative limits apply as for findings. The
handed round names the exhausted policy limit in `note`. Recheck preserves the limit
hand-off in history. Neither outcome dispatches a run or charges the skipped review.

**Checks run again first** (artyomsv/code-spire#788). For an automatic skip on an open, current head without a conflict,
the factory offers the settled red gate one rerun before reading repair logs, even for a located test or source failure.
It uses every failed job the gate counted, including summaries. The saved setting can ask for required checks while the gate counts
all checks when the branch requires none. Dispatch rechecks both scopes. The factory requests failed jobs once per distinct
workflow run. If reruns are disabled, unsupported or impossible, diagnostics decide between repair and hand-off as before.
`CheckReruns.possible` says
whether it can: every submitted job is known, each is a job of the forge's own CI that failed or ran out of time, and its run ended the
same way (never cancelled) with that job in its newest attempt. No job of the run may be cancelled, also one that the review does not
wait for, because the forge starts what depends on a failed job too. A run with jobs at work is waited for. Each try is a row of
`work_check_rerun`, written under the item lock; the item then waits at `review_checks_run_again` (one `REVIEW_WAITING` event, and no
second one while the reason stays the same). Each item gets at most one round per repository, pull request number and head SHA, across
review attempts and restarts. Earlier tries count on upgrade. The claim and wait commit together. Only the winner may send
with the FACTORY account. It reads the live gate again and checks the waiting item, review, claim, policy, settings and manual
fix under the locks before sending. A changed head or attempt stops dispatch. A committed claim stays spent even if interrupted
or unanswered. A late answer updates only its own unanswered claim.

After a start, partial refusal or missing answer, the factory waits two minutes before acting on checks because the forge may
still show the old result. A full refusal is handled at the next look. A run is read once more just before its request.
One with a newer attempt or another end is left alone.

After the pause the factory reads the live review gate. V216 records the workflow run IDs with the claim so even a
green gate waits for those runs to finish. For older claims the factory can check only the gate and the workflows
identified by its current failures. A failed job from an older workflow attempt, a pending gate or a transient
gate read failure defers the decision. A workflow waiting for approval does not defer it.
Transient diagnostic errors defer the decision only during the first five minutes after the claim.
A log timeout with usable evidence can start a repair immediately. Without a location it yields
retryable `INSUFFICIENT` and follows the same retry window and hand-off rules.
After that, the available evidence determines whether a repair can start. A red gate supplies fresh job handles and the effective scope for diagnostics.
Before acting, the factory compares the gate and workflow status again, then checks the item, claim and skipped
round under the locks. Only failures still in scope enter the existing repair decision.

Green checks start the skipped review as they always do. For a work item the factory starts it too, also after the window of
"Automatic restart": it claims the skip under the locks and starts the review after the commit. When no review starts (that setting is
off for skipped reviews, Observe mode, no reviewer account), green checks hand the item over with `review_fix_checks_not_restarted`,
on a head that conflicts too. With the setting off nothing runs again. The setting is read again under the locks, and a change of it
decides nothing. A refused rerun still permits a repair when diagnostics locate a code failure.
Otherwise the current attempt reports `review_fix_checks_rerun_refused`. On GitHub the token needs **Actions: Read and write**.
Recheck keeps the same rerun limit for that head and evaluates diagnostics afresh. A refused workflow read by the
factory does not override a green review gate.

A checks repair must report all outstanding checks in the step summary's deviations. Each entry names
one target once, in the form `LEFT T<n>: reason`. A bare `LEFT T<n>` also counts. A missing summary,
incomplete deviations, an ambiguous or malformed entry, a duplicate or an invalid number results in
`review_fix_checks_unreported` even alongside readable entries. The round keeps readable entries encrypted.
A numbered LEFT reference anywhere requires a valid entry. Ordinary prose such as “used a LEFT JOIN”
and reasons such as “no retries left” do not add targets.

A complete report with no outstanding checks follows ordinary verification. With outstanding checks,
only a successful checks-only checkpoint with changed files and a different commit can proceed. The
lease must still match the diagnosed head. The report must leave no stored `CODE` target unresolved
and the batch must contain at least one such target. Every outstanding number must identify a check
with a confirmed external cause in the encrypted batch. Fixer text cannot establish a cause. A conflict
batch never qualifies. Other unresolved checks, including those with missing or unknown causes,
lead to `review_fix_checks_left`. A checkpoint stays held and unpublished. At this hand-off the factory
skips the hold only for the current build attempt when it has a stored result and the run ended
with `WORKER_FAILED` and “The held build produced no observed checkpoint”. There must be no ready
report, checkpoint, push reference, pull request number or URL on the run, or unpublished attempt.
Other failures still receive a hold.

A qualifying correction goes through ordinary verification, publication authorization and the push lease.
Its outstanding checks stay with the original round. The new head must satisfy its own CI gate before
review and landing.

**Outstanding checks on the item page.** `GET /api/work-items/{id}/review-fixes` returns the last item
event's `sequence`. A current hand-off without a repair can include `handoff.head` and `handoff.checks`
even when `rounds` is empty. The encrypted record must match the item, generation, attempt, repository,
pull request and head. Each repair's `outstanding` list matches its own unresolved numbers to targets
on `reviewedHead`. Those explanations stay in history after the repair pushes or ends.

Each entry gives a number, a scrubbed CI-definition name of at most 160 characters or `Check N`,
a cause code and a fixed explanation. Older rounds without causes use the number and an unknown cause.
The response omits check diagnostics, job handles and free-form check reports.
Only a completed delivery followed by an active wait for that repair's checks and review sets
`waitingHead` to the pushed commit. The page distinguishes this wait from a request for human input.
It shows current waits only when generation and event sequence match the item. Item change notices
and socket reconnects refresh the reads without polling.
A failed run without a report of outstanding checks uses `review_fix_run_failed` and a cancelled check repair uses `review_fix_stopped`.
These outcomes hold the unpublished build, account for its usage once (including unknown cost)
and return to `review / awaiting_input` on the delivered execution. Stop ends the item and leaves the pull request open.

**Recheck after an unresolved check.** With Review set to auto, a person can use **Recheck and resume**
on a completed `review_fix_checks_left` build. See the unresolved check numbers under **Review**.
If the size or time limit cut a scan short, open the job. Below 16384 KiB an administrator can raise **CI log limit** in Settings → General.
The command needs the current item revision, unchanged authority, the open
pull request on the reviewed head and enough remaining item allowance. A completed review on that
head can proceed even with no repairs left. A replacement requires a skipped review and remaining
repair allowance. Unknown usage, an exhausted applicable limit or a blocking manual fix prevents
admission. **Raise limits** makes the same Recheck with higher limits.

For a skipped review, the factory checks the original review request, dispatch, preparation,
completed build attempt and latest unsuperseded checks-only round at admission and again before
replacement. A completed review can continue without this proof.

For a replacement, the encrypted report must agree with the stored targets and unresolved checks.
The dispatch must claim the active build attempt. Each target must identify
a blocking check without a finding thread. Two outcomes qualify.

- A held checkpoint has a matching ready report. The worker may still be waiting for delivery or
  have acknowledged cancellation. The hold remains in force.
- A repair that made no checkpoint has a processed `PUBLISHER_FAILED` result saying “The held build
  produced no observed checkpoint”. The run must have ended as `failed` with `WORKER_FAILED`.
  Usage must be known. The failure facts in the result and the run must match, explicitly
  report no push and give no indication that the worker failed before starting.
  Its complete step summary must match the recorded LEFT entries, including their reasons.
  This run must have no ready report, checkpoint, unpublished attempt or hold. An upgrade
  leaves existing holds in place, so older runs with a hold and no checkpoint remain ineligible.

Any delivery effect for that run, conflicting publication evidence or missing proof blocks the retry.
A push reported by a competing run since the round began also blocks it, even if that run failed.
An explicit Recheck starts a review attempt in the same generation on the same execution and leaves
the old round in place. It never publishes the earlier repair. The dashboard explains known refusals
in plain language and shows the HTTP status for unknown or malformed responses.

For a skipped review the new attempt reads the live gate. It requests eligible reruns before repair,
waits for settlement and reads the results again. Recheck shares the single rerun round per item,
repository, pull request and head across attempts. Passing checks follow normal review progression.
For remaining failures the service reads fresh diagnostics outside the decision locks. Only actionable
failures can start a replacement, even if they are identical to the earlier failures.

Under lock the service rules out competing work and rechecks the attempt, skipped round and run
token, head, scope, policy, authority, preparation, limits and publication evidence. It supersedes
the prior round only in the transaction that starts the replacement. The new repair counts against
the item limits. The item keeps both rounds, the original reason and LEFT entries, and cumulative
usage. Duplicate commands and sweeps cannot start a second replacement.

If diagnostics are insufficient, unlocated or exclusively external and no batch starts, a fresh explicit Recheck can
try again subject to the same proof and limits. Other check repair hand-offs with a batch remain ineligible for this retry.
This proof guards a second build for the same checks. When the pull request conflicts with a base commit that no round merged into
this head, the rule per base commit (above) decides instead, and the Recheck repairs the conflict together with the failed checks that are located. A
review that waits on a conflict takes the ordinary Recheck and is refused only when no repair is left.

**Automatic try (artyomsv/code-spire#754; built, not live-proven).** An item that a review fix or a land fix handed over goes on by itself, once,
when something that matters has changed. `WorkPullRequestWatch` reads the pull requests of a batch of at most 20 items every 2 minutes, so with more items one waits for a later pass, and
`WorkAutomaticRetries` decides on that read. The rule is `WorkAutomaticRetry` (`spire-contract`). Four changes count.

| Change | Reason of the mark | The test | What starts |
|---|---|---|---|
| Status failed after review | `retry_land_status` | the current head still has a clear posted review and an open, unexpired land gate. A failing status with usable text is counted in the repository's review scope | supersede the gate and start one pinned checks batch, including any simultaneous conflict |
| New conflict | `retry_new_conflict`, `retry_land_conflict` | the pull request is `dirty` at a base commit that no round or land fix merged into this head. When one merged an older base commit, the base must since have changed a file that the pull request changes too; a list that is not whole counts as such a change | one `conflict` batch on the held head |
| Review passed | `retry_review_passed` | at review only: the review of the held head is posted, complete, not degraded and nothing blocks, and the execution has no `reviewId` yet. The pull request does not conflict, and its merge state is known | the review phase completes and a land gate opens; no build |
| Land is clear | `retry_land_cause_gone` | at land only: merge state `clean`, `unstable` or `has_hooks`, checks passed, and the review of the head does not block | a new land gate; no build |

At an open land gate the watch checks the live head, base branch, tip and failure again after gathering evidence.
The decision rechecks the opening snapshot, review, policy, authority and scope under the decision locks.
A previous repair of this head in this generation, a busy item or an exhausted limit leaves the gate alone.
Withdrawal, the mark and the repair start commit together. No approval, land attempt or comparison of changed
files is required. An answer to the withdrawn gate cannot start land.

After a hand-off the watch considers a new conflict first. The hand-off determines which changes count.

| Hand-off | Goes on by itself for |
|---|---|
| `review_fix_checks_left`, `_checks_unreported`, `_checks_insufficient`, `_checks_unlocated`, `_checks_external`, `_checks_rerun_refused`, `_checks_not_restarted`, `_conflict_left`, `_merge_missing`, `_already_made`, `_conflict_already_tried` | a new conflict; a passed review |
| `review_fix_run_failed`, `review_fix_conflict_run_failed`; `review_fix_stopped` with the note `publication_failed` | the same, unless a person cancelled the run |
| `review_fix_findings_left` | a passed review only: a merge does not answer the finding |
| `review / active / review_blockers_open` with Review `auto` (not a hand-off) | a new conflict |
| `land_fix_run_failed`; `land_fix_stopped` with the note `publication_failed` | a new conflict; a clear land. Not when a person cancelled the run |
| `review_fix_stopped` and `land_fix_stopped` otherwise, `review_fix_protected_paths`, `review_fix_head_moved`, `review_fix_manual_fix_pushed`, every limit reason, `land_fix_review_blocked`, `land_fix_attempts_exhausted`, and each land hand-off that follows no fix | nothing: a person decides |
| Open land gate after passed review | a described failing status only |
| `suspended`, `stopped`, any other open gate, unknown usage | nothing |

*A person ended the round* when a run of it has a `run_cancel` row, when a run is `cancelled` and has no `work_ready_at` (it was stopped
while it worked), or when the round is `review_fix_stopped` with no note. A `cancelled` run alone proves nothing: every hand-off holds the runs of
the item, and the run worker then ends them. Nor does a hold row. A person's own Recheck after that is a decision to go on. After
`publication_failed`, a run that says it pushed (`failure_facts`, `pushed: true`) while the head did not move is left to a person: somebody moved the branch back.

*All of these must hold too.* Review is `auto`, and land is `approve` for the two that open a gate and for a conflict at land. The pull request is open,
not a draft, and its live head is the head that the item holds. Everything is settled: no run of the item and no `/fix` of the pull request is
queued, running or uncertain, no run since the round began waits for delivery without a hold or has a `pushed_ref`, and every delivery is `delivered` or
`refused`. No review of the head runs. A conflict retry after a land hand-off needs a remaining land fix attempt.

*Once.* `AUTOMATIC_RETRY` is a milestone of the item: phase `review`, or `land` for a clear land; the reason names the change, the correlation is
`auto-retry:<head>:<repair or continue>`, and no person is named. It is written under the item lock, in the transaction that starts the build or opens the
gate, so a mark without its effect cannot exist. For one generation and one held head there is at most one repair mark and one continue mark. "Once" is read from
the history, never from the correlation, and a Recheck does not renew it. The events after the mark are the ordinary ones: `PHASE_STARTED` review
(not when it is active), `REVIEW_FIX_REQUESTED` and `PHASE_STARTED` build; `PHASE_STARTED` and `PHASE_COMPLETED` review and `GATE_OPENED` land;
or `GATE_OPENED` land. A try never merges and never uses an earlier approval. A repair that started from land is a review fix: when it fails, the item
waits at review.

*The limits stay.* The limits of the stored policy are asked first, before anything is read from the tracker. The try itself is decided on the policy of now, its limits included. After a hand-off, when a limit is used up and a change is there, the item is handed over once more with
`review_fix_conflict_limit_reached`, `review_fix_item_limit_reached` or `land_item_limit_reached`, with no mark and no round, and "Raise limits" is offered. A try that
could not start for another cause (the ticket or a file list cannot be read, a label is gone) is looked at again after 15 minutes, or at once when
the item, the head, the base commit, the merge state or the policy differs. That is kept in memory only.

**What the item says of it.** `GET /api/work-items/{id}` has `automaticRetry`, null in the list and in every state that the rule does not cover. It is
computed from the same functions as the watch, with no remote call:

| Component | Values |
|---|---|
| `state` | `waiting`; `used` (a repair mark exists for this head); `limit` (a limit stops every start that is left, or the item was handed over for one; it comes before `used`); `person` (nothing starts by itself) |
| `waitsFor` | what can still start now, of `status`, `conflict`, `base_files`, `review`, `land`; empty unless `waiting` or `used`. `base_files` stands in place of `conflict` when an older base commit was merged already |
| `change`, `at` | the reason and the time of the repair mark; null unless `used` |
| `busy` | a run, a delivery, a fix or a review is at work, and nothing starts before it ends; false when nothing is waited for |

`cs.registry-integration` carries `RepositoryRegistration`, keyed by registration UUID (not a
review id). Its `type` discriminator is `RepositoryRegistration`; fields are `registrationId`,
positive monotonic `revision`, `providerType`, nullable `forgeOrigin`, `scope` (`repo`/`org`),
`target`, `enabled`, `deleted`, nullable `repositoryId`, `eventKind` (legacy default REVIEWER),
and nullable `sourceId`. The gateway outbox publishes only after its SQL transaction
commits and marks sent only after broker acknowledgement. The orchestrator accepts newer
revisions transactionally. New records reject blank origins while allowing null. At legacy
ingress the bridge converts blank origins to null before strict record decoding, then records
`registration_origin_unknown` and acknowledges the snapshot. Missing origins are never inferred
from account workspace equality; they remain operator-visible pending mappings for repair.

This is an integration snapshot, not a domain event or a new aggregate. Webhook keys and secrets
never cross the channel. Failed processing uses `cs.dlq`; the discriminator routes manual replay
back to cs.registry-integration.

Slice 2 sends signed SCM ingress on cs.repository-integration as RepositoryDelivery, with the
RepositoryDelivery discriminator, repositoryId (nullable for legacy/org hooks), registrationId,
registrationRevision, providerType, forgeOrigin, eventKind, deliveryId and the existing typed
IntegrationEvent. Gateway deliveryId is the SHA-256 of the signed request bytes. A manual review
uses its explicit repository UUID. The consumer resolves full forge identity, verifies any
explicit UUID and repository state, then applies REVIEWER lifecycle handling or forwards FACTORY
activity to cs.repository-activity for the existing activity publication. M3's `WorkActivityConsumer`
independently consumes FACTORY `RepositoryActivity` envelopes directly from cs.repository-integration
under the `spire-orchestrator-work-activity` group, rechecking registration and repository identity.
It does not consume cs.repository-activity. ISSUE routes through the bound work-source ingress to
cs.work-integration rather than the SCM review path.

FACTORY `RepositoryActivity` carries optional `attribution` with `bot`, a nullable account `login` and a
controlled `action` description. Missing attribution on older deliveries or other adapters supplies no
bot evidence. Authorization and machine matching still use `actorId`. The routing `kind` is unchanged.
A comment also carries `command` or null: `word`, the word it starts with (`approve`, `reject`, `fix`, `review`, `finding`), and
`unrestricted`, true only when every reader of the pull request can read the comment. Without it the ticket gets no reply,
and with it only when the ticket is in the same repository on a forge whose issues and pull requests have the same readers
(`WorkCommandReplies.ticketMayAnswer`). The command is settled with its receipt in both cases.
`fixCommand` keeps its meaning: `/fix` where the deployment accepts it. `SlashCommand` (`spire-worksource`) is the one
list of these words; a new command must be added there, or it counts as a takeover.
For verified GitHub activity, only root `sender.type` equal to `Bot` qualifies. Only when the field is
absent can an exact terminal `[bot]` on the sender login qualify. The adapter distinguishes reviews,
inline and conversation comments, branch pushes and pull request updates without copying comment text.

New deliveries for unknown repositories produce Attention with their incoming registration and
prefilled coordinates. Unknown origins remain repairable, never inferred from namespace equality.
Old raw SCM messages on cs.integration fail with a provenance reason and enter cs.dlq; operators
must redeliver through a verified webhook. DLQ replay of RepositoryDelivery returns to its new
topic with provenance intact. Worker integration-result channels and old review IDs stay intact.

**Upgrade order:** provision cs.registry-integration, cs.repository-integration and
cs.repository-activity and their producer/consumer ACLs when auto-creation is disabled. Upgrade
gateway first: new ingress can wait durably on its new topic while the old orchestrator runs.
Then upgrade orchestrator (the new input begins at earliest), then the UI. Upgrading orchestrator
first would dead-letter still-legacy gateway deliveries. Retain database/keyset backups; an
application-only downgrade is not an ingress rollback because the wire topic changed.

**API cutover:** account ProviderInput/ProviderView have no workspace. Account create/update
accept an optional validationRepositoryId query parameter for account-less token validation;
it must name the same forge kind and origin and creates no binding. Stored account checks may
use one of that account's explicit repository bindings as validation scope. Scope introspection
remains advisory; an unobserved report never establishes permission.

Manual registration without a URL and POST /api/runs require repositoryId. Supplied coordinates
must agree with it; URL preview resolves complete forge identity. Serving views take repositoryId
and read the selected REVIEWER/FACTORY accounts. Missing, disabled and unmapped configurations
cannot dispatch. The repository screen owns coordinates, role bindings and optional per-kind
hooks; legacy organization hooks and origin repair remain at /settings/webhooks.

> The shared kernel every service depends on: identifiers, the event envelope, the event & command
> catalog, the `ReviewLifecycle` decider, the SPI ports, the context-aggregation policy, topics, and
> the Bitbucket **Cloud** mapping. Companion to [EVENT-MODEL.md](EVENT-MODEL.md) (the narrative slices)
> and [ARCHITECTURE.md](ARCHITECTURE.md). Status: design — pre-implementation.

## 1. Conventions

- **Two event kinds.** *Integration events* cross a system boundary (ingress from SCM, results from
  workers, egress). *Domain events* are appended by an **aggregate** and are the source of truth for
  its state. Only the aggregate writes its own domain-event stream (single-writer → clean optimistic
  concurrency); workers never write aggregate streams directly.
- **Naming.** Events = past tense (`ReviewRequested`). Commands = imperative (`RequestReview`).
- **Everything is keyed by `reviewId`** for per-PR ordering (partition key on every topic).
- **Idempotent by `eventId`** at every consumer; re-delivery is safe.
- **Additive evolution only** — new optional fields; breaking changes get a new `eventVersion` + an upcaster. Published events are never mutated.

## 2. Identifiers

| Id | Shape | Notes |
|---|---|---|
| `RepoRef` | `{workspace}/{repoSlug}` | Bitbucket Cloud workspace + repo |
| `prId` | `long` | Bitbucket PR number, unique within a repo |
| `reviewId` | `review::{workspace}/{repoSlug}#{prId}` | **aggregate stream id** — one `ReviewLifecycle` per PR |
| `commit` | provider head identifier **as delivered** (12-char short hash on Bitbucket Cloud) | the PR **head** commit a run targets; the idempotency/supersede key. Expanded to the 40-char SHA only in the worker where an outbound API requires it (ADR-013) |
| `threadRef` | opaque thread handle (`ThreadRef`) | conversation anchor — comment id on BB/GH/DC, discussion_id on GitLab (SCM-MAPPING §6) |
| `eventId` | UUID | globally unique; dedup key |
| `correlationId` | = `reviewId` | threads the whole flow across services |
| `causationId` | UUID | the command/event that caused this one |

## 3. Event envelope

Every event (integration or domain) is wrapped:

```
{
  eventId: UUID,          // dedup key
  eventType: string,      // "ReviewRequested"
  eventVersion: int,      // schema version, starts at 1
  streamId: string,       // aggregate id (domain) or source id (integration)
  sequence: long,         // per-stream monotonic (domain events only; optimistic concurrency)
  occurredAt: Instant,    // producer clock
  correlationId: string,  // = reviewId
  causationId: UUID,      // parent event/command id
  actor: string,          // "system" | "bot:<name>" | "webhook" | "operator:<sub>"
  payload: { … }          // type-specific, below
}
```
`globalPosition` (a monotonic long) is assigned by the event store on append and used by the dispatcher; it is store metadata, not part of the published payload.

## 4. Event catalog

### Integration events (ingress / worker results / egress)

| Event | Producer | Payload (beyond envelope) |
|---|---|---|
| `PullRequestEventReceived` | `spire-gateway` | repo, prId, action(`OPENED`/`UPDATED`), title, description, sourceBranch, targetBranch, **diffRefs{baseSha,startSha,headSha}** (populate what the provider gives), author{**providerUserId,username,displayName**}, htmlUrl |
| `AuthorReplied` | `spire-gateway` | repo, prId, reviewId, **threadRef**, commentId, text, author{providerUserId,username} |
| `PullRequestClosed` | `spire-gateway` | repo, prId, reason(`MERGED`/`DECLINED`) — triggers the cancel saga (ADR-013); for a pull request a work item delivered, also the land observation (M4 land §7.8). `found` (null for a webhook's close and in older messages) = lastReport, how: the orchestrator sends the same event for a close that a read of the forge found, because a forge does not send a failed delivery again (below, "A close that no webhook reported") |
| `ManualCommandReceived` | `spire-gateway` | repo, prId, command(`review`/…), args, author{providerUserId,username} — parsed from a `/command` PR comment; the saga maps `review` → `RequestReview{force=true}` |
| `PushReceived` *(P3)* | `spire-gateway` | repo, ref, commits[] |
| `ChecksChanged` | `spire-gateway` | repo, headCommit — a GitHub `check_suite` (completed) or final `status` on the Reviewer webhook. Only wakes the reviews waiting on that head (review waits for CI, V121); the orchestrator's own read of the checks decides |
| `DiffFetched` | `spire-review-worker` (via `DiffSource`) | reviewId, prId, commit, changedFiles, languages[], sizeBytes, truncated — **metadata only; no diff content** (deliberate two-fetch: content is re-fetched by commit at generate time; a 404 on re-fetch means the commit was force-pushed away → treat as superseded) |
| `ContextRequested` | `spire-context-worker` | reviewId, repo, prId, commit, **references[]**, **expectedSources[]**, **scmType** — fan-out signal each `ContextProvider` subscribes to (§8) |
| `ContextContributed` | each `ContextProvider` | reviewId, source(`JIRA`/`CONFLUENCE`/`GITHUB_ISSUES`/`GITLAB_ISSUES`/`RULES`/`CODE`/`MEMORY`), status(`OK`/`EMPTY`/`ERROR`), items[], latencyMs |
| `ContextAssembled` | aggregator | reviewId, prId, commit, contextRef, contributingSources[], missingSources[] |
| `ReviewGenerated` | `spire-review-worker` (via `LlmProvider`) | reviewId, prId, commit, findings[] (inline `ReviewResult`, small; it also carries truncated, degraded and **omittedFiles[]**, the paths the model did not fully see because the diff exceeded the review input limit, empty when nothing was cut, and missing in an older result, which reads as empty; and **clippedInputs[]**, the prompt inputs cut to their budget — `diff`, `context`, `code_context`, `prior_findings` — where only a cut diff holds an approval, read as empty when missing; and **failedAgents[]**, each `{agent, reason}` of a review agent that did not finish — an agent name or `(combined call)` — empty unless agents ran separately and one failed, read as empty when missing; a review with one never approves and is never labelled `review: approved`, reason `agent_failed` — review agents increment 2; and **deltaFrom**, the last reviewed head when the model read only the change since it, null when it read the whole change or in an older result, which the orchestrator names in the posted round line — round-aware re-review; and **declinedMatched[]**, each `{path, line, severity, message}` of a new finding the worker did not post because it matched a declined finding, named in the posted body, empty when missing — round-aware re-review slice 3; and **listed[]**, the new findings (each a `Finding`) a re-review bound did not post, in review order, drawn with their lead after the summary when it is posted so a learned preference can hide one first, empty when missing or when the list did not fit — artyomsv/code-spire#529; unused since the severity ladder; and **deferred[]**, the new Blocker, Major and Minor findings this round did not post, at most 50, the most severe first, stored for the review page and empty when missing — severity ladder), summary, model, tokensIn, tokensOut, costMillicents, verdicts[]? (reconciliation verdicts — ADR-019; an ACKNOWLEDGED one carries **decline?** `{source: RECONCILE|REPLY|THREAD_RESOLVED, actorId, actorHandle}`, who declined it, missing on any other verdict and in an older event — round-aware re-review slice 3), reconcileUsage? (reconcile LLM call usage — ADR-019), **run?** (the run whose `GenerateReview` this answers, 2026-12-22: an earlier run's answer on the same commit is charged and then dropped, as for `FindingsVerified`; null from an older worker reads as the current run) |
| `ReviewFailed` | any worker | reviewId, commit, phase, error, retryable, attempt, credentialRejected, llmKeyId? (the pool id of the API key a failed `generate` was sent with, so that key is checked at its vendor; null for any other phase), runToken? (the posting command’s run token for post-comments), dispatchRevision (zero for older records), contentCreationLimited (false for older records), retryAfterSeconds? (nonnegative provider delay for posting). A post-refused failure indicates a definitive refusal. A post-comments failure may follow acceptance. |
| `AgentsPlanned` | `spire-review-worker` | reviewId, prId, commit, run, separate[] (the agents that run alone: built-ins in their order, then repository agents by name), combined (true when the combined group still has agents), verdicts[] and reconcileUsage? (the lead's one reconcile, charged `RECONCILE` under the bare slot), contextRef and agents (the lead's `ReviewAgents`, so every agent command plans alike) — emitted instead of a review call when the plan fans out (review agents increment 2b); never when nothing runs alone, which is today's `ReviewGenerated` path; **harness?** (review agents increment 3: true when a harness review planned separate runs; then `combined` means the lead run exists, the combined group or the one reconcile, `verdicts` is empty and `reconcileUsage` null; absent reads false) |
| `AgentReviewGenerated` | `spire-review-worker` | reviewId, prId, commit, run, agent (null = the combined group), attempt, findings (a count: the answer itself is stored encrypted under the agent's claim), usage? (charged `REVIEW` under `<commit>[#runN]@<agent>`, the bare slot for the combined group, outside the stale-run guard), failure? (null on success: `the call failed: …`, `expired before it started`, `not in this review's plan`, `its stored answer could not be read`, `the call's outcome is unknown`: a copy of an attempt whose owner died mid-call, after its lease, settles that attempt with this failure, not retryable, and never calls again), retryable; **verdicts[]?** (increment 3: the harness lead run's verdicts on a re-review; absent reads none. A harness agent run's answer carries no usage: the run plane charged the run) |
| `FindingsMerged` | `spire-review-worker` | reviewId, prId, commit, run, result (the merged, de-duplicated `ReviewResult` with 7a, the anchor-collision drop and the scope bound applied once, and failedAgents[]), verdicts[], answered[] (the entries merged, `""` for the combined group; empty = nothing finished, and the review fails) — goes on to the one verify call as a `ReviewGenerated` with no reconcile usage |
| `PostProgress` | `spire-review-worker` | reviewId, commit, runToken, part (last settled, zero before the first), dispatchRevision, resumeAt (UTC instant), contentCreationLimited (true when an early dispatch still owes a content wait). Schedules a continuation without completing the round or spending a failure attempt. |
| `CommentsPosted` | `spire-review-worker` (via `CommentSink`) | reviewId, prId, commit, summaryThreadRef, inline[]{threadRef,path,line}, postedVerdict?, reviewRef?, reviewUrl? (the accepted native review, replayed from the settled worker receipt), threadOutcomes[]? (thread resolution outcomes — ADR-019), labelFailure? (why the verdict label call failed — V120; raises `REVIEW_LABEL_FAILED`), runToken? (the posting run's `PostComments.runToken`: only that run's outcome becomes the next round's complete baseline; absent or stale tokens cannot acknowledge a pending post — V201), dispatchRevision (zero for older records) |
| `ChecksFailedLabelled` | `spire-review-worker` | reviewId, commit, round, outcome (`LABELLED`, `STALE`: the head is another full commit so nothing was written, `FAILED`: including a head the pull request read did not give as a full commit, "head unknown"), labelFailure? — the answer to `LabelChecksFailed`, once per skipped run (a redelivery repeats the recorded outcome). The orchestrator writes a history line and, for `LABELLED` or `FAILED`, `review_status.label_failure` guarded by commit and `run_round` (raises `REVIEW_LABEL_FAILED`) |
| `FollowUpGenerated` | `spire-review-worker` | reviewId, threadRef, answerText, decision? (a `Decline` with source `REPLY`, only when the answer withdrew the thread's finding with a last line `DECISION: withdrawn` after a reply by a person with push access; `DECISION: stands` and `DECISION: fixed` decline nothing, and a fix is left to the next review; the line is never posted; the orchestrator records it as `RecordFindingDeclined` — round-aware re-review slice 3) |
| `FollowUpPosted` | `spire-review-worker` (via `CommentSink`) | reviewId, threadRef, commentId, countsTurn, triggeringCommentId — countsTurn is true on every event emitted since the turn receipts (V110) exist, so the orchestrator counts the answer as a turn once; absent (false) on an event recorded before them, which is filed and never counted (ADR-050, step 7). triggeringCommentId (nullable, PR #457) names the reply answered: the orchestrator ends only that reply's "responding" mark (V122 `review_answering`); absent on an event from before it, which ends every mark of the review |
| `FollowUpDeclined` | `spire-review-worker` | reviewId, threadRef, triggeringCommentId, reason (`NO_THREAD_SOURCE`, `MULTI_PARTY_NO_MENTION`, `ALREADY_ANSWERED`) — the worker stayed quiet on an `AnswerFollowUp` or a `PrepareHarnessReply`; nothing was posted and no model called. The orchestrator ends only this comment's outstanding reply and, when that removed its row, files "reply not answered: …" under the conversation root once (not for `ALREADY_ANSWERED`, a redelivery of an answered comment; a redelivered or late decline finds no row and files nothing) (V122 `review_answering`: `answering` stays up while another reply is outstanding); deliberately not `FollowUpPosted`, so no turn is counted |
| `TurnCapNotified` | `spire-review-worker` (via `CommentSink`) | reviewId, threadRef, commentId — deliberately not `FollowUpPosted`: the hand-off notice must not consume a conversation turn. It leaves `answering` alone: a cap notice never set it |
| `ArchivedNotified` | `spire-review-worker` (via `CommentSink`) | reviewId, threadRef? (null → top-level), commentId |
| `FindingConfirmed` | `spire-review-worker` (via `CommentSink`) | reviewId, threadRef, commentId — deliberately not `FollowUpPosted`; links the confirmation back to the conversation root so a reply to it (on an SCM that threads by immediate parent) is still recognized |
| `FindingRefused` | `spire-review-worker` (via `CommentSink`) | reviewId, threadRef, commentId — same non-turn-consuming, link-back-to-root shape as `FindingConfirmed` |
| `HarnessReviewPrepared` | `spire-review-worker` | reviewId, prId, commit, round, kind (`REVIEW` or `RECONCILE`), inputs (`HarnessReviewInputs`: `context.md`, on a re-review `prior-findings.md`, and, on a single run (no entry), `decided-findings.md` when the pull request has declined findings (`PriorRun.decided`), at most 352 KiB in total, plain text, never a diff; `toString` prints sizes) — harness reviews, step 6; **entry?** (`HarnessAgentEntry`: agent (null for the lead), attempt, paths (a separate repository agent's globs, for the prompt's pathspec); review agents increment 3; absent is today's single run); **deltaFrom?** (the last posted head when that review read the whole change (`PriorRun.complete`), the forge confirms it is an ancestor, the change since it is all in the pull request's own diff (a target merge or an undone change of the pull request gives none), and the target branch head that review saw (claim `base#target`) is today's or an ancestor of it; the launch uses it only from round 2, as the preamble's diff commands (the pull request's hunks that overlap the change since that head); absent is the whole change; round-aware re-review slice 2) |
| `FindingsVerified` | `spire-review-worker` | reviewId, prId, commit, run (the run that sent the command: the VERIFY charge is keyed to it, and only that run posts the answer), result (`ReviewResult` without the findings the verify call refuted, counted on `verifyDropped`; unchanged with an input note when the verify could not run), verdicts[] (carried from `ReviewGenerated`), verifyUsage? (the verify call's usage, charged as `VERIFY`; null when nothing was paid for) — review quality 7c |
| `HarnessReviewGenerated` | `spire-review-worker` | reviewId, prId, commit, round, result (`ReviewResult`), verdicts[] — the harness answer parsed by the API path's own parsers; applied as a `ReviewGenerated` with no `reconcileUsage`, since the run was charged once |
| `HarnessReviewFailed` | `spire-review-worker` | reviewId, commit, round, phase (`harness-prepare` or `harness-finish`), error, retryable, credentialRejected — the worker could not prepare or finish a harness review; applied as a `ReviewFailed` (attempt 1) under the review's round lock only for its own round, so a late failure of an ended round never fails or retries the current one (review of PR #370); **entry?** (increment 3: the agent entry whose prepare or finish failed; absent is today's single run) |
| `HarnessReplyPrepared` | `spire-review-worker` | reviewId, prId, commit (the pull request's head the worker read, which the reply run checks out), threadRef (the conversation root), triggeringCommentId, round, inputs (`HarnessReviewInputs` holding `thread.md`: the anchor, the review's other findings and the thread, fenced, at most 96 KiB) — harness reviews, step 7 |

> Only the **assembled context** is offloaded to the object store (encrypted, referenced by `contextRef`)
> so events stay small. **Diffs are never stored** (re-fetched by commit); **findings** ride inline in
> `ReviewGenerated` (small) and are projected to the `review_finding` read model. See DATA-MODEL.md.

### Domain events (appended by the `ReviewLifecycle` aggregate)

| Event | Meaning |
|---|---|
| `ReviewRequested` | a run started for `commit` (trigger OPENED/UPDATED) |
| `ReviewSuperseded` | a newer commit arrived mid-run; the old run is abandoned |
| `ReviewOutcomeRecorded` | the aggregate acknowledges a produced review for `commit` |
| `ReviewCompleted` | comments posted; run done; `commit` added to reviewed set (carries `summaryCommentId` so `evolve` can fold it into state) |
| `ReviewFailedTerminally` | automatic attempts ended in the named phase |
| `ReviewPostingResumed` | saved post resumed on the same commit and round |
| `ReviewCancelled` | the PR was closed/merged/declined mid-run (or an operator cancelled); run abandoned |
| `ThreadOpened` | a conversational thread was started |
| `FollowUpRecorded` | a follow-up answer was posted in a thread |
| `ConversationFindingRaised` | a human ran `/finding` in a thread; anchor + severity only — no `message` (may quote source, stays out of the replayable log, DATA-MODEL §5) |
| `FindingDeclined` | a person with push access declined the finding of a thread (source `RECONCILE`, `REPLY` or `THREAD_RESOLVED`); threadRef, path, line, severity, source, actorId (stable id), reviewRound — no message, no reason, no handle; never for a BLOCKER, once per thread (round-aware re-review slice 3) |

## 5. Command catalog

**Action commands** (to workers/adapters — cause side effects, produce *integration* result events):

| Command | Handler | Payload |
|---|---|---|
| `FetchDiff` | `spire-review-worker` | reviewId, repo, prId, commit |
| `GatherContext` | `spire-context-worker` (fan-out) | reviewId, repo, prId, commit, **references** (`Set<String>`), contextCredential, **scmType** — the platform the review runs on, so a repo-relative reference (an issue number) is not resolved against the wrong host's same-named repo |
| `GenerateReview` | `spire-review-worker` | reviewId, prId, commit, contextRef, attempt, providerOverride? (set by the fallback saga on retry; worker re-fetches the diff by commit), priorRun? (prior posted run's findings — ADR-019), llmCredential (the encrypted `LlmCredential`: type, baseUrl, apiKey, model, temperature, maxTokens?, profile, **maxInputTokens?** (the catalog context window minus the output cap the call sends; null when the window is unknown) and **diffTokenCap?** (the Review diff limit, app setting `review.diff-limit-tokens`; null when unset). Both are null in a credential packed before them, which the worker reads as today's fixed diff budgets; an older worker ignores them. The same values ride every pack, `AnswerFollowUp` included, but only REVIEW and RECONCILE size their diff by them), **agents?** (`ReviewAgents`: run (from 1), depth (`ECONOMY`, `STANDARD` or `THOROUGH`, the repository's "Review depth", V130; when the plan runs an agent alone the command reconciles and emits `AgentsPlanned` instead of a review call) maxRepoAgents (0–16, Settings → General "Max repository agents per review", app setting `review.max-agents`) and separateRuns (set by an orchestrator that holds a fan-out; absent reads false, and the worker then never emits `AgentsPlanned`: roll the orchestrator first); missing from an older orchestrator reads as run 1, Economy, 4 — never 0. The worker caps the context's repository agents to maxRepoAgents once, before any prompt is built — review agents increment 2), **reviewRound?** (`ReviewRound`: number from 1; majorBlocksFrom, 0 or 2 to 6: from it a new finding is posted only when it is a Blocker or a Major on a changed line; **blockersFrom**, 0 (never) or 2 to 20: from it only a new Blocker is posted — an older orchestrator sends it as `roundLimit`, which reads as blockersFrom; **documentsBlock**, absent reads false: a finding in a document is then posted in round 1 only, except a SECURITY Blocker; the whole value absent reads as the rule before rounds — round-aware re-review and severity ladder. The result's `limitHeld` is 0 from 2026-12-16 and no reader acts on it; a `FULL` round, round 1 or the first after a reset, bounds nothing and always calls the model) |
| `GenerateAgentReview` | `spire-review-worker` (lane `cs.agent-reviews`) | reviewId, repo, prId, commit, run, agent (null = the combined group), attempt (1, or 2 after a retryable failure), contextRef, agents (`ReviewAgents`), priorRun?, verdicts[] (the reconcile's, for the "already reported" list), reviewPrompt?, lensAdditions?, notAfter (the fan-out's deadline: a command still queued too close to it makes no call), scmCredential, llmCredential, replayOnly (absent = false), reviewRound? (from round 2 the agent reads its slice of the change since the last reviewed head; absent reads the whole change; round-aware re-review slice 2) — one per fan-out entry, sent once after the spend gate (review agents increment 2b). A replay-only copy (no credentials, no gate) is sent to a silent entry a claim lease after the deadline and again each lease while it stays silent, up to three leases after the deadline: the worker announces the answer or failure its claim keeps for that attempt, or does nothing; it never claims or calls the model (review of PR #502, H-1). The worker claims `LLM:agent:<name>#<run>` or `LLM:combined#<run>` for the command's attempt (the row records the owning attempt; a failed attempt keeps its failure there, only the next attempt takes it over, and an older attempt never does) (run-bound, so an earlier run's queued command never fills this run's slot), recomputes the plan and refuses an entry it does not hold |
| `MergeFindings` | `spire-review-worker` | reviewId, repo, prId, commit, run, answered[] (`""` = the combined group), failed[] (`{agent, reason}`), priorRun?, verdicts[], scmCredential — sent when every entry answered or failed; no claim and no paid call, so a re-sent one recomputes the same result; **harness?** (increment 3: read the answers under `harness:agent:<name>#<round>` and `harness:lead#<round>`, the agent lane's encrypted format; no reconcile clipping; absent reads false), **reviewRound?** (as on `GenerateReview`) |
| `VerifyFindings` | `spire-review-worker` | reviewId, repo, prId, commit, run, result (the API review's `ReviewResult`, inline), verdicts[], scmCredential, llmCredential — sent on an API `ReviewGenerated` with a MINOR or higher finding, after the same pre-spend checks as `GenerateReview`; one paid call checks each such finding against its file's diff (review quality 7c). Its own command, so `GenerateReview`'s two-call ack budget is unchanged |
| `PostComments` | `spire-review-worker` | reviewId, repo, prId, commit, runToken? (the native review delivery identity on this head), findings[] (inline — same `ReviewResult` as `ReviewGenerated`; findings are not stored as blobs, ADR-011), verdicts[]? (follow-up reconciliation verdicts — ADR-019), priorSummaryRef? (summary comment to update in place on follow-up review), verdictLabels? (the repository's "Verdict labels" — V120; null is off; false for an approving review that is partial, i.e. its result is `truncated` or names `omittedFiles`: such a review is posted with verdict COMMENT and never labelled `review: approved`, while a blocking one still requests changes — PR 456), declined[]? (the pull request's declined findings, `DecidedFinding` with threadRef and decline, which the body lists as "Declined (N)"; empty when missing — round-aware re-review slice 3), dispatchRevision (zero for older records). The worker looks for an unconfirmed review by run and part before reporting failure. A confirmed review with unreadable threads stays pending until its references are known (ADR-047, artyomsv/code-spire#727) |
| `AnswerFollowUp` | `spire-review-worker` | reviewId, repo, prId, threadRef, question, replyAuthor? (the triggering comment's author, no email; the answer opens with the forge's mention of them) — the worker fetches the thread history from the SCM on demand (no blob; same re-fetch philosophy as diffs) |
| `NotifyTurnCap` | `spire-review-worker` | reviewId, repo, prId, threadRef, turnCap — fixed-text hand-off notice, no LLM credential; the worker claims once per thread (the slot is the thread ref) so later replies to a capped thread post nothing |
| `NotifyArchived` | `spire-review-worker` | reviewId, repo, prId, threadRef? (null → top-level PR comment) — fixed-text retirement notice, no LLM credential; claimed once per review (ADR-024) |
| `LabelChecksFailed` | `spire-review-worker` | reviewId, repo, prId, commit, round — the head's checks failed and run `round` was skipped (V121), sent once by the call that ended the run, only with Verdict labels on and Start review "After checks finish". The worker claims `LABEL_CI_FAILED#<round>` once, reads the pull request's head right before writing and writes nothing unless it is exactly the full SHA `commit` (a missing or short head counts as unknown); the receipt survives a dashboard Re-run; otherwise sets `review: ci-failed` through `setVerdictLabel` (every other `review: ` label removed), posts nothing, and answers `ChecksFailedLabelled`; best effort |
| `ConfirmFinding` | `spire-review-worker` | reviewId, repo, prId, threadRef, triggeringCommentId, severity, path, line — fixed-text confirmation that a `/finding` was filed, no LLM credential; claimed per triggering comment, so a second finding in one thread gets its own confirmation |
| `RefuseFinding` | `spire-review-worker` | reviewId, repo, prId, threadRef — fixed-text refusal that a `/finding` had nowhere to anchor, no LLM credential; only emitted when there is a thread to reply into (a bare timeline note otherwise) |
| `PrepareHarnessReview` | `spire-review-worker` | reviewId, repo, prId, commit, contextRef?, scmCredential, priorRun?, round (from 1), kind — `RECONCILE` exactly when `priorRun` has findings, `REVIEW` otherwise, `FOLLOWUP` refused; maxRepoAgents? (the same setting as `GenerateReview.agents`; missing reads as 4; the worker caps the agents' input files by it); `toString` prints neither the credential nor a finding; **agents?** (increment 3: `ReviewAgents` from an orchestrator that can hold separate harness runs; with `separateRuns` the worker plans, and when an agent runs alone it emits `AgentsPlanned` with `harness` and writes no inputs; absent never fans out) and **entry?** (one agent run to prepare: its files only; a separate agent's run is a `REVIEW` that may carry the prior findings, written as `reported-findings.md`, never judged). Sent by the orchestrator from increment 3b |
| `FinishHarnessReview` | `spire-review-worker` | reviewId, repo, prId, commit, round, kind, answerText? (null: the answer was over the cap), usage, scmCredential — `toString` prints the answer's length and never the answer or the credential; **entry?** (increment 3: one agent run's answer: tagged in code, capped, stored encrypted, answered with `AgentReviewGenerated`; no 7a and no scope bound, which the merge applies once), **reviewRound?** (as on `GenerateReview`) |
| `PrepareHarnessReply` | `spire-review-worker` | reviewId, repo, prId, threadRef, triggeringCommentId (non-blank), scmCredential, mentioned, round (from 1), otherFindings[], retry (`ReplyRetry`: maxAttempts, backoffBaseMs, backoffFactor), replyAuthor? (the triggering comment's author, no email; the answer opens with the forge's mention of them) — a reply on a harness: the worker fetches the thread, applies "smart 1:1", claims `followup:<commentId>` and answers `HarnessReplyPrepared`; `toString` prints neither the credential nor a finding |
| `PostHarnessReply` | `spire-review-worker` | reviewId, repo, prId, threadRef, triggeringCommentId, answerText (non-blank), scmCredential, retry — post-only: the reply run's answer, posted under the same claim and answered with `FollowUpGenerated` (no usage: `ReviewRunCharges` charged the run) and `FollowUpPosted`; `toString` prints the answer's length |

**Record commands** (to the `ReviewLifecycle` decider — append *domain* events):

| Command | Guard → Emits |
|---|---|
| `RequestReview{commit,trigger,force}` | new commit → `ReviewRequested`; if newer run active → also `ReviewSuperseded`; `force=true` bypasses the reviewed-commit idempotency (FR-12). The triggers `rerun_full` (the dashboard's Re-run as full review) and `retarget` (the target branch changed) start the round count again (round-aware re-review slice 4; `review_status.round_base`) |
| `CancelReview{reason}` | REVIEWING → `ReviewCancelled` (from `PullRequestClosed` or an operator action) |
| `SkipReview{commit,round,reason}` | commit==current AND round==the current round → `ReviewCancelled{reason}` (review waits for CI: the head's checks failed; reason `CHECKS_FAILED`, projected as `skipped`; a skip for a replaced head → no-op). A skipped head whose checks later read green is reviewed again by `ReviveReview` (below; ADR-047, amended 2026-12-10) |
| `ReviveReview{commit,round,reason}` | status==CANCELLED AND the reason the run ended with == reason (`CHECKS_FAILED`) AND commit==current AND round==the current round → `ReviewRequested{commit,"checks-passed"}`; anything else (an operator's stop, a close, a newer commit or round, a revival already made) → no-op. The state folds the reason of the `ReviewCancelled` that ended the current run (`cancelReason`), cleared by the next `ReviewRequested`, and the trigger of the `ReviewRequested` that started it (`runTrigger`) |
| `ResumePosting{commit,round}` | current failed posting round only → `ReviewPostingResumed{commit,round}` |
| `RestartReview{commit,round}` | status==FAILED AND phase differs from post-comments AND commit==current AND round==the current round → `ReviewRequested{commit,"auto-restart"}`; anything else (a Re-run, a newer commit, a restart already made) → no-op. Sent only by the restart the saga scheduled: a refusal ends a run as FAILED too, and only the saga knows why (ADR-016, amended 2026-12-12) |
| `ContinueReview{commit,trigger,seenRound,seenCommit}` | round==`seenRound` AND current commit==`seenCommit` (null before the first round) → as `RequestReview{force=true}`; anything else (a push or a Re-run was admitted since the item looked) → no-op. The round of a work item after Continue (artyomsv/code-spire#774) |
| `RecordReviewOutcome{commit,findingsCount,summaryDigest}` | commit==current → `ReviewOutcomeRecorded` (aggregate keeps only a digest, not the findings) |
| `RecordCommentsPosted{commit,summaryCommentId,count}` | commit==current → `ReviewCompleted` |
| `RecordFailure{commit,phase,retryable}` | commit==current AND !retryable → `ReviewFailedTerminally` (stale failure from a superseded run → no-op) |
| `OpenThread{threadRef,parentCommentId}` | → `ThreadOpened` |
| `RecordFollowUp{threadRef,commentId}` | → `FollowUpRecorded` |
| `RaiseConversationFinding{threadRef,path,line,severity,message,triggeringCommentId}` | `triggeringCommentId ∉ raisedFindingComments` → `ConversationFindingRaised` (redelivered comment id → no-op) |
| `RecordFindingDeclined{threadRef,path,line,severity,source,actorId,reviewRound}` | severity ≠ BLOCKER, a thread, and the thread not yet declined → `FindingDeclined` (otherwise no-op) |

Sagas translate integration result events → the next Action command *and* the matching Record command
(e.g. on `CommentsPosted` → `RecordCommentsPosted`; on `PullRequestClosed` → `CancelReview`; on
`ManualCommandReceived{review}` → `RequestReview{force=true}`). Fine-grained progress (diff fetched,
context assembled) lives in the **read model**, not the aggregate — the aggregate holds only
decision-relevant state.

### Manual posting recovery

An open, unarchived failed review with a readable matching hold exposes `postingRetry` on
the review detail GET. It contains `reviewId`, `head`, `runToken` and integer `revision`.
The dashboard sends that object unchanged as JSON to
`POST /api/reviews/{workspace}/{slug}/{pr}/retry-posting` (spire-admin). A missing or
unreadable hold yields `postingUnavailable` with a safe explanation instead.

HTTP 202 means scheduled. HTTP 403 denies a viewer. HTTP 409 explains a stale binding,
unavailable data, changed or closed PR, failed live check or ineligible round. Each click
must match the current failure, even after another failure on the same head and token.
The scheduler dispatches only the held `PostComments` with fresh credentials. A retry
preserves the verdict decision and incurs no new review, verification or harness charge.
Re-run remains a separate paid action.

## 6. `ReviewLifecycle` decider

**State**
```
reviewId, repo, prId
status: IDLE | REVIEWING | COMPLETED | FAILED | CANCELLED
failurePhase: string | null
currentCommit: sha | null
reviewedCommits: Set<sha>          // idempotency across redeliveries
summaryCommentId: string | null
threads: Map<threadRef, {status, lastCommentId}>
raisedFindingComments: Set<commentId>  // idempotency for /finding, same shape as reviewedCommits
```

**decide(command, state) → events**

| In state | Command | Guard | Emits | Next state |
|---|---|---|---|---|
| any | `RequestReview{c, force=false}` | `c ∈ reviewedCommits` or `c == currentCommit` | `[]` (idempotent no-op) | — |
| any | `RequestReview{c, force=true}` | — (bypasses reviewed-commit idempotency, FR-12) | (`ReviewSuperseded{currentCommit}` if a run is active) + `ReviewRequested{c}` | REVIEWING, currentCommit=c |
| | | | *note: forcing while `c == currentCommit` is mid-run deliberately yields `ReviewSuperseded{c}` + `ReviewRequested{c}` — a commit superseding itself, modeled as **restart the run*** | |
| `REVIEWING` | `RequestReview{c}` | `c != currentCommit` | `ReviewSuperseded{currentCommit}` + `ReviewRequested{c}` | REVIEWING, currentCommit=c |
| `IDLE/COMPLETED/FAILED/CANCELLED` | `RequestReview{c}` | new commit | `ReviewRequested{c}` | REVIEWING, currentCommit=c |
| `REVIEWING` | `RecordReviewOutcome{c}` | `c == currentCommit` | `ReviewOutcomeRecorded` | REVIEWING |
| `REVIEWING` | `RecordCommentsPosted{c}` | `c == currentCommit` | `ReviewCompleted{c}` | COMPLETED, +reviewedCommits, summaryCommentId set |
| `REVIEWING` | `RecordFailure{c,retryable=false}` | **`c == currentCommit`** (stale failure from a superseded run → no-op) | `ReviewFailedTerminally` | FAILED |
| `REVIEWING` | `CancelReview{reason}` | — | `ReviewCancelled{reason}` | CANCELLED |
| `IDLE/COMPLETED/FAILED/CANCELLED` | `CancelReview` | — | `[]` (nothing in flight — no-op) | — |
| `REVIEWING` | `SkipReview{c,r,reason}` | **`c == currentCommit` and `r == round`** (`round` counts the `ReviewRequested` folded; a skip decided for a run a newer commit or a re-run of the same head replaced → no-op) | `ReviewCancelled{reason}` | CANCELLED (a redelivered event for `c` stays a no-op; a new commit requests afresh) |
| `CANCELLED` | `ReviveReview{c,r,reason}` | **ended by `ReviewCancelled{reason}`, `c == currentCommit` and `r == round`** (a stop, a close, a newer commit or round → no-op) | `ReviewRequested{c,"checks-passed"}` | REVIEWING, round r+1, cancel reason cleared |
| `FAILED` | `ResumePosting{c,r}` | `failurePhase == post-comments`, current commit and round | `ReviewPostingResumed{c,r}` | REVIEWING, same round |
| `FAILED` | `RestartReview{c,r}` | other failures only, **`c == currentCommit` and `r == round`** (a newer commit or round → no-op) | `ReviewRequested{c,"auto-restart"}` | REVIEWING, round r+1 |
| any | `ContinueReview{c,t,r,s}` | **`s == currentCommit` and `r == round`** (a push or a Re-run admitted meanwhile → no-op) | (`ReviewSuperseded{currentCommit}` if a run is active) + `ReviewRequested{c,t}` | REVIEWING, currentCommit=c, round r+1 |
| any | `OpenThread` / `RecordFollowUp` | — | `ThreadOpened` / `FollowUpRecorded` | threads updated |
| any | `RaiseConversationFinding{threadRef,path,line,severity,message,triggeringCommentId}` | `triggeringCommentId ∉ raisedFindingComments` | `ConversationFindingRaised` (redelivered comment id → `[]`, idempotent no-op) | +raisedFindingComments |
| any | `RecordFindingDeclined{threadRef,path,line,severity,source,actorId,reviewRound}` | threadRef set, severity ≠ BLOCKER, `threads[threadRef].status ≠ DECLINED` | `FindingDeclined` (else `[]`) | threads[threadRef] = `DECLINED` (a later `FollowUpRecorded` keeps it) |

**Invariants**
- One active run per PR; a newer commit supersedes an in-flight run (latest-commit-wins).
- A commit is reviewed at most once (`reviewedCommits`) unless re-review is forced (`force=true`).
- Stale worker results **and stale failures** (`commit != currentCommit`) are ignored — they belong to
  a superseded run and must never flip the state of the current run.
- A closed/merged/declined PR cancels the in-flight run (CANCELLED); a reopened PR starts fresh via
  `RequestReview`.
- Conversational threads never block or change the main `status`.

**Idempotency keys**
- Consumers dedup on `eventId`.
- `RequestReview` idempotent by `(reviewId, commit)` (unless `force`).
- Workers idempotent by `causationId` (never re-fetch/re-generate for the same command).
- Comment posting idempotent by `(reviewId, commit, anchorKey)` persisted **before** the external call,
  with reconcile-on-retry (ADR-013; table in DATA-MODEL §5).

## 7. SPI ports (hand-rolled interfaces)

Core abstractions (in `spire-contract`):
```java
interface Decider<C, S, E> { S initialState(); List<E> decide(C c, S s); S evolve(S s, E e); }
interface View<S, E>       { S initialState(); S evolve(S s, E e); }
interface Saga<E, C>       { List<C> react(E e); }
```

Plugin ports:
```java
interface ScmIngress {                                  // gateway
  boolean verifySignature(RawWebhook raw);
  List<IntegrationEvent> translate(RawWebhook raw);     // → PullRequestEventReceived / PullRequestClosed / ManualCommandReceived / AuthorReplied / PushReceived
}
interface DiffSource {                                  // scm adapter
  ScmType type();
  PullRequest fetchPullRequest(RepoRef repo, long prId);
  Diff fetchDiff(RepoRef repo, long prId, String commit);   // canonical FilePatch list
  Optional<Boolean> isAncestor(RepoRef repo, String ancestor, String head);  // default empty: cannot say (round-aware re-review)
  Optional<Map<String, String>> fetchChangedFiles(RepoRef repo, String base, String head);  // path → content id at head, "" when gone; both names of a rename; default empty: not the whole list (GitHub: 300 files)
}
interface CommentSink {                                 // scm adapter
  ScmType type();
  CommentRef postSummary(RepoRef repo, long prId, String bodyMd);
  CommentRef postInline(RepoRef repo, long prId, DiffRefs refs, InlineAnchor anchor, String bodyMd);
  CommentRef replyInThread(RepoRef repo, long prId, ThreadRef thread, String bodyMd);  // ThreadRef, not bare id
  Author     getPullRequestAuthor(RepoRef repo, long prId);
}   // DiffRefs feeds GitLab/GitHub anchoring; ThreadRef = comment id (BB/GH/DC) or discussion_id (GitLab). See SCM-MAPPING.md
interface ThreadSource {                                // scm adapter
  ScmType type();
  ThreadTranscript fetchThread(RepoRef repo, long prId, ThreadRef thread);   // the whole conversation, in order
  Map<String, ThreadResolvedBy> resolvedThreads(RepoRef repo, long prId);    // resolved threads → who resolved (GitHub; others empty) — slice 3
}
interface IdentitySource {                              // scm adapter
  ScmType type();
  Author whoami();                                      // who the configured token IS — the self-loop guard
}
interface PullRequestSink {                             // scm adapter — the factory opens PRs (M2)
  ScmType type();
  PullRequestRef open(RepoRef repo, NewPullRequest request);              // throws NothingToPropose
  Optional<PullRequestRef> findByHead(RepoRef repo, String head, String base);  // find-first, so a redelivery opens nothing
}   // NothingToPropose normalises "the agent changed nothing", which all four forges report as a 4xx that reads like failure
interface ReviewThreads {                               // scm adapter, bound to one pull request and to the REVIEWER account (GitHub only)
  Snapshot read();                                      // every open thread, and who resolved each other one; whole or a failure
  Optional<OpenReviewThread> again(OpenReviewThread thread);   // as it is now; empty = resolved or gone
  void reply(OpenReviewThread thread, String bodyMd);   // on the thread or a failure, never beside it
  void resolve(OpenReviewThread thread);                // returns only when the forge confirmed it
}
interface PullRequestLander {                           // scm adapter — the factory lands PRs (M4, GitHub only)
  boolean available();                                  // false by default: land is capability_unavailable there
  OpenPullRequests openPullRequests(RepoRef repo);      // COMPLETE with the numbers | CUT_SHORT | UNSUPPORTED (the default); a failed read throws, never a part of the list
  PullRequestPhase phaseOf(RepoRef repo, long pr);      // OPEN | MERGED | CLOSED | UNKNOWN, one request, no checks
  LandState read(RepoRef repo, long pr);                // state, merged_by, head/base, mergeable(_state), reduced checks, draft (null: the read does not say)
  AllowedMethods allowedMethods(RepoRef repo);          // allow_*_merge; checked=false when not reported
  MergeOutcome merge(RepoRef repo, MergeRequest request);  // (pr, expectedHead, method): Merged | HeadConflict | Refused (<500) | Uncertain (5xx, I/O)
  BranchDeletion deleteBranch(RepoRef repo, String branch, String expectedSha);   // reads first; check-then-act, not a CAS
  MergeBlocks blocks(RepoRef repo, long pr, LandState state);   // why a merge is blocked: rules found, and rules unread (never taken for met)
}
interface ContextProvider {                             // jira, confluence, issues, rules (shipped) / code (P3) / memory
  String source();
  boolean supports(ContextRequest req);
  CompletionStage<ContextContribution> contribute(ContextRequest req);  // async; may return EMPTY/ERROR
}
interface LlmProvider {                                 // langchain4j default impl
  String id();
  Uni<Completion> complete(Prompt prompt, ModelParams params);
}
interface Capability {                                  // review (v1), describe, changelog…
  String name();
  Set<String> commands();          // e.g. {"/review"}
  CapabilityConfig defaultConfig();
  Uni<Void> run(CapabilityContext ctx);   // ctx exposes diff, assembled context, ports, resolved config
}
```
Discovery: each is a CDI bean; the core injects `@All List<ContextProvider>` etc. Config selects the
active `LlmProvider`/`DiffSource`. Adding a plugin = new bean, no core edit.

### A close that no webhook reported (artyomsv/code-spire#777)

A read of the forge that finds a pull request merged or closed ends nothing itself. It sends the event that the webhook would have sent: a `RepositoryDelivery` (kind `REVIEWER`) with
`PullRequestClosed` on `cs.repository-integration` (`FoundPullRequestCloses`). The key is the review id, as for the pushes and the reopenings, so one ordered line handles them all and nothing comes in between. Two reads send it:

- **The hourly check** (`ClosedPullRequestCheck`, `spire.review.closed-check-interval`, default `1h`, first after 3 minutes). For each repository with a stored open review it reads the
  list of open pull requests with the reviewer's account. A review that is not in the list is read alone, and only the answer merged or closed sends the close. A list that failed or was
  cut short (more than 3,000 open pull requests) sends nothing. Each pass reads at most 100 pull requests alone for each account, and that account's next pass goes on after the last of them. An account that the forge refuses for too many
  requests is asked nothing more in that pass, its next pass begins with the review that was refused, and other accounts go on. All pages of one list have 2 minutes together, and one pull request has 30 seconds.
- **The wait for checks** (`ChecksWaitResolver`). The read of the checks already says how the pull request is, so this costs no request. Merged or closed sends the close and starts no
  run. The wait stays: the close cancels the round, and the next read drops the wait. If the event is lost, the next read sends it again. The one GraphQL query still asks for the checks, but for an ended pull request they are not looked at, an error that is only about them does not fail the read, and the
  target branch's requirements are not asked for. A read that failed never sends a close.
  Until the close is handled, nothing starts that round: the waiting row keeps when the read that found the end began (`ended_read_at`, V193), and the statement that claims a start or a skip refuses the
  row while it is set. So it holds in each orchestrator, after a restart, and against an older read that ends later. Only a readable answer "open" of a read that began after the mark removes it, and a new
  round starts without it. The times are from the database's clock, which all orchestrators share.

**A late answer.** `found.lastReport` is the place of the last `PullRequestEventReceived` in the review's history, read before the forge was asked. The consumer compares it with the review's last report before it does
anything. When they differ (a reopening or a push was handled since), nothing is ended and nothing is cancelled, and no work item hears of it.

**What a close does** (`PullRequestClose`, for both kinds): the run is cancelled, `pr_state` is set, "answering" ends, the review's harness runs are stopped, and last the history gets `PullRequestClosed`, with how it was found. Each step can be repeated. The
history line says that the close is complete: a second close with the same state and no newer report writes no second line and sends no second cancel, but a redelivery or a dead-letter replay of a close that stopped half way does all steps again. A cancel of the current round that was
stored but not published is then published again, also when a reply was recorded after it. The close holds the review's round lock, and a Re-run reads the state again under it before it deletes or starts anything.

A found close of a pull request that a work item delivered is also its land observation, as the webhook's is. Its `deliveryId` (`found-close:<reviewId>:<lastReport>:<reason>`) is the same for each repeat and another one after a new report, so an item takes it once.
GitHub only: another forge answers `UNSUPPORTED` and is left alone. A lost "reopened" webhook is not found.

## 8. Context-aggregation policy

1. On `GatherContext`, the context-worker computes `expectedSources` = every enabled `ContextProvider`
   where `supports(req)` is true, and emits `ContextRequested{expectedSources}`.
2. Each provider emits `ContextContributed{status}` (`OK`/`EMPTY`/`ERROR`).
3. An aggregator tracks arrivals and emits `ContextAssembled` when **received ⊇ expected** OR a
   **timeout `T` (default 20s)** elapses, recording `contributingSources` and `missingSources`.
   *Shipped form (single worker):* the aggregator is worker-local — an in-process
   `allOf(providers).get(T)` fan-out rather than an event-sourced `View` + timer; a distributed
   arrivals model is only needed once context providers run in separate processes.
4. Guarantees the pipeline never blocks on a slow/broken provider; missing sources degrade gracefully.
   The assembled context is persisted encrypted to the `BlobStore` (Postgres today, DATA-MODEL §4) and
   referenced by `contextRef` on `ContextAssembled`/`GenerateReview`. **Jira is the first live provider**
   (`spire-context-jira`).

## 9. Kafka topics

| Topic | Carries |
|---|---|
| `cs.registry-integration` | Revisioned registration metadata; keyed by registration UUID |
| `cs.repository-integration` | Verified `RepositoryDelivery` envelopes around SCM ingress; keyed by the existing event key |
| `cs.repository-activity` | Existing FACTORY activity publication, keyed by repository UUID; M3 takeover instead consumes the verified original envelope on cs.repository-integration |
| `cs.work-integration` | Bound tracker deliveries, keyed by stable work-item identity |
| `cs.work-events` | Durable work-item event notifications from the encrypted outbox |
| `cs.work-dlq` | Failed tracker and factory-activity processing |
| `cs.run-commands` | Standalone ExecuteRun, held ExecuteWorkRun and read-only ExecuteWorkDraftRun, keyed by run ID |
| `cs.review-runs` | Read-only ExecuteReviewRun, keyed by run ID: the run-worker's review lane, never behind a build |
| `cs.agent-reviews` | `GenerateAgentReview`, keyed by reviewId: the review worker's agent lane, read unordered on its own pool (`SPIRE_REVIEW_AGENT_CONCURRENCY`, default 4) and acked only once the record's work is done: its answer or failure announced, or a live claim of another delivery answering it. A failed read, call or announcement nacks it (`cs.dlq`), and the orchestrator's next replay or re-send asks again; a worker that dies leaves its record for Kafka to deliver again. AgentLaneBudget requires the ack threshold to exceed two calls (a thread's, then its own) plus 300 s. So one review's agents run side by side instead of holding its `cs.commands` partition in turn |
| `cs.run-control` | CancelRun, SteerRun, PublishWorkRun and HoldWorkRun; each worker consumes control independently |
| `cs.run-results` | RunStarted, RunWorkReady, RunPublicationClaimed, RunPublicationParked, RunCredentialObserved, RunWorkStoreUnavailable, RunWorkHeldElsewhere and terminal RunFinished/RunWorkArtifact/RunReviewArtifact/RunFailed facts |
| `cs.run-worker-status` | `RunWorkerStatus(workerId, arm, buildSlots, sequence, at, partitions, holds, stopped, host, toolImages)`, keyed by worker ID: how many factory runs one run worker takes at a time. Sent after its startup checks, every 30 s, and with 0 slots when it stops; a worker whose build lane is off always says 0. `toolImages` says how it makes the image of a check with tools: `LOCAL` (Docker), `REGISTRY_REQUIRED` (Kubernetes), or null from an older worker, which cannot make one. The orchestrator stores the last one of each worker with its own database's time (V160 `run_worker`), and only when its `sequence` is higher than the stored one: the worker counts its statuses from 1 and has a new ID after each start, so a record read twice changes nothing. A worker not seen for 90 s has no slots; one not seen for 24 h is forgotten when another one reports. The consumer ignores a failure and never dead-letters: the next status is 30 s away |
| `cs.build-stores` | `BuildStoresCurrent(stores, deleted)`, always with the key `build-stores`: every build store with its keys, the retired ones too, each encrypted with the AAD `build-store:<storeId>`, and the ids of the deleted ones. Sent after every change of the setting and again every 10 minutes, in as many records as it needs (at most 20 stores or 1000 deleted ids in one), so a run worker that was down during a key change has the new keys within one repeat. Every run worker instance reads every record, from now on. It keeps a store with a higher `revision` than its own, and removes the keys of one only when its id is in `deleted`: a store that is merely not named stays. A deleted id is remembered, so no late record or command brings the store back. A record that cannot be read is dropped |
| `cs.run-events` | Bounded run transcript facts, independent of workflow decisions |
| `cs.integration` | Retained legacy SCM ingress; new consumers dead-letter it with a provenance repair reason |
| `cs.commands` | action + record commands |
| `cs.events` | aggregate domain events |
| `cs.results` | worker-produced integration events (`DiffFetched`, `ContextRequested`, `ContextContributed`, `ContextAssembled`, `ReviewGenerated`, `FindingsVerified`, `ReviewFailed`, `PostProgress`, `CommentsPosted`, follow-ups, `HarnessReviewPrepared`, `HarnessReviewGenerated` and `AgentsPlanned`, `AgentReviewGenerated`, `FindingsMerged`, `HarnessReviewFailed`, which carry a harness review's inputs, parsed answer and round-tagged failure, and `HarnessReplyPrepared`, which carries a harness reply's `thread.md`). **Short retention** — carries source-quoting payloads without app-layer encryption (ADR-014) |
| `cs.forge-api-usage` | `ForgeApiUsageReported`: what one service instance counted of its forge API requests in one window (about a minute): counts by source, method, path template and status class, the newest rate-limit bucket each source reported, and the newest refusal for a limit. **Sent with no key, not keyed by reviewId**: it belongs to no review and no order matters (a count's row keeps the larger value, a limit is kept only when newer), and this is the one deliberate exception to the key rule. It names no repository, branch or person and holds no token. The orchestrator stores it (V148): a count replaces its own row, so a redelivery counts once; a limit or a refusal is kept only when newer. Its consumer ignores a failure and never dead-letters: the DLQ replays by a `type` discriminator this message does not have, and a lost summary costs one window of counts |
| `cs.dlq` | dead-letters (after retry budget); surfaced on the dashboard with a replay action (FR-8) |

Review lifecycle messages retain their existing `reviewId` ordering. Repository metadata and
factory activity use the explicit UUID keys shown above.

The orchestrator stores one dashboard entry per incoming `cs.dlq` topic, partition, offset and
Kafka record timestamp. A later timestamp distinguishes a reused offset after topic recreation.
It encrypts the original payload and keeps the Kafka key, message type, inferred replay topic and last
`dead-letter-reason` header. Redelivery after commit succeeds without changing those fields,
timestamps or the pending, replayed or discarded status. Identical content at different coordinates
creates separate entries. Without Kafka metadata each message receives a fresh ID.

On a connection failure, a pool acquisition timeout or any other storage failure without a
confirmed content rejection, the ordered consumer logs one warning per delivery. It releases
the database connection and waits five seconds between attempts with no retry limit. Later
deliveries wait behind that record. The consumer neither settles nor republishes it while
waiting. If the wait is interrupted, Kafka can redeliver the record after restart.

After storage succeeds, including a duplicate insert after an uncertain commit, the consumer
acknowledges once. To recover a result, restore database access, then inspect the pending entry
under **Settings → Dead-letter** and replay it manually. Recovery does not restart the review
automatically.

If the orchestrator logs `Dropping dead letter because PostgreSQL rejected its content`, there
is no dashboard entry to replay. PostgreSQL reported a data exception (SQLSTATE class 22) or
a NOT NULL violation (23502) with a null payload. The consumer acknowledges that record once
and moves on without retrying or republishing it. A connection error or acquisition timeout
alone cannot trigger this diagnostic. Both diagnostics identify the Kafka topic, partition
and offset, exception class and SQLSTATE when available. They omit keys, headers, payloads and
database error messages.

Waiting for PostgreSQL can leave a dead letter unacknowledged past SmallRye's default 60 seconds.
Only `dlq-in` sets `throttled.unprocessed-record-max-age.ms` to zero. Age alone cannot fail
readiness or liveness. Kafka connectivity checks and datasource readiness still report failures.
With Kafka auto-commit disabled, the throttled strategy commits only through consecutive
acknowledged offsets in each partition. The connector uses `failure-strategy: ignore` to prevent
a failed delivery from looping back to `cs.dlq`.

## 10. Bitbucket **Cloud** mapping

Webhook subscriptions on the bot's repo/workspace hook: `pullrequest:created`, `pullrequest:updated`,
`pullrequest:comment_created`, **`pullrequest:fulfilled`** (merged), **`pullrequest:rejected`**
(declined) — the close events feed `PullRequestClosed` → the cancel saga (+ `repo:push` for P3).
Verify `X-Hub-Signature` (HMAC) with the hook secret.

| Contract field | Bitbucket Cloud webhook path |
|---|---|
| repo | `repository.workspace.slug` + `/` + `repository.name` |
| prId | `pullrequest.id` |
| action | event key: `created`→OPENED, `updated`→UPDATED, `fulfilled`→CLOSED(MERGED), `rejected`→CLOSED(DECLINED) |
| title / description | `pullrequest.title` / `pullrequest.rendered.description.raw` |
| headCommit | `pullrequest.source.commit.hash` |
| sourceBranch / targetBranch | `pullrequest.source.branch.name` / `pullrequest.destination.branch.name` |
| author | `pullrequest.author.{account_id, nickname, display_name}` |
| htmlUrl | `pullrequest.links.html.href` |
| (comment) threadRef/parent | `comment.id` / `comment.parent.id` |
| (comment command) | `ScmIngress` parses the comment body: if it starts with a registered `/command` (e.g. `/review`, from `Capability.commands()`), emit `ManualCommandReceived{command,args}` instead of `AuthorReplied`. Bot-authored comments are dropped before either (ADR-013) |

REST (`api.bitbucket.org/2.0`), auth = bot **App Password** (Basic) or OAuth, scopes `pullrequest:write`,
`repository:read`:
- diff: `GET /repositories/{ws}/{repo}/pullrequests/{id}/diff`
- summary comment: `POST …/pullrequests/{id}/comments` `{content:{raw}}`
- inline comment: same + `{inline:{path, to}}`
- thread reply: same + `{parent:{id}}`
- author: from the PR resource `GET …/pullrequests/{id}`

## 11. Versioning
`eventVersion` starts at 1 per type. Additive fields don't bump it; breaking changes bump it and ship an
upcaster (`vN → vN+1`) in `spire-contract`. Consumers tolerate unknown fields. Published events are immutable.

## Resolved people and repository fix overrides (M3 slice 3)

All person endpoints require `spire-admin` and use the explicitly selected account. A resolution
response contains status, candidates (`providerUserId`, observed `handle`, `displayName`) and a
safe capability explanation. It never contains credentials or email fields.

| Endpoint | Behavior |
|---|---|
| `POST /api/providers/{id}/actors/resolve` | Resolve `{handle, repositoryId?}`; repository scope must be bound to this account. |
| `GET /api/providers/{id}/actors?refresh=true` | Read account policy; optional refresh resolves each stored ID, never its old handle. |
| `POST /api/providers/{id}/actors` | Save `{handle, providerUserId, revision, repositoryId?}` after repeating lookup and by-ID verification. |
| `DELETE /api/providers/{id}/actors/{actorId}?revision=` | Remove an account entry with optimistic policy revision. |
| `/api/repositories/{id}/fix-actors` | Corresponding list/save/delete operations using its reviewer; save additionally requires `effect: ALLOW|DENY`, and the existing actor revision (zero for creation). |
| `POST /api/repositories/{id}/fix-actors/resolve` | Resolve through that repository's selected reviewer. |

Not-found, ambiguous or unsupported identity input returns 422 without writing; upstream
unavailability returns 503. A stale policy, disabled account or missing reviewer returns 409.
GitHub/GitLab support exact handles. Bitbucket/Jira return `SELECTION_REQUIRED`; the browser
must name a returned candidate, and the server repeats that selection check on save. Candidate
IDs are disambiguators in selection controls, not an operator input requirement.

Account create no longer accepts a raw author list: save credentials first, then resolve people.
An ordinary account update can omit `authors` to preserve policy; a supplied list must match the
current list under the account lock. A policy edit during token validation makes the old form
return 409 and rolls back its credential/configuration changes. It cannot replace the list with
unresolved text. Account views include `actorDisplays` for cached labels and stale states. Legacy
unresolved entries are labelled for repair. Repository fix overrides are separate from account
review/conversation policy; /fix uses explicit overrides and measured push access.

## Effective repository permission (M3 slice 4)

RepositoryPermissionSource.permission(RepoRef, providerUserId) returns CAN_PUSH, CANNOT_PUSH or
UNKNOWN with a safe explanation. It reads through the repository's selected reviewer account.
FixAuthorization evaluates unknown identity, DENY, ALLOW, then measured permission. UNKNOWN
records PERMISSION_UNAVAILABLE and refuses dispatch; a prior successful read gives no authority.
The saga records the exact reason as FixAuthorization in the timeline, with the reason and safe
capability detail in the durable refusal. Allowed commands still pass the existing dispatch guards.
The full lookup, including identity, redirects and pagination, is bounded to 20 seconds.
