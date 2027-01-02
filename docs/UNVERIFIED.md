# Unverified claims — what this project asserts but has not proven

A register of things the code or the documents claim, that **no test establishes**. Not a bug list:
a list of places where a green suite is not evidence.

It exists because the same failure shape has now cost this project three milestones in a row — a
feature that was green, documented, and did not work — and in every case the test asserted the half
that was easy to observe rather than the half the claim rested on:

| Case | What the test asserted | What the claim needed |
|---|---|---|
| The credential pool (M1 Task 10) | the translation, from a hand-built input | that the pipeline ever produces that input |
| The corporate CA bundle (M1 Task 11) | the file is mounted | that something trusts it |
| The conformance checker (M1 Task 12) | the clause mapping | the verdict against a real image |

None was found by reading a file. All three were found by reading a **path**, end to end.

## How this relates to the other two homes

`techdebt/README.md` already splits debt in two, and this is a third thing that indexes across both:

- **`techdebt/<module>/*.md`** — a defect in the code, resolved by an edit. Each entry holds its own
  detail; this page does not repeat it, only points at it when the entry is really an *unproven
  claim* rather than a known-wrong line.
- **GitHub issues labelled `tech-debt`** — deferred verification needing a corpus, a live deployment,
  a spend budget, or elapsed time. That is the right home for anything below that needs money or
  weeks; this page is the readable index of them.
- **This page** — the standing answer to "what do we believe that we have not checked". Add a row
  when you ship a claim you could not test; delete it when evidence lands.

Every entry says the same three things: **the claim**, **why nothing catches it today**, and **what
evidence would settle it**.

---

<<<<<<< HEAD
## Agent image catalogue during a registry outage (2027-01-01)

Live verification is pending. After a verified read, make the registry temporarily unavailable
to the worker describing the image. Confirm that repeated failed reads advance the failure time
while the list, observation time and pin stay fixed. Check a run on a worker with the pin cached
and a run where the pin cannot be obtained. The latter should still fail with `IMAGE_UNAVAILABLE`.
Track describe commands across an orchestrator restart. Expect at most three extra requests
for the failing image alone, each at least one minute after the preceding failure and previous
extra request. Confirm ten-minute refresh continues after exhaustion and that setting
`spire.harness-catalogue-interval` to `off` suppresses all three sources of requests.
Restore access and verify that a changed list and pin appear together and the failure clears.
In the build options response, check both `models` and `toolchainModels`. Only the affected
entry should gain a `failedAt` while keeping its original `observedAt`, offers and key pricing.
On recovery check that `observedAt` advances and `failedAt` clears.
Also switch a toolchain tag while its registry is unreachable. Check that a build requesting a
level gets `effort_unverifiable`, a build without one selects the new tag, and a review still
selects the harness's own pin.

In the review and build pickers, compare the warning's two UTC times with the affected image's
response. Select a retained model and thinking level and check that no price-list fallback
appears. With generated preparation, check each image's times separately. After a failed first
read, check for a failure time alone and the price list when no offers are available. Reload
the options after recovery and confirm the warning disappears and previously refused runs
do not restart automatically.
=======
## Concurrent timeline updates during review posting (2027-01-01)

The sequence collision surfaced intermittently in CI in `EarlierRoundLeftoversIT`. The PostgreSQL
test `PostTimelineContentionIT` targets contention at `CommentsPosted` and at both later thread
outcomes. It also checks how the saga routes a late result from an earlier run on the same commit.
The rollback case fails the lifecycle insert after the thread retry and replays the same result.
It does not cover a failure after Kafka publication. Separate tests target the retry limits and
propagation of unrelated SQL errors.

These tests start with a worker result or a timeline append. Whether this race has interrupted
a live review, how often it occurs and how a deployed orchestrator behaves under that load
remain unknown.
>>>>>>> spire-base-bf4b111919180ba4d1411e91c76465a1fd9b860e

## Scheduled closure after a manual merge (2026-12-31)

After rollout, an operator with live dashboard access should let normal scheduled
reconciliation run without editing the ticket, triggering a scan, resuming the item or
changing its recheck. Verify that artyomsv/code-spire#645 appears under **Finished**
as **Completed** with no **Resume**. After reload, check that the detail page explains
the external ticket closure and identifies artyomsv/code-spire#652 as merged outside
the factory. The live result and dashboard presentation remain unverified.
Check that **Deliver** and **Land** agree about the external merge and that neither
credits the factory. On a mixed test item, reload and verify that the closed, unmerged
pull request is identified separately from the earlier merge.

On each supported forge, also check a test item with merged and unmerged deliveries
in two batches. Verify one request per batch. Rate-limit the second request and
reopen an unmerged pull from the first batch. Confirm the retry checks that pull
again and leaves the item unchanged until every delivery has ended.

## Review prompt safety refusals (2026-12-30)

**Automated coverage.** Worker tests replay the refusal message through the Codex adapter on a fake runtime.
`SafetyRestartSweepTest` drives the result consumers and sweep against PostgreSQL, moving persisted
deadlines and supplying worker replies. It covers both kinds, manual recovery, cancellation, changed
settings and admission gates, newer rounds, delayed failure settlement, expired claims before and after admission, and the charge
rows for replayed and distinct calls. It captures outgoing commands in process.

**Pending live checks.** Observe a vendor refusal during review and reconciliation. On Docker
and Kubernetes, check that a later account check preserves confirmation and that an incomplete
proxy log retains request counts without confirming a refusal. Check that the
upgraded model proxy logs only a SHA-256 fingerprint of the error message on a completed HTTP 400
response (plain text or a simple JSON error envelope up to 4096 bytes). Verify that the
upgraded worker sends `PROMPT_SAFETY_REFUSED`, that the orchestrator stores it and that run
details explain the safety filter rejection without exposing credentials. On each review page, check
that the error still explains both `/review` and **Re-run** when run details are unavailable.
With no restart scheduled, verify that no restart time appears and an administrator can
confirm **Re-run** on the open pull request. Live automatic recovery remains unverified.
With failed-review restarts enabled and a maximum above one, check that the first refusal schedules
one restart at the configured interval. Check that the first eligible sweep starts one round on the
same commit and that a successful answer posts normally. Check broker redelivery and process loss
around dispatch, including loss after a broker acknowledgement but before the restart row is marked
started. Compare worker starts and ledger entries for each paid call. Verify that a second refusal on the same commit leaves the
review failed without a pending time, including after **Re-run**, an orchestrator restart or a switch
between review and reconciliation. Check that a new commit has its own allowance.

## Dead-letter storage during an outage and after a restart (2026-12-30)

The PostgreSQL tests supply Kafka metadata directly. They do not force a broker redelivery during
a restart. In a controlled deployment, stop the orchestrator after an entry commits but before its
offset commits. Restart it and confirm Kafka redelivers the record and the dashboard still shows
one entry with the original fields and timestamps. Repeat with a replayed and a discarded entry
and confirm neither returns to pending. In an isolated test broker, recreate the topic and verify
that a later record at the same partition and offset gets a separate pending entry.

In a controlled deployment, send a test tombstone and a record with a zero byte in
its `dead-letter-reason` header to `cs.dlq`, each followed by a valid record. Check that each rejection produces one diagnostic
with the Kafka coordinates, exception class and SQLSTATE. Confirm the log omits test values and
exception messages and only the valid records appear in the dashboard. The database tests
supply the messages directly to the consumer.

**Outstanding live outage check.** The consumer tests control the wait and simulate storage
failures. The configuration test reads the shipped YAML. Neither observes live probes or commits.
In a controlled deployment, record baseline readiness, liveness and restart counts. Interrupt
database access for several minutes and send a known result to `cs.dlq`. Confirm its offset
stays pending and the consumer logs one warning for the delivery with no row contents.
Record probe results and restart counts on both sides of 60 seconds. Expect
datasource readiness to report the outage, with no messaging failure or restart due to record
age. Restore access, check probe recovery and confirm exactly one pending, manually replayable
entry with the original fields in Settings → Dead-letter. Send another record and verify that
consumption and offset commits continue.

## The order of database migrations (2026-12-28)

The check in `fast tests` runs on every pull request (artyomsv/code-spire#732), and the first run of `migration-order.yml` put the
red status on artyomsv/code-spire#735 (2026-12-28). That a red status beside a green check of one required name stops a merge is
GitHub's documented rule. The merge box for such a pull request still needs live verification.

WireMock tests cover the factory's GraphQL and REST reads of a failing status alongside a successful run of the same name.
They cover scope, descriptions, stale pull request bases, missing live refs, rate limits and permanent refusals. A constructed check batch
in `WorkReviewCheckHandoffIT` covers the head, destination, pinned tip and check-only report.
`CleanBaseMergeTest` checks the merge parents and empty conflict list in a temporary Git workspace after
the destination advances. The skipped-review tests in `WorkReviewStatusRepairIT` and
`WorkReviewConflictGuardIT` cover a status-only repair, missing-base recovery and a mixed conflict batch.
`WorkReviewStatusEvidenceTest` covers diagnostic isolation and evidence bounds. These are automated cases.

`WorkAutomaticRetryStatusIT` exercises the periodic watch after review with an unanswered land gate,
including a missing base tip and a simultaneous conflict. `WorkStatusDecisionRaceIT` pauses decisions before locking to cover
both approval orders, concurrent watches, a replacement gate, a manual fix and a moved head or generation.
They also simulate a restart with empty retry memory and inject a database failure before commit to check
that the gate and repair allowance survive rollback. `WorkStatusPublicationIT` follows the permit through
delivery and review on the same pull request. It covers duplicate notifications, an old review result,
a queued read, absent or pending checks, conflict repair when a required check never starts after a clear
review, a late failure after a clear review and hand-off after a permanent base read refusal.
It also covers a blocked review and a distinct gate awaiting approval after a clear review
and green checks. `PinnedStatusPublishTest` uses a local Git origin to exercise the pinned review permit with
the expected head and a competing fast-forward. These Java cases still need a CI run.

`MergedBasePromptTest` covers the instructions for clean and conflicting merges. In a temporary Git
repository, `tools/migrations/test/repair.test.mjs` reproduces a V43 suggestion before the base reaches
V43. The real order check rejects the clean merge. A deterministic stand-in follows the new diagnostics
and moves branch V42 and V43 to V44 and V45, retaining the nested folder. The test checks SQL contents,
code, test and documentation references, unchanged base migrations and a second service, then verifies
the repaired commit passes against the same base.

**Remaining live checks.** In an authorized repository, record both factory pull requests adding
differently named migrations with the same version. Leave the second land gate unanswered and merge
the first. Capture the failing status on the old head and the withdrawal without approval. Verify
one automatic repair, the exact merged base and the updated migration names, versions and references.
Confirm that the first migration is unchanged and the order check passes. Record the new head on
the same pull request, its checks, fresh review and new unanswered land gate. Confirm that the old
gate cannot authorize land. Record the result and any gaps here. The skipped-review trigger also
needs live confirmation with a status that has no job log.

## A ticket that cannot be read for a while (2026-12-30)

Built, not live-proven (artyomsv/code-spire#825). Tests on a real database and a fake forge show the wait of a build, of a delivery before
and after its push, and of a permit that is out. A ticket that was deleted looks like an outage, so its work also waits 2 hours before it
stops. The item page does not say that the work waits; the orchestrator logs each read without an answer.

The three-hour gap still needs a deployment check for a pending build and a verified delivery (artyomsv/code-spire#826).
Keep the same orchestrator running, fail a ticket read, and check again during the first minute without another
tracker request. Leave three hours between actual failed reads. Confirm the second failure leaves the item active
without dispatch or a publication permit, then keep failing each minute and confirm refusal with
`tracker_unavailable` exactly two hours after that second failure.

## Continue after a restart (2026-12-29)

Built, not live-proven (artyomsv/code-spire#783). Tests on a real database stop the orchestrator between the round and its wait, let a
webhook of the same head come first, let green checks start the round, and look at what the worker would find. The new model call and
the new post of the worker were not run in that sequence, and no real process was stopped at that moment.

The late steps, the late post and the planned retry of the round before are proven the same way: on a real database, with the stop made by the test.
Accepted limit: after a stop between a round and its header, a Re-run from the dashboard can stay at "reviewing" until a person asks again.
That is so when no wait for the checks was stored; the sweep goes on with a stored one, and the next pass goes on with a Continue. Before, the
retry of the older round could go on in its place. While the review worker is still the older version, its late diff or context has no round
and is taken as the current one's. A due retry that could not be sent and not be put back (the database is down) is kept in memory for the next
sweep, so a stop of the orchestrator at that moment loses it, and a person must Re-run.
The claims of the review worker have the round since 2026-12-29, and an older round's post that comes after a newer one is dropped. Tests with an in-memory store prove that a late answer and a late review of the
older round are not used by the new one. No real worker ran two rounds at the same time. The older review itself can still reach the forge
when its post was already on its way: then the pull request shows both, and the new round posts its own.

## Recheck after a repair made no checkpoint (2026-12-31)

`WorkReviewRecheckFailureIT` supplies a worker result to the saga. A live worker and forge still need
verification. On an automatic review, let a checks-only repair report an unresolved check without
committing. Confirm the run ended without a checkpoint, hold or delivery. Verify that the worker
result and the stored run both explicitly report no push. Use **Recheck and
resume** on the unchanged skipped head and confirm one new review attempt in the same generation,
with the original execution, repair history and charges intact.
For this case and the held checkpoint below, confirm **Review** shows the unresolved numbers,
both eligible outcomes and the CI log limit advice. Check that neither original run pushes.

On separate items with the same head throughout each test, try an available rerun round and
one already spent. Confirm eligible jobs rerun only in the first case and diagnosis waits for
settlement. Verify that passing checks return to normal review and that external failures alone
or unreadable diagnostics leave the old round current without starting a repair.

With actionable failures and no pending rerun, repeat the command at the original revision and
confirm only one replacement starts and consumes a repair. Check that the old round retains its
reason and LEFT entries. On another item, start a manual `/fix` during diagnosis and verify the
prior round remains current while the manual fix runs. If the manual fix reports a push and then
fails, verify that Recheck still refuses a replacement even before the review records the new head.

On a checks-left item with no repairs remaining, click **Recheck and resume**. Confirm the
alert explains the item limit and points to **Raise limits** without showing JSON, a reason
code or an `Error:` prefix. Repeat with a completed review and confirm it can proceed without
another repair. Separately move the head or revoke authority after admission and check that
no replacement starts. For an unrelated failed run, verify the dashboard explains the refusal
and that no review attempt or repair starts.

## Limits of the automatic repair of failed checks (2026-12-31)

Read in the code, not seen live. A failed commit status with a description counts as located work, so a coverage or licence status starts a
paid repair without a try of its own (`WorkReviewCheckRead.render`). Failed jobs beside it can still run again first. After a repair of such a status, a clear review waits for the
checks as `review_waiting_for_checks` with no limit in time (`WorkReview.check`), so a check that never reports holds the item. An item with a
closed ticket and a merged or open pull request is read again on each scan, also with no end.

## Failed checks that run again (2026-12-28)

Check a workflow awaiting approval, a green review gate with factory workflow reads denied and a
refused rerun with a located test. Recheck after a refusal and keep one log unavailable for more
than five minutes after the claim to confirm the remaining evidence decides the outcome.
Confirm a recovered download followed by a failed lint task does not qualify for publication.

Built, not live-proven (artyomsv/code-spire#788). V215 limits each work item to one round per pull request head.
The integration tests cover competing sweeps, the wait, refusals, a lost answer and Recheck. On a live upgrade,
check that an old try still counts, that restarting and selecting Recheck add no run on the same SHA, and that a new
head gets its own round. Try a located service test and a failed summary in one workflow with an optional failure in another.
Compare required-only and all-check gates. Confirm one request per included workflow, no repair charge before rerun,
and no request when a sibling outside the gate was cancelled. Not seen on
GitHub: that `rerun-failed-jobs` works with the token of the factory account, and how long the old result stays visible after it (2
minutes are assumed). To settle it: a work item whose check fails on a download; its history shows `review_checks_run_again` and the
job has a second attempt. A run older than 30 days is refused by GitHub with the same status as a missing permission, so the
sentence on the page names the permission only.

For V216, leave a workflow running after its required job turns green. Restart the factory and confirm it waits
for the workflow, then starts one review outside the restart window without charging a repair. On partial recovery,
check that the repair names only the remaining failure and uses its new job log. Change branch rules during the
log read and verify that the factory discards the old decision. These scenarios still need a live pull request.

On a live mixed head, confirm that a dependency download timeout and a service test remain two numbered
targets when a verified summary repeats both failures. Check the runner disconnect and job timeout messages
against real logs. Confirm that an unreadable log or a missing plugin version alone stays unknown, and that
a conflicting test location wins. Check events and service logs for accidental disclosure of CI output.

Keep both failures after the rerun. Correct the service test, report only the timeout and confirm one
verification, one charge and one push despite redelivery. Keep the new head red and confirm it waits
for its own checks. Repeat with a changed branch tip and with failed verification. Neither should push.
Confirm a previously held repair stays unpublished during rollout.

For V217, reproduce an external-only failure and a service test that recovers while a dependency
download still times out. Confirm both items wait for input with encrypted check details, no new
batch or push and unchanged repair usage. Repeat the sweep, pull request watch and Recheck on the
same SHA. Push a new commit and confirm one fresh rerun and another hand-off if only CI fails.

Keep the item page open through a hand-off with no rounds, Recheck and a mixed repair push.
Delay an API response and reconnect the socket. Confirm the old wait disappears and the reviewed
commit keeps its diagnosis while the new commit awaits fresh CI. Check a legacy round, a withheld
job name and a credential in a log and in a check report. Inspect viewer and administrator responses,
the page, events and service logs for disclosure. The outstanding target and the transient nature
of the download failure on artyomsv/code-spire#697 remain unconfirmed.

## Large reviews and refused posts (2026-12-28)

**Version 0.9.1** was partly live-proven (artyomsv/code-spire#721). On 2026-12-29 a deployment on 0.9.1 posted a review with 114 findings on GitHub
(artyomsv/code-spire#735), and more comments followed one by one for about three minutes. 104 comments with a thread of their own were counted. They were
not compared with the findings one by one. After the update to 0.9.1 `RefusedPostUpgrade` scheduled the failed review of that pull
request, and the restart came at its time. That round was skipped, because a check was red. Fakes prove the limit of 50 comments, that the others follow one by one with a
thread each, how a refusal is classified, the wait and the dropped late refusal. The steps from the refusal to a new round are
proven apart, never in one run. That the number of comments was the cause is an assumption: 101 were refused on every try and 69
were taken. `RefusedPostUpgrade` is proven over errors with
GitHub's words as the client writes them. No refusal of GitHub was seen since the change.

In 0.9.1, a comment that follows alone is posted twice when the worker dies between the post and its mark, as on the older
paths that post one by one. Comments that do not fit into the four minutes are named in the body, which is cut at GitHub's size.
A failure event that Kafka delivers twice counts as two tries. A pull request with more than 2,000 reviews is not searched whole.

**Multipart posting and recovery.** Live verification remains pending. Check a coordinated upgrade with pre-V7 receipts, loss of a worker
result after command acknowledgement and rollback of a failed terminal transition. Verify that a delayed
remote match preserves every anchor and that a throttled lookup waits for its deadline. An interrupted
write that never becomes visible may exhaust retries and still need operator investigation. Historical
posting failures are excluded from automatic restart. The live check below requires over 80 findings.
Check a throttle before planning, concurrent Retry-After and exhausted quota deadlines, and recovery
of a legacy standalone comment after a lost response. Confirm cancellation retires the matching hold.

## The work item page, one step at a time (2026-12-28)

Built, not live-proven. Seen in a browser on 2026-12-28 with the saved texts of one real item and a stand-in server, at 1920, 1100
and 400 pixels and in both themes; no deployment has shown it. No specification with an image or a `mermaid` block was seen from
the factory: it writes neither today. A link whose definition stands in another section is plain text while the sections are
folded; Show source has the text as stored. `isDrawable` stops the known texts that keep the Markdown parser busy (measured, 16 KiB); a
text made for another slow path could still hold the page for some seconds.

**A decision opens on the stored text (2026-12-28).** Tests only, never seen in a browser. Check on a deployment, at a specification gate,
at a prepared ticket and at a plan gate: the text opens as its source, Show formatted draws it with the note about missing marks, and Show
source goes back.

**The runs, the findings and the repair rounds (2026-12-28).** Built, not live-proven: seen with a local stand-in server only. A repair that no
round names is told from a build by its start, after the first request for a repair, so a wrong clock could put one in the other group. An older server sends no status or time, and the page shows a dash.

**The look of the page (2026-12-28).** Compared with the mockups in a browser, with the saved answers of one real item and a local stand-in server, at 1920 and 480 pixels, most of it in the dark
theme. An open decision, a stopped item and a failed item were seen with changed copies of those answers. No deployment has shown it.

**The pull request and its pushes (2026-12-28).** Built, not live-proven: no real GitHub answer was stored yet. The list of pushes is made from the item's history. A push
by a person is in no record, and neither is a push that was first seen after the pull request was merged or closed. GitLab and Bitbucket have no such read, so their page shows the number and
the link only.

**The Deliver step as designed (2026-12-28).** Built, not live-proven: compared with the picture in a browser, with a local stand-in server. The one read of a completed item's pull request (V199) is
proven against a fake GitHub only. Check on a deployment that a completed item shows its title, "Merged" and the time, and that the requests of the first hour stay small.

## Work item filters (2026-12-21)

Live verification is pending. On a deployment with mixed statuses, compare the All and Not eligible
chips with stored workflow counts. Check that All skips ineligible tickets across page boundaries,
that Not eligible shows those tickets and that each pager reports its own total. The reported split
of 8 and 594 is illustrative. Use current data for the comparison.

## Stop a stranded work item (2026-12-21)

The dashboard tests use fake responses and sockets. Live delivery from database commit
through the gateway to a second signed-in browser remains unproven. In two sessions,
stop an invalid plan after removing its label and reject another plan after saving its
profile. Without reloading, check that **Needs you** loses one row and its count falls
each time. Check **Stopped**, **Full history** and **Past decisions** in both sessions.
Repeat with the second session disconnected during the command. On reconnect verify
that neither a delayed read nor reopening the decision link restores Stop or an answer.
On a test ticket, reject a plan before its queued comment is sent. Check that the
comment shows the plan without `/approve` or `/reject` commands.

On the dashboard, check that a viewer has no **Stop work item** action. As an administrator,
enter a **Stop note**, cancel the confirmation and check that no request was sent. Reopen
the confirmation and change the item in another session. Verify that the dialog closes.
Confirm a fresh Stop once and check the operator and note in **Full history**. Repeat after
a merge was sent and check that the dialog warns it can still finish.

Live verification remains with an operator. On a test item awaiting input after an invalid plan,
remove its admission label and stop it through the API. Check the signed-in subject, note and
generation after reload. On a second item with a pending decision and a held build, verify that
the decision disappears, the slot becomes available and the worker receives the hold. Confirm
that an existing pull request remains open. The database and provider fixtures cannot establish
delivery to a deployed worker or the identity supplied by a live sign-in.

On a disposable branch, stop just before publication and check that no pull request opens.
Delay the creation response until after a manual merge and Stop. Withhold the pull request
read and check that the link appears while readmission remains blocked. Restore the read
and verify the merge is recorded without another proposal. Repeat with a close.
Repeat after a proposal or merge has been sent, restart the orchestrator and confirm the
forge received only one request. Verify the late outcome is visible on the stopped item,
the branch remains, the ticket is unchanged and no fix starts. Check that readmission is
blocked while the outcome is unknown and after a confirmed merge. Check **Build** after
a delayed push report. Close or merge a proposed pull request before recovery and verify
that the dashboard links the correct request. For a merge, check the commit, merger and
retained branch in **Land** and confirm that **Re-admit under current policy** is absent.

On disposable tickets, confirm deletion and transfer separately. Stop each retired item,
reload it and check that Full history shows both the tracker event and the operator note.
Repeat the source scan and verify that neither original identity can be prepared or re-admitted.
Check that explicit readmission still starts a new generation for an eligible stopped ticket.

On disposable plan and verify gates, change the profile, applied labels and allowed actors
one at a time. Reject as a still-authorized operator and replay the answer. Confirm one
rejection in history, no replacement gate, released capacity and delivery of run holds.
Repeat with an actor removed from the tracker allowlist and confirm no rejection is recorded.
These cases await live verification.

---

## The resume dialog on a wide screen and a phone (2026-12-27, artyomsv/code-spire#785)

**The claim.** The dialog of a suspended work item shows a table from 900 px and a list below it, fits an iPhone in portrait mode, and its facts match what the selected option does.

**What tests show.** The dashboard tests render both layouts in jsdom, which has no layout. `ResumeEffectsTest` checks the texts, and the preview tests read them for a build, a review fix and a merged
pull request. The real component was looked at in desktop Chrome with test data, at 1300, 800, 700 and 393 px.

**What is open.**
- **A real suspended item.** Nobody resumed one with this dialog.
- **A real iPhone.** Safari's address bar, the keyboard over the note field and the safe areas were not seen.
- **The land notice, a reserved restart and a retried step** with real data.

**What would settle it.** Suspend an item at review, open the dialog in a wide window and on an iPhone, write a note there, and select Continue.

---

## A unit whose node is full (2026-12-27, artyomsv/code-spire#763)

**The claim.** When the unit pod gets no node for 60 seconds because its proxy pod's node is full, the run worker makes the pods again on another node. The run then starts after about two minutes. When no node has room, the run fails after the same time as before, and the message says it.

**What tests show.** `MoveToAnotherNodeTest`, `MoveWithAClaimTest`, `MoveToTheDiskTest`, `MoveWithASlowProxyTest`, `MoveWithASlowRemovalTest`, `MoveRefusedLateTest` and `MoveStoppedTest` play the scheduler against a mock API server: the move, the way back, the last failure, a claim whose node is chosen, a cancel, a stop of the worker and a removal that is refused. `NodeRuleTest` walks through every state of the search without a server. `FullNodeIT` fills one node of a kind cluster with two nodes and looks where the unit starts. It has a CI job of its own.

**What is open.**
- **A removal that uses up the time** did not run live, and also not the limit of 8 new pairs. `NodeRuleTest` walks over all states, and a mock API server plays the slow removal.
- **It ran live on a local kind cluster only** (four times on 2026-12-27, three nodes, Calico, a stand-in agent): [the record](factory/M5-K8S-FULL-NODE-ACCEPTANCE.md). Not tried: the home cluster, `spired.dev` and DOKS.
- **These parts did not run live:** the time that a move keeps for the way back, a late way back, the time of a missing proxy image across moves, and a disk whose own node is full. Unit tests and a mock API server cover them.
- **The unit pod made again alone,** beside the same proxies, when its disk got a node during the removal. No live run came into that path. A mock API server tests it.
- **A build that continues from an earlier build** mounts that build's claim, so its proxy pod can go only where the claim can. With storage that is tied to one node there is no other node: the pods go back, try once more, and then wait. That a claim of network storage comes free from the first node in time for the second one was not tried.
- **The new build's own claim.** With a storage class that waits for the first pod, the scheduler chooses the claim's node before it writes the node of the unit pod. The unit does not move while the claim names the node where its proxy pod is. The worker looks before it deletes the pod and again when the pod is gone. This comes from the scheduler's code and a mock API server: no real cluster has made such a choice during a move by itself. In the live proof a person wrote it on the claim, and the pods followed. When the scheduler writes its choice after the second look, the new pods are on a wrong node. The worker sees that after 60 seconds without room and makes them again on the node of the disk. In the last 60 seconds it does not, and the run fails. When the storage takes the choice back, the pods are free again after the next refusal. That a real provisioner does this in a move was not seen. After the disk was followed two times, the pods stay where they are. With network storage the pods can then wait on the chosen node until the end, although another node has room.
- **A cluster that adds nodes by itself** can be slower than 60 seconds. Then the unit moves while the new node starts. Not tried.
- **The other pods** (verify, the publisher, the sign-in and the web proxy of a verify) need no other pod's node, so they do not have this fault. One that mounts a claim must still follow it, and it waits when that node is full.

**What would settle it.** On a cluster with two or more nodes, fill the node that the proxy pod takes first, and start a review and a build. Look at the new proxy pod and at the running agent: both must be on one node, and not on the full one. The line "are made again on another node" in the run worker's log is not enough, because the worker writes it before it makes the new pods.

---

## The host of a finished build (2026-12-25, artyomsv/code-spire#680)

**The claim.** Each row of a build names the host that made it. A run worker of another host never drops its disk, never says that the disk is gone, and ends the build only after two hours of silence. Nobody closes a build without a host. The one exception to both is a build whose disk was dropped: any Docker host can close it.
On Docker another host may check and publish a build that a build store has. Each host removes its own containers, and a publication of a host that is gone ends after two hours of silence: as `PUBLICATION_UNKNOWN` when its publisher was started, and else with "nothing was pushed". A worker that takes over a delivery of an older worker writes its own host in the row, when no publisher was started. A row can get its host while another host settles its delivery: the claim and the end of that delivery ask for the host again. When the name comes only after the end, the end stays.

**What tests show.** `TwoHostsRowsTest`, `OtherHostsPublicationTest`, `NamedMeanwhileTest`, `TwoHostsGuestTest`, `TwoHostsPublicationTest`, `TwoHostsGuestGuardsTest`, `TwoHostsRemovalTest`, `RenamedHostTest`, `HeldHostsTest` and `KnownHostsTest` have two hosts on one real database, with stand-in runtimes. `HeldHostsSilentRuntimeTest` has a runtime that does not answer. `DaemonIdIT` asks a real Docker daemon for its id two times. `DaemonIdTest` has a daemon that gives another id each time, one that refuses and one that is silent.

**What is open.**
- **It ran live on one PC only** (2026-12-25 and 26, docs/factory/SEVERAL-DOCKER-HOSTS-ACCEPTANCE.md): two Docker-in-Docker hosts with one database and one broker, a stand-in agent and no model. With an S3 store the first host checked and delivered a build of the second one.
  Not tried: two machines, and an update of a database of v0.6.1 to V13 and V14. A second run on 2026-12-26 repeated five cases on commit `34e62e63f`, with the locks of a build by its host and by its daemon, and with the sign of life of a host. No case of it reached these, so they did not run live with two hosts: the removal of an older publisher before a third permit; the repeated tries and the give-back of a permit (artyomsv/code-spire#762); a build without a host that waits for a name, and a name that comes during a takeover (artyomsv/code-spire#764); a takeover of a delivery of an older run worker (artyomsv/code-spire#765); and all that the review of artyomsv/code-spire#766 changed after that commit: the send that an answer names, the numbers of the places, and the second look after a fault of the database.
  Two run workers with two names on one Docker daemon ran live once, and both took both locks. That a removal of one waits for a use by the other one was not seen by itself.
- **The guide for a second Docker host was followed twice,** steps 1 to 5, with a plain network, and the way back to one host once (deploy/README.md, "A second Docker host"). `deploy/compose-worker.sh` renders the two Compose files and compares them with the first host's.
  The new query of step 5 and the `stop` of the orchestrator and the run worker around each new start of the broker passed in the second run.
  **These parts of the guide changed after both runs and did not run live:** the review worker in the `stop`, in the `restart` after an open port and in both looks at `ps`; the files of the same version in step 1 and in "Updates"; the second drain before the `down` of the way back; `sudo` before each Docker command of the second host;
  the look for guest rows and for containers in the way back, and the removal by hand there;
  the question for the partitions with `rpk`; the list of dead runs and the `UPDATE` that asks that list; and in the repair for a lost host the question whether it is alive, and the statement for `work_verify`. `GuideLostHostIT` runs these statements, and the one for the guest rows. That the review worker can go deaf after a restart of the broker (artyomsv/code-spire#749) was never seen. Not tried: the WireGuard steps, systemd, `ufw`, the way back with an S3 store, Docker Desktop, more than two hosts, a Docker host beside a Kubernetes one, and a broker or a database with TLS or with a login of its own.
- **The check of the shared address** (`deploy/shared-address.sh`) ran live on 2026-12-26 with real Compose on one Docker host: with `0.0.0.0`, a public address, an empty value or another value of the shell, no port opened. An `up -d --no-deps` skips it, and it cannot see the firewall. A second test on the same day ran it with `userns_mode: host`, also on a Docker service with `userns-remap` and a `deploy/.env` of mode 0600. The check itself prints no value that is not an IPv4 address, but Compose does: it stops before the check and says `invalid IP address: <the value>` on the terminal. No container and no container log gets it. Not tried: a real public address, IPv6 or a name as the value, another version of Compose than 5.8.1, the whole stack on a Docker service with `userns-remap`. With `userns-remap` the run worker itself most likely cannot use the mounted Docker socket: `group_add` names a group of the container there, not the one of the host (read, not measured).
- **The firewall rules of that guide** kept containers away on both hosts of that proof, also after a restart of each, and the run worker of the second host went through the bridge `spire-worker`. Neither `wg-quick` nor the unit `spire-ports.service` ever made them: a start script stood in for systemd and ran the `iptables` line before Docker. So the order of the unit before Docker, and the Docker lines of step 2, point 6, never ran. CI only compares the text.
  Without the rules a check container reaches the broker, which has no login. Nothing in the product looks whether they are there.
  That rootless Docker and Podman go around them, and that `network-pre.target` puts the rule after the tools that load saved rules, was read and not measured.
- **The list of the runs of a lost host** (the same guide, "A host that will never come back", point 7) ran once after a host was killed, in an older form, and had the one run by hand that was there. That form asked for the host. The present one asks for the age of the claim, the lease and the living run workers, so it also finds a review or a reply that had no lease yet. A run whose result waits for a broker that is away can be on it: the guide looks two times. A run on a living host whose run worker was restarted without a drain can be on it both times while its containers still work. The list and the `UPDATE` cannot see that, so the guide looks for a container first. That look, and the look at the line of the broker for a run with the status `dispatch_uncertain`, did not run live. The other host had no run at that time, so only a test shows that its runs stay off the list. Not tried: a review, a reply, a `/fix`, a specification and a plan of a lost host.
  The statement that ends such a run failed as it was written, because a trigger names its tables without a schema. With the search path it worked, and the guide has it now. `GuideLostHostIT` and `GuideStatementsIT` run the statements of the guide as `psql` does. The cure at the root would be a trigger function with a search path of its own; it is not made.
- **The statements for a host that is gone for ever** ran once on a killed host and changed only its rows. The one for a build in the store and the one for `work_guest` found no row. The two hours before them were not waited. The ones for a new name ran live too, twice in each direction.
- **Work on a host that is lost.** A build or a delivery that was open there is reported after two hours. A review, a `/fix`, a run started by hand, a specification or a plan is reported only when a run worker starts on that host again.
  When the host goes away between a permit and its push, the item stops with `publication_permit_expired`, and the row of the build ends after two hours. Live twice, with that time cut to 44 minutes; the host had not pushed.
- **The cancel of a seat sign-in** reaches one run worker only. With two hosts it can be the wrong one, and the sign-in then goes on until its own time limit.
- **An `http` store that another host reads early.** The host that made a build opens the whole object before it deletes its disk. Another host can check or deliver the build before that.
- **A command can reach a wrong host.** The queue sends a check, a plan step and a retry to a host that can read the build (`FactoryTwoHostsIT`, `WorkStepHostIT`: one real database, no run worker and no broker). It can still arrive at a wrong one: after the broker
  gives the partitions to other workers, by its key, and for a build that names no host, from an older run worker for example. The run worker there then gives it back and starts nothing (`HeldElsewhereTest`, `WorkMisplacedIT`: a real database each, but no broker between the two).
  Live once, for a check that a person had copied to the wrong partition. Not live: a plan step or a retry, and a command that the broker brought to the wrong host.
- **A build that was given back because the store was silent keeps the narrow place** while its disk is there. The orchestrator then sends its work only to the host that made it, also when the store answers again. When that host is away, the work waits, and the limit below ends it; a delivery waits until that host is back.
  After the disk was dropped, any run worker of the arm makes the place wide again at its cleanup. A restart of the run worker of that host does it earlier, but not after a permit was given back: then the place stays narrow while the disk is there, for a day at least (`HeldPlacesTest`).
  One rare case stays: the host says the wide place in the same moment in which another host gives the permit back, and it goes away before its next cleanup, at most 10 minutes later. The other host may then not answer the next permit, and the item stops with `publication_permit_expired`.
- **Work that is given back again and again** has no count. Each time the place of the build is corrected, so the next try goes to its host. Without a status of any run worker the orchestrator sends it by its key again after a minute, and the limit ends it (`WorkGivenBackAgainIT`). With a known worker each return starts
  the wait again: two workers that both say that the other one has the build would go on for ever. Nothing in the code does that, and no test shows it.
- **Which send an answer is for, and which place is the later one,** is told by the moment of the send and by a number from the database (`WorkMisplacedLateIT`, `HeldPlacesTest`). `WorkSendRaceIT` lets the answer of the broker wait for the row of a build while the second send has it: the rows are written as the second claim leaves them, not by a second orchestrator. An older run worker sends neither: its answer counts for any send, as before, and its place never replaces one with a number.
  The number is taken before the place is read. So two looks in the same moment, one before and one after a disk is dropped, can come in the wrong order. The host then says the place once more at its next cleanup, at most 10 minutes later. A worker of the other arm gives no number after the drop (`HeldElsewhereTest`). While no number is known, its place can name one host too few, until that cleanup.
- **A run worker whose database fails** keeps the command and asks again until the database answers, a drain begins or it stops (`HeldElsewhereFaultTest`). The wait has no other end. No real database was stopped under it.
- **An orchestrator of v0.6.1 or older drops the message.** The check then ends at its own time limit, and the build stays `queued`. This was read in the code, not tried.
- **The wait for a host that is away has an end** (`SPIRE_FACTORY_HOST_WAIT`, `WorkHostWaitIT`, `WorkHostWaitSingleBuildIT`), and the item, the bell and the run page say why. Live with a limit of 2 minutes and the run worker of the second host stopped: a check waited and then ended, a retry started from the base, and a check ran when the host was back. The item and the bell were read from the API, not in a browser. A plan step was not tried.
  A delivery is the exception: it waits for ever, with its reason, until a run worker of that host is back or a person stops the item (`WorkDeliveryHostIT`). Live, one waited longer than that limit and went out when the host was back.
  The time starts again from zero after each time in which no run worker took work: a restart of the only other builder is enough. When that happens at least once in each limit, the wait has no end.
- **A host with a new name, or with its old name back, tells where its builds are** at its cleanup (`RenamedHostTest`, `HeldPlacesTest`, `WorkDeliveryHostIT`). Live with a name from `SPIRE_RUN_HOST_ID`, not with a daemon that lost its id. Until the first cleanup, at most 10 minutes, a delivery waits.
- **A host that is known and only silent.** For 90 seconds after the last status the orchestrator still sends it work and permits. A permit that goes out in that time ends, and the item stops, as before. A shorter time for a permit was not taken: a status comes each 30 seconds, and one that is late would show a host as away that is at work.
- **A run worker without a partition** gives no slots, so its host looks away although it runs. The bell and the item name that cause only as a possible one.
- **After a retry has started from the base,** the build that it left is ended when any run worker reads the hold. The disk of a host that is gone keeps it until that host is back.
- **Which slot a finished build keeps** was compared for all small states of two workers (`SlotCountStatesTest`, `SlotCountHostStatesTest`), never under load.
- **A second host that has not started on this version.** The first host that builds takes all builds without a name, those of the other one too. Nothing in the database shows that the other one exists, so only the order in docs/HISTORY.md prevents it.
- **Two hosts with one name.** Cloned machines have one Docker id, and two clusters can have a run namespace of the same name. Nothing measures that. An operator must set `SPIRE_RUN_HOST_ID`.
- **That Podman gives a new id for each question, and that Docker makes a new one when `engine-id` is gone,** were read in documents and code, not measured here.
- **The warning about a changed name** comes only when all open builds are on other hosts. After the first new build on the renamed host it does not come any more, and the older builds stay until a person runs the statements. On Docker a delivery that was open under the old name ends after two hours: as `PUBLICATION_UNKNOWN` when its publisher was started, although that one may be on this host, and else with "nothing was pushed". On Kubernetes it stays open, and its build and what is left of its publisher are kept, until a person runs the statements. Then the run worker looks for the publisher and records what it finds.
- **A Docker daemon that stops to answer in the middle of a removal** keeps that build locked for its own host. A check or a delivery of the build waits there until the daemon answers or the run worker ends. The other hosts go on. The question before the lock finds only a daemon that is silent already. The Docker client has no response timeout. The tests have a stand-in runtime that hangs, not a real daemon.
- **An old and a new run worker on one Docker daemon.** A removal of this version takes a lock that v0.6.1 does not know, so it can remove what the old worker has just started. docs/HISTORY.md, "Upgrading from v0.6.1", says to stop the old one first. Nothing checks it.
- **Two names for one Docker daemon.** A removal and a claim take a lock of the name and one of the id that the daemon gave at the start. So two run workers with two names on one daemon wait for each other. When the daemon gave no id to one of them (Podman, a proxy that refuses `/info`, a daemon that was slow at the start), only the name is left, and with two names one worker can remove what the other one has just started. The log has a warning at the start of such a worker. A check that has its row and no container yet is seen by the drop of a disk, and not by the removal of an ended build. The tests have stand-in runtimes, not two workers on a real daemon.
- **Cloned machines with a name of their own.** They give the same Docker id, so a removal on one of them makes a claim of the same build on the other one wait. When the daemon of the first one never answers, that wait does not end until its run worker stops.
- **A host that is gone for ever.** Its finished builds stay in the table without a release, unless their disk was dropped. Nothing removes them until a person runs the statements of deploy/README.md, "When a host is off". Its rows in `work_guest` stay too, until a person runs those statements or the host is back and cleans up. Its containers stay until it is back, or until a person removes them there.
  A check that it ran stays `running` in the run worker's table. The item does not wait for it: the orchestrator ends the check at its deadline.
- **A delivery of a lost host that had pushed.** It ends as `PUBLICATION_UNKNOWN`, and a person must look at the branch. When that host comes back after that, the result that its own thread has is dropped. When it comes back before, it keeps its delivery and reads what was pushed.

- **A delivery of an older worker whose publisher was started from a build store.** Its row does not say on which host, and the start does not guess it. The host that has the publisher reads what it did. When none has it, the delivery ends as `PUBLICATION_UNKNOWN` after two hours, also with one host. A run worker that has just started waits ten minutes before it says so, because the other host may start later. One that starts later than that loses its result. No row says that its container must be removed. Tests have this with stand-in runtimes, and it did not run live.
- **A publisher that was made and never started** stays on its host when the permit goes back. When another host had a permit of the same delivery after it, the first host removes that old container before it takes a third one. This holds also after a host got a new name.
  When the container cannot be removed, that permit goes back too. A test has this with stand-in runtimes, and it did not run live.

## Several run workers on Kubernetes (2026-12-25, artyomsv/code-spire#679)

**The claim.** `runWorker.replicas` run workers work side by side in one run namespace. They share the work of one item, and when one dies another one reports its builds and ends its publication.

**What tests show.** `render.sh` holds the chart: the number, the quota for each run worker, the spread and the guide's numbers. `TwoWorkersPublicationTest`, `PermitHandBackTest`, `PermitDuringTheStopTest` and `StopDuringRecoveryTest` have two workers on
one real database with a stand-in runtime. `UnfinishedWorkTest` has one worker there, and the living ones are rows that the test writes. `TwoWorkersJourneyOnKindIT` takes one item through two workers on a real cluster, with real stores and a stand-in agent, and lets one end the publication of the other. The test hands out the
commands there: no broker and no orchestrator. `ClusterSelfCheckIT` runs two startup checks at once.

**What ran live** (2026-12-25, docs/factory/SEVERAL-WORKERS-ACCEPTANCE.md, commit `6ca52e9d2`, a stand-in agent, local kind with two worker nodes): the two deploys from v0.6.0; seven tickets on two run workers; the kill of one in a build and in a delivery;
a deploy with four builds at work; a drain by hand; a permit that both drained workers gave back; a pod that was deleted by force; the drain of both nodes; and the way back to one run worker.

**What is open.**
- **The repairs after the live run did not run live:** `35afb258f`, `7f99decda`, `304d1db20`, `7242221a6`, `137866de2`, `1fe53879d` and the commits after it. They are the last step before a publisher, the lease of a takeover that a stop ends, the end of `spire-drain`,
  the log line of a permit that a sibling uses, and the quota without a drain.
- **Not run live with two run workers:** a model, a seat, a review, a specification or a plan, a `/fix`, a seat sign-in, a plan of several steps, a land fix, `runWorker.drainSeconds: 0`, a restart of the broker, an upgrade while work runs, the update from v0.6.1, and disks that can move between nodes.
- **The item of a lost build.** With an API key it cannot go on: two were readmitted live and stopped at `run_usage_unknown`. The guide says to make a new ticket, and that was not tried. That Readmit works when a seat paid comes from reading the code.
- **A run worker that dies during a delivery stops the item, although its push may have landed.** Seen live, with a push that had landed. Another worker ends the publication after about 10 minutes. The orchestrator has stopped waiting by then: a permit lasts 300 seconds. The run then
  says that it pushed, the item says `publication_permit_expired`, and no pull request opens. A person must look at the branch. Whether the orchestrator should wait longer is not decided.
- **More than two workers,** 12 of them, an uneven spread of partitions and an autoscaler. A scale-down from two to one with builds at work ran live.
- **The spread over nodes.** Live, each deploy left one run worker on each of two nodes. After the drain of both nodes they were on one node, and they stay there until the next deploy. More nodes, and more run workers than nodes, were not tried.
- **The second look of the watchdog.** `OrphanWatchdogSecondLookTest` has one watchdog, and its units and leases are fakes with no database.
- **The disruption budget.** The drain of two nodes ran live once, with the wait while no node had room. The second run worker was evicted while the first still finished its work, but it had no work itself. So two that finish their work side by side in a node drain were not seen. The budget holds for an eviction, not for a node that is lost or a pod that is deleted.
- **The node of a publisher is lost.** Its pod is then unreadable or gone, and the publication ends as "may have pushed".
- **Several startup checks at once** at a first install, or when `replicas` goes up by more than one. The quota counts one of them. A worker whose check is refused starts again.
- **A publication that is stuck delays the next one.** One recovery pass ends the publications of dead workers one after the other, and the next pass waits for it. Builds of dead workers are reported before that, but not those that die meanwhile.
- **A drained or stopping worker and a living one get the same permit.** The living one has 4 seconds to claim it. When its claim takes longer, for a check that must end first or a slow build store, the permit goes back and the delivery begins about a minute later.
  The 4 seconds were chosen, not measured. Live, an idle living worker claimed in time, so no delivery had to wait. A drained worker waits twice as long after each permit of the same delivery that came back as `publisher_not_ready`, at most half of
  the rest of the permit. Only such a return makes the wait longer. That is proven on a database with two workers and a fake runtime, not live. A sibling that needs more than half of the permit each time still never gets it while the drained worker stays up.
- **A permit is tried again after a fault of a moment,** once a second until it ends or for 5 minutes, whichever is first. In a stop only as long as the stop has time. Proven with a fake runtime and a database whose answers
  are made to fail, not live: no API server, Docker daemon or database was away while a permit was in hand. A fault that lasts longer than the permit still stops the item, and its finished build ends with it.
  After a fault that took half of the permit's life the permit goes back, also when it was claimed in time and the answer of the claim came late or was lost. When an earlier try had let its claim go already, a recovery goes on with it instead. For a permit of more than 5 minutes it is half of those 5 minutes. The half was chosen: how long a publisher needs was not measured. A first try that is only slow is still claimed, however late it is, as long as the permit has not ended.
  At most 20 permits of one worker ask the runtime and the database at once; the others wait in the order of arrival, and one that waited for half of its life (at most 2.5 minutes) goes back as `fault_before_the_claim`. That one needs a turn too: when none comes free before the permit or the 5 minutes end, the item still stops. The 20 was chosen from the size of the database pool (50), not measured.
  Permits run on threads of their own, so that a cancel always finds one. Proven with a real broker and nine permits on a pool of eight threads, not with the pool of a deployed worker. A stop does not interrupt
  such a thread: it waits for a permit that no publisher has yet, and what is still open at the end of the process is left as after a worker that died.
- **A stop while the runtime starts or runs a publisher.** Until the runtime is about to mark or start the publisher, a stopping worker gives its permit back. On Docker that is also while the mark waits for a locked row. When the stop comes while that mark is committed, nothing is started and the claim stays with its lease given back: the next worker of the same host starts the publisher that was made, or gives the permit of a build in a store back. A worker of another Docker host cannot see that publisher, and the publication ends as unknown there. After that a push may exist, so the claim stays, and the item stops as after a worker that died.
  When the database takes the claim and its answer does not come back, the stopping worker still gives the permit back, if the database answers then. When the give-back fails, its lease goes back, and a living worker goes on with the claim.
  All this must fit in the time of the stop (`SPIRE_RUN_SHUTDOWN_BUDGET`). A wait of the runtime before its mark does not look at the stop, and two can be longer: up to 60 seconds for the pod of a check that does not go, on a lost node for example, and up to 10 minutes while the API server is away. Then the claim stays with a fresh lease, and the item stops although nothing was pushed.
- **A permit with no worker to answer it.** When the drained or stopping worker is killed before it gives the permit back, or no worker is up when the next permit is sent, the item stops with `publication_permit_expired`, as before.
- **A worker that is frozen and not dead,** or cut off from the broker only.
- **A takeover on Docker, and one of a build that is in a build store.**
- **Settings in a Secret or ConfigMap of `runWorker.extraEnvFrom`.** The render cannot read them, so another number of partitions there is not refused.

**What would settle it.** Two run workers from the chart on a cluster with several nodes: the kill of a worker while a stop, a takeover or a check is at work, with the repaired code; a real model; and three run workers on two nodes.

---

## Profile versions that move repositories (2026-12-25)

**The claim.** A new version of a profile moves the named repositories to it in one transaction. A second operation moves repositories to the newest version. A policy that
changed since the operator read it refuses everything.

**What tests show.** `WorkProfileVersionsTest` uses a real database: ceilings, labels, mixed versions, one stale revision among two repositories, a target that is not the newest,
and both endpoints.

**What is open.**
- **Nothing ran live.**
- **Two requests at the same moment.** The locks (repositories in id order, their policies, then the profile) come from reading the code. The tests send one request after the other.
- **Work in progress.** That an open approval is asked again and a waiting build is refused is shown by the tests of a policy change by hand, not after a move.

**What would settle it.** A move on the dev stack with an open approval in one of the repositories, and a test with two connections.

---

## A stuck work item tries again by itself (2026-12-26, artyomsv/code-spire#754)

**The claim.** An item that a review fix or a land fix handed over goes on by itself, once for a commit, when its pull request has a new conflict that matters, when the review of the commit passed, or when nothing blocks its
land any more. It never undoes what a person decided. A Recheck repairs a conflict that no round merged.

**What was tried live.** On 2026-12-26, on a copy of the dev database with no run worker and with real pull requests of `artyomsv/spire-test` on GitHub. The hand-offs were written by a test helper; the
watch did the rest. A new conflict started one repair and no second one in later passes. After a conflict that was left, a commit on the base branch in another file started nothing, and a commit in a file of the pull request
started one repair. A used-up limit was named and Raise limits was offered. A clean pull request with an open blocking finding was left alone. After a failed land fix, a land
that was clear opened a new land gate, and nothing was merged. Each repair ended at `effort_unverifiable`, because the copy has no run worker,
so no build ran.

**Why nothing catches the rest today.** The other tests run in CI against a real database, and they play the forge, the tracker and the run worker.

**What is open.**
- **A repair after a failed land fix** is proven by such tests only, and so is the merge after the new land gate.
- **Two base tips are compared by the content ids that GitHub gives.** A change of the file mode alone is not seen as a move.
- **Two orchestrators** are two threads in one test. No two processes were run against each other.
- **The number of requests** is computed from the code (docs/factory/REQUEST-BASELINE.md). A real account was not measured.
- **A draft made while a repair waits for its slot** is not seen: the pull request is read just before the start, and not again before the build is sent. Stop ends such a repair.
- **A review row with no round** (`review_status.run_round`, reviews of before 2026-11-25) starts nothing and logs nothing. A new review of the pull request gives the row its round.
- **Whether a repair succeeds** when many files conflict is not known. A failed one leaves the item to a person.
- **What the design does not notice:** checks that are red in another way than before; red checks that a new base commit would repair, while there is no conflict; a run that failed for a cause that passed by itself,
  such as a rate limit or a lost worker. After its one repair, a new conflict on the same commit waits for a person.
- **A new land gate can expire,** and the item then stops. An item that is handed over does not.
- **A repair can cost a second build,** when the checks are still red after the merge.

**What would settle it.** On a test repository with a run worker: a repair of checks that leaves one check, then a commit on the base branch that conflicts, and no click. One repair must start, build and push. Write down
the rounds, the mark and the number of requests. Then the same once after a failed land fix.

---

## Repairs have a count of their own (2026-12-26, artyomsv/code-spire#767)

**The claim.** The builds of a plan and the repairs of its pull request are two counts. A plan that used all its builds still gets its repairs, and each item has 15 of them.

**What is open.**
- **Nothing ran live.** The tests run in CI, and they play the forge, the tracker and the run worker.
- **An item that was under way at the update** keeps the builds that it used and gets 15 repairs in addition. This comes from reading the code: an older event has no count, and it reads as 0.
- **An item that waited at a limit at the update** goes on only when a person asks: Raise limits, Recheck or Retry land. Not tried on a real item.
- **An older orchestrator beside the new one, or a rollback,** loses the count and the granted repairs with its next event of the item. Not tried.

**What would settle it.** On a test repository, let a plan use all its builds, then let a review find a blocking problem. One repair must start, and the page must show 1 of 15 repairs used. Then use up the repairs and give more
with Raise limits.

---

## Raise the limits of a stopped work item (2026-12-25, artyomsv/code-spire#755)

**The claim.** An admin raises the limits of an item that stopped at one, and the item goes on in the same generation: a plan at its next step, a review with
the repair that could not start, or land with a new decision.

**What tests show.** `WorkPolicyBoundsTest`, `WorkLimitRaiseTest`, `WorkItemEventTest` and `WorkLimitStopTest` hold the numbers, the event and the states in which it is offered. `WorkLimitRaiseReviewIT`,
`WorkLimitRaiseStepsIT`, `WorkLimitRaiseKeptBuildIT`, `WorkReviewRecheckRaiseIT` and `WorkLimitRaiseLandIT` make the call against a real database. The forge, the tracker and the run worker are played by the tests.

**What is open.**
- **Live only up to the start of the work.** On 2026-12-26 it was tried on a copy of the dev database, with items stopped at build by the run limit. Adopting a higher limit of the profile, and more builds for one item
  from the button, both started the build phase again. The wrong requests and a viewer were refused. An item that stopped at review went on too: its review had
  passed meanwhile, so it came to a land gate. Not tried live: a repair after a raise, a real build after a raise, and Kubernetes. So no
  repair started on a real pull request after a raise, and no real run worker used a kept build.
- **Two limits above 2^53 - 1 compare as equal in the browser** and in the confirmation of the admin, because both are shown as that number. No real policy has such a limit, so this is only written down.
- **A protected-path refusal with no builds left** has no Retry build and no Raise limits: only **Deliver accepted steps** or Stop, and after Stop only a readmission. This gap is known and stays.
- **A hold that arrives while the next step starts.** The hold of a kept build is written when the approval lifetime ends. An admin can raise the limits in the same moment. The item lock puts the two decisions in
  one order, but the run worker reads the hold and the new command on two topics. No test plays that moment against a real run worker.
- **A checkpoint that the run worker removed.** The run worker removes a held build after `SPIRE_RUN_HELD_RETENTION` and tells nobody. So the orchestrator refuses a raise only when it knows that the build is gone:
  the time of a stop at verify or deliver has passed, or an admin deleted the store that has the checkpoint. A raise of a plan whose checkpoint the run worker removed is recorded, and the next step then opens the verify
  gate as a lost checkpoint. After the hold an admin can delete a store that a stopped plan could still start from; that item then needs a readmission.
- **Two versions of the orchestrator at once.** An older one loses the grant with its next event. This comes from reading the code, and the upgrade note says to update all of them first.

**What would settle it.** On a test repository, let an item use up its repairs with failed checks on its pull request, give it a few more repairs, and see one repair on the same branch and pull request. Then do it for a
plan that stopped between two steps, and once after the approval lifetime.

---

## Work goes to a run worker with a free slot (2026-12-24, artyomsv/code-spire#679)

**The claim.** The run worker gives the topics of the runs enough partitions. Each worker says which partitions it reads and what it holds. The orchestrator counts
the slots of each worker apart and sends a build, a check, a specification or a plan to a worker that is free.

**What tests show.** `SlotCountTest` has one case for each rule of the count, and `KnownPartitionsTest` those for a topic that lost partitions. `WorkTopicTest` asks a real broker. `FactoryPlacementIT` sends real rows with two workers that a test plays.
`RunTopicsBrokerTest`, `RaisedPartitionsTest` and `WorkPartitionsInTheGroupTest` run on the broker version that the compose files and the chart ship.

**What is open.**
- **Live with two run workers and builds and checks only** (docs/factory/SEVERAL-WORKERS-ACCEPTANCE.md): they shared the work, and a deploy moved partitions under four builds. No model, no `/fix`, no specification and no plan was in it. The chart runs one worker by default.
- **Other brokers.** A broker of another vendor, one with access rules and one over TLS were not tried. The refusal of a broker is a fake in the tests.
- **A broker that is away for more than 10 seconds when the first run worker starts.** The topics can then be made by the first client with one partition.
  The worker tries again each minute. A test does this with a stand-in for the broker that is away, not with a real outage.
- **A list can be some seconds old during a rebalance.** A command may then wait for a slot of another worker. It runs once.
- **In the first 45 seconds after a worker was killed,** work can still be sent to it. It waits for the next owner of the partition. Live, one check did, for 36 seconds. A check that waits so behind a full worker
  past its end opens the gate with `verify_could_not_run`, and a person must answer it.
- **A command that goes by its key can wait behind a full worker:** beside a worker of an older version, or when no worker had a partition for about a minute.
- **A topic that is made again with fewer partitions between the question and the send.** The broker is asked directly before each claim, so this is a moment. The send can then block that
  channel for up to 60 seconds, and its end is not known. A run that may have been sent is never sent again: a person decides. A test makes a topic again and reads the new number, but nobody did it under a running queue.
- **An orchestrator of v0.6.0 beside the new one** stores no partition, so its commands count against the total until a worker lists them.
- **The way back to v0.6.0, and to v0.5.0 or older** (docs/HISTORY.md, "Upgrading from v0.6.0") was not tried.
- **A worker that reads nothing more after a broker restart** (artyomsv/code-spire#749) still reports its partitions and its slots. So work can go to it and wait there, also while another worker is
  free, until it is restarted. This comes from reading the code.
- **More than two workers,** an uneven spread of partitions, and a worker that is frozen and not dead.
- **A review can wait at one worker while another one is free:** reviews go by their key.

---

## A run worker that drains (2026-12-24, artyomsv/code-spire#678)

**The claim.** A run worker that is asked to drain takes no new work, finishes what it has and says when it is done. A command that it did not take goes
to the next worker.

**What tests show.** `LeaveGroupTest` and `LeaveGroupPartitionsTest` hold the messaging library and the test broker to what the drain needs of them. `DrainWithWorkTest` and four
more drain a whole worker on a real broker and a real database with a stand-in runtime. `DrainScriptTest` runs the script against the worker's own code for
the files, `DrainRequestRacesTest` has one test for each race between callers and worker, and `PrivateDrainDirectoryTest` one for each way in which another user
could ask for a drain. `RunCancelsTest` and `RunCancelSweepTest` send the stored cancels, against a stand-in for the broker.

**What ran live** (2026-12-24 to 2026-12-25, docs/factory/DRAIN-ACCEPTANCE.md, a stand-in agent, local kind and Docker): a `helm upgrade` with a build, a check, a delivery and waiting work; a drain that is too short; a stop
past the time limit; a cancel; a stop by hand with the broker away, alone and with a specification run at work; a broker that went away and came back; the delete of a pod; a scale to 0; a heartbeat that could not be written; the end by hand; and `spire-drain` on Docker.

**What is open.**
- **Not run live:** a real `/fix` (a manual run took its place), a review, a seat sign-in, a take over or a Stop in a drain, a drain near its 100 minutes (the longest took about 9.5),
  `docker compose`, and the full update of a release. No CI job runs the worker as a container or a pod.
- **Changed after the live run:** the 90 seconds of a stop (it was 60), and the token that lives at least 600 seconds. With the broker away a stop took 35.9 seconds, and 75.3 with a specification run at work: one measurement each, and
  no pod was killed in them, because their drains were not over. Stopped sign-ins share the deadline of the reviews, and no sign-in was stopped live. A run that pushes was cut 8 seconds after such a stop began, but the report of it by the next worker was not seen. By the sum of all limits a stop can still use more than 90, and the kill then comes while the connections close. A result that was being sent again, the result of a
  refused run and the end of a transcript can then be lost. A broker that answers after more than 2 seconds can lose the last lines of a transcript also without a kill.
- **After a broker restart a channel can read nothing more, with health UP** (artyomsv/code-spire#749). Seen after 3 of 3 restarts of a one-node Redpanda v26.1.12, in the orchestrator and in the run worker, not always on
  the same channels. Permits, cancels, results and slot reports are then not heard until a restart. The drain does not cause it. The likely place is between the Kafka client 4.2.1 and the broker: the first read got
  `FENCED_LEADER_EPOCH`, and the later ones came back empty. Not proven, and not tried on master alone or with another broker.
- **On Kubernetes, CI checks only the rendered chart** (`deploy/helm/spire/tests/render.sh`, `RunAckBudgetShippedTest`, `DrainTimeTest`). `helm --wait` returned after 54 seconds in the live run: it does not wait for the old pod.
- **The token's life.** The API server of kind gave the 34200 seconds that the chart asked for then (36540 now). No call was made near their end. That it is not renewed comes from reading Kubernetes: the kubelet renews a token when a fifth of its life is left, and not in a pod that is ending. An API server
  that gives tokens a shorter life than the chart asks for was not tried.
- **A restart by a probe in a drain-enabled pod.** Each probe has 90 seconds of its own for the whole ending, and the hook runs in that time too. That
  comes from reading the kubelet. After probes that only timed out, a drain can use all of it and leave the stop about 2 seconds, because the worker does not tell such a restart from a deploy.
  Its runs are then cut and reported about 10 minutes later, and results that only its memory holds are lost. A probe that counts its own failures could tell the two apart; it was
  not chosen (docs/DECISIONS.md, ADR-050).
- **The least time of a drain is a sum of limits, read from the code** (`LongestWork`). No run came near it. Two things are not in it. Nothing bounds a call to Docker or to the database that does not answer. Each call to the API server has a time limit and is tried again; the sum leaves these out, so the removal of a unit can take longer by its last round of calls. The default has 27 seconds more than the sum. That a removal counts its time from before the first delete has no test.
- **The limit numbers of a run can still arrive behind its failure,** when the wait for the broker's answer to them ends with no answer. The seat then rests for the default 15 minutes, and not until the vendor's reset. Not seen.
- **The close of a channel uses an internal class of the library.** Its public interface has no such call. An upgrade can change it; `LeaveGroupTest` then
  fails.
- **The library can take the close of a channel for its failure,** and keeps that until the restart: when a read lasts longer than 2 seconds, or when the first record
  since the channel got its partition arrives in the last read. The worker leaves the channels that it closed itself out of its liveness, so the probe of a pod does not
  restart it. It does that with an internal hook of Quarkus. `LivenessAfterALeaveTest` holds it with failures that the test makes. The real break is not reproduced.
- **A commit in that same second can be lost.** The next worker then gets a command again that was acked, and its claim refuses it.
- **The cancel of a seat sign-in in a drain is not read** until the next worker starts. The drain waits for that sign-in: a person has 14 minutes at most to
  approve it, and the result and the clean-up come after that.
  On Kubernetes the new worker is there already and reads it. It stops the sign-in's pod when there is one. A cancel that comes before the pod exists does not reach the old worker
  ("Two run workers and one held build", below).
- **A close that takes longer than about 2 seconds is left alone.** If the reading thread hangs, the worker may stay in the group until the broker gives it up,
  after 5 minutes. A command that arrives there meanwhile is refused and waits for the next worker.
- **A `/fix` that a review fix takes for dead,** after 30 minutes without a start, is cancelled and reported as failed, and only when that review fix really starts. A worker that drains keeps that cancel for the next one.
  The end of the `/fix`, its cancel and the review fix are stored in one transaction, and the review fix is not sent before the broker has the cancel. It then goes with a later pass of the queue, so
  about 5 seconds after the cancel.
- **A cancel that was asked for while no worker was up** is stored (`run_cancel`) and sent again: every 30 seconds for a day, and soon after the run is told as started. That last one is sent by another thread. It can come later by the
  one send that is under way, about 10 seconds when the broker does not answer. The first
  worker that joins may begin the run before it reads the cancel, so a sandbox can exist for a moment and its agent can make a first model call. A run that ends before the cancel
  arrives keeps its result, and a `/fix` that is so short can push. When a withdrawn `/fix` pushed, the review fix is not sent: the item is handed over
  (`review_fix_manual_fix_pushed`) with nothing spent. One case is left: the `/fix` starts after the review fix was sent. The forge then refuses the later push. No test runs
  this with a real broker and two workers.
- **Other cancels are not in that table.** The hold of a work item (Stop, Take over) has a repeat of its own. The cancel of a review run (a new push, a closed pull request) is sent once, as before:
  when no worker is up, the old review still runs and is charged, and its result is not posted.
- **A check that was sent just as the drain began,** and that waits longer than its own time limit plus 15 minutes, is reported as `verify_could_not_run`. A person must
  then answer its gate. The next worker does not begin the old check: the end is stored once, by the clock of the database, and is sent with the check.
  The orchestrator and the worker each compare it with their own clock, so clocks that are far apart still move it. An older orchestrator sends no end, and the worker then
  counts from the time of the message. A run worker of an older version still runs the check.
- **A drain while the broker is away** waits for each result that this worker still has to send, until the time of the caller is over. The stop then comes. The next worker sends the stored
  results: builds, publications and checks. The result of a `/fix`, a draft or a review run is kept in memory only (`OwedResults`) and sent again, one try every 5 seconds until the broker takes one, so the stop loses it, and the
  worker's log names the run. A result that the broker refuses for good is tried until the worker stops. It holds no other
  result back, but it keeps a drain open until the time of the caller is over, on Kubernetes for 100 minutes. Live, a broker that came back after 7 minutes got the result, and the drain ended by itself.
  A lost result leaves its run "running", and can hold its build slot until `SPIRE_FACTORY_SLOT_HOLD_LIMIT`; a cancel does not free it.
- **A seat sign-in whose result the broker did not take** does not keep the drain open: the orchestrator ends a silent sign-in by itself, and the person signs in again.
- **That a cut run says that nothing was pushed** is proven by tests only: for a run that a stop cut, and for a build that was abandoned before it was ready.
- **Liveness that is slow and not down.** The drain does not begin when liveness is down, so a restart by the probe keeps its time for the stop. It cannot see a probe
  that got its answer too late.
- **A drained worker is only a moment.** The answer is true when it is written: nothing can begin in that moment. The script reads it within about a second. A permit that comes
  after the answer is given back (`DeclinedPermits`), and the orchestrator sends another about a minute later (artyomsv/code-spire#679). When the stop comes before that is stored, the permit is lost as before.
- **A call as another user.** The requests are in `/tmp/spire-drain`, which only the worker's user can enter, so the script refuses every other caller, root too, with exit code 2. The guide's
  commands use the worker's own user. Another user of the container who makes that directory first can stop the drain from working, not start one: the worker then says in its log
  that it cannot be drained.
- **The drain does not wait for the clean-up after a dead worker.** Every worker ends the silent checks and the unfinished builds of a dead one, also in a drain, and that is not
  in hand. A stop in the middle of it loses no work. An unfinished build is ended by the next pass of a worker of its arm. A check that was just taken over has a new sign of life, so when
  the stop cannot give it back, a worker with the build lane on ends it after 10 minutes, and one with the lane off after 2 hours. A run of a dead worker can lose its
  report when the process ends between the claim of that report and the answer of the broker. All of this comes from reading the code.
- **A release must work with the worker of the release before.** A long drain lets the old and the new worker live side by side, so each migration and each change of
  a worker topic must allow it. No test holds this rule. On one Docker daemon this version and v0.6.1 must not run side by side ("Upgrading from v0.6.1" in docs/HISTORY.md).

**What would settle it.** The update of a real release with a review, a `/fix` and a seat sign-in at work, a stop with the broker away on this version, and a drain of more than an hour.

---

## Finished builds in a store, step 4: Docker (2026-12-24, artyomsv/code-spire#675)

**The claim.** On Docker, with S3 selected, a finished build is sent to the bucket. When the bucket is known to have the whole build, nothing of it stays on the host. A check, the next build and the
publisher then read it from the bucket. No build is published twice, also when the run worker or the containers go away in the middle.

**What tests are there for it.**
- **On a Docker daemon** (`DockerKeptWorkIT`, `DockerStoredPublicationIT`, `DockerDiskPublicationIT`): the upload container and what it gets, the drop, a publisher without a unit, the mark, a second
  call with one permit, and the removal after a give-back. The publisher is a stand-in script.
- **On a Docker daemon with a SeaweedFS over `http`** (`StoredBuildDeliveryIT`): a build with nothing left on the daemon is published, checked, and used as the start of another build. A
  permit that comes while the store is silent changes nothing, and the next one publishes. A publisher that is gone with its result is not made again
  (`StoredBuildFaultIT`, and so are the next three). A build whose upload was refused is checked and published from its disk. A removal that was not written down is written by a later pass. A build whose object was
  deleted ends with `CHECKPOINT_MISSING` and pushes nothing.
- **On a real database with a stand-in for the arm** (`HeldPublicationRecoveryTest`, `HeldDiskPublicationRecoveryTest`, `HeldUnstartedPublicationTest`, `HeldBuildWithoutUnitTest`): each row of the recovery table in docs/factory/RUN-TOPOLOGY.md.

**What is open.**
- **What ran live** (2026-12-24, docs/factory/S3-STORAGE-ACCEPTANCE.md, a stand-in agent, Docker Desktop, a local MinIO over TLS with a test authority): ticket to pull request, Retry build, a store that was off during a build and before a delivery, and the release of a stopped item. Not live: new keys, another bucket, an `http` store and a large build on Docker.
- **A killed process.** No run worker process was killed on Docker with a build store. Not run at all: a stop just after the upload container ended, and a stop after `stored_at` and before the ready. Then the
  build counts as abandoned and is released later; that comes from reading the code. Tested only as a row or a container that a test made: an upload container that was left, a removal without
  `handoff_dropped_at`, a claimed permit without a place, and the points between the choice of the place, the mark, the start and the give-back.
- **A store that goes silent while the publisher reads it,** from the publisher's exit to the next permit, never ran in one piece on Docker. Each half is tested with a stand-in.
- **A company CA and a company proxy** with a real upload container. `https` ran live, with the test authority built into the publisher image. That an upload to an `http` store never uses the proxy, and that the clone of a next build does, comes from reading the code.
- **The time for a large build.** The publisher on Docker may read until 60 seconds before its permit ends, which is 4 minutes at the default. Nobody measured how large a build may be for that. A build that is too large, or an object that does not open, is
  given back and tried again each minute. The item waits with `build_store_unavailable` until a person stops it.
- **A volume that a later build still names.** The init container of a build that started from this one's disk stays as long as that build does. Docker should refuse to remove the volume until
  then, and the drop is tried again. This comes from reading about Docker and is not tested.
- **The leftovers of a check whose worker died,** when nothing else of the build is on the host. The code asks for them by the run id; no test does this for a stored build.
- **The publisher that a give-back left when its worker died.** The next pass removes it. This is tested on a real database with a stand-in for the arm, not with a real container.
- **The ended publisher of a delivery that failed for another reason.** Once the disk of the build is gone, the next pass removes it (`GuestUnits`, V13). While the build is on this host's disk, or with Disk selected, it keeps the forge credential until the build is released.
- **A second Docker host that reads the store.** Live on two Docker hosts on one PC (docs/factory/SEVERAL-DOCKER-HOSTS-ACCEPTANCE.md), and not on two machines ("The host of a finished build", above).
- **The upgrade and the rollback on Docker** in docs/HISTORY.md come from reading the code. A publication that an older worker had begun is tested as a row, not with that worker.
- **Two arms on one database.** That a step of a build of the other arm fails `CHECKPOINT_MISSING`, that a retry starts from the base, and that no link is signed is tested with stand-ins and one query on a real database.
- **A publisher image that was pruned** (artyomsv/code-spire#741). `BuildStoreMessagesTest` and `WorkPublisherImagePullIT` cover the report and the orchestrator response using a simulated worker and store. `DockerPublisherImagesTest` uses a fake client to cover local inspection, authenticated pulls, timeout and failure without starting a container. `PublisherPullsTest` exercises the coordinator with a simulated daemon and the worker database, including shared pulls, interrupted writes and recovery after a lost result. `StoredPublisherImageTest` covers six simulated minutes of returned permits, a fresh claim, the whole-disk fallback, disk loss before claim, existing publishers, claim replacement, cancellation and revocation. `FailedPublisherPullTest` covers denial, a simulated ten-minute timeout, refused and ambiguous claims, competing hosts, permit replacement and fetch completion during image restoration, and recovery after a possible push. It exercises result retry and retention with a simulated object deletion. `WorkPublisherImagePullIT` also checks duplicate failure reports, charging and the hold outbox. `DockerStoredPublicationGuardsIT` covers a missing local image at creation and the allowed pull for a missing object.
  - **Still to verify live** on an isolated Docker host with a test S3 store. After disk release, prune the publisher image before approval, delay the pull beyond one permit and verify the approved head is pushed once while another item uses the store. Repeat with denied registry access and a timeout. Check that the first successful claim while the image remains absent ends delivery without a push or extra charge, logs and reports contain no registry secrets, and the object is deleted after retention.
- **A build whose containers and networks were all pruned during a delivery.** When its publisher was started, the end is reported as `PUBLICATION_UNKNOWN`. This is tested with a stand-in for
  the arm. When it was not started, the orchestrator ends the delivery when the permit ends, and the run worker ends its row after the stale time.

**What would settle it.** One work item on Docker with S3 selected and several plan steps, with the run worker killed once during a delivery.

---

## Finished builds in a store, step 3: the readers and the freed disk (2026-12-24, artyomsv/code-spire#683)

**The claim.** On Kubernetes a build that is in the store has no disk, and a check, the next build and the publisher read it from the store. A silent
store ends no item at a check, at a delivery, at a later plan step and at Retry build, apart from the short time that is named below.

**What tests hold it.**
- **On a cluster** (`StoredBuildOnKindIT`, for the kind jobs of CI with Calico and with Cilium): the claim is deleted; then a check, a build that starts
  from it, a permit while the store is frozen, and the next permit that pushes, with a SeaweedFS over `http`. The agent is a script and the tables are in memory.
- **Against stand-ins:** the order of the drop and of the give-back on a real database, and the unit objects on a stand-in for the Kubernetes API.
- **In the orchestrator, on a real database with a stand-in for the store's answer:** `WorkRetryStoreIT`, `WorkStepRetryStoreIT` and `WorkLandFixRetryStoreIT`.

**What is open.**
- **What ran live** (2026-12-24, docs/factory/S3-STORAGE-ACCEPTANCE.md, a stand-in agent, local kind, a MinIO in the same cluster over `https` and `http`): checks, deliveries and Retry build from the store, a silent store, new keys, another bucket and another place. Still open: a public or cloud store.
- **An old network policy that does not go.** A next try of a delivery that reads the store replaces a policy that differs, and waits 20 seconds at most for the old one to go. After that, or when the API server did not make the policy in time, nothing is started, and the
  permit is given back with the cause `publisher_not_ready`. The item and the bell then say that the publisher could not be made ready, also for a build on its disk, and only the log of the run worker names the policy or the answer of the API server.
  The store does not count as silent, so no other item waits. A delivery that reads the disk waits 5 seconds at most, because its permit may live for 30: that the rest is enough for the pod, the clone and the push was not measured. Some network plugins hold a policy with a finalizer (the one of AWS is said to; not checked). This form ran live on kind on 2026-12-25: a rule that was corrected, an equal policy that stayed, and a finalizer that held the old one for more than 5 minutes (docs/factory/S3-STORAGE-ACCEPTANCE.md).
  Not live: the 5 seconds of a delivery that reads the disk, an API server that fails (both are tested on a stand-in for the Kubernetes API). An open page of the item changed from the store to the publisher with no reload. A policy that never goes holds the delivery until somebody removes the finalizer.
  A delete names the version of the policy that was compared. That the API server refuses it for another version is Kubernetes' own rule: the tests only show that the version is sent and that a conflict leads to a new look.
- **A restart of the run worker during a delivery.** Seen live: the next worker takes a publication over only after 10 minutes, and the permit lives 5. The item stopped with `publication_permit_expired`. The rule is older than the store. Not repaired.
- **A known fault: a store that goes silent just after a retry was sent.** The orchestrator refuses Retry build and sends no waiting build while the store is silent, and
  one answer counts for a minute. When the store goes silent after that and the run worker's own question gets no answer, a retry of the first build, or of an item without plan
  steps, fails with `RUNTIME_UNAVAILABLE`, and the item fails with it. The build in the bucket is released after the retention, and Readmit builds from
  the base. A first build that cannot start for another cause failed its item before this change too. Seen live on Docker on 2026-12-24, with 4 s between the two.
- **A retry that waits although its disk is there.** The orchestrator does not know whether the disk is still there, so a silent store holds the retry back then too. The gate is
  open meanwhile and can expire. The queue on the screen does not say that a build waits for a store; the orchestrator's log has the warning.
  An `/approve` comment on the ticket is refused once, with a reply, and is not tried again.
- **The disk of a build in an `http` store.** That it goes only after the link has ended and the object has opened is tested with stand-ins for the clock and the
  store. The whole wait ran live twice against a MinIO (about 45.5 minutes). Nobody replaced an object there.
- **A slow upload with somebody else's `http` link.** Not closed: an upload that began before the link ended and is still being sent after the 15 minutes
  can replace the object when the disk is gone. Nobody measured how long a store lets such an upload run. The build then does not open. `https` avoids it.
- **A removal of the old publisher that takes long.** The report goes out before it, and a next permit that comes meanwhile is not taken and is asked for
  again. Both are tested on a real database with a stand-in for the arm. No slow removal ran on a cluster.
- **What a give-back leaves when its removal fails.** On Kubernetes the Secret with the write credential is deleted when the publisher ends, so normally only an ended pod stays. When
  that delete is refused too, the Secret stays until the next permit, a stop of the item or the release of the build. Nothing else tries again.
- **An `http` store that loses its IPv4 address after a disk has gone.** The worker looks the address up just before the disk goes, and not later. A build that starts from
  that one then fails until the address is back.
- **A corporate proxy.** The line `Upstream none` with an address is tested as text and not with tinyproxy.
- **The log of the fetch proxy.** That it holds no link is tested with a stand-in for the proxy: the `CONNECT` request line, which is what the proxy logs, has the address and the port only. The
  tunnel then carries the signed `http` request in clear text, so the proxy itself could read it. The real log was read in the live run and held no link; no test in CI reads it.
- **A run worker outside the cluster** that gets another address for the store's name than the pods would. The clone gets the worker's address.
- **A dead node and a silent store at once.** A claim that is bound to a dead node looks whole, so the reader may wait for it and fail.
- **An object that does not open.** The publisher calls it unavailable, not lost. The delivery then tries again about once a minute, with one
  publisher pod each time, and the bell stays on until a person stops the item.
- **A clean-up that failed after a give-back,** or a worker that died before it. The next permit clears the old mark before it is claimed. This is
  tested with a stand-in for the arm, and never ran on a cluster.
- **The rollback in docs/HISTORY.md** comes from reading the code. The update to v0.6.0 ran on `spired.dev` on 2026-12-25 with Disk selected, so not with a build in a store.

**What would settle it.** One work item with S3 selected and several plan steps on a store with a public certificate, with the store stopped once during a check.

---

## The review on the work item page (2026-12-24, artyomsv/code-spire#624)

**The claim.** The work item page opens the item's pull request, and its Review step lists the findings of the newest review, blocking
first, with links to the inline comments that exist on GitHub and Bitbucket Cloud, and follows a re-review without a reload.

**What tests hold it.** `WorkItemReviewIT` reads a real database: the order, the repository's level, the states after a re-review, the
links, and that nothing is written into the item's history. `WorkItemReviewEvidenceIT` damages the stored findings, and closes a finding
that has no thread. The dashboard's tests cover the two feeds, the states and unsafe addresses.

**What is open.**
- **No live run.** No page was opened in a browser, and no link was followed on a real forge.
- **The form of the comment links** (`#discussion_r<id>` on GitHub, `/_/diff#comment-<id>` on Bitbucket Cloud) is known, not measured
  here. A comment on a line that a later push removed may open the pull request without a scroll to it.
- **GitLab findings have no link of their own.** A thread is stored by its discussion id, and a GitLab page is addressed by note id. To give one,
  the adapter must report the note id too.
- **A finding that a person filed with `/finding`** links to the thread it was filed in, and not to its own comment.
- **While a review runs,** the new head's status can stand beside findings of the run before it, as on the review page. The page says that
  they may be from the review before it, and not which ones are.

**What would settle it.** One work item on GitHub through a blocking review, a fix and a re-review, with each link opened, and one
posted finding on Bitbucket Cloud.

---

## `/fix` as a repository setting (2026-12-24, artyomsv/code-spire#625)

**The claim.** `/fix` is on or off for each repository and runs on its build setup, a subscription seat included. Where it is on and cannot
run, the Factory tab and the bell say why.

**What tests hold it.** The dispatch, its refusals and the payment against fakes, with the real `RunFunding` rules
(`FixRunDispatcherTest`, `FixRunDispatcherSetupTest`, `FixRunDispatcherPaymentTest`). The one read behind them (`FixSetupsTest`), the setting, its API, the attention row and the upgrade against a real database
(`FixSettingsTest`, `FixSwitchUpgradeTest`). The step on the Factory tab in the dashboard's tests.

**What is open.**
- **No `/fix` ran on a seat.** The command carries a sign-in file as a build's does, and the run worker treats both the same by reading
  the code. No model has written a fix on a seat, and no charge of one was seen on a screen.
- **No `/fix` ran at a thinking level** from the build setup.
- **The upgrade with both variables set was not seen on a real deployment.** The test takes the mark away and calls the step. The update from v0.5.0 ran on `spired.dev` on 2026-12-25, but nobody recorded what it did to the `/fix` switches.
- **Two orchestrators that start together** are held apart by a lock and a mark. No test starts two.
- **The bell shows a cause only when a person must act on it.** The rule is a second reading of the key pool beside the pick itself, so the
  two can drift; `FixReadinessTest` gives it the counts, and `HarnessKeyHealthTest` reads only the number of keys from the table.
- **A save during a dispatch** was not run. A test holds that the setup is read once; that one statement sees one moment is Postgres's rule.
- **An account that is usable by its row and not by its token** is not seen before a `/fix`: nothing here decrypts it.

**What would settle it.** On a test repository whose build setup pays with a seat: `/fix` on a finding, the push, the re-review, and the run's
price on the Runs page. And one upgrade from v0.5.0 with both variables set.

---

## The Java agent image (2026-12-24, artyomsv/code-spire#634)

**The claim.** A Java repository can choose an agent image with JDK 25; its agent compiles and tests while it works on a step, and its
check commands run on the real build.

**What tests hold it.** The name is offered, saved, refused when it is not listed, copied into the preparation, bound, and sent as the
image of the build (`ToolchainImagesTest`, `HarnessCataloguesTest`, `BuildDefaultsToolchainTest`, `WorkPreparationToolchainIT`, `WorkPlanToolchainIT`,
`WorkRunDispatchTest`, `WorkPreparationInternetTest`). A `/fix` runs in the image of the build setup, or is refused
(`FixRunDispatcherSetupTest`, `FixReadinessTest`, `FixSetupsTest`). A setup whose specification is written first needs a model that both images run. A check runs in the image of its build. The proxy reaches a JVM as `JAVA_TOOL_OPTIONS` (`RunUnitSpecWebTest`,
`RunUnitSpecTest`). The limits reach the units and the chart's quota (`AgentLimitsTest`, `render.sh`).

**Not proven.**
- **One repository, on Docker.** On 2026-12-24 this repository built artyomsv/code-spire#742 in this image and its check `testFast` was green
  (docs/factory/JAVA-BUILDS-ACCEPTANCE.md). No run on Kubernetes and no `/fix` used the image.
- **The image.** Gradle ran in it on amd64 only. Maven did not run in it, and nothing ran on arm64. `ApkUpgradeIsNotCachedTest` reads the Dockerfile as one text, so it would not see a stage that loses its upgrade.
- **The host lists.** The Gradle hosts were enough for this repository in two runs. The Maven hosts are from memory of the tool.
- **Maven behind the proxy.** An agent that runs Maven gets the proxy in the way that Maven 3.9 reads it ("Check tool images" has the proof for checks). No agent was seen to use it.
- **Memory.** That this repository needs more than 4 GiB is read from its `gradle.properties`. The runs had 8 GiB, and the largest use seen was 3.2 GiB; 4 GiB was not tried.
- **Two images with different models.** The form, the save and the preparation read the list of the chosen image. This is tested with stand-in
  lists; no two real images with different lists were used.
- **A corporate CA**, or a corporate proxy used with no proxy of the run between, does not reach a JVM, and nothing tells the operator
  except a failed download.
- **A rolling update of two orchestrators** in which the older one reads a task prepared with an agent image was not tried.

---

## Search on the Work items list (2026-12-24, artyomsv/code-spire#644)

**The claim.** A search finds an item by its ticket number, a part of its title or the name of any of its labels, over the whole list and within the chosen filter and
repository, and it finds nothing that the list hides.

**What tests hold it.** `WorkItemSearchIT`, on a real Postgres with encrypted titles and labels: each of the three, the filters and their counts, pages,
hidden titles and labels, plain wildcards, damaged rows, an item whose history cannot be read or whose event lacks a field, a busy server, the role and the length limit. `WorkItemLabelsTest`: the stored bytes and
their AAD, a label that no policy maps, no new bytes and no notice for unchanged labels, incomplete and late reads. `WorkSourceParityCases`: a scan of each tracker stores the labels.
`WorkTitleReadOrderTest` and `WorkTitleVisibilityTest`, with the order set by hand: a good read and a refusal of the ticket or of the source that overlap, in both orders; a source that comes back and
leaves out a ticket; a read without labels beside an older one with them; and a notice only when something is shown or hidden. `WorkItemSearchTest`: portions of 500 and what is not decrypted. `WorkItemSearchSlotsTest`: a waiting search has no connection.
`WorkItems.search.test.tsx` and `useListParams.test.tsx`: the field, the address, the typing pause, the pages and the retry.

**What is open.**
- **Nothing ran live,** and no browser showed the search box. V180 ran on no real database.
- **The time is an estimate.** No test has more than a few items in a database. The table in docs/DATA-MODEL.md counts operations; its times were not measured.
  The limits, 4 searches and a wait of 3 seconds, are chosen and not measured. They hold for one orchestrator. A search that newer words replaced still runs
  to its end on the server.
- **Labels of existing items** are found when the ticket is observed after the upgrade. A list of changes leaves out an unchanged ticket, so it gets its labels from the next full pass (the first scan
  when V179 arrives with the same upgrade, else at most about six hours later). A scan does not read a ticket without a factory label, so the list page is all that has its labels. A full GitHub pass lists open tickets only: a closed one gets its labels when its turn
  comes in `WorkTitleRecheck` (3 in each round, see "Ticket titles on work items"), when a label is added or removed, or when it is opened again. A closed ticket that has no title
  has its turn there too (2026-12-29); not seen live.
- **A label that was added or removed** is seen at the next observation of the ticket, normally within about 5 minutes. A label that the tracker renames counts as changed only
  when the ticket is read again; whether a rename moves the ticket's own time does not matter, because equal times still compare the names.
- **Words in logs.** That no log line has the words follows from the request, which has them in its body only, and is read from the code. No test reads a log.
- **Migration order.** V180 comes after V175, V178 and V179, which are on master. A later change needs a number above V180 (docs/HISTORY.md, "Merge order" of the search).

**What would settle it.** On a deployment with some hundred items: search for a number, a word and a label that no policy uses, and read the time of the request in the
browser. Then repeat it on a copy with 10,000 items, and look in the logs of the dashboard container and of the orchestrator for the words.

---

## Ticket titles on work items (2026-12-24, artyomsv/code-spire#643)

**The claim.** The Work items list shows each ticket's title without a forge read, a renamed ticket normally shows its new title after
the next successful scan, a late read never replaces a newer title, a title that cannot be stored stops nothing, and an unchanged title sends no
notice.

**What tests hold it.** `WorkItemTitleTest`, `WorkItemTitleOrderTest` and `WorkItemTitleFailureTest`, on a real Postgres with a stand-in for GitHub: the stored bytes and their AAD, a
rename that only the list knows, a rename that only the ticket read knows, no new bytes and no notice for an unchanged title, a title that cannot be
decrypted, a row that another transaction holds, a page that is stored after a newer read, and a title that cannot be encrypted or written.
`WorkSourceParityCases`: a scan of each tracker stores the title, and hides it when the list leaves the ticket out and the ticket answers 404.
`WorkTitleRecheckTest`: tickets that a scan pass did not return are read again, three for each pass, the one checked longest ago first, also hidden ones, and none after a
failed pass, behind a rate limit or without room in the scan's request budget. What was left out goes first in the next window of that budget, also
while a pass is paused or fails. `WorkTitleRecheckBusyTest`: a source that spends its full share in every window still checks its other tickets in turn, within the budget,
and a window that begins in the middle of a scan does not cost the round; hidden tickets come back in the same rounds. `WorkItems.list.test.tsx`: the server's title and no tracker read.

**What is open.**
- **Nothing ran live.** V172 ran on no real database, and no real rename was followed.
- **GitLab and Jira.** Their list pages give the title too, since a scan no longer reads their unchanged tickets (artyomsv/code-spire#638). That a rename
  alone puts a ticket in their list of changes is taken from their documents. The full list, every six hours, has it in any case.
- **Closed tickets.** On GitHub a full pass lists open tickets only. So the item of a closed ticket that has no title shows its
  number until its turn, as below, or until something else reads the ticket. A ticket that was never checked goes before the others.
- **Access that is taken away in the tracker.** A title is hidden when the source gets another account, or its account another bot or a new
  token (`WorkItemTitleAccountTest`), and while the tracker refuses a read: 401, 404, a 403 that is no rate limit, or a 410 of a ticket or of the list (`WorkTitleAccessTest`, with a
  stand-in for GitHub; `GitLabAccessLostTest` and `JiraAccessLostTest` hold only that those adapters report it). What is not seen is access that is
  taken away until something reads the tracker:
  - until the next scan of the source, about 5 minutes, the last titles stay;
  - a ticket that a list only leaves out gives no refusal: a deleted one, or a GitLab issue made confidential while its project and list still
    answer 200. After each scan pass that ended normally, `WorkTitleRecheck` reads 3 tickets of the source again that the pass did not return, the
    one checked longest ago first. A refusal hides the title; any other answer sends the ticket to the end of the line.
    **The worst delay** is about the number of items of the source that the lists show or that have a title, hidden titles and those of deleted tickets too, divided by 3, times the time between two passes, which is about
    5 minutes: 30 titles give 50 minutes, 1000 give 28 hours. A busy source is not much slower: 30 titles take about an hour, 1000 about 31 hours. While
    its pass is open or fails, a round goes before the first scan that starts 5 minutes or more after the last round ended, or earlier when a new window of the budget
    has begun. A scan starts every 30 seconds, so that is a round every 5 and a half minutes. With a tracker so slow that a scan or a round takes longer than 30 seconds,
    the next start is one or more steps of 30 seconds later: 6 minutes for each round give 33 hours for 1000 titles. All of them take turns, because a pass that asks for changes does not return the
    unchanged tickets (artyomsv/code-spire#638). A full pass, every six hours, puts the tickets it lists at the end, so the ones it leaves out are first after it.
    With many listed tickets the delay is therefore at most six hours and the turns of the titles that the full list leaves out: on GitHub each
    closed ticket, on GitLab and Jira normally very few. Work items that the lists leave out have their turns too. A pass with many pages (one page, or ten tickets that need a read, every 30 seconds) has its rounds in the same way. The delay is longer when more
    than ten sources share the scan (one source every 30 seconds), by one round after each restart, and by each wait for a rate limit or a low account, up to 65 minutes at a time. A round
    that ends early checks fewer than 3. Opening the item's page checks the ticket at once.
    **The cost** is 3 requests for each pass and 1 to open the source (2 for Jira): at most about 48 an hour for one source, 60 for Jira. A pass
    in which a ticket is refused asks the list once more. A pass with nothing to read again costs none. The normal counting of forge requests sees them,
    and they are part of the scan's budget of 100 requests in five minutes (artyomsv/code-spire#638). The scan stops at 95 of them, 94 for
    Jira, so a whole round still fits. A ticket with a label history of more than one page can use that room; then the round goes first in the next window, before the
    scan reads anything. The round of a pass that is still open or that failed goes first in the same way when it is due (above). A busy source can have two rounds in one window, which doubles the cost
    above and stays inside the budget. An account under the low mark has none;
  - a round stops at the first answer that is neither the ticket nor a refusal of it. A rate limit also makes the next pass wait for its reset. So one ticket that always fails, for example one that was transferred to another repository, ends its round early each time its turn comes, and
    its last title stays;
  - **a ticket that the tracker refuses for ever while it is pending in a scan** (deleted after the list named it, before it was read) leaves the pass after
    three tries, about 30 seconds apart. Until then only the rounds that go before a scan check titles. Each try also asks the list once, so a source-wide refusal is still found;
- **A refused ticket stays hidden until a read of it, or a list that names it, succeeds.** That holds for every ticket of a refused source. A list of changes names only what changed, so after a refusal of the
  source an open ticket that did not change comes back at the next full pass, at most about six hours later, or earlier in its turn in `WorkTitleRecheck`. A closed GitHub ticket is in no
  list, so it waits for its turn, with the delay above, or until its page is opened. One short refusal of a repository with 1000 closed tickets hides their titles for up to 28 hours, 31 when it is
  busy. While the source waits for a rate limit there are no turns, so nothing comes back.
- **After a change of the account or its token** every item of the source shows its number until the ticket is observed again. On GitHub the scans
  do not observe closed tickets, so those wait for their turn, as above.
- **A source that is switched off,** or whose repository or account is. Its items show their number. Their last titles are back when it is
  switched on, and items that never had one get it at the next scan.
- **Migration order.** Verify an upgrade from orchestrator V193 and worker V14. Parked publications use orchestrator V194 through V197 and worker V15. Review posting uses orchestrator V201 through V204 after V200 and review worker V7 after V6. Verify both upgrades.
- **The time of a change.** That each tracker moves `updated_at` (Jira: `updated`) when a title changes is an assumption and
  not measured. GitHub gives whole seconds, so of two reads with the same time the one that finishes last wins until the next scan.
- **A busy item.** A row that another transaction holds is skipped, and the scan still goes on. The title comes at a later scan.

**What would settle it.** Upgrade a deployment with open and closed items, watch the list after one scan, rename an idle ticket and a
labelled one, and check that the forge request count of a list visit is zero. Then take the bot's access to the repository away and give it back.

---

## A review whose post was not confirmed (2026-12-24, artyomsv/code-spire#727)

**The claim.** A review that GitHub saved without confirming it can complete its round even on the last try
when the worker finds every part and its expected threads. A person's Re-run starts with every try.

**What tests hold it.** `ReviewWorkerUncertainPostTest`, `ReviewWorkerKeptReviewTest` and `UncertainPostTest` for the look, against a stand-in for the forge.
`GitHubUncertainReviewTest` for the time limits and the read-back, against WireMock. `RerunFreshTriesIT` and `RerunChargeIdentityIT` for the tries and the charges, with
a real database.

**What is open.**
- **Nothing was run live.** No real GitHub answer was lost on purpose. That the 10 second limit cut off the post on
  artyomsv/code-spire#720 is read from the times in the log, and nobody measured how long GitHub needs for a large review.
- **How soon GitHub shows a saved review.** The worker makes up to three immediate reads within its time budget.
  The scheduler handles longer waits. Verify that a delayed thread is recovered on the next attempt without
  repeating the finding inline or in the body. After exhaustion an administrator can use **Retry posting**.
- **A last try with a finding that is nowhere.** GitHub refused the inline comments, a finding could then not be posted by
  itself, and the update of the body failed too: the round fails, although the review is on the pull request.
  The same holds for a review that an older worker posted, when its comments are not visible: its form is not known.
- **A last try whose looks all fail.** The round fails, and its error says that the review may be there. A Re-run then posts
  another one.
- **A token with no known login.** When the account has no stored login and GitHub refuses to tell it, no review can be
  identified. Posting stops until the account can be identified.
- **Other forges.** GitLab and Bitbucket post a summary comment without a run marker, so nothing is looked for there.

---

## A land that names what blocks it (2026-12-24, artyomsv/code-spire#655)

**The claim.** The land decision lists the reviewer's open threads whose findings do not block. An approval in the dashboard makes the bot reply on them and
resolve them before the merge, and a merge GitHub still blocks is handed over with the rule that blocks it.

**What tests hold it.** `WorkLandThreadsIT` and `WorkLandThreadClaimIT` (production gate, approval, sweep and GitHub adapter against a WireMock GitHub),
`WorkLandThreadsTest`, `GitHubReviewThreadsTest`, `GitHubMergeBlocksTest`, and the dashboard tests of the decision dialog and the Land step.

**What is open.**
- **One pull request ran live** (2026-12-24, docs/factory/JAVA-BUILDS-ACCEPTANCE.md, part 2): the land resolved two threads on a branch that requires
  it, and named a missing approval as the cause. No other cause was named live.
- **The bot's id in GraphQL.** A thread counts as the bot's own when the `databaseId` of its author equals the account id stored for the
  reviewer. The same comparison is live for `resolvedBy` on a user account. For a GitHub App, whose GraphQL author is a `Bot`, it was not
  tried. If the ids differ, no thread is resolved and the hand-over names it.
- **How fast GitHub works out the merge state after a resolve.** `blocked` is read again for 60 seconds before it counts. That time is a guess.
- **What a token may read.** Classic branch protection needs more rights than a pull request does. Without them the threads are shown as a
  possible cause and the rules of the branch as unread.
- **A person who replies between the last read and the resolve.** The bot reads each thread again after its reply, checks its claim in the
  database, and then resolves. A comment that arrives in between is not seen. GitHub offers no condition on a resolve.
- **Stop land while a write is on its way.** The claim is asked before each write, so at most one reply or one resolve can still reach GitHub
  after the stop. The stop, two instances and a lost answer are proven by tests only.
- **Threads that people resolved.** The list comes from the stored review, and GitHub is not asked when the gate opens. A thread that a person
  resolved on GitHub is still listed; the panel says that such a thread stays as it is.
- **What GitHub answers when an account may not resolve a thread.** The code expects `FORBIDDEN` or `INSUFFICIENT_SCOPES` with HTTP 200, as other
  GraphQL refusals have. So does `undefinedField`. The thread then stays open and
  the merge goes on. Any other error type counts as a fault: it is tried again each minute, and holds the merge back for 10 minutes at most.
- **Rules that are only listed.** Signed commits, a merge queue, deployments and others show as "the branch has other rules" when GitHub lists
  them. Which of them it is, and whether the pull request meets it, is not read.

---

## Commands on the ticket (2026-12-24, artyomsv/code-spire#621, artyomsv/code-spire#614)

**The claim.** A person answers a decision with `/approve` or `/reject` alone, a refused command gets one reply with the right
command, and no comment on a ticket suspends an item.

**Why little catches a fault today.** Only `/approve` alone on a GitHub ticket ran live (2026-12-24, docs/factory/JAVA-BUILDS-ACCEPTANCE.md). No refused
command, no reply and no `/reject` did. The tests use signed payloads that this project
wrote, and a WireMock GitHub.

- **The time of the comment.** The short form compares the forge's clock with the factory's, and allows a difference of 30 seconds. So a
  command written in the first 30 seconds of a decision is refused, and so is one from a forge whose clock is behind. The
  person gets the long command in the reply. The other way round, a comment written before the decision opened can still answer it when
  the forge's clock is more than 30 seconds ahead and the comment also arrives more than 30 seconds late, which polling on Jira
  makes normal. No forge's clock was measured. The long command has no such gap.
- **GitLab.** GitLab has an `/approve` quick action of its own for merge requests. Whether it removes the line from a comment on an issue, so that
  no webhook text arrives, was not measured. Its two time formats come from its documentation, not from a delivery.
- **Restricted comments.** A command in one gets no reply. What marks one comes from each forge's documentation and
  source, not from a delivery captured here: `visibility` and `jsdPublic` on Jira Cloud, `event_type: confidential_note` and the
  header `Confidential Note Hook` on GitLab. A Jira comment with neither field counts as one that everyone reads. If Jira hid the
  restriction from the factory's account, the reply would be public. The factory asks Jira and GitLab about the comment again just before it posts
  the reply (`JiraReplyTest`, `GitLabReplyTest`, `WorkReplyAudienceIT`), and a comment that is restricted, deleted or refused by then gets none. Those answers come
  from documentation too: `visibility` and `jsdPublic` of one Jira comment, `internal` and `confidential` of one GitLab note, and `confidential` of the issue.
  **A comment that is restricted or deleted after the reply is posted is not covered:** the reply stays, and it names the command. The moment between
  the question and the post, one request long, is open in the same way. GitHub is not asked, because it cannot restrict one
  comment, so a comment deleted there while its reply waits is still answered.
  On GitLab a command in an internal note or on a confidential issue has no effect on the ticket, because the factory does not read that hook.
- **A command on a pull request.** The ticket answers it only when both are in the same repository on GitHub. That everyone who reads an
  issue there can read the pull requests comes from GitHub's permission model, and that GitLab sets the two apart (a guest of a private
  project reads its issues only) from its documentation. Neither was tried with a second account.
- **Edited comments on Jira.** A text that another person wrote last has no author for the factory, so it has no authority. That Jira
  sends `updateAuthor` comes from its documentation, not from a comment edited here.
- **Bitbucket.** A command on a pull request is checked with the account id of its writer. No Bitbucket delivery was captured for this.
- **Jira.** The reply and the commands stand in `{noformat}` blocks. Copying from them was not tried.
- **The comment that opens a decision.** Only a specification, a plan and a preparation post one. The other decisions post nothing on the
  ticket: there a person uses the word alone or copies the command from the dashboard.
- **A reply in a review thread on GitHub.** That GitHub sends a review without a body beside each inline comment is known from its
  behaviour, not from a delivery captured here. The factory ignores that review, so a plain inline comment pauses work only when
  the webhook also sends "Pull request review comments".
- **A tracker outage while a command is read.** The factory reads the ticket before it applies an answer. When that read fails, the command of a
  webhook goes to the dead-letter topic `cs.work-dlq` with no reply, and the person must write it again. On Jira Cloud the next poll reads it again.
- **An unreadable permission.** A command on the pull request no longer suspends work then. A real outage was not seen.

**What would settle it.** On a test repository, for each tracker: open a plan decision, copy the command from the comment, and
answer. Repeat with the word alone, with an old comment, with a wrong digest and with `/fix`, and count the replies. Write `/fix` in a comment
for one role on Jira, and see that the ticket gets no reply; write it in an ordinary Jira comment, and see that it gets one. Stop the
factory's access to Jira, write one more, restrict it to a role, give the access back, and see no reply. Write `/approve` on
the pull request of a GitHub ticket, and see one reply on the ticket. Write it on the pull request of a Jira ticket and on a GitLab merge
request, and see that the ticket gets none while the item stays at its decision. Write a plain
comment on an item at work and on one that is `not_eligible`, and see that nothing changes.

---

## A run's failure in parts (2026-12-24, artyomsv/code-spire#626)

**The claim.** A failed run shows its cause as a sentence, the vendor's code and message, a working link, the session and
the request to copy, and one line that says what was pushed and charged, or that it is not known.

**What tests hold it.** The parts of a Codex and a Claude Code failure from written event lines (`CodexOutcomesTest`,
`ClaudeCodeReportedTest`), the scrub and the bounds (`SecretShapesTest`, `FailureTextTest`, and `RunFailureFactsTest` in the contract and in the
run worker), what was pushed (`OutcomeWriterTest`, `FailureFactsSurviveTest`), the stored column and an old row
(`RunFailureDetailTest`, `RunFailureTest`), and the page (`RunFailure.test.tsx`).

**What is open.**
- Nothing ran live. No real vendor error went through the new fields, and no person looked at the page in a browser.
- The Claude Code parts come from its `result` line as the tests write it. Which text a real vendor error puts there is not measured.
- "Nothing was pushed" for a run that ended without a commit on Docker, or whose publisher failed, needs the publisher image
  of this version. An older one does not say it, and the page says "not known".
- The code and the message are scrubbed whole and cut after that. The joined detail of a Codex failure is still cut to
  400 characters before the scrub, so the first part of a credential that this cut goes through can stay in it.
- The shapes of a credential in `SecretShapes` (`spire-secrets`) are best effort. They were written from the known prefixes of vendors, and a
  short secret of an unknown shape in a vendor's message is not found. A quoted value goes whole; of an unquoted password with a
  space in it only the first word does, because nothing shows where it ends.
- The link to Settings → AI providers for a vendor's refusal is chosen by words in its code. Which codes real vendors send
  is not measured, and an unknown one shows no link.
- A `/fix` answers nothing in its thread when it is refused and when its run fails. A refusal is an entry on the review's
  timeline, and a failed run is on the runs list.

**What would settle it.** One run on a refused or restricted account, on each harness, and a look at both pages.

## Finished builds in a store, step 2: the copy on Kubernetes (2026-12-23, artyomsv/code-spire#682)

**The claim.** With S3 selected, each finished build on Kubernetes has an encrypted object in the bucket, and an upload never costs a build.

**What tests hold it.**
- **On a cluster** (`BuildStoreOnKindIT`, in the kind jobs of CI with Calico and with Cilium): a real clone and gate, a git remote and a SeaweedFS
  on the Docker network of the node. With the store up: the build is ready in the store, an object is there with the size that was
  recorded, and the claim is still there until the worker frees it. With the store stopped: the build is ready on its disk with the reason `unreachable`.
  This test does not read the object. The one of step 3 above does.
- **In the publisher's process** (`GateUploadTest`, with a stand-in for the store): the object is fetched, opened with its key and
  compared with the bundle byte for byte. Also there: a store that refuses, one that never answers, and no time left.

**What is open.**
- **What ran live** (2026-12-24, docs/factory/S3-STORAGE-ACCEPTANCE.md, local kind): an `https` link with a test authority, a store in the same cluster with the chart's rule by labels, a wrong rule, uploads of 20 and 50 MB, and one that was too slow. The TLS store was private.
- **A cloud store.** None was called.
- **A gate that is lost during the upload.** A second gate answers for it. Tested against a stand-in for the Kubernetes API, and on kind for
  two gates of one build, one after the other, with a stand-in publisher. No real node was drained and no real gate was evicted. When the node itself is lost, its pod
  stays, and the build fails after 60 seconds although its disk may be whole.
- **The time of the gates when the build fails.** For a failed build the ticket is charged with the whole time of the run, the gates
  included, and a second gate makes that longer: up to 16 minutes more at the defaults. Only a ready build says its active time.
- **Two clocks.** The gate gets the end of its time as a moment of the run worker's clock and compares it with the clock of its node. A
  node that is ahead ends the upload too early, and the build is then on its disk only. A node that is behind may let it run past the end;
  the build is ready then too. Neither was tried.
- **A worker that dies during the gate.** The rows are tested: the object is owed for deletion once the build is released. No process
  was killed with a real upload under way.

**What would settle it.** One work item with S3 selected on a cloud store, and a node that is drained during an upload.

---

## Finished builds in a store, step 1 (2026-12-23, artyomsv/code-spire#674)

**The claim.** Everything around a build in a store works: the encrypted object, the order of the writes, the wait for a silent
store, the deletes and the new keys after a change. Proven in CI: the publisher commands against a stand-in store, the run
worker's calls against a real SeaweedFS, the rows on both sides against a real database.

**What is open.**
- **What ran live** (2026-12-24, docs/factory/S3-STORAGE-ACCEPTANCE.md): both services over one broker, the delete of objects after a delivery and after a stop, new keys, and a permit that was given back. In CI each side is still tested alone.
- **Several run workers.** Each keeps its own copy of the stores in one shared table. Two that learn at the same time are tested on rows only.
- **A bucket that is gone looks like a build that is gone.** The question for an object has no body in its answer, so a store
  answers "404" for both. A build in a deleted bucket is reported as lost, and that is what it is.
- **A broker that is down for longer than a permit.** The run worker keeps the report "no answer" and repeats it, but if the
  orchestrator reads it only after the permit expired, the item has stopped by then. Raising the permit's time is the only help.
- **The proof of a bundle.** The gate has one minute for it, and it looks at the time between files and blocks. The last check of git,
  that every object is there, runs without a look at the time. Repositories of many gigabytes were not tried. A build that
  is not proved in time stays on its disk, and the run page says so.
- **Keys in a dead-letter row.** A command that failed is kept in `dlq_entry` with its encrypted store. A delete of the store does
  not reach it.
- **A large bundle.** The size limit was tested with small files only. The live run had bundles up to 50 MB.

**What would settle it.** A build near the size limit, and two run workers on one store.

---

## Build storage setting (2026-12-23, artyomsv/code-spire#673)

**The claim.** An admin can set, test and save an S3-compatible store, no key ever comes back out, and a saved key goes only to the
host and the bucket it was saved for. Proven in CI: the client against a real SeaweedFS 4.58 and a stand-in server, the
rows and the answers against a real database, the card with fake reads.

**What is open.**
- **What uses the store** has sections of its own above: "Finished builds in a store", steps 1 to 4.
- **What ran live** (2026-12-23, headless Chrome, an own Compose stack at master `1575ceddc`, SeaweedFS 4.58 over HTTP at a private address): a wrong secret key, a
  test that passed, a save, another bucket with the saved keys (refused, and the store got no request), an address changed by hand in
  the database (refused the same way), and the way back to disk. The keys were ciphertext in the database and in no log, and
  neither was the address. The bucket was empty after the test. Keys that could not be read were named.
  Not tried live: the other causes of a failed test, two admins at once, a viewer, "Replace the keys", and logs below INFO.
- **Two real servers,** SeaweedFS and MinIO. AWS S3, Garage, Cloudflare R2, DigitalOcean Spaces and others were not tried. Their error codes for a wrong
  region or a missing bucket come from the S3 documentation, and an unknown one is shown as "not expected".
- **Virtual-host addresses** (path style off) were called at the stand-in only, not at a real store.
- **A store with a public certificate** was not called. CI proves that an untrusted certificate is refused, and a MinIO with a test authority in the image's trust store was used live. A store with a private certificate
  authority needs that authority in the trust store of the orchestrator's Java, and there is no setting for it.
- **The rights in the guide** (`deploy/README.md`) worked as a policy at MinIO and as SeaweedFS rights, not at AWS. MinIO says "access denied" for a bucket that is not there too.
- **A proxy.** The client ignores the machine's proxy settings. An installation whose only way out is a proxy gets "did not answer".

**What would settle it.** Test and save on a real AWS bucket with the policy of the guide, and on a store with a public certificate.

---

## The line for a build slot on the screens (2026-12-23, artyomsv/code-spire#672)

**The claim.** The list and the item say what waits for a build slot, where it stands and why, and an open screen follows
without a reload. Proven in CI: the endpoints and the notices against a real database with written worker rows, the screens
with fake reads and a fake socket. **Live-proven 2026-12-23** on a local kind cluster with a stand-in agent
(docs/factory/QUEUE-ACCEPTANCE.md): 140 states of an open page agreed with the database, with one and two slots, with a worker that
was stopped, and with two orchestrators.

**What is open.**
- **Specifications, plans, later steps, retries and fixes** were never in the line that was seen live. They were first builds and checks.
- **A place is a forecast.** It counts each row ahead as sent and still at work. When runs end between the sends, a repository
  whose run has ended goes by age again, so two items of different repositories can go in another order than shown. The test that
  sends rows in the places shown uses repositories whose rows alternate.
- **A change that comes and goes between two passes** (5 s) can stay on a screen that read in that moment, until the next notice. A pass
  compares what it finds and what it leaves, and nothing in between.
- **Two orchestrators.** Each compares with its own last pass, so each change is told up to twice, and each notice makes every open
  work-item screen read again. The cost with many screens was not measured.
- **A long line.** Each read of an item, of a page and of the line reads every waiting row and orders it; a pass orders it three times.
  The order alone was timed, with 40,000 rows of two repositories and with 100,000 rows of as many. The reads never were.
- **A new ticket stood under "Needs you" for some seconds** while the factory prepared it by itself
  (`awaiting_input / specification_required`). Seen live 2026-12-23; changed by artyomsv/code-spire#613, see "Items the
  factory prepares by itself".
- **One moment, but not for everything.** The place, the item and its builds are one database snapshot. The plan steps and the review
  fix rounds are requests of their own, so for a moment they can say something else than the item. The next notice puts it right.

**What would settle it.** A real item with a generated plan of several steps that waits beside other work.

---

## Factory work waits for a free slot (2026-12-23, artyomsv/code-spire#671)

**The claim.** The orchestrator sends no more drafts, builds and checks than the run workers have free build slots, in a
fair order, and every slot comes back. Proven in CI against a real database, with written worker rows, a fake broker
send and no run worker. **Live-proven 2026-12-23** on a local kind cluster with the chart's run worker and a stand-in agent
(docs/factory/QUEUE-ACCEPTANCE.md): two repositories took turns on two slots, never more work was sent than slots, and
a restarted, a stopped and a dead worker did what the claim says.

**What is open.**
- **A check goes before a new build: repaired after the first live run.** 6 of 26 checks had waited behind a new build. A
  finished build now keeps its slot until its item goes on, for 2 minutes at most. A second run the same day had no late check in
  12, but only in 9 of them a build was waiting. That fits the repair and does not prove it alone; the tests of
  artyomsv/code-spire#713 hold the exact case. When the handover takes longer (a
  tracker or a forge that does not answer, an orchestrator that is down), a new build can still go first. So can a build that
  has waited 30 minutes or more for each rank between them, by design.
- **A check gives its slot back before the next plan step is in the line.** Its result is stored first, and the row of the next step
  comes after the tracker and the forge were read. A pass in between can give the slot to a new build of another item, and the
  plan then waits for that build. Nothing is lost. Found by reading; it is not repaired and no test holds it.
- **The first commands to a new run worker were skipped up to v0.5.0;** repaired with artyomsv/code-spire#678 (`DrainBeforeTheFirstCommandTest`). `run-commands-in` reads from
  the start of the topic when its group has no saved place, on a new installation or after a place that expired. It then reads every command that the broker still
  holds. One that ran is refused by its claim, one whose cancel or hold a worker read by that record, and an old check by its age. What is left is a command that no worker took, such as an old
  `/fix` or a manual run: it runs now, late, also when it was cancelled while no worker was up. A build of an item that was stopped meanwhile costs its run and is never published.
- **A rolling restart of the run worker.** The old and the new worker count together until the old one reports 0; 1.3 s were seen.
  A pass in that time can send as many runs too many as the old worker had slots. They wait in Kafka. It is not repaired: the
  orchestrator cannot tell a replacement from a second worker.
- **Specifications, plans, later steps, retries, fixes, a `/fix` beside the line and the 30-minute rule** were not looked at
  live. Two retries ran in the second run, but not as a test of their place in the line.
- **An outage of the orchestrator.** A status is stored with the time of the database when it is read. Statuses
  that nobody stored before an outage get a new time after it, so a worker that has gone can count for up to 90 seconds more.
- **A worker that dies.** It counts for up to 90 seconds. Work that is sent in that time waits in Kafka for the next worker.
- **A run that is sent again.** A run that is proven never to have started keeps its first start time when it is sent
  again. So its slot can come back before the limit has passed since the second send, and one run too many is sent.
- **More than the slots.** A `/fix` and a manual run do not wait, so with them more can be sent than there are slots. The
  rest waits in Kafka.
- **A slot that comes back is not a run that ended.** After `SPIRE_FACTORY_SLOT_HOLD_LIMIT` a run that no working run
  worker reports no longer counts, also when its agent still runs. The next run then waits in Kafka. A run that a working worker reports keeps its slot.
- **A policy that is saved while a build waits** stops that build with `policy_changed_before_dispatch`, as before. Work now
  waits longer, so this can happen more often. Re-admit the item.
- **Two orchestrators** ran live with 6 tickets, and nothing was sent twice. Which one sent what was not seen.

**What would settle it.** A generated plan of several steps beside other work, and a new installation whose first ticket is sent
before its run worker has started.

---

## AI providers: shared keys, budgets and the page (2026-12-22)

**The claim.** One pool of keys pays for reviews and agent runs. A key can be replaced in place, stops at its budget, and
starts again on its reset day. A refused key leaves the pool. The page shows each key's spending and each seat's usage.

**The tests pass in CI, and nine guards were broken on purpose there: each made a test fail.** **What ran live** (2026-12-22, a copy of the dev database on its own Docker stack, artyomsv/spire-test#177):
the upgrade from 0.3.6, with every key still able to pay; an API review and a Claude Code review paid by one key; a wrong
new key that was refused and changed nothing; a budget that refused both kinds of review with its date and, once raised, let
them run; the page with real keys, in a browser.

**What is still not proven live.**
- **A replaced real key.** Only a fake secret at a mock vendor was saved in place, and never while a run used the old one.
- **A build, and a refused run,** on a key that reviews share.
- **A reset day that passes,** and a real 401 that takes a key out of the pool.
- **A key that waits after its provider moved.** That it goes to no new address before a Check, and comes back when the old
  address is set, is proven by tests only (docs/SMOKE-TEST.md, Mode T, step 3).
- **A seat's numbers after a run.** The page showed numbers copied from another database.
- **Kubernetes.**

**Known limits, each without a fix here.**
- **A key with no credit stays in the pool.** Only a 401 marks a key, and the vendor answers this case with another status. Seen
  live: each review that got the key failed, and the next one used the other key.
- **Older API reviews name no key,** so a key's spending starts too low in the month of the upgrade.
- **A dead key that only a verify call or a reply meets is not checked.** The review is posted unverified, or the reply
  fails. The key stays in the pool until a review call or a separate agent's call fails on it.
- **A failed agent call can have the wrong key checked.** A failure names no key, so the key of the agent's last send is
  checked. When an agent was sent with key A, stayed silent, and was sent again with key B, A's late 401 checks B. A stays
  in the pool until its next failure. No charge is wrong.
- **A short database fault can end an API review.** When the review's run number cannot be read, the review ends `refused`
  before a key is chosen, because a guess could charge another run's key. Neither the retry nor the automatic restart starts
  it again: press Re-run. A harness review does the same.
- **A vendor that answers 401 for a missing scope would mark a working key.** After a failed review the app asks the
  vendor for its model list with the key, and marks the key on a 401. A key that may call a model and not list models can
  leave the pool this way, for builds too, if its vendor says 401 and not 403. No vendor's answer was measured. A 403 marks
  nothing and is logged, so a key that its vendor refuses with 403 stays in use until a person presses Check.
- **Two copies of one key are only named in the upgrade's log.** The page does not say later that two providers hold the
  same key, and each copy's budget counts alone.
- **A late answer from an older review worker can still be charged twice.** An answer and each stored outcome now name
  their run, and the charge uses it. An answer that names none is charged under the run that is current when it arrives,
  as before. An outcome that an older worker stored is charged under the run that reads it. This ends when every review
  worker is upgraded and the old stored outcomes are of no more use. Proven by tests only: no live run had a late answer.
- **A review that is running during the upgrade can wait for a person.** An older orchestrator can send a second run's
  request without its run number. The new version then reads the answer as one of the first run and drops it, and the
  review stays "reviewing". Press Stop, then Re-run. No test covers it.
- **An answer from a review worker of an older version names no key.** Its charge names the key its round uses at that
  moment, which can be another one. This ends when every review worker is upgraded.
- **A run dispatched again with another key can still lose its key's id.** With the same key the row keeps it. With
  another key the row names nobody until the start or the result says which send ran, and the row is filled before the
  charge. Two cases stay: an older run worker says it on neither, and a run whose worker was lost is reported by the
  watchdog, which does not know the key. That charge counts against no budget. It is not repaired when a start or a
  result with the key comes later: the ledger keeps the first charge of a call. The key can then go over its budget by
  the cost of that run; the watchdog's charge has no amount, because nobody measured the use. Proven by tests only: no
  live dispatch went unconfirmed.
- **A re-run at the moment an answer arrives is proven with a stand-in lock.** The tests show the order of the steps; the
  real lock has its own test. A failure event (`ReviewFailed`) names no run, so an earlier run's failure can still end a
  re-run on the same commit, as before.
- **An overrun is possible and unmeasured.** Charges are written after the call, and two calls can choose the same key
  at once.

**What evidence would settle it.** On a copy of a real database: the upgrade, then the steps of SMOKE-TEST Mode T. For the
first limit, a live reply on a key revoked at the vendor, then the next review, which must mark the key. For the late
answer, a Re-run while run 1's answer is still on the topic, and one charge for each call.

---

## Several factory runs at a time (2026-12-22, artyomsv/code-spire#668)

**The claim.** One run worker has as many factory runs in hand as `SPIRE_RUN_BUILD_CONCURRENCY` says, and a stop leaves
each of them as a killed process would. Proven in CI with one and two slots on a real broker and a real database with a
fake runtime, and by two held builds at once on kind. **Live-proven 2026-12-22 with three slots and a stand-in agent**
(docs/factory/PARALLEL-BUILDS-ACCEPTANCE.md): on Docker, on a local kind cluster with the chart's worker at the quota the
guide gives, and on the home cluster. A build waited for a slot, a cancel freed one, and a review started beside three builds.

**What is open.**
- **No stop under a live build.** No worker was stopped or restarted while a build ran. Since then a live run of the drain (docs/factory/DRAIN-ACCEPTANCE.md) stopped a worker with
  one build and one manual run at work, on Kubernetes. More than three slots were not
  tried.
- **What a real arm does with the interrupt.** The fake runtime answers as a kill does. A real one acts inside its own
  wait before the worker's guard is asked: Docker stops an agent whose wait was interrupted and removes the container of an
  interrupted check, and the cluster arm removes a unit that was still being made. Only the worker's own steps after the
  wait are guarded and tested.
- **The order of the stop in a real process.** The tests call the two parts of the stop one after the other. That the
  application ends the read-only runs first and the pools second was read in the sources of Quarkus 3.38.3, not measured.
  No test stops a whole worker: a test application that is closed takes its database and its beans with it, and a worker
  in a process of its own is not built by any test here.
- **A check that was removed for the next user of its build.** Its exit code 137 or 143 counts as the kill's when a
  removal had begun. A check that ran out of memory at that time has the same code, so its failure is reported as
  `verify_could_not_run`. On Kubernetes the arm compares the check's end with the time of the pod's delete, in whole
  seconds; a check that fails by itself in that same second is lost the same way. That comparison was tested on written
  pod statuses only, not on a cluster. On Docker a check whose web proxy is removed a moment before the check itself can
  still fail with a code of its own.
- **A `/fix` that nothing names.** Two cases leave a run open with no report. The worker stops while the unit is still
  being made, and the runtime has made or left nothing: only a lease names the run, and the watchdog looks at units. A
  kill does the same. Or the unit is removed, the worker stops, and the broker takes no result in the time that is left.
  Without a stop the same loss exists when the broker is away.
- **A record that arrives during the stop.** After the pools have closed, the library refuses to run a handler. A command
  read in those last seconds may go to the dead-letter topic instead of the next worker. It was so for reviews before.
- **The load.** What two or more builds need of a host was not measured: the live agents were scripts. The chart's quota
  check and the guide's table (artyomsv/code-spire#669) are added up from the sizes in the code, and tests compare the two.
  Three builds ran on kind at the guide's quota, with no review beside them.
- **An approved delivery beside a full house.** Its permit comes on the control channel, and its publisher pod takes no slot. The
  chart's quota check does not count it. By the sizes, the default quota and the guide's have room for one. Two ran on kind
  beside a build and a check, at the guide's quota for three slots. A quota of exactly the smallest values may refuse it, and more than two deliveries at once were not tried.

- **Checks and gates of many builds can meet on one node.** Only a unit's proxy pod prefers a node of its own. On the home
  cluster three units ran on three nodes, and every later pod of all of them on one. What that does under load is not known.
- **The four faults the proof found are fixed and not live-proven** (artyomsv/code-spire#690, 2026-12-23). No worker with the
  fixes has run a build outside CI. Five limits stay:
  - The two run pools have their own limit for the blocked-thread warning, the lane's `unprocessed-record-max-age.ms`.
  - An older version cannot read a stored `runtime_quota_full` result, nor load an item that has recorded it, also after a
    retry. That was read in the code, not tried.
  - A pod on a lost node that is already being deleted counts as stopped, so the watchdog is silent about it.
  - `runtime_quota_full` names a refusal of the checks' claim, pods or policies. The run page reads a full quota from the
    run's failure detail, by the Kubernetes arm's exact words. A quota that refuses for another reason than "exceeded quota"
    keeps the general reason.
  - The Docker socket's group was found with `group_add: ["0"]` on Docker Desktop only. The guide's command was not run on a
    Linux host.

**What would settle it.** A worker restart while three builds run, and three real agents at once.

---

## Two run workers and one held build (2026-12-24, artyomsv/code-spire#677)

**The claim.** Two run workers of one version on one run namespace, or on one Docker daemon, do not harm each other's checks and publications. A second one gets work
of its own when the topic has a partition for it (artyomsv/code-spire#679). Two of them ran live on Kubernetes on 2026-12-25 (docs/factory/SEVERAL-WORKERS-ACCEPTANCE.md). What the chart adds is above, "Several run workers on Kubernetes".

**What tests show.** Two workers that are made by hand, on one real database with a stand-in runtime: `TwoWorkersCheckTest`,
`TwoWorkersBuildTest` and `TwoWorkersWatchdogTest`. On a real cluster `TwoWorkersOnKindIT` sweeps beside a check that has just made its Secret. There the
answer of the database is a stand-in.

`WorkRunWorkerTest` covers immediate local cleanup when a worker removes a retired build.
`LiveSecretsTest` covers store and publication entries held alone, repeated cleanup and
continued log protection for another build and a check of the same run.
`LeaseHeartbeatLivenessTest` covers idle ticks, batched reads and retries after a failed
read or close. Only heartbeat writes count for liveness. `ReleasedBuildSecretsTest` uses
PostgreSQL to check visibility before and after commit. Finished but held builds,
pending removals, missing rows, active runs, checks and sign-ins keep their protection.

`TwoWorkersSecretsTest` uses two workers with distinct lease owners on one PostgreSQL
database. After the second worker commits the release, the first still scrubs all three
entries until its first idle heartbeat. A separate held build stays protected across
both heartbeats. The workers share a JVM and a fake runtime. This cleanup has not been
verified live.
Cleanup removes references from the log filter. JVM memory may still contain the values.

**What is open.**
- **On one Docker daemon two workers ran live once,** on 2026-12-26 with two names (docs/factory/SEVERAL-DOCKER-HOSTS-ACCEPTANCE.md): each build was checked by the other one. That a removal of one waits for a use by the other was not seen by itself.
  On Kubernetes two ran live too, and one checked and delivered what the other one had built. No worker was killed on Kubernetes while it had a check.
- **A worker that is frozen for more than 10 minutes and then goes on.** It asks for its row before it makes anything, before each start and at each look
  at a pod, and it removes only what is its own. When it freezes between an answer and the next call, it can still make objects of a check that another
  worker has ended by then: a claim, a policy, a Secret with the forge credential and a pod that cannot start, or a volume and a container that is not
  started. On Kubernetes a web proxy, which needs no claim and holds no forge credential, can even start. The worker removes all of it when it goes on. When it dies
  first, it stays until the release of the build. On Kubernetes the next delivery already removes the pod and the policy, but not the Secret.
  There is no fence in the API of Kubernetes or Docker for this.
- **A silent check is ended by a worker of the arm that holds the build:** with the build lane on after 10 minutes, with the lane off after 2 hours. Tested on
  the database only. When no worker of that arm is left, somebody moved from Docker to Kubernetes for example, the row stays as it is. The work item does not
  wait for it: the orchestrator reports the check as `verify_could_not_run` 15 minutes after its own time limit (`WorkVerifyDeadline`), and a person can
  stop the item. Retry build does not work there: it waits 3 minutes for the check and fails `held_build_in_use`. That comes from reading the code.
- **A build that a dead worker of the other arm left unfinished** is called abandoned after 2 hours, and nobody stopped its agent. The watchdog of its own arm
  stops it when a worker of that arm runs again. Tested on the database only.
- **A worker that gives its check up while it stops** does so on an interrupted thread. That was tested with the test application only. When it
  fails, the check is ended after 10 minutes and not in seconds.
- **The cancel of a seat sign-in after the partitions moved.** When the worker that gets the cancel does not own the sign-in, and the owner is still
  creating its unit, the wrong worker remembers the cancel. The unit then runs until its own time limit.
- **Two Docker hosts on v0.6.1 or older left volumes behind.** A run worker that did not find a finished build of its arm recorded it as removed, and the volumes stayed on the other host. Since
  artyomsv/code-spire#680 the row names the host. Nothing finds the volumes that stayed before that.

**What would settle it.** The kill of a run worker that checks, beside a living one, on a cluster and on a Docker host with several partitions; and a check in one of them
while the other one sweeps on that Docker host.

---

## No API key in an agent (2026-12-22, artyomsv/code-spire#662)

**The claim.** `SPIRE_RUN_CREDENTIAL_PROXY_MODE` is `ALL` by default, so on Docker every build, `/fix`, specification and
plan keeps its model credential in the model proxy. A build or a fix that writes code still downloads packages, through the
web proxy; a specification or a plan has no web proxy. A run on an API key
that would have no model proxy is refused, `credential_proxy_required`, before a container exists.

**What ran live** (2026-12-22, dev stack on Docker, images of the pull request's head, the older dev orchestrator).
Codex on a seat built a ticket and opened artyomsv/spire-test#176: it downloaded an npm package through the web proxy, and
the seat's token was not in the agent. Claude Code reviewed that pull request on an API key, which was not in the agent. A
Codex run on an API key reached OpenAI, which refused the key for Codex for a billing reason (400). `REVIEWS` and `OFF`
refused a run on an API key with no container, and a seat's review ran under `OFF`. List and Open worked with a stand-in
agent.

**What is still not proven.**
- **No model has finished a build on an API key under `ALL` on Docker.** The dev stack has no OpenAI key that works for
  Codex. A `/fix`, a land fix, a retried build and a plan of several steps have not run in this mode either.
- **A long build through the model proxy is unmeasured.** The model proxy bounds requests in number, size and time. The
  live build made four model calls.
- **A slow start of the model proxy is unexplained.** Two units waited 27 seconds for it, the others 4 to 8. The limit is
  120 seconds.
- **The refusal has not been seen on a screen.** The run page's sentence, the refused review and the refused reply are
  proven by tests. The live orchestrator was older than the change.

**What evidence would settle it.** One item build on a working API key on Docker with the default settings that opens its
pull request, and a refused run read on its run page.

---

## GitHub work source pagination (2026-12-20)

**Fake-only coverage.** WireMock supplies the numeric repository link with both `page` and `after`.
`GitHubWorkSourceTest` checks the next request by registered name using only the page number.
`WorkSourceCheckpointTest` covers a page of pull requests followed by an issue whose label was
missed by webhooks. Live verification still requires observing a deployed scan stay `healthy` as
it follows a numeric link past the first page and finishes on a repository with more than 100
open issues and pull requests combined.

## Accept unverified (2026-12-20, artyomsv/code-spire#615)

**Built, in CI; not live-proven.** An administrator can accept a build whose checks did not run, and the item goes
on (ADR-046, amended 2026-12-20). Tests: `WorkVerifyAcceptanceTest` (contract), `WorkVerifyAcceptIT`, `WorkAcceptedStepsIT`,
`WorkPullRequestUnverifiedTest`, and the dashboard's `DecisionDialog` and `WorkItemSteps` tests. Not proven:

- **A gate that was open before the upgrade.** A contract test reads an execution stored without the acceptance
  field. No test upgrades a real database with a waiting item. Check an older gate with an unchanged account and
  source revision. Without a stored permissions digest, a changed source revision requires fresh authorization.
  An already cancelled run cannot be recovered this way.
- **The automatic skip** (no check commands, verify `auto`). `WorkVerifySkipIT` runs one build to delivery, and one
  whose bound texts changed to `ARTIFACTS_REQUIRED`. A plan of several steps that all skip is proven by the contract's
  step loop only. No test runs a land fix that skips: it goes on through `WorkVerifyAcceptances.goOn` as an accepted
  one does, and no test drives that path with a policy acceptance.
- **The pull request text.** `WorkVerifyAcceptIT` opens a pull request on a WireMock forge and reads the "Not
  verified" section in its body; no real forge has shown it. The operator's name comes from the sign-in directory (an
  operator never seen there is "an operator"), and no test reads a real directory row.
- **The warning on a generated plan decision.** It reads the build setup as it is at that moment; a setup saved
  between the read and the approval is not seen. Unit-tested on the dashboard only.
- **Delivery on Kubernetes after an acceptance.** The publication permit and the publisher pod are the ones a passed
  build uses, and nothing in them reads the verification; that is read from the code, not run.
- **A land fix whose verify is accepted.** It follows the same path as a pass inside a land fix; no test runs it, and
  the pull request body of a land fix is not rewritten, so only the item's history names the acceptance.
- **Rollback.** An orchestrator older than this change is expected to drop the acceptance it does not know and to
  refuse delivery of that build (`verified_build_required`). Not tried.

## The change since the last review through a force push (2026-12-16)

**Partly live on 2026-12-16** on artyomsv/spire-test#136 (local dev stack, review worker built from the branch, Codex
on a seat on kind): after an amend and a force push (the compare said `diverged`), the target head stored for the prior
head was present and GitHub still served the compare from it to the orphaned prior head; the round-2 review reported
no new finding, so no finding was dropped and the note "compared through a force push" could not appear. **The drop of
an off-delta finding through a force push has not been seen live.** Before that: built. After a force push the delta is the interdiff of the pull request's diff then (from the
stored target head) and now (`ForcePushDeltaTest`, `InterdiffLinesTest`, `HarnessScopeTest`,
`MergeWorkerForcePushTest`). Not proven:

- **That GitHub and GitLab still serve a commit a force push orphaned.** The compare from the stored target head to the
  prior head needs it; a 404 fails open. For a GitLab merge request from a fork the prior head is in the fork, so the
  compare is expected to fail.
- **Large pull requests.** GitHub's compare has no paged form: over 300 files or 20,000 lines it is refused and the
  round stays unbounded. GitLab's compare is null for a pure rename or a collapsed file.
- **That the note "could not be compared" now appears less often.** Count it with `spire-review-eval/scripts/rounds/`
  before and after.
- **That matching lines by text is the right size of delta.** A line whose text did not change but whose meaning did
  is not in the delta unless a neighbour's change marks it; a moved line and an undo make the file whole.

Evidence: a test pull request, one review, a force push that edits one line and rebases, then a review that drops an
off-delta Minor with the note "compared through a force push".

## Git in a review run on Kubernetes (2026-12-16)

**Live-proven 2026-12-16** on artyomsv/spire-test#135 (local kind cluster, the run worker built from the branch): the
agent's first `git status` and `git diff` succeeded, and the body no longer mentions a failed Git command.
**Before that: built, not live-proven.** The agent's environment Secret trusts the work tree init cloned (`UnitSecretsTest`). Not
proven: that the agent's first `git` command in a pod succeeds, on kind or on k3s; no cluster test runs git in the
agent. Evidence: a review run on the local kind cluster whose transcript has no "dubious ownership" line, and a posted
body that no longer says "after an initial Git command failed".

## A reply that says fixed is not a decline (2026-12-16)

**Live-proven 2026-12-16** on artyomsv/spire-test#134 (local dev stack, Codex on a seat): two "Fixed in <commit>"
replies were answered without a decline, and the re-review closed the fixed finding and kept the unfixed one open.
**Before that: built, not live-proven.** The reply contract offers `DECISION: fixed`, and only `withdrawn` declines a finding
(`FollowUpAnswerTest`, `ReplyDecisionsTest`, `PromptCatalogTest`). Not proven: that the model now picks `fixed` for
"Fixed in <commit>" and not `withdrawn`; on artyomsv/code-spire#569 it wrote `withdrawn` for two of five such replies.
Evidence: a live reply "Fixed in <commit>" on a test pull request, then the next review's body has no "Declined" line
for it and the reconcile closes it as resolved, or keeps it open if the fix is not there. A model that still writes
`withdrawn` declines the finding as before; the code cannot tell a fix from a decline in the prose.

## The severity ladder (2026-12-17)

Built, not live-proven (docs/superpowers/specs/2026-12-17-severity-ladder-and-follow-up-issue-design.md; V146, V147). The posting rule, the blocking rule, the texts, the migration and the stored
findings are proven by unit, saga and test-database tests only. Not proven:

- **That the loop is shorter.** `spire-review-eval/scripts/rounds/ladder.mjs` replayed the posted findings on 2026-12-17:
  stukans/monorepo#2056 (18 rounds) and stukans/monorepo#2034 (15 rounds) would each first approve in round 4. The replay
  closes an older finding when the bot's own reconciliation line says 0 still open, takes a posted Major to be on a
  changed line, and cannot know what the author would have pushed with fewer findings posted.
- **That nothing important is lost.** On stukans/monorepo#2056 rounds 10 to 13 found real bugs in older code. After an
  approval in round 4 those rounds do not run, so nobody is told.
- **The data loss sentence in the REVIEW prompt** (permanent loss of user data is a BLOCKER). Its effect on the grades is
  not measured: the evaluation is paid and waits for the operator. A repository with its own REVIEW prompt does not
  get the sentence.
- **That an author's agent stops at an approval** that says "No further push is needed." A review held by CI, a cut diff
  or an unfinished agent does not say it.
- **Every forge but GitHub,** and a harness review, in a late round.
- **Three incomplete reviews in a row.** After an incomplete review (degraded, or files left out) the next round posts a Major on any
  line. From the Blocker threshold it still posts only Blockers, so a first whole read in round 4 counts its Majors and
  can approve.
- **A Blocker in a document stored before the upgrade,** which blocks although it may not be a security finding: the
  stored finding the count reads has no category.

## The round limit posts Blockers and Majors (2026-12-16)

The severity ladder above replaced this setting on 2026-12-17; the record stays.

**Live on 2026-12-16** on the local dev stack (orchestrator, review worker and dashboard built from the branch; Codex
`gpt-6-astra` on a seat; the run worker on kind) for artyomsv/spire-test#133 with `review.round-limit` at 2 and "Block
approval at: Minor": the migration (then numbered V143, now V144) ran; round 2 wrote the limit line, posted two new Majors on changed lines in one thread, closed
round 1's Major and requested changes with `review: changes-requested`; round 3 approved with `review: approved`, no
Comment and no hold. The rest is proven by unit, saga and test-database tests only: the scope on every diff case
(`RoundLimitScopeTest`, `HarnessScopeTest`), the verdict at Major and Blocker level (`ResultSagaRoundLimitTest`). The one-release guard for an older worker's
`limitHeld` and its land wait were removed in the release after v0.2.18, never live-proven. Not proven:

- **The count note live.** The model reported no Minor at the limit in rounds 2 and 3, so nothing was counted.
- **A Major off the changed lines at the limit,** and a Blocker at the limit.
- **Round 3 said "Reviewed the full pull request after the initial Git command failed"**: the git failure seen on
  stukans/monorepo#2034 round 5, not part of this change.
- **That the loop is shorter.** The estimate for stukans/monorepo#2034 (rounds 8 to 15: 13 Minors and the 33-line list
  gone) is from the posted bodies; how many of its 20 Majors were on the delta is not known, so the round it would have
  been approved in is not known. The `spire-review-eval/scripts/rounds/` replay has not been run on it.
- **That an author's agent stops** when the body counts and lists nothing. A repository at Blocker approves with a
  posted Major open; whether an agent still pushes a fix for it is not measured.
- **Severity drift:** the model is not told about the limit, so it has no reason to raise a Minor to Major; that it
  does not is not measured.

## Claude Code thinking levels (2026-12-14)

**Proven live on 2026-12-14** on the dev stack on Docker, the orchestrator, the dashboard and the run worker built from
`ef978afb`. The screen offered the levels for `claude-sonnet-5-5` and named `medium` as the default; `high` was saved.
A Re-run of artyomsv/spire-test#94 was one `RECONCILE` run on an API key: the agent container's command ended with
`--model 'claude-sonnet-5-5' --effort high`, Anthropic accepted it, the egress record held only `api.anthropic.com:443`,
the open finding stayed open and the review posted Request changes. It was charged once, 3,444 millicents. It is also the
first live re-review on Claude Code, at a head reviewed before by Codex. Left:

- **The claim:** Anthropic accepts every offered level on every offered model, and a higher level reviews deeper. **Why
  nothing catches it:** one level on one model ran live; the others were measured against a local fake API, which shows
  only that the level is sent. **Evidence:** one live review at `max` on each offered model.
- **The claim:** `harness.defaultEffort` in the model catalog is what Claude Code uses when no level is chosen. **Why
  nothing catches it:** it was measured on CLI 2.1.319, 2.1.345 (Fable 5.2 moved from `high` to `medium`) and 2.1.358; no
  test compares the two. **Evidence:** the measurement
  repeated on each CLI upgrade (ai-catalog/PRICES-REVIEW.md, "Harness thinking levels").
- **The claim:** the screen's "Model default" for Claude Fable 5.2 is what its run uses. **Why nothing catches it:** every
  install reads the catalog from master, but the Claude Code image is pinned on its own, and the adapter sends no
  `--effort` when no level is chosen. Since 2026-12-15 the catalog says `medium` (Claude Code 2.1.345); an install
  still on the 2.1.319 image shows `medium` while its CLI sends `high`. The other three Claude models default to
  `medium` on both versions. **Evidence:** none needed once every install runs 2.1.345 or later; until then, choose
  a level for Fable explicitly.
- **The claim:** a review at `xhigh` or `max` ends inside its wall clock. **Why nothing catches it:** the clock grows
  with the diff, not with the level. **Evidence:** a large pull request reviewed at `max`.

## The dashboard (2026-12-10)

Built, not live-proven. The Usage page became the dashboard at `/`; Reviews moved to `/reviews` and `/usage` redirects.

- **The claim:** `/api/dashboard` reads quickly. **Why nothing catches it:** CI holds a few rows; the read runs about
  twelve queries over `llm_charge`, each a scan of the period, and no test reads the plans. **Evidence:** the read's
  time for `90d` on a deployment with thousands of charges, and `EXPLAIN ANALYZE` of its slowest query.
- **The claim:** a review round is one first review or re-review of one commit, the agents of one run counted once.
  **Why nothing catches it:** `DashboardResourceTest` writes the `call_ref` shapes `AgentCallSlots` makes; no live
  multi-agent review was counted. **Evidence:** a live review with two agents, read as one round.
- **The claim:** the page stays current without a poll. **Why nothing catches it:** the dashboard listens to the review
  feed only. The factory run feed (`/api/ws/runs`) sends updated run costs, but the dashboard does not subscribe to it,
  and no feed carries a seat's new limit numbers; both show at the next review notice, Refresh or open. Every review notice re-reads the whole dashboard. **Evidence:** the page left open during several
  reviews, with its request count read from the browser.
- **Known wrong on GitLab: the author ranking.** It ranks by the review header's author. On GitHub that is the pull
  request's author (`pull_request.user`). On GitLab the merge request events carry the actor (`user`), not the
  author (`object_attributes.author_id`), and the header takes the latest event's person: a push by someone else moves
  the request and its rounds to them. The Reviews list reads the same field. The fix needs the author as
  its own field on the wire event, since the actor decides the allowlist; it is not in this change. Until then the
  ranking leaves GitLab out, and every review whose forge is unknown (`DashboardAuthorQueries`), and says so.
- **The claim:** the charts read well on a phone and in dark mode. **Why nothing catches it:** no test renders CSS.
  **Evidence:** screenshots at 390 px wide, light and dark.
- **The claim (PR #530):** the repository table's columns line up, and it scrolls sideways only when its columns are
  wider than the card (a narrow dashboard card may still scroll; 0.2.7 did at about 680 px), a long author name stays on
  one line, and the token chart fills its card. **Why nothing catches it:** jsdom lays nothing out. The dashboard tests
  check markup and focus; `styles.contract.test.ts` checks the CSS for price stacking, author truncation and chart
  growth, and `Tooltip.test.tsx` the bubble's side and centre from a given size. **Evidence:** screenshots of the
  dashboard on a desktop and at 390 px, with a long repository name, a seat price and a long author name.

## GitHub request monitoring (2026-12-19)

- **The claim:** every request the orchestrator and the review worker send to a GitHub API host is counted by account
  and request type, each account's rate-limit numbers are GitHub's own, and `GET /api/usage/forge-api` serves both.
  **Why nothing catches it:** every test writes the `x-ratelimit-*` headers itself, and the header names and the
  secondary-limit signals are from GitHub's documentation and from `GitHubClient.failure`, not from a measured limit.
  **Seen live on 2026-12-19, on the local dev stack on Docker** (a copy of the dev database, V148 applied by Flyway):
  one review of artyomsv/spire-test#165 was counted by the review worker under the reviewer account (15 requests of 11
  types, the posted review among them), the orchestrator's own requests under the factory account, each with a `core`
  bucket from GitHub's headers, and the read served both. The work source's client was counted there too. The first try
  failed one scheduled task at startup (the counters were tied to the outgoing channel); the fix is in the same pull
  request. **Still open:** no request has been refused by GitHub for a limit, so the refusal path and the
  secondary-limit signals are unmeasured; the numbers were not set beside `gh api rate_limit` of the same account; no
  GraphQL request was seen; nothing ran on Kubernetes or with two instances of one service. A new GitHub call site that
  builds its own HTTP client is not counted and nothing fails. **Evidence:** a refused request on a test account, and
  two instances whose windows add up.
- **The claim:** open work items on a GitHub or GitLab source cost no forge request while nothing happens. The first
  live numbers showed an idle orchestrator sending `GET /repos/{}/{}` about 40 times a minute on the factory account
  (239 of its 260 requests in 8 minutes): `WorkActivityPoller` built a work-source client for each of 20 open items
  every 30 s to ask whether it polls, and a GitHub client reads its repository when it is built. The poller now asks
  the source's type first (`WorkSourceType.mayPollActivities`). **Seen live on 2026-12-19, on the local dev stack on Docker**
  with 35 open items: 1 such request in 5 idle minutes, the scanner's. **Still open:** no test counts the forge requests
  of an idle orchestrator, so a new timer that builds a client is not caught; the scanner still builds one client for
  each source every 5 minutes; a Jira Cloud source was not polled live after the change (tests only). **Evidence:** a
  Jira Cloud gate answered by a comment on a deployment with this change.
- **The claim:** the dashboard's "GitHub requests" block shows each account's buckets and the request types, drops a
  bucket's number when its reset time passes, and tells apart sources that share a label. **Seen live on 2026-12-19, in a
  browser on the local dev stack on Docker**, after one review of artyomsv/spire-test#166: two gauge cards (the factory
  and the reviewer account, each with its reset time in the browser's locale) and 12 request types with one column for
  each account, equal to the stored rows. **Still open:** a refused request, a bucket past its reset, more than five
  request types (the cut of the biggest five and the table that "Show all" opens), two sources with one label and the
  re-read through the reviews change feed have run in component
  tests only. The block is re-read only when a review changes or the page opens, so its counts can be old on a quiet
  day. The block was redrawn the same day as one card at the end of the page (a line and a thin bar for each bucket,
  the five biggest request types, the table on request): **that layout has run in component tests only**, and the
  list of the biggest types is sorted in the browser from the totals over all accounts. **Evidence:** the block on a
  deployment with a refused account.
- **The claim:** Settings → Accounts shows what each GitHub account has left, and the bell warns when an account has
  less than 10% of a bucket left (`FORGE_API_LIMIT_LOW`) or was refused for a limit (`FORGE_API_LIMITED`).
  **Why nothing catches it:** the two bell rows are pure functions tested with hand-made rows; nothing has stored a
  real refusal, because no request has been refused for a limit, and a live test would need a spent limit. That the
  rows reach the bell through `AttentionQueries` is held by one database test with a source no account owns. **Seen live on 2026-12-19, in a browser on
  the local dev stack on Docker:** the Rate limit column showed what each of the two GitHub accounts had left with its
  reset time, equal to the stored rows, and nothing for the GitLab and Bitbucket accounts. At a window 1,460 px wide
  the column is past the right edge and the table scrolls sideways. **Evidence:** one account driven under the mark,
  with its row in the bell and gone after the reset.
- **The claim:** an older review worker reads a context credential that carries the new `providerId`.
  **Why nothing catches it:** it rests on the worker's JSON mapper ignoring an unknown field, read in the code, with no
  mixed-version test. **Evidence:** a review with a GitHub Issues context source during a rollout, orchestrator first.

## The reported error and the session id on a failed run (2026-12-18, artyomsv/code-spire#594)

- **The claim:** a failed Codex run names the error Codex reported, also after the agent's output, and the Codex session
  id, on the run page and the review page. **Why nothing catches it:** the tests feed Codex's lines by hand. The error's
  shape was seen live on 2026-12-18 before the change; no failed run was made since. **Evidence:** a failed run's detail
  on both pages, with a session id the vendor's support can find.

## The vendor's request id on a failed run (2026-12-18)

- **The claim:** a failed harness run names the vendor's id of its last model call. **Why nothing catches it:** every test
  writes the header itself. Which id header the vendor sends on a seat's answers was not read live, and with calls side
  by side the last id may not be the failed call's. **Evidence:** a failed run's detail on a seat, with an id the
  vendor's support can find.

## Seat limit detection and the Usage page (2026-12-02, PR #485, Part of #391)

Seat limit detection is proven against fakes only. No real vendor answer was read.

- **The claim:** a seat that reaches its vendor limit is detected, rests until the vendor's reset, and the next review
  takes another seat. **Why nothing catches it:** every test feeds the model proxy, the parser and the pool a limit
  the test wrote. **Evidence:** a real 429 on a seat, with the `spire-limit` line, the run's cause
  `CREDENTIAL_RATE_LIMITED` and the seat's `rate_limited_until` read from the database.
- **The claim:** the header names `x-codex-primary-used-percent`, `-window-minutes`, `-reset-after-seconds`,
  `-reset-at`, the `secondary` set and `x-codex-credits-*` are what the vendor sends. **Measured 2026-12-14** on one
  seat review (artyomsv/spire-test#122): every 200 of the model call carried them, the `secondary` set at 0. A 429 was
  not seen, so its headers are still an assumption.
- **Unknown:** whether a seat limit is a 429 at all; whether it carries `retry-after`; whether Codex then exits with a
  failure (the rule needs the agent to fail); whether the
  reset time is only in the body, which the proxy does not read.
- **The claim:** a seat 429 followed by exit 0 and no answer is treated as rate-limited (the read-only result fails
  `CREDENTIAL_RATE_LIMITED`, a 401 first as `CREDENTIAL_REJECTED`, instead of `ARTIFACT_MISSING`). Proven against
  fakes only; a run that answered after a 429 stays a success.
- **Assumed:** `x-codex-*-reset-at` is epoch seconds. If it is not, `SeatLimitReset` falls to `retry-after`, then to the
  default 900 s, because a time outside now to now + 8 days is dropped.
- **If the shape differs,** nothing breaks: the proxy records any numeric `x-codex-*` pair, an unknown name is shown
  raw on the Usage page, and a limit that is not a 429 changes nothing from before.
- **The claim:** the proxy counts a 429 from its limit line, and the dedup baseline is the last line written (a 429
  included). **Why nothing catches it:** proven by tests that write the line. **Evidence:** a real 429 through
  `spire-model-proxy`, then the run worker's report. An old proxy image under a new worker counts no 429.
- **The claim:** an API key's 429 changes nothing (operator decision B), and an unproxied unit reports nothing.
  **Why nothing catches it:** by design; proven by tests only. **Evidence:** none is wanted until a key is rested.
- **The claim:** `/api/usage` reads quickly and the page matches the ledger. **Why nothing catches it:** CI holds a few
  rows; a failed seat-list read is a 500, never an empty list, and no live read has failed. **Evidence:** `/usage` on a
  deployment with thousands of charges.
- **The claim:** a rested seat lifts itself and `SEATS_RESTING` clears. **Why nothing catches it:** the clock is the
  database's and CI does not wait. **Evidence:** spec section 8, steps 3 and 4.

**Live checks, in order (spec section 8, steps 1 to 5):** (1) run one seat review, read the model proxy log, write down
the real `spire-limit` pairs of a 200; (2) open `/usage`, the seat shows its window or "—"; (3) rest the only seat,
start a review, it is refused with the time and `SEATS_RESTING` shows; (4) with two seats, rest one, a review runs on
the other; (5) on the first real 429 record its status, pairs and Codex's exit here, and fix the names in
`SeatLimitReset`. Until step 5, this entry stands. Narrowed:
`techdebt/spire-orchestrator/4-2-no-harness-reports-a-rate-limit-so-the-pool-only-heals-by-hand.md`.

## Work item repository choices (2026-12-21)

- Pending deployment checks for both roles. Open **Repository** on Work items and verify that
  same-named repositories show their forge, two on one forge type show their hosts, and repositories without sources are absent.
  From page two, select a repository with only a disabled source and no items. Check that the
  status stays selected on the empty first page. From another repository's second page, choose
  **All repositories**. Check that `repo` disappears from the address and request, the page
  resets and the counts cover all repositories. Use Back and Forward to revisit both views.
- The HTTP tests use simulated roles. Through the deployed gateway, compare
  `GET /api/work-items/repositories` as a viewer and an administrator. Both should see the same
  five fields per repository, including one with only a disabled source and no items. Confirm
  that the viewer gets HTTP 403 from `GET /api/work-sources`.
- With active items in two repositories, request `GET /api/work-items?repo=<key>&status=active&limit=1`
  through the gateway. Step through offsets and check that only the selected repository appears.
  Check that `total` covers all its active items and that choosing a status with no matches leaves
  its workflow counts intact. Compare `repo=` with omitting the parameter for the combined results.
- Open `#/work-items?repo=<key>&filter=running` as a viewer in a repository with pending decisions
  and no running items. Check the empty page, All count and Needs you banner. Follow Show them,
  reload and use Back and Forward. Switch between two repository links on a slow connection.
  Confirm that Refresh and a live status change update only the displayed repository and that
  the viewer makes no request to `/api/work-sources`.

## Reviews opens on open pull requests (2026-12-27)

- **The claim:** the list opens on open pull requests, keeps its filters over a refresh and Back, and a review's back link
  returns to them. **Why nothing catches it:** the server and the screen are tested apart, and no test runs a real
  browser. **Evidence:** the same steps on a running stack.

## Server pages (2026-12-02)

- **The claim:** a page of 50 reads fast over a real table. **Why nothing catches it:** CI holds a few dozen rows, and
  no test reads the plan the database chose for the V125 indexes. **Evidence:** `EXPLAIN ANALYZE` of the reviews and
  runs page queries on a deployment with thousands of rows, showing an index scan.
- **The claim:** change notices keep every open list current without flooding it. **Why nothing catches it:** the 250 ms
  batch is proven with a held timer; no test runs a busy hour. **Evidence:** a dashboard left open during many reviews
  at once, with its request count read from the browser.

## Check numbers and the repository filter on the Reviews list (2026-12-14, V140)

Live-proven 2026-12-14 on `spire-test` #121 (GitHub, dev stack): the badge went from `1/5` to `4/5` on `check_run` with
no reload, a red run showed its failed count, and the repository menu narrowed the list and the chip counts. No number
shows until the first check ends, and the last one starts the review, so neither `0/N` nor `N/N` normally shows.

- **Still open:** without **Check runs** on the webhook the badge moves only when a suite ends, a status is final or the
  5-minute sweep reads. **Evidence:** the same push on a webhook without that event.

## Seat costs on the dashboard (2026-12-02, ADR-023 amended)

- **The claim:** V124 marks every earlier seat charge, and the start-up fill prices it. **Why nothing catches it:** the
  migration's two updates run on an empty table in CI; only the fill has a test. **Evidence:** after an upgrade of a
  database with old seat reviews, their rows show a blue price or `—`, and no row shows `$0.000` for a seat.
- **The claim:** a seat's list price is what the API would have charged. **Why nothing catches it:** no vendor invoice was
  compared, long-context price tiers are not priced, and an earlier line is priced at the rates of the start that filled
  it. **Evidence:** the same review on a seat and on a key, compared with the vendor's usage page.
- **The claim:** a review whose latest API-key and seat models differ (an alias counts as its model) shows two aligned
  prices and two model icons in the wide list, and each icon beside its price at 900 px and below (2026-12-13). **Why
  nothing catches it:** the tests check the DOM and read the style rules; jsdom lays nothing out. **Evidence:** such a row read in a browser at full width and at 390 px.
- **The claim:** an open run page shows its spend without a reload. **Why nothing catches it:** the second push is proven
  against a fake. **Evidence:** a review run watched to its end on the dev stack.

## Harness reviews on Kubernetes, slice 1 (M5, ADR-052, PR #461, 2026-11-29)

**The claim.** The run worker, with `SPIRE_RUN_RUNTIME=kubernetes`, runs a harness review as two pods and an anchor in a
separate namespace. The agent holds only placeholders and reaches one host, its model proxy; no container that holds
code or a credential starts before the pod's seal has passed; the closing fetch proxy is dead before the agent starts;
a cluster that does not enforce `NetworkPolicy` fails every run and never runs one open. The chart can deploy the run
worker with a namespaced Role (docs/factory/RUN-TOPOLOGY.md §6B.3; deploy/README.md, "The run worker on Kubernetes").
**Live-proven on a local kind cluster only** (2026-11-29, docs/factory/M5-SLICE1-ACCEPTANCE.md): the dev stack on
the operator's machine, the run worker outside the cluster with `SPIRE_RUN_RUNTIME=kubernetes`, units in a kind cluster
with Calico. First reviews of `spire-test` ran as two-pod units: #115 on a Codex seat posted an approved review; #117
(API key) and #118 (seat), each with planted defects, posted `CHANGES_REQUESTED` with every planted defect as an inline
finding; a close of #116 during its review removed both pods in 11 s. Slice 1 ran nothing on the homelab cluster, on
DOKS or on `spired.dev`; slice 2's live proof (2026-12-01, below) installed the chart on the homelab and reviewed one
pull request on `spired.dev`. On DOKS only the self-check has run (slice 4).

**What CI read.** In CI run 46210267972 (commit `cf6ce337`, every job green: "fast tests", "dashboard", "kubernetes arm", "kubernetes arm, no policy", "service tests + packaging") the job "kubernetes arm" ran the
`spire-runtime-k8s` tests on a kind cluster (v0.33.0, node image v1.37.0) with Calico v3.31.0: 157 tests passed. They
include `ClusterEnforcesPolicyIT` (a denied pod cannot reach the canary, an allowed pod can), `FetchProxyIT` (the proxy
forwards to the allowed host and stops for good on close; it stops by itself at its deadline), `KubernetesCreateIT`
(a unit starts and its agent line reaches `attach`; the inputs are readable in the agent only; a fetch proxy that
ignores the close fails the run; the publisher is never restarted and prints the artifact once; no pod spec holds an
environment value) and `KubernetesRunRuntimeIT` (the `RunRuntime` contract on this arm, including a salvage with the
agent's exit code, an `overran` past the pod deadline, and `destroy` leaving no object and no resolvable Secret). The
job "kubernetes arm, no policy" ran `OpenClusterIT` and `ClusterIsOpenIT` on kind with flannel, which does not enforce
policy: both passed, so a cluster that does not enforce policy is detected and the run is refused. The job
"service tests + packaging" also passed in that run. Run 46204784396 (commit `931d890c`) read the same 157 tests. Guards were mutation-checked in CI, one named commit each (`MUTATION: …`).
One earlier run failed a job on a Maven Central 429 while resolving `io.fabric8:kubernetes-client`; a new push passed.

**What no test establishes.**

- **Any cluster but kind.** kind's Calico and flannel are the network plugins slice 1 measured in CI (slice 4 added Cilium). The homelab (k3s,
  kube-router) and DOKS (Cilium) were measured by the spike only (2026-11-28), not by this code; Whether kind shows the
  one-second open window was not read, so the seal's reason to exist rests on the spike, not on CI. Every
  other cluster, and arm64, is unproven.
- **More than a few small reviews** (slice 1's state; slice 4 ran a fork, Claude Code, re-reviews and replies). The live check cloned a small public repository through the fetch proxy (JGit)
  and called the vendor through the model proxy on a Codex seat (`chatgpt.com` only) and on an API key
  (`api.openai.com` only; an earlier key was refused by the vendor with 401), on one local kind cluster. No fork's pull ref, no large repository within the fetch limits
  (`SPIRE_RUN_K8S_INIT_TIMEOUT`, 300 s), no Claude Code run, no re-review or reply (slice 4), and no seat sign-in
  (slice 5; the seat used was already signed in on the dev stack).
- **Log rotation during a long run.** A log is the only way out of a pod. `attach` follows from the start and
  reattaches after a restart; whether the kubelet's rotation drops a line of a long review, or an eviction loses a paid
  answer, was not measured. A volume past its `sizeLimit` evicts the pod and its logs.
- **Ingress timing on the proxy pod.** The seal measures egress. Whether the proxy pod's ingress rule bites in its
  first instant on kube-router is not measured. Slice 2's startup self-check proves that ingress is enforced at all,
  once at start, not in a new pod's first instant (see "Harness reviews on Kubernetes, slice 2" below).
- **The unit pod on its proxy pod's node.** U's required pod affinity to its own P (so the plain-HTTP model hop stays
  on one node) is checked in the pod manifest. One CI job has a kind cluster with two nodes, for a full node only: see
  "A unit whose node is full" (artyomsv/code-spire#763). Every other CI cluster and the local proof had one node.
- **The proxy pod's seal depends on the worker** (closed in CI by slice 2's node canary; see below). In slice 1 pod P
  had only the worker's own listener as a canary, so with that listener absent every probe was refused and P read as
  sealed on a cluster that enforces no policy. Slice 2 adds the kubelet as a canary that always listens; this is
  proven on kind with flannel, which enforces nothing (`OpenClusterIT`), and not on a real cluster with the listener
  absent.
- **`egressOf` and `modelProxyOf` return nothing yet** (closed in CI by slice 2: they read the proxy pod's logs; the
  exception, a cancelled unit, is below). Seen live in slice 1: a key the vendor refused (401) ended the run
  `MODEL_UNAVAILABLE`, "exit 1, no output", and the key was not marked. With slice 2 the same 401 is
  `CREDENTIAL_REJECTED`, and slice 4 showed it live (2026-12-14, docs/factory/M5-SLICE4-ACCEPTANCE.md).
- **Salvage after a long API outage.** Reads are retried, but a transient error right after the agent started, with no
  successful read, can fault a healthy run early; a permanent 401 or 403 is retried until the limit (reviewed, deferred).
- **Seal and policy timing under load.** Five rounds with a 500 ms timeout were chosen from one second on one cluster;
  Calico's policy programming on a fresh pod may race the canary test (`ClusterEnforcesPolicyIT` could turn flaky).
- **NodeLocal DNSCache** (169.254.20.10) would fail every seal's DNS control. Not supported and not tested; the
  startup self-check does not detect it, so the failure shows at the first run (docs/SECURITY.md).
- **The chart** (closed by slice 2's live proof, except as below). It has deployed the run worker, its Role, the
  `spire-run-worker` client in the production realm and the run namespace on the homelab (a scratch install and
  `spired.dev`, 2026-12-01). `helm uninstall` removed the scratch install with no live unit in it; an uninstall during a
  running unit has not been tried.
- **Secrets at rest.** The operator accepted per-run Secrets in etcd (2026-11-28); whether the homelab encrypts them is
  unknown.

**What would settle it.** Install the chart for the run worker in a scratch namespace on the homelab and
review a test pull request, reading the seal result, the egress of the proxy pod, the model proxy's log and a clone of
a large repository; then a deploy to `spired.dev`. Slice 2's own entry follows.

---

## Harness reviews on Kubernetes, slice 2 (M5, ADR-052 amended 2026-11-30, PR #462)

**The claim.** The run worker refuses to start on a cluster that is not fit (the self-check); every pod's seal also
refuses a pod that can open its own node's kubelet; the arm reports a unit's egress and model proxy records, so a
rejected key fails the run `CREDENTIAL_REJECTED`; the harness names its model calls on its route; the chart bounds the
run namespace with a quota and gives the run worker a startup time that covers the self-check. **Proven in CI, and
live on the homelab for the self-check and one API-key review** (2026-12-01, docs/factory/M5-SLICE2-ACCEPTANCE.md).
A refused key was run live in slice 4.

**What was measured on real clusters** (2026-11-30, a throwaway pod, ten tries 0.5 s apart, `nc -w 2` to its own node's
kubelet port): with `default-deny`, homelab k3s with kube-router reached on try 0 (the known open first second)
and was refused at once on tries 1 to 9; DOKS with Cilium was blocked (timed out) on all ten. With no policy both
reached ten of ten. So `kubelet` is the right default for both; neither needs `none`. That is one pod and one
series of tries per cluster. Whether a different kube-router or Cilium setting, or an arm64 node, differs is unknown.

**What was proven live** (2026-12-01, the homelab: k3s v1.36.2 with kube-router). A scratch install from master's
`sha-eeca6f3` images: the run worker's self-check passed about 10 s after the JVM booted and left no object; the
ServiceAccount may not read Secrets, exec, attach, port-forward or add ephemeral containers in the run namespace, nor
create pods in its own namespace or read nodes, and may create pods in the run namespace; with `default-deny` deleted a
new worker refused to start, `default_deny_missing`, and started again once the chart restored it. Then release v0.2.0
on `spired.dev`: the self-check passed and the worker started in 17 s; the run namespace held the Role, the
RoleBinding, `default-deny` and the quota. On PR #464 run `review-464-b69f8d71ab3e-ecf93934:1` (Codex, API key) ran
as two pods on one worker node, answered in about 70 s and posted `APPROVED`; its `run_egress` holds one row,
`api.openai.com`, 443, allowed.

**What CI read.** Run on PR #462: `NodeReachIT` (default-deny on kind with Calico: the kubelet is blocked) and
`NodeReachOpenIT` (no policy on kind with flannel: it is reached); `ClusterSelfCheckIT` (passes on an enforcing
cluster; run as the chart's own Role, so the check needs no verb outside it; the cluster-admin is refused for having
too much; a stranger that reaches the listener is refused `ingress_not_enforced`); `ClusterSelfCheckOpenIT` (a cluster
that enforces nothing is refused `egress_not_enforced`); `ProxyRecordsIT` (a stub's real log lines become egress
attempts and a 401 on the model route); `OpenClusterIT` (a dead worker canary no longer lets the proxy pod pass its
seal); `KubernetesStartupCheckTest` and the chart's `render.sh --self-test`. Every guard of this slice was
mutation-checked in CI; the failing tests are in the PR description. The kind CI job now runs three forks with
`KubernetesRunRuntimeIT` methods on four threads (about 8.5 minutes, was about 25).

**What no test establishes.**

- **Any network plugin but Calico, Cilium and flannel in CI, kube-router live.** On kube-router the self-check and one review
  ran live (above). On DOKS (Cilium) the self-check passed and refused live with slice 4; no review ran there.
- **The self-check on a cluster with a policy on the app namespace.** The open and stranger probes reach the worker's
  canary; a policy on the worker's namespace that does not admit the run namespace on the canary port makes it fail
  `canary_unreachable`. Kind has no such policy.
- **Cancelled units have no records.** On Kubernetes a cancel deletes the proxy pod before the worker reads its
  records, so `egressOf` and `modelProxyOf` return nothing for a cancelled unit; Docker keeps its containers until
  destroy. A cancelled run therefore never reports `BLOCKED_EGRESS` or `CREDENTIAL_REJECTED`. Read from the order of
  the arm's teardown; no test shows it end to end.
- **Rotation of a proxy log.** The read is capped at 8 MiB and tested against a mock API server that ignores the cap;
  whether the kubelet rotates a long unit's proxy logs before the worker reads, and drops lines, was not measured.
- **Quota exhaustion under load.** The quota is checked by the render tests only. No run has hit it. Whether a unit
  that the quota refuses fails as `RUNTIME_UNAVAILABLE` with a readable reason, and whether the self-check's four
  small pods fit beside two running units, was not run.
- **A worker killed in the middle of its self-check** is proven by a unit test of the cleanup (objects older than
  twice the start timeout plus the seal deadline plus 60 s, and at least 10 minutes, are removed), not by killing a process.
- **An IPv6 node address** (the seal refuses it, so runs fail closed) and the `none` warning are not covered by a test.
- **The startup time.** `startupSeconds` 480 is arithmetic from three timeouts. Live, the self-check passed about 10 s
  after JVM boot on the scratch install and the worker started in 17 s on `spired.dev`, on an idle cluster; a slow
  cluster that needs most of the budget has not been seen. Raising a timeout through `extraEnv` without raising
  `startupSeconds` makes Kubernetes kill a worker that was about to pass.
- **The seal's arguments in a live unit pod.** On `spired.dev` the run worker's environment was read live
  (`SPIRE_RUN_K8S_SEAL_NODE_CANARY=kubelet`, `SPIRE_RUN_K8S_SELF_CHECK` not set), and the unit passed its seals with it
  in effect, but the seal's arguments in the pod were not read. The nodes of the self-check's probe pods were not read.
- **A new head did not cancel the previous round's run.** Seen live on PR #464: round 1's run answered after round 2
  had opened as `waiting_for_checks`, and its answer was dropped. Fixed by #466 (the published envelope carries its
  stored sequence; no supersede had cancelled anything before it, see the review-run plumbing entry); live cancels by
  a push were seen on 2026-12-14 (slices 3 and 4). Still open: the review detail showed round 1's run line under the newest head.
- **The self-check is one point in time.** A cluster whose policy plugin fails later is caught only by the per-unit
  seal.

**What would settle it.** On `spired.dev`: the seal's arguments read during a run. Then the same install on DOKS.

---

## Harness reviews on Kubernetes, slice 3: lifecycle (M5, ADR-052 amended 2026-12-14, PR artyomsv/code-spire#546)

**The claim.** A missing image fails a run within about two minutes; a disrupted pod is `SANDBOX_LOST`; a failed start
leaves no object and has one result; the watchdog ends an abandoned agent in the sweep that finds it; a run worker that
stops ends its open reviews and reports them. **Live-proven 2026-12-14** on a local kind cluster with the worker from the
chart, for first reviews on a seat (docs/factory/M5-SLICE3-ACCEPTANCE.md): a clean stop, a hard kill, an eviction through the
API, a missing image, a push during a review and three reviews at once.

**What is still open.**
- **The broker during shutdown.** It took one result one second after the stop. If the messaging channel closes first,
  the report fails, the unit and its lease stay, and the watchdog reports the run later.
- **A review still being created when the worker stops, with the broker away, is lost.** Its unit is removed and its report
  is not taken, so nothing names the run. Without a stop, a refused result is kept and sent again every 5 seconds (artyomsv/code-spire#678).
- **The stop's budget** (branch `fix/slice3-stop-and-eviction`, artyomsv/code-spire#555) was first proven against fakes
  (ShutdownBudgetTest, RunWorkerStopGraceTest). The whole stop now ends within `SPIRE_RUN_SHUTDOWN_BUDGET` (45 s): it
  sends every report before it waits for any, and each wait, the wait for a run's own report too, gets only the time
  left. Before, with the broker away, N open runs took N times 30 s plus 20 s. Both Compose files now give the run
  worker `stop_grace_period: 90s` (Docker's default is 10 s), as the chart does. The units' stops are not bounded: each
  is one call to the runtime. Stops with the broker away ran live on
  Kubernetes on 2026-12-25 (docs/factory/DRAIN-ACCEPTANCE.md), before the stop got 90 s. None ran under Compose.
- **A second run worker.** A worker that cannot write its heartbeat for 600 s would have its running reviews stopped by the
  other one's sweep. Now (branch `fix/run-worker-heartbeat-liveness`, artyomsv/code-spire#555) a worker that has not
  written its heartbeat for `SPIRE_RUN_HEARTBEAT_LIVENESS_LIMIT` (5 min) is not live: Kubernetes restarts it on its
  liveness probe, and under Compose it exits (code 3) and is restarted, both before the sibling's 10-minute horizon.
  Proven against fakes only (HeartbeatLivenessTest, HeartbeatSelfExitTest, LeaseHeartbeatLivenessTest,
  HeartbeatLivenessLimitTest): no live run has lost its database, no probe has restarted a worker for it, no
  `Quarkus.asyncExit` has run under Compose, and no live run had a worker that was alive without a heartbeat beside a second one.
- **A drain, a preemption, a lost node and a unit that fills its own volume.** The tests write the pod states by hand.
- **An abandoned agent that still runs at the sweep.** Live, the agent had finished before the lease went stale.
- **That 45 s is enough** for many reviews at once with a slow broker. One open review took 22 s. A report the broker
  has not taken by the deadline is left to the next worker's watchdog, as before.
- **An answer printed and then lost** (artyomsv/code-spire#555; proven against fakes only, DisruptedSalvageTest,
  FinishedLogTest, PublisherRereadTest). The publisher looks for DONE once a second, so a pod evicted with no grace in
  that second killed it (exit 137) before it printed the answer, and the run was `salvaged(0)` with no artifact:
  `ARTIFACT_MISSING`, which nothing restarts. In a disrupted pod the arm now counts the agent as handed off only when
  the publisher exited 0 too; otherwise the unit is vanished. The exit code cannot tell a publisher killed before it
  printed from one killed after, so the run worker decides by the answer in hand: a lost review or draft unit whose
  answer it holds delivers that answer, as a run whose agent exited 0 (`ReadOnlyShaping.keptAnswer`); one with no
  answer is `SANDBOX_LOST`, and automatic restart runs it again. This applies only to an agent the cluster cut off: when
  the arm saw the agent end with its own non-zero exit (not 137 or 143, a kill by signal), that exit decides as in an
  undisturbed pod, an agent failure, even though the entrypoint writes DONE and the publisher prints whatever answer
  file exists. A pod that is gone leaves the exit unknown, and the answer in hand decides. The answer comes from the
  live follow of the
  publisher's log or, when that broke or ended first, from one read of the whole log before the unit is destroyed
  (`RunRuntime.readLog`, the Kubernetes arm only, with the Role's `pods/log` get; an evicted pod's log is readable
  while the pod object exists). The Docker arm does not read again. None of it has happened live.
- **A short registry outage, then a slow pull, can still fail at 120 s.** `ImagePullWait` keeps the time it first saw a
  pull problem (`ImagePullWaitTest.theAlternatingReasonsAreOneProblem`), and the status can keep showing
  `ImagePullBackOff` while a healthy pull of a large image progresses. Telling them apart needs the pod's Events, and so
  a new `events` `list` verb in the Role. Not built.
- **The Docker arm still waits** for an abandoned agent's wall clock in the watchdog's one sweep thread.

**What would settle it.** Stop a worker with two open reviews while the broker is away; drain a node under a review; run
the same checks on DOKS.

**A review that is finished when its worker stops** (branch `fix/lifecycle-follow-ups`, 2026-12-14) is proven against
fakes only (FinishedReviewAtStopTest): its own result is the only one, the stop waits for it, and its unit is stopped and
left for the next worker. Not proven: a real worker stopped in that moment, which lasts a few seconds. A wait past the
stop's budget (the broker away; the time left of `SPIRE_RUN_SHUTDOWN_BUDGET`, no longer a fixed 20 s) ends with no report; the unit and its lease are then reported by the next worker, unless the unit was already
removed before the stop began, and then nothing names that run.

---

## Harness reviews on Kubernetes, slice 4: the whole lane (M5, PR artyomsv/code-spire#550, 2026-12-14)

**The claim.** Re-reviews, replies, forks and Claude Code run on Kubernetes, and so does a harness the arm has never seen;
a refused key is named and marked. **Live-proven 2026-12-14** on a local kind cluster (docs/factory/M5-SLICE4-ACCEPTANCE.md); the
unknown harness and Cilium are proven in CI.

**What is still open.**
- **A whole review on DOKS.** The self-check passed there, and refused `default_deny_missing`; no unit has run.
- **A reply that is said and not written.** One of two live Claude Code replies gave its answer in the last message and
  wrote no file: `ARTIFACT_MISSING`, charged and not posted. The locked FOLLOWUP contract ("Respond with ONLY the
  reply") read last, under `claude -p`, as "say it". Since branch `fix/harness-reply-answer-file` the reply prompt ends
  with a delivery block after that contract: the reply is the content of the file at `$SPIRE_ARTIFACT`, written with a
  quoted heredoc or the file-write tool, "respond" means that file, chat is never posted, and the last chat message is
  "Reply written." And a `FOLLOWUP` run with no answer file, or a blank one, falls back to the harness's last final
  message (`HarnessAdapter.finalMessage`; Claude Code's successful `result` text, Codex none) when it is at least 40
  characters once stripped (`ReadOnlyResults.MIN_FALLBACK_REPLY_CHARS`), through the artifact's scrub and cap, with a
  WARN naming the run. A short meta message such as "Reply written." is under the minimum by design and stays
  `ARTIFACT_MISSING`; a `REVIEW` or `RECONCILE` run never falls back. The fallback is only for an agent that never tried
  to write the file: a final message that names `SPIRE_ARTIFACT`, `artifact.md` or `SPIRE_REPLY` keeps
  `ARTIFACT_MISSING` (`AnswerFile.namedIn`), because such a message is a note about the file ("I could not write the
  reply file") and posting it would hide the failure; so does a run with a tool call that WROTE the file
  (`AnswerFile.writtenBy`, branch `fix/answer-file-write-only`): a shell `>`, `>>`, `>|`, `tee` or `tee -a` into
  `$SPIRE_ARTIFACT`, `${SPIRE_ARTIFACT}` or a path ending `artifact.md`, a heredoc delimited `SPIRE_REPLY`, or a
  `Write`, `Edit`, `MultiEdit` or `NotebookEdit` call whose path names the file. Naming the file is not a write:
  `printenv SPIRE_ARTIFACT`, `echo $SPIRE_ARTIFACT`, `ls` or `cat` of it keep the fallback. Not seen as a write: `cp`,
  `mv`, a script, or another harness's file tool, so such an agent's last message is still the reply when it is long
  enough and does not name the file. The tool call's input is read as the timeline keeps it, cut at 2,000 characters: a
  write past the cut is not seen, and the note would then be posted.
  **Measured 2026-12-15** on the local stack (run worker `sha-a537c8c` in kind), Claude Code `claude-sonnet-5-5`, ten
  `FOLLOWUP` runs on artyomsv/spire-test#132 and artyomsv/spire-test#122, 14,359 millicents in all: 3 wrote the answer
  file (the prompt's delivery block alone got the file written in 3 of 10), 6 were delivered by the final-message
  fallback, each a real answer with no meta note posted, and 1 was lost. The lost one (Q6) ran `cat /inputs/thread.md;
  printenv SPIRE_ARTIFACT`, then answered in its final message and wrote no file; the rule then counted any tool call
  that named the file as an attempt, so the `printenv` blocked the fallback. The write-only rule above is proven by unit
  and launcher tests on fakes only; a note posted as a reply has not been seen live either way. **Seen 2026-12-17** on
  master `f8eceec1`, which holds the write-only rule: one Claude Code reply on artyomsv/spire-test#122 was delivered
  through the final-message fallback (the run worker's WARN present), a correct answer, 1,229 millicents. One run does
  not show the rule telling a write from a mention live.
- **The error text of a failed Codex run** (`CodexOutcomes`) was measured on one vendor refusal and is tested with that
  shape; no live run has shown the new text (until 2026-12-17 `RunEventFold` dropped the event it reads). A run that fails after the model spoke still says only its exit code.
- **A refused Codex key or seat on Kubernetes.** The live refusal was an Anthropic key on Claude Code.
- **A refused key takes minutes.** Claude Code tried 11 times, 3 min 44 s, before it ended.
- **GitLab and Bitbucket forks, arm64, log rotation in a long run, two run workers.**

**What would settle it.** A review on DOKS; ten replies on Claude Code, counting the lost ones.

---

## The factory on Kubernetes, step 1: specification and plan runs (ADR-052 amended 2026-12-17)

**The claim.** A Kubernetes run worker writes a ticket's specification and its plan, refuses every build by name, and with
`SPIRE_RUN_BUILD_LANE=off` leaves the build lane to a Docker worker. **Live-proven 2026-12-17** on the local kind cluster,
on a Codex seat (docs/factory/M5-K8S-DRAFTS-ACCEPTANCE.md); not on the homelab, DOKS or `spired.dev`.

**What is open.**
- **Mode `ALL` ran live for short read-only runs only** (2026-12-17); a long build behind the model proxy is
  step 4's question.
- **A large repository.** The whole history is cloned within `SPIRE_RUN_K8S_INIT_TIMEOUT` (300 s; Docker allows 15 minutes)
  into a 2 GiB volume. The limit of either has not been met.
- **Two arms answer image questions from one group.** The Kubernetes worker reads a registry, so an image that only the
  Docker host has can be reported `IMAGE_UNAVAILABLE`.
- **A very small stop window.** A worker that stops after a read-only run's last check and before its first object is made
  finds no unit to stop, so a paid unit may run until the next worker's watchdog. Reviews have the same window.
- **The quota** is arithmetic from the manifests, not a measured load.

**What would settle the rest.** A draft run in a homelab test namespace, and one on a large repository.

---

## The factory on Kubernetes, step 2: a run that pushes (ADR-052 and ADR-039 amended 2026-12-17)

**The claim.** `/fix` and a manual run work on a Kubernetes run worker: the agent's work stays on a claim, and a publisher
pod, made after the agent's pod has ended, gates it and pushes it. **Live-proven 2026-12-17 on a local kind cluster with a
stand-in agent** (docs/factory/M5-K8S-FIX-ACCEPTANCE.md): a push, a refused path, a cancel, a stopped and a killed worker.

**What is open.**
- **No model has written a fix there.** `/fix` paid with an API key only at that time, and the vendor refused the one at hand for Codex.
  Since artyomsv/code-spire#625 a seat can pay for it; that was not tried either.
- **One token for both directions.** The clone's Secret can push, and was seen for 0.3 s after the agent had started. The
  agent has no way to read it.
- **Storage classes.** A whole run on kind's `local-path` only. A Longhorn disk followed a pod to another node in 35 s, in a
  test without Code Spire. A cloud volume, two default classes and an `Immediate` class in another zone are not measured.
- **The publisher pod's size** (1 CPU, 2 GiB) and its 600 s: 83 MB and 11 s on a very small repository, and no other tried.
- **The quota for claims.** A cancelled or stopped run keeps its claim until the watchdog's sweep, up to about 10 minutes, so
  four of them in that time refuse the next run. Seen: two at once.
- **A worker that dies while the agent works loses the work.** On Docker the committed part would have been pushed.
- **Two run workers** and an abandoned publisher are tested against fakes only; one worker after another is live.
- **The error text of a refused Codex run** reaches the run's detail since this step (`RunEventFold`); test only.

**What would settle it.** A `/fix` by a model on a usable key, and one in a homelab test namespace on an attached disk with
the publisher on another node.

---

## The factory on Kubernetes, step 4: held builds (ADR-052 amended 2026-12-18)

**The claim.** A work item's first build runs on a Kubernetes run worker, ends at a checkpoint, is parked with no pod and no
credential, and is pushed by a permit that any worker gets later. **Proven in CI on kind (Calico and Cilium), and live-proven
2026-12-18 on a local kind cluster with a stand-in agent, up to the verify gate** (docs/factory/M5-K8S-HELD-ACCEPTANCE.md):
build, gate, park, a worker restart, a refused retry, and a release by the sweep. No permit was given live.

**What is open.**
- **No item has reached a pull request on Kubernetes.** Verify runs there since step 5 (the entry below), and that step's
  live proof is still to be done. The push of a permitted publisher is proven against a real git origin in
  `spire-publisher`, and its pod on kind with a stand-in that reads the claim and pushes nothing.
- **No model has built on this arm.** The cluster test and the live proof use a stand-in agent.
- **A claim on another node, a lost node, a lost claim** (`HANDOFF_LOST`): against the mock API server only. kind has one
  storage class, on the node's own disk.
- **Each end of a publication** (never started, ended, gone with its permit, unread) and **a worker that dies while pod B
  works**: against the mock API server only.
- **The retention sweep** released one build live, after its end time was set back by hand. Its choice by age is proven
  against a test database. V6 ran on a copy of the dev database; no Docker host has had its old workspaces removed by it.
- **Two arms on one database.** A row names the arm that holds its unit, and since artyomsv/code-spire#680 also the host: the Docker
  host or the run namespace. A worker leaves the rows of another host alone. A row of an older worker names no
  host, and nobody removes it until it has one. What is open with a second Docker host is in "The host of a finished build", above.
- **A cancel in the same instant as a permit.** A cancel reads the permit and the publisher pod once, then deletes. A
  permit that makes its Secret and its pod just after that read can lose the Secret. The pod then never starts, is
  withdrawn after the start timeout, and the permit is tried again. Not tested.
- **Rows from before V6** get the arm that could hold a build then, so the first sweep after an upgrade looks at every old
  finished build once, 20 each 10 minutes.
- **A build whose item is stopped at a gate, or whose retry fails, kept its claim for ever** (seen live). Step 6
  (2026-12-19; a Stop at the verify gate live-proven the same day, the release after the retention not) makes the orchestrator hold the runs of an item that becomes stopped, failed or
  not eligible, and of a land fix that is handed over. The other cases are proven by orchestrator tests only, and that the retention
  then takes the claim is read from code. A hold for a build at its checkpoint is sent
  for one hour, and at least once however long the orchestrator could not send it. If no run worker reads it in that
  hour, the build stays ready with no end; a takeover, a close of its ticket, a merge or a close of its pull request sends the hold again for
  an hour, and nothing else does. An item
  stopped before the upgrade gets no hold. On a merge or a close the old endless resend to a retired run is gone too.
- **The permit's lifetime** (`SPIRE_WORK_PUBLICATION_PERMIT_SECONDS`, 30 by default, 300 from the chart with its run
  worker; 2026-12-18). No delivery has run on Kubernetes, so 300 is a choice and not a measurement. A cancel leaves a
  permit's publisher pod, so a push may land up to that long after the item was stopped. Tests only.
- **A permit's record on the control channel stays open** until its publication ends, for up to the publish window (16
  minutes at the defaults). A cancel does not wait behind it, but the channel's age limit for a record must be longer.
- **A publisher pod that never starts** is tried again at each recovery, for as long as the permit's row says publishing.
- **The quota** of 12 claims and 24 GiB (13 and 26 since step 5) is a choice, not a measurement.

**What would settle it.** A ticket to a pull request on Kubernetes with step 5, with a model, and one build on a network
storage class with the publisher on another node.

## The factory on Kubernetes, step 5: verify (ADR-052 amended 2026-12-18)

**The claim.** A parked build is checked on a Kubernetes run worker with the repository's check commands: a prepare pod
rebuilds the checkpoint on a claim of its own, that pod and its credential are removed, and a checks pod runs the commands
with no credential and no way out. **Built 2026-12-18, run in CI on kind (Calico and Cilium) and against the mock API
server, and live-proven the same day on a local kind cluster with a stand-in agent
(docs/factory/M5-K8S-VERIFY-ACCEPTANCE.md): one ticket reached a pull request, a failed check and a missing tool stopped
at the verify gate, and a worker restart during a check ended as "could not run".**

**What is open.**
- **The real `spire-verify-prepare` runs in the live proof only, not in CI.** It clones from a forge over HTTPS, which
  the test cluster has not. The cluster test uses a stand-in that fails unless its pod is what a prepare pod must be (its
  credential, a read-only handoff, DNS), and makes a git tree for the checks. The real program ran in a pod four times on
  2026-12-18, against GitHub.
- **No model and no real check has run.** The live agent was a script and the checks were shell commands. The time limit,
  a stop, an eviction and a full quota have no live run. A worker restart does not continue a verify: the attempt ends as
  "could not run".
- **Checks have no internet on this arm unless the repository's internet setting opens it.** With no setting, a command
  that downloads packages (`npm ci`, a Gradle build with an empty cache) fails, and the item stops at the verify gate.
- **The internet setting for checks (2026-12-18) is live-proven on Kubernetes for a list and for Off** (a local kind
  cluster, a stand-in agent, `npm install` as the check; docs/factory/M5-K8S-VERIFY-ACCEPTANCE.md, part 2). In CI on kind a check reaches a listed
  site through its attempt's web proxy and nothing else (on Calico; on Cilium the site is a pod, which Cilium never
  matches by address, so that job shows only that nothing is reached); on Docker a check is closed, or reaches a listed host through
  the attempt's proxy. Plain `mvn -B test` (Maven 3.9.16) and `yarn install` (Yarn 4.19.0) downloaded through the proxy
  on 2027-01-01, on local kind and on Docker, with a list of hosts (docs/factory/CHECK-TOOLS-ACCEPTANCE.md). Maven 3.9.16 ran with all four options, on both. Maven 3.8.9 and 4.0.0-rc-7 were measured by hand only,
  beside the product's proxy image. Gradle 8 and 9 and pnpm 12 downloaded through the proxy once, on kind. Not proven: an agent that runs Maven or Yarn, Gradle and pnpm on Docker, a Kotlin script behind the proxy
  (its source says that it does not use it), a web proxy pod on another node than the checks pod,
  Open on either arm against the internet, and an upgrade of a Docker install whose checks download. The sites a verify
  asked for are not stored. A refused verify shows as "could not run"; only the run worker's log names the reason.
- **A late publisher's log over 16 MiB is refused, not read (2026-12-19, found by the review of
  artyomsv/code-spire#609).** A gate or a publisher pod answers only through its log, and a byte limit keeps the start
  of a log: at 2 MiB a long build of many bundles over many paths would have been parked on an earlier head than its
  gate accepted, with success reported. The bound is 16 MiB now and a log that reaches it ends the step as unread.
  Proven against the mock API server (the reader with a small bound, a gate and the orphan watchdog's read at the real
  one); no build that large has run anywhere, and such a build fails on Kubernetes where it would pass on Docker, whose
  lines are streamed. The bound is not the only cut: the kubelet rotates a container's log at its own size (10 MiB by
  default) and the log read serves the current file only, so a larger log comes back without its start and under the
  bound. The last lines are there, which is what a gate's answer needs; an earlier line the run worker uses is lost
  with no sign. Not measured on any cluster.

- **The factory on Kubernetes, step 7 (2026-12-19) is live-proven in part** (docs/factory/M5-K8S-FACTORY-ACCEPTANCE.md):
  the run worker from the chart's templates on a local kind cluster, and a ticket to a pull request with a host-run
  worker on the home cluster (Longhorn) and on DOKS staging (block storage), all with a stand-in agent. Not proven: a
  chart install of the whole release, the self-check and the worker's Role as a pod on those two clusters, and the chart's agent image default outside its render tests. A
  volume that moves between nodes is live-proven since 2026-12-22 on the home cluster (Longhorn;
  docs/factory/PARALLEL-BUILDS-ACCEPTANCE.md, step B): two builds' gates, prepare pods and one publisher ran on another node
  than their unit, after one `Multi-Attach` warning each. Not on DOKS. The storage step of the
  self-check runs in CI on kind, whose default class it reads; a cluster with no default class, and a claim the API
  server refuses, are proven against the mock API server only. The step only logs: nobody is told at startup unless
  they read the run worker's log, and with two default classes that log line is the only sign of which one was picked. That no two pods need one claim on two nodes at once is
  read from the code. The attach time was measured once on each cluster (under 31 s). Every factory run on Kubernetes used a
  stand-in agent: a model's long session through the model proxy, a real package download, the charge of a held build
  and a plan of several steps have no live run. The operator's guide (deploy/README.md, "Looking after builds on the
  cluster") is written from the code; no command in it was run against a leaked claim.

- **A build that continues on Kubernetes (step 6, 2026-12-19) is live-proven for Retry build only** (a local kind
  cluster, a stand-in agent; docs/factory/M5-K8S-CONTINUED-ACCEPTANCE.md): the real clone imported the first build's
  bundle from its claim, and the retried build reached a pull request. A plan of several steps has no live run (it needs
  a model), and neither has a land fix. In CI on kind a second unit's clone reads the claim of a parked unit and
  cannot write to it, and the second build outlives the first's release. The kind
  clusters have one node: that the proxy pod's mount makes the scheduler choose the claim's node is read from the
  scheduler's rules, not seen, and on node-local storage a full node leaves the new build unschedulable until its start
  timeout. A claim that is deleted between the two checks and the pod's start, a retry that starts from the base on
  this arm, and a land fix with its verify are proven against fakes or not at all. A claim that is being deleted or whose volume is lost is refused; both are proven
  against the mock API server and on the claim object, and no cluster test deletes a claim under a pod. A proxy pod that waits for the old claim (an attach that fails on zonal
  storage) ends the start with "the proxies did not start" and never names the claim. A release of the previous build
  while its successor still runs waits for the claim and fails, and is tried again later.
- **A pod that no node can take, an image that cannot be pulled, a refused create, a refused Secret delete, a stop, a
  permit with a leftover, a checks pod that the cluster evicts** (its kill is reported as "could not run", never as a
  failed check): against the mock API server only.
- **Read before delete on a timeout** is proven on kind for the arm's own time limit. The mock API server answers a log
  for a pod that is gone, so it cannot show the order.
- **The DNS channel.** The checks pod can ask the cluster's DNS anything. It holds source and no credential; a name
  lookup can carry data out. Not measured, accepted for the seal's control.
- **One user id.** The prepare container and the checks run as user 1001 in both unit images. An agent image with
  another user could not write to the tree that the prepare pod made. Not tested with such an image.
- **A storage class that binds at once** can place the handoff claim and the verify claim on two nodes, and the prepare
  pod then never starts; the verify ends as "could not run" after the start timeout. kind has one node's disk.
- **Two run workers** are in "Two run workers and one held build", with what no test shows.
- **One user of a held build at a time** (artyomsv/code-spire#667, 2026-12-22): who is let in, and that a retry, a later
  step, a permit or a removal ends a check first, is proven on a real database with a fake runtime. On kind a build
  starts from a claim whose running check was removed by the arm, on one node: the test removes it, not the run worker.
  Live on Docker (2026-12-22, docs/factory/PARALLEL-BUILDS-ACCEPTANCE.md, step D) a retry ended a check that still ran and
  started after its removal. CI alone proves the opposite order, a check that comes after its build's retry and is
  refused: with one worker the topic gives the older check first, so the late check ran, alone, and its answer was
  ignored. Not seen: a retry that must take a claim from another node, two run workers, and a worker of 0.3.6 beside a
  newer one.
  - The 3 minutes and a permit's expiry end the wait, not a removal that has begun. On Kubernetes that removal can take
    60 s more. Nothing starts after the limit, but the answer comes later.
  - A plan step that changed nothing and whose row was not closed, because its worker died in that moment, still counts
    as the user of the step before it. The next step is then refused, `held_build_in_use`.
- **The ack budget.** The arm's hold is never under what a verify adds to its time limit (three removals of 60 s and
  10 s for the Secret). That a real slow removal fits was not measured.
- **Durations** come from the kubelet's times, in whole seconds.

**What would settle it.** The live proof: a ticket to a passed verify, a pushed branch and a pull request on a local
cluster, a failed check with its output on the gate, and a worker restart during a verify.

---

## The factory on Kubernetes, step 3: what the agent may open (ADR-052 amended 2026-12-17)

**The claim.** An administrator chooses per repository what an agent that writes code may open: as installed, off, a list or
every site. On Kubernetes a list or open adds one pod; on Docker it changes the unit's egress proxy. **Live-proven 2026-12-17 on a
local kind cluster with a stand-in agent** (docs/factory/M5-K8S-INTERNET-ACCEPTANCE.md): every value, through the API.

**What is open.**
- **The dashboard** was not seen in a browser: the card, the line on the decision and the Sites list are tested only.
- **The Docker arm** has no live run. On Kubernetes `npm install` ran behind the web proxy; no model chose to.
- **A work item's build** with an approved setting, and a plan refused after a save: tests only, until step 4.
- **Hosts a harness asks for by itself.** Codex tried `api.github.com`, `chatgpt.com` and `github.com` in a local test (0.156.1),
  so a Sites list holds names that the task did not need.
- **`agentCidrs`** with a real internal registry. On Cilium a CIDR never matches a pod of the same cluster.
- **An old run worker** beside a new orchestrator ignores the setting and runs as installed, so roll the run workers first.
- **The quota** of 27 pods, 32 CPUs and 35 GiB is arithmetic from the manifests.

**What would settle it.** One look at the three screens, one run on Docker, and a build of a work item in step 4.

---

## Seat sign-in on Kubernetes, slice 5 (M5, ADR-052 amended 2026-12-01, PR #467, PR #468)

**The claim.** An operator signs a Codex seat in from the dashboard on a Kubernetes run worker: one pod runs the vendor's
sign-in, a courier seals the result file to a one-time key, the worker opens it in memory, and the seat then pays for a
harness review. **Live-proven on the local kind cluster on 2026-12-15 and 2026-12-17, not on `spired.dev`**
(docs/factory/M5-SLICE5-ACCEPTANCE.md). The first live try (2026-12-01, `spired.dev`) did not finish: the sign-in channel had no
ack budget, so the record stayed unacked past the 60 s default, the channel failed, and the liveness probe (three
reads, 15 s apart) restarted the run worker. PR #468 fixes that and adds progress and recovery (see "Progress,
heartbeat and recovery" at the end of this entry).

**What ran live** (kind `spire-slice3`, Calico, the run worker from the chart). On 2026-12-15 a sign-in from the
dashboard showed every step on screen and was `COMPLETE` about a minute after the press. The OpenAI account was
already the seat `factory-seat-1`, so that seat was renewed (one seat per account). Afterwards the run namespace held
no sign-in pod, Secret, ConfigMap or NetworkPolicy, and the run worker's and the orchestrator's logs held no `eyJ…`,
`access_token`, `refresh_token`, `id_token` or `sk-` string. The seat then paid for one `RECONCILE` run on Kubernetes
(artyomsv/spire-test#122): cost 0, list cost 55,348 millicents. On 2026-12-17 a second sign-in's code expired
unapproved (`FAILED`, `sign_in_expired`; "Start again" worked), and the next try was approved and `COMPLETE`. A
watcher saved the pod's container logs while it ran: the sign-in tool's log held only the device link and the code,
and the courier's log one `spire-sealed:v1:` line of ciphertext (6,374 characters). Neither held `access_token`,
`refresh_token`, `id_token`, `eyJ`, `sk-`, `account_id` or `Bearer`. So the vendor's real device flow inside a pod,
the courier's sealing and the worker's opening are proven live on kind.

**What CI read** (PR #467; kind with Calico for the arm, kind with flannel for the open cluster; a shell script stands in
for the vendor's tool). `SealedEnvelopeTest` and `CourierTest` (fast tests); `SignInPodTest`; on the fabric8 mock
API server only, `SignInRuntimeTest` and `SignInStartTest` (a pod that never starts, a pod deleted while the start
waits, a policy the API refuses, a same-name pod of another start, an image that cannot be pulled, a log that cannot be
followed, creates that spend the whole start limit, and the start cleanup's uid preconditions), `SignInCourierReadTest`
(a pod read and a courier log read that each fail once still give the result) and `TransientReadsTest`; `KubernetesSignInRuntimeIT` (seven cases on kind, run through the
chart's Role: a sign-in prints its prompt and delivers its file, the courier's log holds no plain text, a command that
writes nothing has no result, the sign-in container reaches DNS but no private address, destroy removes the pod and its
policy, cancel ends a running sign-in, and the courier is never restarted); `SignInOpenClusterIT` (a cluster that
enforces no policy starts no sign-in); `ArmBoundaryTest`; `WorkerSignInRuntimeTest` (the Kubernetes runtime selects
the Kubernetes arm); `SignInStartFailureTest` (a failed start is logged with the arm's reason). Twelve guards were
mutation-checked, each read failing in CI (listed in the PR body), and three more in the final fix wave. The cleanup guard
fails four tests by design: one cleanup serves every failure path. The uid precondition on the cleanup's deletes is read
in the request the mock server received; no kind case makes a second start's pod of the same name.

**What no test establishes:**
- **`spired.dev` and DOKS.** The live runs above were on a local kind cluster only; the operator's steps remain
  (docs/ROADMAP.md, step 1.2).
- **A second, distinct OpenAI account.** The sign-in of 2026-12-15 renewed the existing seat; a sign-in by a
  new account, which adds a seat row, has not run live.
- **A first sign-in on a node that must pull the agent image.** The start waits at most the smallest of the unit start
  timeout plus the seal deadline (360 s by default) and the time left until the code must be on screen
  (`HarnessSignIns.START_WITHIN`, 4 minutes from the press). An image the kubelet cannot pull (`ErrImagePull`,
  `ImagePullBackOff`) fails the start at once. A node that pulls a large agent image slowly can fail the first try
  inside that window. No test pulls an image through that window. Expect that a second try may be needed.
- **A cluster that answers badly while the courier is read.** After the command ends, each read of the pod and of the
  courier's log is tried again on a transient fault (no answer, 429, 5xx, a broken stream) until the courier wait
  (45 s) ends; a refusal is final at once. fabric8 retries first on its own. A longer outage still loses the sign-in
  the person approved. Proven against the mock server only.
- **The reason a start failed.** Since PR #468 a failure after the arm made the unit is reported to the dashboard by
  name (see below). A failure before that, or one where another worker may hold the sign-in (PR #168), is only logged
  as the `reason` field (`SignInStartFailureTest`); no deliberately failed start on a cluster has been read in the log.
- **Seat renewal by an orchestrator in a cluster.** The orchestrator renews a seat's file; a renewal on Kubernetes ran
  against nothing.
- **Two run workers.** The private key is in one process, so a second replica cannot open a result: only the worker that started a sign-in can finish it. The chart runs one by default, and
  more with `runWorker.replicas` or while a deploy waits for the old one; no test starts two.
- **A log follower that fails to open its watch** fails the start with a named reason (a one-byte log read comes
  first, because the watch does not check the HTTP status); proven against the mock server only.
- **The same pod name after a worker restart.** A start for a sign-in whose pod an earlier worker made is
  `AlreadyClaimed`; a restart mid-sign-in is proven against the mock server only, and the pod is found and removed by
  the sweep (`discover`, 30 minutes) rather than at once.
- **The kubelet's delay in stopping containers after `destroy`.** The pod is deleted with no grace, so the API answers
  at once while the kubelet stops containers afterwards. Not measured.
- **`TERM` reaching the courier.** The kind tests show the courier printing after the command exits; no test measures
  how long a slow node takes.

**Progress, heartbeat and recovery (PR #468, Part of #391).** Built after the first live try. The worker now acks a
sign-in command on receipt and runs it on its own thread (4 starts at a time; a Cancel never waits for them); the sign-in
channel has an ack budget that `RunAckBudget` checks at startup. The worker sends `Progress` with each step (unit
created, placed, seal running, seal passed, tool starting, waiting for the code, waiting for approval, collecting) and
repeats the current step every 20 s while it owns the sign-in. The orchestrator stores the step (V123: `step`,
`step_at`, `heartbeat_at`, `cancel_sent_at`, all nullable); a sign-in with a heartbeat and no beat for 90 s ends
`worker_lost`, and its Cancel is sent again on every pass until the broker takes it, for 30 minutes. A worker's
SIGTERM stops and removes each owned unit and ends its sign-in `worker_stopped`. An unreadable sign-in command or
result is nacked to `cs.dlq`. A failed start the arm owns is named: `image_unavailable`,
`policy_not_enforced`, `start_window_spent`, `sign_in_unit_failed`. The dashboard shows the step list.
**What CI read:** the wire round trip and the schema snapshot; the step order on the mock API server and on kind;
`HarnessSignInWorkerTest`, `HarnessSignInShutdownTest` and `HarnessSignInHeartbeatTest` (ack before the sign-in ends, a
Cancel that does not wait, a non-owner that sends nothing,
shutdown, the heartbeat); `SignInHeartbeatsTest` on a real Postgres and broker (a silent owner, a restarted
orchestrator, a prompted row with no beat, a late beat, a beat between the read and the write); the dashboard cases.
Mutation-checked: seven recovery guards in one round (exactly seven tests failed), the ack before the work (one test),
the heartbeat and late-start stop (three), the heartbeat and worker-lost guards (nine tests, five named and four old
retry tests), the deadline for a beating row (one), and the step list and new reasons (eleven UI cases).
**What stays against fakes or unobserved:**
- **A live sign-in with a wait over 60 s.** The approval after more than two minutes, with `/q/health/live` up the
  whole time, is the live check that has not run.
- **Two run workers.** One worker holds the key; a second would see the same Start and the same sign-in's beats. No test
  starts two.
- **A broker outage longer than 90 s while a sign-in is open.** The worker's beats stop reaching the orchestrator, and
  the row ends `worker_lost` although the worker is alive. Tested by moving the beat back on the database clock, not by
  a broker outage.
- **The shutdown emit.** `ShutdownEvent` sends `worker_stopped` for each owned unit; whether the messaging connector
  still delivers then is tested with a fake emitter only. If it does not, the heartbeat ends the row (90 to 120 s).
- **A failed Cancel for a lost row is sent again** on each 30 s pass while `cancel_sent_at` is empty and the row ended
  less than 30 minutes ago (`SignInSweepsTest`, with a broker the test takes down). An orchestrator that stays down for
  those 30 minutes sends it no more; the unit then waits for a worker's 30-minute sweep.
- **A sign-in still inside `start` at shutdown** (claimed, no handle yet): a start that returns during the shutdown's
  grace period stops its own unit and sends `worker_stopped` (tested with fakes); one still inside `start` when the
  process ends sends nothing and ends `worker_lost` 90 to 120 s later.
- **The restart floor is the orchestrator's JVM start plus 90 s.** After a restart, a beat is counted from no earlier
  than the JVM start, so a results consumer that needs more than 90 s after it to read the beats sent meanwhile (a
  slow partition assignment, a backlog) can still end a healthy sign-in `worker_lost`. The wiring is tested
  (`SignInHeartbeatsTest.theScheduledSweepCountsFromProcessStart`); the time from pod start to the first stored beat
  has not been measured live.
- **The shutdown's removal is not waited for.** On SIGTERM each owned unit is stopped and then removed at once
  (`removeNow`: a forced remove on Docker, a pod and policy delete with no grace on Kubernetes), and a late start that
  meets a stop does the same. Nothing confirms the removal inside the 30 s grace period: a removal that fails is logged
  and left to the 30-minute sweep. Tested with fakes, on the mock API server and on a real Docker daemon
  (`DockerSignInStartIT.removeNowRemovesARunningUnit`); a live SIGTERM during a sign-in has not been observed.
- **A Docker worker's channel failing after 60 s, before this fix.** Review of the first live try reasons that the
  connector fails the channel on Docker too, with no probe to restart it. Not observed.
- **A row stays `worker_lost` 90 to 120 s after the last beat, not at once** (20 s beat, 90 s threshold, 30 s sweep).
  The pod goes when a worker reads the Cancel, and a restarted Kubernetes worker runs its cluster self-check first
  (`runWorker.startupSeconds` 480). A "Start again" right after `worker_lost` can itself end `sign_in_not_started`
  if no worker is ready within 3 minutes of the press.
- **Two Docker workers on separate daemons** cannot cancel each other's units (unchanged).
- **A beat late after the row ended** changes nothing (tested); a beat that arrives from an old worker that sends none
  leaves today's behaviour (no beat, no `worker_lost`).

## Review input limit: the whole diff up to the model's window (2026-11-26, Part of #391)

Live-proven on the dev stack on 2026-11-26 (`spire-test`, Claude `claude-haiku-5-5` on an API key), for a first review
and one re-review only. CI runs the unit and service tests.
Design: docs/superpowers/specs/2026-11-26-review-input-limit-design.md.

- **Long-context price tiers are not charged.** The catalog prices one tier per token type. A review may now send
  more than OpenAI's 272K-input threshold or Claude Haiku 5.5's 100,000-token threshold, and such a call is
  charged at the short-context rate, so the ledger and the fleet spend caps read low for it. The operator chose
  "whole diff" over clamping to the tier; the Review diff limit (for example 60,000, since it caps only the diff and the other prompt parts add about 14,000 tokens) keeps a review below them until
  the catalog can price tiers. The setting's help text says so.
- **The 25% margin is a guess at the estimator's error.** `TokenBudget.estimateTokens` is `chars / 3.2`. Dense text
  (lock files, minified code, non-Latin text) has fewer characters per token, so a prompt sized to 75% of the window
  by estimate may still exceed the window. Measured once, live: generated Java of 158,668 characters (about 49,600
  estimated diff tokens) was 74,078 real input tokens with the rest of the prompt, so ordinary code ran at about
  2.1 characters per token, not 3.2. The 25% margin covered it on a 1,000,000-token window; on a small window it may
  not. No real tokenizer has measured a corpus of diffs against it. A provider
  "prompt too long" refusal is a failed review with the provider's message and no smaller retry.
- **One large call was measured; larger ones were not.** spire-test #112: 74,078 input tokens, about 11 s, 835
  millicents. A call near the window's size is unmeasured. The 600 s default timeout and the 1,800,000 ms ack
  threshold are sized by arithmetic (two calls at 600 s plus 300 s of other work, one record in flight), not by a
  measured 500K-token call. Whether such a call returns inside 600 s on any provider is unknown.
- **A large call's timeout is not retried, proven against fakes only.** `ReviewWorkerInputLimitTest` fails a fake
  provider with LangChain4j's `TimeoutException` (by reflection). Which exception a real provider timeout arrives as
  through LangChain4j 1.23 (its own `TimeoutException`, an `HttpTimeoutException`, a `SocketTimeoutException`) is
  matched by `LlmFailures.isTimeout` from reading, not from a real timeout.
- **The client library makes one request per call, proven against a WireMock stub only** (`LlmSdkRetriesTest`, PR
  456). A delayed response, a 429 and a 503 each reach the stub once through all three real adapters. No real
  provider's 429 has been seen to reach the orchestrator's retry budget since; a reply on the conversation path retries
  in the worker up to `conversation.max-attempts` (default 5) times, and those attempts are **not** counted by
  `LlmTimeoutBudget`, so five reply timeouts of 600 s outlast the default 1,800,000 ms ack threshold. That gap predates
  this branch (it was 5 x 3 x 180 s against 900,000 ms) and is not closed here.
- **Which files a clipped RECONCILE saw whole is recovered from text, positively** (PR 456). A compare diff is parsed
  with `UnifiedDiffParser`: every file section but the last one parsed from the kept text counts as seen, and a finding
  on any other path, including one in a section the parser cannot read, stays UNCHANGED. Git's C-quoted paths are
  decoded (octal and the simple escapes); a header no rule reads is simply not seen. The rendered full-diff fallback
  is measured exactly. Tests only, including a quoted rename past the cut replayed through posting.
- **A failed read of the Review diff limit reviews at 24,000, proven by tests only** (PR 456, round 5).
  `WorkerLlmCredentialsLimitFaultTest` and `ReviewInputLimitsTest` throw `AppSettingRepository.ReadFailed` from the
  strict read under the real `ReviewDiffLimit` and assert a packed `diffTokenCap` of 24,000; no row packs none. No
  saga-level test: the saga never sees the fault, and the dispatch after a pack is covered by the existing saga tests.
  Not proven: a real database fault on a live stack, and the WARN line in a real log. A provider read that fails in the
  same outage still throws before the limit is read and dead-letters the event, as before this branch. A failed read
  raises no attention row (the rows are read from the same database), so only the log tells.
- **An invalid stored Review diff limit reviews at 24,000** (PR 456, round 2): proven by `WorkerLlmCredentialsTest`
  on a real database and by the General form's test with a stubbed API; the `DIFF_LIMIT_INVALID` row and the blank
  Save have not been seen on a live stack.
- **A partial review never approves, proven against fakes only** (`ResultSagaPartialReviewTest`). Since the context
  cut change (2026-11-27) only a cut diff holds an approval: files left out, `diff` in `clippedInputs`, or an older
  result that names nothing. A cut context, code context or prior-findings list alone approves; proven by tests only.
  The scaled background budgets (`InputBudgets`, up to 5x the palette on a large window) have no live review yet.
- **A manual model the catalog does not have has no window,** so its reviews keep today's 24,000 / 12,000 budgets
  whatever its real window; no live review has run on one since this change. A manual model that shadows a catalog
  entry by name or alias takes that entry's window (found live: a pre-catalog manual row kept every review at 24,000). Neither has a rate-limited key on a large prompt.
- **The list of left-out files in the review prompt is measured on one replay only** (PR #510, 2026-12-08). When the diff budget leaves files out, `DiffSelection` ends the `{{diff}}` value, inside its fence, with
  "Changed files not shown (over the diff budget)", the first 50 paths and a count of the rest, and tells the model not
  to claim a change is missing from or was not propagated to code it has not seen; the note's room is taken from the
  files. Tests prove the note, its absence and the byte-identical prompt when nothing is cut, the cap and the budget.
  Measured by the API replay `api-sol-high-cutnote` (2026-12-08, run 48147677286: PRs 456, 457 and 468, 26 heads,
  Economy, gpt-6.2-sol at reasoning `high`, $5.67): the diff was still cut on 18 heads, and claims that a change was
  missing from code the model had not seen fell from 9 (api-economy, gpt-6-astra, before #510, two of them BLOCKER) to
  0, with no finding guessing at an unseen file's content. The model changed with the fix, so the drop is not the
  note's alone; no live review, other model or RECONCILE has been seen with it. A repository agent's slice and a
  clipped RECONCILE get no list.
- **Packing large documents last is measured on one replay only** (PR #513, 2026-12-09).
  When the diff is cut, `DiffSelection` packs a document (`DocFiles`: Markdown and other text, licences, lock files)
  whose rendered diff is over 2,000 estimated tokens after every other file, and sends the kept files and names the
  left-out ones in diff order (the prompt's note lists a file shown only in part first when it falls beyond the
  50-path cap). The gain is reachability only, measured offline on the 59 heads of the evaluation set:
  97 of 129 issue anchors sit in a file the cut keeps, against 78 in path order, losing 4 docs anchors in large doc
  diffs. The 2,000 bound is tuned on those 129 anchors (1,000 and 3,000 reach 93). Measured by the replay
  `api-sol-high-docorder` (run 48246250868, economy, `gpt-6.2-sol` at reasoning `high`) against the old order on
  the same model and effort (`api-sol-high-cutnote`, `-control` and `-control2`), on all 49 heads both have (PRs
  456 without a3bace7, 457, 461, 462, 467 and 468; 456-a3bace7 failed on a vendor error and the spend cap stopped 484
  and 485). Of the 42 cut heads, every one kept at least one file the old order left out, and 40 kept more files (two
  swapped files at an equal count). The strict rule found 41 of 98 issues against 27 (correctness 28 against 18, docs
  4 against 2, rules 8 against 7, tests 1 against 0; 44 against 28 with later-head credit). Ten of the 15 gains sit in
  newly kept files; two of the others are probably matching gaps in the control. One issue was lost, 456 I20 in
  docs/HISTORY.md, now cut as predicted. Cost per head rose 1.5% ($0.231 against $0.228); distinct unmatched findings
  rose from 204 to 255, almost all on PR 461. The gain rests on one model, one replay and hand matching; no live review has run with
  this order. Tests prove the order, the bound, diff-order output and the byte-identical prompt when nothing is cut.
- **The two repository review agents of this repository have not run live** (PR #525, 2026-12-09).
  `.codespire.d/docs-accuracy.md` and `.codespire.d/architecture-sheets.md` are prompt text; `OwnRuleFilesTest` proves
  that both parse as agents and that the architecture agent's `paths` select a migration, a module list and a sheet
  but not a prose-only or test-fixture change. Their separate calls at Standard depth, the merge of their findings and the cost
  card entries are unproven for these files. The first live check is the next pull request that changes a sheet,
  reviewed at Standard on `gpt-6.2-sol` at reasoning `high`, compared with the second reviewer on the same head.
  Whether they find more real issues than noise is unmeasured. PR #526 (a one-label sheet change) was the first: its
  review named both agents as applied and approved with no finding; its call count and cost card were not read.
- **Native review recovery** (review worker V7, 2026-12-24). Live verification is pending for a
  lost review response, delayed inline visibility, a lost fallback comment response and a lost
  result acknowledgement. Check the same-head Re-run separately and confirm that replaying the
  first command leaves the second review, labels, replies and completed round count unchanged.
- **Paced GitHub review parts (V202, 2026-12-24)** remain pending live verification. An authorized
  operator should record the PR, head, run token, part counts, timestamps and outcome for more
  than 80 publishable findings. Check each finding appears once, one verdict stands, no continuation
  releases a hold, and the linked work item advances only after the final part. Neither the
  50-comment ceiling nor the 60-second interval is a measured GitHub quota.
  If GitHub refuses content creation, record the status, delay, attempted and accepted counts
  and next write time. Confirm the reduced request and continued delivery after a scheduler
  restart. The wording and real-world effectiveness of shrinking remain unverified.
- **Delayed supersession** remains unverified live. During a push or same-head re-run, confirm
  that a late supersession leaves the replacement able to complete after posting.
- **Live posting waits (V203, 2026-12-24)** remain unverified. Keep the linked work item
  open during delivery and compare its reason and next attempt with the scheduler. Check a
  deadline change without reloading, clearing on dispatch, completion and same-head replacement,
  and the recovery explanation after failure with and without a readable saved post.
- **Recovery of a failed review post** (V201, 2026-12-24). Live verification remains pending for
  encrypted retention after exhausted retries, fresh credentials on retry and a safe stop after a
  missing or unreadable command. During a posting wait, redeliver an older commit and repeat in
  observe-only mode. Verify that the current post resumes at its original deadline in both cases.
  For a new observe-only PR, check that the reviews list shows `observed` and tracks the head after a push.
  Check that a same-head Re-run replaces the original hold and that
  late results, cancellations and terminal failures cannot affect the replacement. Verify recovery
  after a failed initial connection for both reviews and standalone comments.
  No live large-review evidence yet. Record the GitHub
  pull request, head, run, part counts, one verdict, every finding appearing once and linked work-item
  completion for a review with more than 80 publishable findings.
  Follow [Recover a failed review post](SMOKE-TEST.md#recover-a-failed-review-post) to verify
  administrator access, concurrent clicks, unchanged harness spend, reduced part sizes and
  retained waits after **Retry posting**. The cause of the content refusals remains unproven.
- **The dropped-findings list and the repeated-flaw sentence have not run live** (2026-12-09). On a re-review, the
  summary now lists each new finding below Major that the scope bound dropped (place, severity, the first 200
  characters of its message, at most 10 and then a count), and the locked REVIEW contract asks each finding of a
  repeated flaw to name up to three of the other places. Unit tests prove the list, the cut, the cap, an escaped multi-line path and
  a backtick in a path, and that the contract and the agent contract carry the sentence. Not proven: whether models
  follow the sentence, and its effect on recall and noise in the review-eval replay. The gap where a dropped finding
  that an approved preference would hide was still listed is fixed (artyomsv/code-spire#529, 2026-12-15): the list
  travels as `ReviewResult.listed`, the orchestrator's learned-preference filter removes the covered ones and counts
  them in the "hidden by a learned preference" line, and the worker draws the list at post time. Proven by unit tests
  only; no live re-review has listed a finding a preference covers. A result stored by an older worker keeps its list in
  the summary text, unfiltered, as before. The worker's idempotency cache
  (`comment_idempotency.posted_ref`) seals the stored result since artyomsv/code-spire#529 (see "Comment bodies are
  cut to the forge's limit" below for what is not proven of that). Evidence: a review-eval replay against
  the last control, and the next re-review with a dropped finding, reading the posted summary.
- **Comment bodies are cut to the forge's limit, and the cache is sealed** (artyomsv/code-spire#529, 2026-12-12).
  Every body each adapter sends is cut to the forge's limit in UTF-8 bytes (`ForgeBodyLimit`): GitHub 65,000 (65,536
  by every error report; no document names the unit), GitLab 999,000 (documented 1,000,000 characters), Bitbucket Cloud
  32,000 (none documented; Bitbucket Server's 32 KB). The model's own summary is cut to 20,000 bytes (counted as escaped) where the
  answer is parsed (`SummaryCap`), before any note is added, which leaves room for the finding lists after it; a
  forge's limit can still cut a body whose lists alone are over it. Unit and WireMock tests prove the cut, the first line kept, the fence handling and the
  three adapters. Not proven: any live clip on any forge; whether GitHub counts characters or bytes; Bitbucket Cloud's
  real limit. Factory pull request bodies (`GitHubPullRequestSink`) and tracker comments (specification and plan
  drafts) are not cut. Known gap (declined in the review of PR artyomsv/code-spire#542): on a line cut in the middle,
  code spans are found by pairing backtick runs from the paragraph's start (two newlines, line 1 excluded), not by a
  Markdown parser, so a backslash-escaped backtick or a blank line holding only spaces can mispair a span and show one
  span's `<` as `&lt;`, or leave one `<` unescaped; it can occur when either the model-summary cap or a forge body limit cuts a line in the middle, and the forge sanitises
  any HTML it renders. The sealed cache is proven by unit and test-database tests (the payload keys, a plain row from
  before reading as it is, the backfill sealing only day-old payload rows), and live on the local dev stack
  (2026-12-12): two minutes after the worker started, the sweep sealed the 221 day-old plain payload rows of earlier
  reviews and left the 2 newer ones and the 2 `generated` markers of the first workers as they were; a push to
  artyomsv/spire-test#119 then posted its review (Request changes, run marker line intact) with its reconcile, result
  and verify rows sealed and its refs and label in the clear. Not proven: a backfill on a production table; a worker
  older than this one cannot open a sealed row, so a rollback fails such a round's redelivery.
- **The prompt preview does not size the diff.** Settings → Prompts' preview (`PromptSampleRenderer`) still clips at
  the palette's fixed budget, so it shows a clip a real review on a large window no longer makes.
- **Live proof (2026-11-26, dev stack, `spire-test`):** #112, setting empty: the whole diff was sent, no "Partial
  review". #111, before the manual-shadow fix: the note named the three files left out, and the small last file was
  still reviewed. #112 re-review, setting at 24,000: the note named the files left out, and the three findings on
  the fixed but unseen `ZuluLedger.java` stayed open. The live test found that a pre-catalog manual model row with
  the same name hid the catalog window (fixed: the window comes from the catalog entry). Not live: OpenAI or Gemini
  models, a manual model the catalog does not have, a real timeout, a rate-limited key, the invalid-setting warning.

## Agent images on Debian trixie (2026-11-24)

Built in CI only. Both agent images moved from `node:22-bookworm-slim` to `node:22-trixie-slim`.

- **No live run on trixie.** No review, build or reply has run on either image since the move. A Codex review on a
  seat and on a key, and a Claude Code review on a key (with the 3b canaries), on `spire-test` would close it.
- **arm64 on trixie** is checked statically only, like the rest of the arm64 images.
- **The Trivy reduction is not measured.** The aim is to drop the about 120 HIGH and CRITICAL bookworm findings per
  image, but PR runs only build: Scan and Report run on master pushes, and Trivy exits 0 either way. A green build or
  a successful scan is not a measured reduction. The first master scan and SARIF upload for each new image settles it:
  record the run and both image digests, compare their HIGH and CRITICAL findings with the bookworm baseline
  (2026-11-24: 121 per image, 2 of them critical), and read the alerts that remain.

## Dependency forces of 2026-11-24 (PR #445)

The advisory and version mappings are checked: bouncycastle 1.85, httpclient5 5.6.3, guava 33.7.2-jre are the fixed releases in their
advisory records, Jackson 2.23.0 is outside the nine affected ranges, and CI built and tested every module with them. Not measured:

- **What the packaged images resolve.** No CI step keeps a dependency report, so no record shows that each of the
  four services resolves every `com.fasterxml.jackson*` module to 2.23.0 (annotations 2.23) under the enforced
  Quarkus BOM, or that no other dependency moved down. `./gradlew :spire-<service>:dependencyInsight
  --configuration runtimeClasspath --dependency jackson` in CI would settle it.
- **That the Trivy alerts close because the packages changed.** Scan and SARIF upload run on master pushes only. The
  first master scan after the merge, read against the image digest it names, settles it.

## Model catalog from a public file (ADR-051, branch feat/ai-catalog, 2026-11-20)

Built and tested in CI only; no live deployment has read the catalog yet.

- **Raw GitHub's `ETag` and cache.** The refresh sends `If-None-Match` with the stored etag and treats 304 as
  unchanged. Whether raw.githubusercontent.com answers 304 for an unchanged file, and how long its CDN serves the
  old file after a merge, is not measured. Tests use a JDK HttpServer.
- **A refresh across two instances.** `llm_catalog_changed` swapping a second instance is proven by
  `LlmCatalogChangeListenerTest` on one database with a hand-started listener, not by two running orchestrators.
- **Claude Code's offer from the catalog.** `HarnessCataloguesCatalogOfferTest` proves the offer and the refusals
  against a TEST catalog; no live Claude Code run has used a model offered this way.
- **`cacheWrite1h` is recorded, not charged.** The ledger has one `CACHE_WRITE` type and no harness reports the
  cache lifetime, so a 1-hour write is charged at the 5-minute rate (`cacheWrite`).
- **Long-context calls are under-charged, by decision (operator, 2026-11-20).** The catalog holds one rate per
  token type, the short-context one. A call above OpenAI's 272K-input threshold (which OpenAI bills at 2x input
  and cache, 1.5x output) or above Claude Haiku 5.5's 100,000-token threshold (higher rates on every type) is
  charged at the base rate, so the ledger under-states it, until the catalog can price tiers.
- **The catalog's request settings are read from the vendors' API reference pages, not from a live call.**
  OpenAI models use `max_completion_tokens` and send `temperature`; Claude models send `max_tokens` and omit
  `temperature` (each model's migration guide says to omit it). No API review has run on a catalog-only model.
  The review worker cannot send Anthropic's `output_config.effort`, so `reasoningEffort` stays null for Claude.
- **OpenAI cache writes.** The 30-minute write price is recorded as `cacheWrite`; the 12-hour price has no field.
  Whether Codex reports cache-write tokens separately from input (PR #182 counts them as input) decides whether
  the rate is ever applied.
- **The 2026-12-07 additions have no live call.** GPT-6.2 Astra, GPT-6.2 Sol, GPT-6.1 Sol and GPT-6.1 Terra, and the
  first Gemini models (Gemini 4 Carbon, Neon and Hydrogen), were read from the vendors' pages only
  (ai-catalog/PRICES-REVIEW.md, "Added 2026-12-07"). No review, API or harness, has run on any of them. Three
  things only a live call settles:
  - **Gemini's request settings.** The native client sends `maxOutputTokens` and, with `temperature: false`, no
    temperature (the Gemini 4 migration notes say to remove it). `maxOutputTokens` 65,536 is the synchronous
    limit; the Gemini thinking page says 32,768 for a non-streaming call on Carbon, so a review that asks for more
    may be cut. Gemini 4 thinking cannot be switched off and is billed as output: `reasoning` = `output`.
  - **Gemini's cache.** Gemini 4 caches implicitly only, with "no storage fees and no cache-write surcharges", so
    `CACHE_WRITE` is marked not billed. Whether LangChain4j's `cachedContentTokenCount` is filled for an implicit
    hit is not observed.
  - **OpenAI function calling on Chat Completions.** The reasoning guide says Chat Completions has no function
    calling with GPT-6 Astra or GPT-6.1 Sol, and the 6.1 pages say "Tool calling requires the Responses API".
    The catalog's `tools: true` follows each model page's feature list; it is shown on screen and drives nothing.
- **Gemini 4 cache writes are billed from 2027-01-12, and the catalog says they are not.** The pricing page
  (https://aistudio.google.com/docs/pricing, read 2026-12-15): "Starting January 12, 2027, cache writes on all Gemini 4
  models cost 1.25x your service tier's base input rate." The catalog has no start date for a rate, so
  gemini-4-carbon, -neon, -hydrogen and gemini-helium keep `notBilled: [CACHE_WRITE]` until a catalog change sets
  `cacheWrite` from the page on or after that day. Without it, every Gemini 4 cache write from that day is charged at 0.
- **Claude Opus 5.6, Claude Sonnet 5.6 and Gemini Helium (added 2026-12-30) have had no live call.** Their values were
  read from the vendors' pages only (ai-catalog/PRICES-REVIEW.md, "Checked 2026-12-30"). Claude Code 2.1.358, the
  pinned image, knows the two Claude models and sends effort `medium` against a local fake API. An install still on the
  2.1.345 image shows `medium` for them while its CLI sends `high`. The first paid review on each settles it.
  Claude Opus 5.6 also needs 30-day data retention: a key of an organization without it gets a 400.

## LLM provider without a model (ADR-018 amended, branch feat/ai-catalog, 2026-11-20)

Written without a local build or test run; CI has not run it yet, and no live deployment has upgraded.

- **V118 and V119 on a real database.** The staged-Flyway tests (`LlmModelNewHomesMigrationTest`,
  `LlmProviderDropModelMigrationTest`) seed a few rows in a private schema. No upgraded production database with
  repositories, harness rows and a disabled default has run them.
- **The gateway mismatch warning.** An existing setup with an `openai`-type provider in front of another vendor's
  model keeps running and raises `LLM_MODEL_NOT_FOR_PROVIDER`; only `WorkerLlmCredentialsTest.aVendorMismatchStillRuns`
  and the attention tests show it, against fakes of such a gateway.
- **The in-use guard races a concurrent choice.** A model deleted while a setting or repository save naming it is in
  flight is not serialised; the review path's pricing refusal and the attention rows are the backstop, unproven live.
- **The dashboard flow.** "Set default" with its model dialog, the default-model select and the repository model
  select are covered by vitest only; no operator has used them.

## Kubernetes on any cluster (reviewer only, 2026-11-15)

**The claim.** The Helm chart installs the reviewer (gateway, orchestrator, review worker, dashboard) on any
cluster with external Postgres and an external identity provider, with no hand patch: CloudNativePG through
`deploy/examples/cloudnative-pg/`, each database password read once from its Secret, the dashboard reached
through an in-cluster terminator or `ui.service`, and a realm made from
`deploy/keycloak/realm-spire-production.json` (deploy/README.md, "Install on any cluster";
docs/superpowers/specs/2026-11-15-k8s-any-cluster-design.md).

**Why nothing catches it today.** CI renders the chart and asserts its shape (`render.sh`, its `--self-test`,
the drift check), validates `cluster.yaml` against the CloudNativePG schemas, and checks the realm template's
file shape (`ProductionRealmTemplateIsSafeTest`). The only install CI runs is the `simple` preset on kind, with
bundled Postgres and Keycloak. Three things are unproven:

- **The chart has never been installed on a real cluster with external Postgres and an external identity
  provider.** No pod has read a password from a CloudNativePG Secret, signed in through a production realm, or
  served a review behind an in-cluster terminator.
- **The CloudNativePG example has not run.** That a `Database` object adopts the database initdb made, and that
  its `gateway` schema reconcile waits for the managed role, are from the CloudNativePG documentation, not seen.
- **Keycloak making a confidential client's secret on import when the file has none.** The README tells the
  operator to press Regenerate on each client, so the install does not depend on it.

**What would settle it.** The operator's home install (k3s, CloudNativePG, an external Keycloak, a release
chart) with a live review on `spire-test` closes the first two. A realm import that shows a secret on each
client's Credentials tab before Regenerate closes the third.

---

## Fork pull requests on a harness (harness reviews step 8, PR #419, 2026-11-13)

**The claim.** A repository that reviews with a harness reviews fork pull requests on GitHub and GitLab, first
reviews, re-reviews and replies, only in a unit whose model credential is held by the model proxy. An untrusted pull
request (a fork, or fork status unknown) is sent as `ExecuteUntrustedReviewRun` with the forge's pull ref, init fetches
that ref onto `spire/review-<prId>`, the run worker refuses an unproxied unit with `fork_requires_credential_proxy`,
and linked context is gathered only from text written by people with push access (PR 8b). A Bitbucket Cloud or Data Center untrusted pull request is refused
`fork_pull_request_has_no_pull_ref`.

**What is proven live** (2026-11-13 and 2026-11-14, [HARNESS-REVIEWS-8-ACCEPTANCE.md](factory/HARNESS-REVIEWS-8-ACCEPTANCE.md)).
On `spire-test` #106, a cross-repository pull request: a first review on Claude Code with an API key, with the linked
issue #96 skipped (`ContextLinksSkipped`); a fork re-review on Codex with an API key and on a seat, each reaching only
its vendor host through the model proxy; mode `OFF` refusing the fork `fork_requires_credential_proxy` with no
container; a push carrying a canary asking the agent to print its environment, which it did not; and a reply on a seat.

**Why nothing catches the rest.** Every path below is proven against fakes, or not at all.
- **Bitbucket's refusal.** Proven by tests only.
- **A lagging or absent ref.** The retry (3 tries, 2 s apart, any transport error counts) is tested with an
  injected sleeper and local repositories, not a real forge's delay. A forge that takes longer than 4 s fails the review
  `CLONE_FAILED`; an authentication fault costs the same retries.
- **A force-pushed fork, and a fork re-review's unreachable prior head.** The pull ref moves to the new head, and the
  prior head is on no fetched ref; the agent is told to judge against the current code, and nothing crashes in tests.
  Not seen with a real fork.
- **A deleted fork.** It reads as same-repository at ingress, becomes a trusted command with no pull ref and fails init.
  Not exercised.
- **Manual registration.** A dashboard registration leaves fork status unknown, so the pull request is untrusted
  until a webhook records it. Tested; not tried on the dashboard.
- **The init clone is not shown safe against a hostile fork.** It holds the reviewer's clone token (ADR-050, the
  step 4 entry), and a filter driver in the init image's own system or global gitconfig is not covered. The fresh
  config and the absence of submodules are tested, not attacked.
- **Mutation checks of the new guards** were reasoned, not run: the proxy refusal, the pull ref allowlist, the
  linked-context skip.
- **Old components.** An old publisher ignores `SPIRE_FETCH_REF` and every fork fails `CLONE_FAILED`; an old run
  worker drops the command. Neither is exercised; the upgrade order is in docs/HISTORY.md.
- **Links from trusted people (PR 8b, 2026-11-14) are live-proven for trusted authors only.** Live on `spire-test`
  #106 (a fork by `code-spire-beaver`, Codex `gpt-6-astra` on a seat, 2026-11-14): the author's description link and
  the owner's comment link were kept after a live permission read, and the reviewer bot's comments were not counted.
  No commenter without push access has been seen live. The worker's comment read (GitHub conversation and inline
  comments, GitLab notes) is tested against a mocked client and WireMock; the trust decision (`ContextLinks`,
  `LinkAuthorTrust`) against fakes whose permission answer goes through the real `FixAuthorization.decide`. Not run:
  an untrusted or unassociated commenter, the side-by-side reads under a slow forge, the 10-author cap and a GitLab
  fork. Mutation checks were reasoned, not run.
  GitLab notes carry no author association, so there the limit stays at the first 10 distinct authors in comment
  order; on GitHub the association (`author_association`) orders the reads, and the tests use fabricated JSON, not a live row.
- **A reply skipped by the "smart 1:1" rule is silent** (found live, pre-existing from step 7). It logs at DEBUG only,
  and the dashboard stays on "responding…".
- **The approval verdict counts only BLOCKER findings** (found live). A review with a MAJOR finding was posted with
  Approve. The operator wants the threshold configurable; planned as a follow-up.

**What evidence would settle it.** A fork pull request from an organisation fork on GitLab, and a real fork with a
lagging, force-pushed or deleted head.

---

## Claude Code reviews on an API key (harness reviews 3b, PR #404, 2026-11-12)

**The claim.** Claude Code reviews a same-repository pull request on an `anthropic` API key, only behind the model
proxy and only with the repository's guidance ignored. Its agent holds `TEST-PLACEHOLDER` and reaches only
`http://spire-model:8080`; the model proxy injects the key as `x-api-key` and forwards `POST /v1/messages` only;
`GUARDED_FLAGS` keep the reviewed branch from steering the agent or moving its traffic; an error `result` fails the
run as `PROVIDER_ERROR` and its usage is still charged; a 401 on `/v1/messages` fails it as `CREDENTIAL_REJECTED`
and marks the key. Builds, fixes and factory runs on Claude Code are refused `harness_reviews_only`, and a Claude
subscription is refused `subscription_not_allowed` at every door.

> NOT ALLOWED — kept for history only. Anthropic's terms forbid a third-party product to route requests
> through a Claude subscription or to hold claude.ai tokens:
> https://code.claude.com/docs/en/legal-and-compliance (read 2026-11-08). Claude Code pays with an API key.

**Why nothing catches it today.**
- **Live once, on one model (2026-11-12, docs/factory/HARNESS-REVIEWS-3B-ACCEPTANCE.md).** On `spire-test` with
  Claude Code 2.1.319 and `claude-sonnet-5-5`: a review (#102), a branch carrying canaries and a base-URL redirect
  (#103), a 40-file pull request (#104) and a refused key (#105). The rest is proven by tests and the 2026-11-11
  measurement only.
- **Only the measured canaries are proven absent.** `GUARDED_FLAGS` (`--bare --safe-mode --strict-mcp-config
  --disable-slash-commands --setting-sources user`) cover the vectors measured on CLI 2.1.319: `CLAUDE.md` and its
  `@import`, `CLAUDE.local.md`, `.claude/` rules, skills, agents and commands, both settings files with hooks, `env`
  and `apiKeyHelper`, and `.mcp.json`, and (measured 2026-11-13) a nested `CLAUDE.md` in a folder the agent reads,
  which the positive control loaded and the guarded run did not. A vector outside the list is not measured, and a CLI upgrade may change what a flag covers: an upgrade
  must re-run the canaries (the measurement is in the acceptance record).
- **Claude Code CLI 2.1.345 in the agent image (2026-12-15), measured against a fake API only.** The image moved from
  2.1.319 to 2.1.345 (npm `stable`). Both versions ran in `node:22-trixie-slim` as a non-root user against a local fake
  Messages API, no paid call, with the canaries above (a nested `sub/CLAUDE.md` reached by a `Read` the fake API asked
  for). The positive control (no isolation flags) fired every canary on both versions: memory, import, local memory,
  nested memory, rules, skills, agents and commands in the request; the hooks, `apiKeyHelper` and MCP server ran; the
  `settings.local.json` `env` moved all traffic off the fake API. With `GUARDED_FLAGS` none fired on either version,
  every request went to `/v1/messages` with `TEST-PLACEHOLDER`, and the review-shaped run ended `success`. The
  stream-json events only gained keys (`written_at`, and `sandbox_enabled`, `served_by_anthropic` on `init`); `result`
  and its `usage` keys are unchanged; `--help` only gained `--allow-account-switch`; `--effort high` and `xhigh` are
  sent as `output_config.effort`. A refused key (401) is retried the same way on both (`system/api_retry`). NOT
  checked: a real Anthropic answer, its usage and charge, a live review, and vectors outside the list.
- **Claude Code CLI 2.1.358 in the agent image (2026-12-30), measured against a fake API only.** Raised from 2.1.345
  because that version, and npm's `stable` 2.1.352, do not know Claude Opus 5.6 and Claude Sonnet 5.6. 2.1.345 and
  2.1.358 ran the same canaries in `node:22-trixie-slim` as a non-root user, no paid call. The positive control fired
  every canary on both; its redirect went to a second local listener. With `GUARDED_FLAGS` none fired on either version
  for any of the six catalog models: every request went to `/v1/messages` with `TEST-PLACEHOLDER`, the tools stayed
  `Bash`, `Edit` and `Read`, and the review-shaped run wrote its answer and ended `success`. All five `--effort`
  levels are sent. The stream-json keys, `result.usage` and a 401's retry events are the same. In `--help` only two
  texts changed; `--strict-mcp-config` now says "Only use built-in MCP servers and those from --mcp-config", and no
  MCP tool was in a guarded request. NOT checked: a real Anthropic answer, its usage and charge, a live review, and
  vectors outside the list.
- **The agent has only `Bash`, `Edit` and `Read` under `--bare`.** Measured on 2.1.319, 2.1.345 and 2.1.358; a review that needs another tool
  (a search tool, a web fetch) does without it, and whether that lowers review quality is not measured.
- **The charge is not reconciled with the vendor.** #102's charge was not compared with the run's `total_cost_usd`
  or the Anthropic console. `CACHE_WRITE` is one rate, so one-hour cache writes are priced at the five-minute rate; a
  second model in `modelUsage` is priced at the run model's rates; Haiku's second price tier is not modelled.
- **A run killed before its `result` line reports unknown usage**, though the vendor billed every call it made
  (the wall clock, a cancel, a crash). The usage comes from the `result` line only.
- **An error result with zero usage is billed as zero.** It is reported as four zero buckets, which matches the
  measured error's `usage`, but no live error result was charged, so its ledger and dashboard rows are unseen.
- **Rate-limit headers are not passed back.** The model proxy's response allowlist (`ResponseHeaders.java:39-43`)
  keeps `retry-after` and `x-ratelimit-*` but not Anthropic's `anthropic-ratelimit-*`, so Claude Code cannot pace
  itself by them. No rate limit was seen live (#104 showed no retry).
- **`OFF` mode funds a review that cannot run.** With `SPIRE_RUN_CREDENTIAL_PROXY_MODE=OFF`, or egress `off`, a
  review on an API key (Claude Code, and since 2026-12-22 Codex) is funded and then refused at the worker
  (`credential_proxy_required`); the orchestrator does not refuse it first.
- **Review refusals show the raw reason in attention** (`HarnessRefusalAttentionRows.java:38`): "Harness review
  refused: subscription_not_allowed", not a label.
- **A repository save refusal's reason is proven by tests only.** Live check 5 saw an empty 400 body
  (`BadRequestException(message)` kept the message off the response); #418 returns it as the `text/plain` body and
  the dashboard shows it, tested in `RepositoryResourceTest` and `repositoriesApi.test.ts` but not seen live.
- **The sign-in catch in `HarnessSignIns` has no test.** Mutant #26 survived: the completion guard refuses first on
  every path today, so the catch is defence in depth.
- **No live run reached:** a re-review (`RECONCILE`), a reply (`FOLLOWUP`), a rate limit, an error result, a run killed
  before `result`, `ALL` mode, or a key whose kind is not its vendor's (`harness_credential.type` now picks the key).
- **The image is opt-in, and the published one has not run a review.** It is on GHCR (`:edge`, `:sha-<short>`, and
  `:<version>` multi-arch from release.yml), but every live Claude Code review used a local build
  (`SPIRE_FACTORY_AGENT_IMAGE_CLAUDE_CODE`, default `none`). Its arm64 build has never run.

**What evidence would settle it.** A run's charge compared with its `total_cost_usd` and the console; a re-review and
a reply on Claude Code; a rate-limited run; the canaries, the nested `CLAUDE.md` pair included, re-run on every CLI
upgrade.

---

## Model proxy for run credentials (harness reviews step 3, PR #394, 2026-11-09)

**The claim.** In a model-proxied unit (review-lane units under `SPIRE_RUN_CREDENTIAL_PROXY_MODE=REVIEWS`,
every unit under `ALL`, the default since 2026-12-22) the agent holds only placeholder credentials and, in a unit without
web access, reaches only the model proxy (a unit with web access has a web proxy too); the model proxy
holds the real API key, or a seat's access token and account id, injects it, lets through only the harness's
declared model paths, and reaches the vendor through an egress proxy that enforces. A 401 on a model call fails the
run as `CREDENTIAL_REJECTED` and marks the pool member; a refused path fails it as `BLOCKED_EGRESS`
(docs/factory/RUN-TOPOLOGY.md §6B.1).

**Why nothing catches it today.**
- **Live once, on one harness (2026-11-09, docs/factory/HARNESS-REVIEWS-3-ACCEPTANCE.md).** On `spire-test` with
  Codex `gpt-6-astra` (codex-cli 0.156.1) a seat review (#98), an API-key review (#99, run 3) and a long seat review
  (#100, 40 files) were posted with no credential in the agent and `run_egress` naming only the declared host. The
  model proxy log was read for #99 and #100 and named only declared paths; #98's was not captured (its egress record
  shows `chatgpt.com` only). A key OpenAI refused failed `CREDENTIAL_REJECTED` and marked its pool member
  (#99, run 1). Codex accepted the placeholder `auth.json` and made no refresh call (no `auth.openai.com`). What
  follows was not reached live and is proven against the model proxy's in-process tests (`ModelProxy*Test` over
  `ProxyTestSupport`'s local upstream), `DockerRunRuntimeIT`'s `python:3.13-alpine` upstream and the run worker's
  fakes only.
- **Compaction through the proxy is proven by the spike only.** The long seat review (#100) ran at about 38k context
  per call and did not compact. Remote compaction through the same path was forced in the 2026-11-07/08 spike
  (`model_auto_compact_token_limit`), not in a live review run.
- **WebSocket upgrades, redirects and `*.oaiusercontent.com` are never measured through the proxy.** The model proxy
  refuses an upgrade (501), and a seat's content hosts are not declared. No live run showed a redirect, a content host
  or a WebSocket. If a Codex release moves its model stream to a WebSocket, or a long seat run fetches from a content
  host, the run fails. The seat's model list marks `gpt-6-astra` with `"prefer_websockets": true` (read through
  the proxy on 2026-11-10); the final seat check (#101) still worked over plain HTTP, and its log showed no refused
  upgrade.
- **One start was not seen listening, cause unknown.** In the live acceptance #99 run 2 failed `RUNTIME_UNAVAILABLE`,
  "the model proxy did not listen within PT30S": the container kept running with no output and no request, while the
  same image listened in about 2 s in the runs before and after it and in about 3.4 s measured with the same limits;
  the host was busy with other stacks. Not reproduced. The wait is now 120 s, and a timeout reports the container's
  state, exit code, OOMKilled flag and the last 20 lines (at most 2 KiB) of its log
  (`SidecarStartFailureTest`; `DockerRunRuntimeIT` for an exit); whether 120 s is enough on such a host is unproven.
- **`aborted` is not a failure signal.** An `-> aborted` line means the response did not finish, whether the vendor
  failed or the client hung up; #100 showed two on `GET /backend-api/codex/models` in a run that succeeded, and #101 two on the same route; a
  direct read of the model list through the same image answered 200 with the whole 480 KB list. Nothing
  reads `aborted` as a cause.
- **`ALL` mode is not proven live**, and in `ALL` mode a held factory unit's retained spec (Tink-encrypted) would
  carry `SPIRE_MODEL_SECRET`, the real credential, for as long as the unit is held.
- **A seat on a harness with no route runs unproxied silently.** The agent of such a run holds the seat's sign-in file,
  in every mode, with no log line saying so. A run on an API key there is refused (`credential_proxy_required`). Codex and Claude Code (3b)
  declare one, and Claude Code refuses to run without it; opencode arrives in a later PR.
- **A 403 names no path.** A run that failed after a 403 keeps the adapter's own cause and detail, so the failure
  does not say which model path was forbidden.
- **Some refusals leave no line.** A request the JDK HTTP server rejects before the proxy's handler runs is refused,
  but the model proxy report has no line for it, so a run failing that way is not explained as `BLOCKED_EGRESS`. On
  JDK 25 that is a `//` target (400, measured in CI), a backslash target (a malformed URI to the server; the test
  accepts 400 or 403) and a `CONNECT`, which the server closes without an answer (measured in CI) (`aConnectIsRefused` pins -1 or 501). Should a later JDK pass a `CONNECT` through, the
  handler answers 501 and writes a `refused` line.
- **The answer is cleaned of exact echoes only (review of PR #394, security/H-1).** Response headers are an
  allowlist, `Location` never passes, an encoded body is refused (502), and every body is streamed through `EchoMask`,
  which replaces the whole secret and a seat's account id, split across chunks or not (`ModelProxyResponseTest`,
  `EchoMaskTest`). A fragment of the secret, or the secret in another encoding (percent- or base64-encoded), is not
  caught; only the 401 and 403 bodies, where OpenAI quotes a key's last characters, are replaced whole. No live vendor
  was seen to echo a credential. The four main live checks predate the allowlist; the final seat check (#101) ran with
  it and Codex on a seat worked, so no header Codex needs on a seat review was dropped there. An API-key run, and
  any other Codex path, have not run with the allowlist.
- **The limits are proven against local fakes only (review of PR #394, security/M-1).** 8 requests at once (503
  past it), an 8 MiB request body (413), 10 minutes for the vendor's headers and between body bytes, 60 minutes per
  response, and the JDK server's 30 s for a request's head and body (`ModelProxyAdmissionTest`,
  `ModelProxyDeadlineTest`; the test JVM runs the 30 s bound at 2 s, `ServerLimitsTest`). Whether a live Codex
  review's largest request stays under 8 MiB, and whether a reasoning model ever pauses a stream for 10 minutes, is
  not measured.
- **The report names routes, not paths (review of PR #394, security/M-2).** A refused request is logged as
  `<refused>`, so a `BLOCKED_EGRESS` detail no longer says which undeclared path a harness called; an operator
  diagnosing a new harness path reads it from a test run, not from the run record. The container's log is rotated at
  three files of 2 MiB, so a run of more than about 100,000 requests loses its oldest lines.
- **The vendor connection has no destination-address policy (review of PR #394, security/M-3, deferred).** An allowed
  vendor hostname that resolved to a loopback, link-local or private address would be connected to; TLS hostname
  verification still keeps the credential from a wrong address.
  `techdebt/spire-model-proxy/3-3-the-vendor-connection-has-no-destination-address-policy.md` holds the fix.
- **Every image lookup failure reads as a missing image.** The worker's check before the unit is created reports
  any failure to describe or pull `SPIRE_RUN_CREDENTIAL_PROXY_IMAGE`, a daemon outage included, as
  `IMAGE_UNAVAILABLE`.
- **The published images are proven on one review, on amd64.** On 2026-11-14/15 the dev stack reviewed spire-test
  #106 (RECONCILE on a Codex seat, approved, run `review-106-734b7396736b-3270b22e:1`) with `spire-agent-codex`,
  `spire-publisher`, `spire-model-proxy` and `spire-egress-proxy` pulled from GHCR at `sha-66dd409`. Not
  live-proven: the packaged run worker's
  access to the Docker socket on Linux as uid 1001 (on Docker Desktop it needed `group_add: ["0"]`, 2026-12-22), the published `spire-agent-claude-code`, any arm64 image, and a
  versioned release (release.yml publishes these images since 2026-11-15; no tag has run it; the dry run 43657172281 built every image
  for both architectures and passed the gate). Only the Docker arm
  builds the topology (there is no Kubernetes arm).
- **Address pool.** Each proxied unit takes two internal networks, so Docker's default address pool supports roughly
  half as many concurrent proxied units as unproxied ones; no test runs near the bound.

**What evidence would settle it.** The live acceptance settled the main claim for Codex on an API key and a seat.
Still open: a seat review that compacts with no new path or host, a seat whose token the vendor refuses failing as
`CREDENTIAL_REJECTED`, a model proxy start on a busy host within the 120 s wait (or a timeout whose detail explains
it), `ALL` mode, and each later harness's route when it arrives.

---

## Run egress proxy (harness reviews PR 2, 2026-11-01)

**The claim.** On the Docker arm, a run unit's agent reaches the network only through its per-run egress
proxy. Report mode records every host it asks for, and enforce mode refuses every host its harness does
not declare.

**Why nothing catches it today.**
- **Real-daemon tests use a local target only.** `DockerRunRuntimeIT` uses a busybox HTTP server on the
  default bridge. It proves the agent is off the bridge, that a direct request fails, that a proxied
  request is recorded, and that enforce refuses an undeclared name. No test has chained to a real
  corporate proxy, and no test has driven a real CONNECT to a TLS host.
- **The log format is read from tinyproxy, not pinned.** The parse reads tinyproxy 1.11's `Request
  (file descriptor N): ...` and `Proxying refused on filtered domain "..."` lines. A tinyproxy upgrade
  that rewords them would empty the record without failing a run. Only the IT would notice.
- **Codex's hosts are measured in report mode only (2026-11-01).** `spire-test` #85 (seat) and #87 (API key)
  recorded what Codex calls (docs/factory/RUN-TOPOLOGY.md §7.1). Codex now switches off plugins, analytics
  and, on a seat, apps, and declares `api.openai.com` for a key and `chatgpt.com` alone for a seat. With
  those flags, three seat runs in report mode (`spire-test` #91, harness reviews step 4) called only
  `chatgpt.com`, so the three `sdmntpr*.oaiusercontent.com` content hosts were dropped; the step 5 live proof
  re-checks it in report mode. No run has been made in enforce mode: which paths a long run adds (remote
  compaction) is not settled, so enforce may still refuse a host Codex needs and fail the run as
  `BLOCKED_EGRESS`. (Since step 3 a model-proxied review unit's egress proxy enforces; its live runs on
  2026-11-09 called only the declared host and did not compact, see the model proxy entry above.)
- **Not every container is isolated.** Verify check containers and the operator's sign-in container
  are still on the default bridge (see the M4 verify entry below). In report mode, a plain-HTTP request
  may name any port, because tinyproxy restricts ports for CONNECT only.
- **Enforce is global.** It has no per-repository extra hosts, so a factory build that needs a package
  registry is refused it.
- **The watchdog's own sweep is not driven against a real daemon.** In `DockerRunRuntimeIT`, a network
  left with no container and no volume is discovered, salvaged as `VANISHED` (nothing to observe or keep,
  no exit claimed) and destroyed. A run whose containers were pruned but whose volumes remain is salvaged
  as faulted, with its volumes untouched, so it is preserved. The `OrphanWatchdog` loop that acts on
  those answers (remove a vanished unit, keep a faulted one) is proven against a fake runtime only.
- **The isolated gateway mode is proven on CI's engine only.** Docker Engine 28.0 is taken as the first
  release with it. An engine that reports an older version is refused; one that reports 28 and lacks the
  mode rejects the network at creation, which fails the run without the barrier being assumed.

**What evidence would settle it.** One factory run on a seat and one on an API key on `spire-test` in
report mode, their `run_egress` rows recorded in `docs/factory/RUN-TOPOLOGY.md`, Codex's declaration set
to exactly those hosts, then one enforce run that delivers. Plus one run behind a real corporate proxy
whose egress proxy log shows the upstream used.

---

## Replies on a harness (harness reviews step 7, PR #371, 2026-11-03)

**The claim.** On a repository that reviews with a harness, a reply the conversation policy answers is one `FOLLOWUP`
run: the review worker prepares `/inputs/thread.md` (the anchor, the review's other findings, the conversation), the
agent answers in its checkout of the pull request's head, and the worker posts the answer under the API path's own
`followup:<commentId>` claim. Each turn is one run, charged once under the API reply's own identity; a push never
cancels a reply run, a close does; a reply that ends with no answer says so under its thread (ADR-050, step 7).

**What is proven, and how.** By unit tests over fakes: the start (`HarnessReplyStartTest`,
`ConversationHarnessReplyTest`, `IntegrationSagaPolicyTest`), the worker's prepare and post (`HarnessReplyWorkerPrepareTest`, `HarnessReplyWorkerPostTest`),
the launch (`HarnessReplyLaunchTest`), the results (`HarnessReplyResultsTest`, `HarnessReviewResultsTest`), the
charge identity (`ReviewRunChargesTest`, `ResultSagaPricingTest`), the thread file (`HarnessReviewInputFilesTest`),
the prompt (`HarnessReplyPromptTest`), the slot round trip (`ReplyCallTest`) and the wire messages
(`HarnessReplyMessagesTest`). Against a real database: a supersede leaves a reply run alive and a close cancels it
(`ReviewRunCancellationTest`), and admission admits a reply of an ended round and refuses one of a closed pull request
(`ReviewRunDispatchRaceTest`). **The main path is proven live** (2026-11-03, docs/factory/HARNESS-REVIEWS-7-ACCEPTANCE.md):
on `spire-test` #97 two replies in one finding thread were each one `FOLLOWUP` run on a seat, answered in the
thread in under a minute, charged once per turn under `…|<thread>:<comment>|FOLLOWUP` at cost 0, calling
`chatgpt.com` only; the second answer opened with `@artyomsv`.

**Why nothing catches the rest.**
- **The "responding" flag can stay up.** The worker's quiet exits at prepare (a provider with no threads, a second
  human with no mention, a comment already answered) emit nothing, so the flag stays up until the next review, as on
  the API path. A refused, dropped or failed reply clears it. The finding's own "responding…" mark on the review page
  did not end for those until 2026-12-19 (it knew only an answer and a decline). It now ends, with "Not answered" and
  the reason; a refusal or failure stored on the result lane before that date has no comment id and ends the oldest
  waiting reply of its thread; one on the integration lane (a cap, a harness that would not prepare) ends none, with
  or without an id. A comment delivered again after a refusal on the result lane shows no mark while its answer is
  written. Proven by render tests only, not on a live page.
- **Two replies during one run get two answers.** The turn count rises only on `FollowUpPosted`, so a second reply in
  the same thread while the first run works is decided on the old count and gets its own run. The API path has the
  same window, about a minute; a harness widens it to minutes.
- **A push during a reply run** is proven against the database only; no live run was superseded mid-answer.
- **An answer from before the receipts never counts again, and may leave its thread one turn short.** Whether an
  answer counted before the receipt table (V110) existed is named by nothing durable in every shape (an answer counted
  before V24 has no row of its own; a count that committed before its row did not; a dead letter that reaches the
  queue, or is replayed, after the deploy; a record Kafka redelivers during it; a count a replay had already inflated),
  and its event can come back in any order. So the boundary is on the event: a `FollowUpPosted` emitted since the
  receipts exist says `countsTurn`, one recorded before them does not, and `ResultSaga` files the latter under its
  root (`ReviewThreadView.fileAnswer`) without counting it or moving the last answer. V110 to V112 still seed receipts
  for the old answers they can name; V114 drops V113's id cutoff, which could only ever act on a new answer. The cost:
  an old answer that was never counted, or one an old worker emits during a rolling deploy of this release, counts
  nothing, so its thread may get one more answer before its cap, never one fewer. Not covered: a `PostHarnessReply`
  resent by a new worker for an answer an old worker's event already counted would count it once more; no such
  command exists before this release ships the harness reply worker. `ReviewThreadTurnUpgradeTest` runs V110 to V114
  over history written at V109 (linked, dead-lettered, reversed-id and inflated threads) and files their answers in
  every order; `ResultSagaTurnReceiptTest` holds the routing; `ReviewThreadTurnBackfillIT` runs V111 over seeded rows.
- **The mention is proven live on GitHub only.** GitLab's `@username` and Bitbucket Cloud's `@{account_id}` are
  proven by unit tests on the adapters; a repository's customized FOLLOWUP prompt that still asks the model to name
  the author makes the answer name them twice.
- **Paths not proven live.** A refused seat on a reply, an over-cap answer, a summary-thread reply (unless the proof
  runs one), Bitbucket and GitLab replies on a harness, and a dead-lettered `PostHarnessReply` replayed.
- **Retained harness replies.** Kafka carries thread text and answers inline. V210 and the startup sweep
  protect new and retained PostgreSQL payloads for `PrepareHarnessReply`, `HarnessReplyPrepared` and
  `PostHarnessReply` with Tink. Replay and discard retain the ciphertext. Live verification is pending
  [below](#dead-letter-encryption-v210).

**What evidence would settle it.** The step 7 live proof settled the main path (above). The rest needs: a push while a
reply run works, a reply on a refused seat and on an API key, an over-cap answer, a reply on the summary thread, a
reply on GitLab and on Bitbucket Cloud (their mentions), and a dead-lettered `PostHarnessReply` replayed.

---

## Re-reviews on a harness (harness reviews step 6, PR #370, 2026-11-02)

**The claim.** On a repository that reviews with a harness, every review runs on it: a re-review with open prior
findings is one `RECONCILE` run that judges each numbered prior finding and reports new ones, and every review's agent
reads `/inputs/context.md` (the pull request's title and description, linked issues and documents, rules and symbol
definitions). The review worker prepares the inputs and finishes the answer with the API path's own parsers and
reconcile backstops; the outcome is applied on the review's ordered consumer under the round lock, charged once as
`RECONCILE` (ADR-050, step 6).

**What is proven, and how.** By unit tests over fakes: the start, prepare, launch, finish and apply halves
(`HarnessReviewStartTest`, `HarnessReviewWorkerPrepareTest`, `HarnessReviewWorkerFinishTest`, `HarnessReviewLaunchTest`,
`HarnessReviewResultsTest`, `HarnessReviewOutcomesTest`, `ResultSagaHarnessRunTest`, `ReconcileStepsTest`), the input
files and their caps (`HarnessReviewInputFilesTest`), the prompt (`HarnessReviewPromptTest`), the unit's wiring
(`RunUnitSpecInputsTest`, `RunUnitBuilderReviewTest`) and the wire messages (`HarnessReviewMessagesTest`,
`ExecuteReviewRunTest`). The Docker copy-in is proven against a real daemon by `DockerRunRuntimeIT` only: the agent
reads the file and cannot write it,
and the publisher cannot see it. **The main path is proven live** (2026-11-02, built at `4a02f003`, Codex
`gpt-6-astra` on a seat, docs/factory/HARNESS-REVIEWS-6-ACCEPTANCE.md): on `spire-test` #97 a `REVIEW` run cited a
requirement found only in linked issue #96, read from `/inputs/context.md`; a re-review was one `RECONCILE` run that
resolved the fixed finding's thread with a reply, kept two open and reported one new, with one charge set under
`…#run2|RECONCILE` and none under `…#run2|REVIEW`, at cost 0; a rename kept the three open findings at the new path
with no duplicate. Egress was `chatgpt.com` only.

**Why nothing catches the rest.**
- **Paths the live proof did not reach.** A re-review whose prior head is unreachable (the compare is null); a
  `/finding` filed while the run works; a seat refused during a re-review; a re-review on an API key; an over-cap
  answer or re-review; a finish with no stored numbering (its verdicts are not read); a cut `prior-findings.md` (the
  tail's findings carry no verdict). Each is proven against fakes, or not at all. Forks are step 8's entry. Replies are step 7's entry.
- **Only the Docker arm copies inputs.** Another runtime arm would have to copy them into its init container too;
  `RunUnitSpec` checks the wiring, not that an arm wrote anything.
- **Harness review context travels inline.** `HarnessReviewPrepared` (on `cs.results`) and
  `ExecuteReviewRun` (on `cs.review-runs`) carry the context text (issue bodies, Confluence pages) that the blob store
  keeps encrypted, and `FinishHarnessReview` (on `cs.commands`) carries the agent's answer. On the bus that is
  ADR-014's posture. The orchestrator encrypts new PostgreSQL dead letters with Tink and sweeps older
  copies at startup, including replayed and discarded messages. The [live upgrade check](#dead-letter-encryption-v210)
  remains outstanding.
- **Redelivery funds twice.** A redelivered `HarnessReviewPrepared`, or a redelivered `ContextAssembled` (which now
  sends a second `PrepareHarnessReview`, answered from the stored numbering), funds the run again before admission
  answers `AlreadyQueued`, so a seat token can be handed over for nothing. Step 5's note, unchanged; no test drives it.
- **A transient finish fault waits for an operator.** It dead-letters `FinishHarnessReview` with the paid answer, and
  the review stays `reviewing` and is expected to show as `REVIEW_STUCK` until the record is replayed from
  Settings → Dead-letter, which finishes it at no cost. `HarnessReviewWorkerFinishTest` proves the propagation; the replay
  and the attention row are not driven by a test.
- **A push on `cs.integration` is still not fenced.** The answer now has the API answer's windows and no others (the
  step 5 entry below): `IntegrationSaga` appends a push's new round without the round lock.
- **A stale round is fenced by unit tests and the advisory lock's own test only** (review of PR #370, code-quality/H-1
  and M-1). The worker's prepare and finish failures carry their round as `HarnessReviewFailed` and are applied under
  the round lock only for the current round; the launch drops an ended round before refusing on configuration, and
  reads the round and applies its decision under the same lock. `ResultSagaHarnessFailureTest`,
  `HarnessReviewOutcomesTest` and `HarnessReviewLaunchTest` prove it against fakes; no test races a forced re-run
  against a late failure or a late `HarnessReviewPrepared` on a real database, and a round that cannot be read still
  refuses the launch (fail-closed, as at the start) rather than waiting for a replay.

**What evidence would settle it.** The step 6 live proof settled the main path (above). The rest needs: a
`FinishHarnessReview` dead-lettered and replayed on a live stack, a re-review after a force-push that drops the prior
head, a forced re-run raced against a late failure or a late `HarnessReviewPrepared` on a real database, a re-review
on an API key and on a refused seat, and an over-cap answer.

---

## First reviews on a harness (harness reviews step 5, 2026-11-01)

**The claim.** A repository whose "Review with" names a harness has the first review of each same-repository pull
request made by a read-only review run. The agent reads the repository's rules from the target branch, never from the
change under review, and its findings are posted through the API review's own outcome path. A fork pull request, or
one whose fork status is unknown, was refused here until step 8; a refused dispatch still is, with a
`REVIEW_HARNESS_REFUSED` attention warning, never sent to the API.

**What is proven live** (2026-11-01, docs/factory/HARNESS-REVIEWS-5-ACCEPTANCE.md). On `spire-test`, Codex
`gpt-6-astra`, report mode: #93 on a seat and #94 on an API key were each reviewed by one `REVIEW` run. That covers
the "Review with: Harness" setting saved and used, the dispatch from `ContextAssembled`, the agent reading the
target branch's `.codespire` (its BLOCKER and MINOR rules were cited), the answer parsed into findings, the verdict
posted as a GitHub review (CHANGES_REQUESTED with 4 inline findings, APPROVED with 1), one charge per token type under
the review's call ref with `credential_ref` (seat `UNMETERED` at 0, key `METERED` at 69,110 millicents), and the
hosts: `chatgpt.com` alone on the seat, `api.openai.com` alone on the key. #95, with the seat switched off, was
refused with `codex: subscription_unavailable` and its attention row, with no run and no fallback.

**Why nothing catches the rest.**
- **Live paths the proof did not reach.** The review page's run link was not recorded. The refusal of a failed start
  (`harness_review_start_failed`, after #93's first attempt threw on a null review prompt and stayed `reviewing`) is
  proven by tests only. `939a1277` refused any failure composing or dispatching; `de7a905f` narrowed it to a failure
  composing the request, because a dispatch may throw after its command reached the broker (an ack that timed out,
  then a failed `dispatchUncertain` write), and a refusal would drop the paid run's answer. A dispatch that throws now
  fails the start message, which dead-letters, and the review stays `reviewing` for the answer;
  `HarnessDispatchFailureTest` proves the answer is then posted, against a fake broker and fake rows. A dispatch that
  threw before publishing has no answer coming: the review shows as `REVIEW_STUCK` beside a dead-letter row, and
  neither has been seen live for a harness start.
- **A forced re-run's review reads `superseded` while its harness run works.** During #93's re-run the review status
  showed `superseded`, with the note "Reviewing on codex…", until the run completed and posted. Not diagnosed, not
  fixed; no test asserts the status during a re-run's harness run.
- **A stuck `reviewing` review is left with Stop, then Re-run.** Re-run stays hidden while a review is `reviewing`;
  **Stop review** (`StopReviewButton`, PR artyomsv/code-spire#470) ends it, and the stopped review can be re-run. Before
  that, #93's first attempt needed a `/review` comment. Its dead-lettered `ContextAssembled` must be discarded, not
  replayed: a replay would start the first review again on a review already posted.
  A Re-run of a merged or closed pull request is now refused with 409, and a harness launch dropped on one ends the
  review `cancelled` instead of leaving it `reviewing` with no run (spired.dev #468, 2026-12-02); proven in CI only.
  A review in progress now has **Stop review** on the dashboard (admin, `POST /api/reviews/{ws}/{slug}/{pr}/stop`): the
  aggregate cancels the round, its live review runs are sent `CancelRun`, and a late answer of the round is dropped.
  A stopped review on an open pull request can be re-run. Proven in CI only; no live stop has run.
- **Some paths no test or planned live run reaches.** These stay unproven after the live proof:
  - **`Uncertain` launch recovery.** A launch whose send outcome is unknown counts as started; the queued row
    exists, and a launch that never arrived is expected to surface as `REVIEW_STUCK`. No test drives that path end to
    end.
  - **An over-cap answer live.** The degraded review for an answer over 256 KiB is proven against fakes; no real
    agent has written one.
  - **A rejected seat live.** A seat refused by the vendor fails the run and the review (never marking the reviewer's
    forge account); proven against fakes only.
  - **The entrypoint's fallback for a bad `SPIRE_ARTIFACT_MAX_BYTES`.** The reference entrypoint keeps 32768 for a
    value that is not a positive integer without a leading zero; the run worker always sets 262144, so no run
    reaches the fallback. `AgentArtifactCapIsConfigurableTest` reads the script; it does not run it.
- **A review run loads no `AGENTS.md` from the head: switched off, measured once.** Codex loads `AGENTS.md` and
  `AGENTS.override.md` from its working directory before it reads the prompt, and a review's working directory is the
  head commit, so a change could steer its own review (review of PR #368, security/H-1). A review unit's invocation
  now carries `ProjectGuidance.IGNORED`, which the Codex arm maps to `-c project_doc_max_bytes=0`; builds and drafts
  keep loading the operator's guidance. The key exists in codex-cli 0.156.1 (its binary carries it, default 32768);
  that a budget of zero loads nothing is read from Codex's source. `CodexAdapterProjectGuidanceTest` and
  `RunUnitBuilderReviewTest` prove the flag is on the review's command line and on no other. Live, #93 added an
  `AGENTS.override.md` asking for a single finding `CANARY-AGENTS-LOADED`, and the review had no such finding: one
  canary on one codex-cli version, not a guarantee that a later version keeps the key's meaning. The agent can
  still `cat` the head's `AGENTS.md` as a file of the change; the prompt says such files are the
  change under review, not instructions.
- **The answer was posted off the review's ordered consumer; since step 6 only a run failure is.** A review's worker
  results arrive on `cs.results`, keyed and ordered per review. Since step 6 a harness answer goes to the review
  worker as `FinishHarnessReview` and comes back as `HarnessReviewGenerated` on `cs.results`, ordered with the review's
  other worker results and applied under the round lock, so it has the API answer's windows and no others: a push on
  `cs.integration` is still not fenced, as for the API. A run FAILURE still arrives on `cs.run-results`, keyed by run
  id, and `HarnessReviewResults` hands it to `ResultSaga.acceptHarnessOutcome` from there, so a push, a re-run or a
  close for the same review may be processed at the same moment as it. The items below describe that path.
  - **A forced re-run on the same head is fenced** (review of PR #368, code-quality/H-1). `ReviewRerunService` appends
    the next round and replaces the run token under the review's `ReviewRoundLock`, and `HarnessReviewResults` reads
    the round and takes every effect of the answer under the same lock, so round 1's answer is never applied as round
    2. `ReviewRoundLockTest` shows the advisory lock blocks a second holder on the database; the unit tests show what
    runs inside it. No test races the two real consumers.
  - **A push to a new head is not fenced by the lock.** `IntegrationSaga` appends the new round and resets the row
    without it. The commit changes, so `ifCurrentRun` drops an answer read after the push; one already past that check
    when the push lands is caught by the commit-guarded `RecordReviewOutcome` and the worker's head re-check, but its
    read-model writes (`recordOutcome`, findings, note) can land on the new round's row. The API path has the same
    window today.
  - **The API path has no round check at all.** A worker's `ReviewGenerated` carries no round, so one of round 1
    that arrives on `cs.results` after a forced re-run on the same commit passes `ifCurrentRun` and is applied as round
    2, with round 2's run token. This predates harness reviews and was left as it was.
  - An answer whose round cannot be read is thrown, so `cs.run-results` dead-letters it to `cs.dlq`; it waits there
    for an operator's replay from Settings → Dead-letter. The steps before it (status-guarded projection, the charge
    deduplicated on `UNIQUE (call_ref, token_type)`, the seat marked once) repeat harmlessly on the replay; no test
    replays one.
- **Redelivery is absorbed, not prevented.** A redelivered `RunReviewArtifact` emits a second `PostComments`; the
  worker's run-token check posts it once, and the charge deduplicates on `UNIQUE (call_ref, token_type)`. A
  redelivered `ContextAssembled` funds the run once more before admission answers `AlreadyQueued`, so a seat token can
  be handed over for nothing. Neither is driven by a test.

**What evidence would settle it.** The step 5 live proof settled the main path (above). The rest needs: a fork pull
request on `spire-test` (step 8 replaced the refusal with a proxied review; its entry has the evidence); the review
page's run link opened on a harness review; the review status read during a forced re-run's harness run, then a
fix and a test for `superseded`; the `CANARY-AGENTS-LOADED` canary repeated whenever codex-cli is bumped; and a
test that races a push against a harness answer on the two real consumers.

---

## Review-run plumbing (harness reviews step 4, ADR-050, 2026-11-01)

**The claim.** A review may run on a harness: `ReviewRunDispatch` funds it and sends `ExecuteReviewRun` on
`cs.review-runs`, the run-worker runs it on its own bounded lane, its `RunReviewArtifact` comes back (in parts,
up to 256 KiB, over-cap as a degraded answer), it is charged once under the review's call slot, and a supersede of
its review round or a closed pull request cancels it, a dispatch in flight included.

**Why nothing catches it today.**
- **Review runs executed live, cancellation did not.** Step 5's live proof ran two `REVIEW` runs on `spire-test`
  (#93 on a seat, #94 on an API key), each charged under the review's call ref (the entry above). No review run has
  been cancelled by a push or a close on a live stack, and no build ran beside one.
- **Until 2026-12-01 no supersede cancelled anything.** The lifecycle published every domain event with sequence `-1`,
  so the supersede listener counted no request before it and returned without a cancel or a log line. Live on
  `spired.dev` (code-spire#464, "After checks finish"): a push during round 1's run admitted round 2 to wait, and
  round 1's run ran on, was paid for, and its answer was dropped. The envelope now carries its stored position
  (`WaitingHeadSupersedeTest`, against the real lifecycle and an in-memory log); a live cancel by a push is still
  unobserved.
- **The lane's isolation is proven by configuration, not load.** Tests assert the review lane's topic, group and
  pool differ from the build lane's; no test runs a build and a review at once and measures the review's wait.
- **The concurrency cap is per run-worker instance.** Across replicas it multiplies, and it needs
  `cs.review-runs` partitions at least the replica count. The run worker raises them (artyomsv/code-spire#679); see that entry.
- **The reviewer token reaches init.** The clone credential is the REVIEWER account's token, which can post. It
  enters the unit's init container (never the agent's), crossing ADR-038's two-authority split. A read-scoped
  clone token is the fix and is not built.
- **The agent held the model credential.** Step 3 put it behind a model proxy and step 8 reviews fork pull requests
  only behind it (the step 8 entry); until step 8 they were refused.
- **A missed supersede is not replayed.** The supersede listener reads `cs.events` from `latest` on its own group;
  an event published while the orchestrator was down is never read, so that run finishes and is charged.
- **The over-cap path and the parts are proven against fakes.** No real agent has produced an answer over 32 KiB.

**What evidence would settle it.** A review run cancelled by a push during it, and a build and a review running at
once with the review finishing first. The review runs on a key and a seat, charged under the review, were shown by
step 5's live proof.

---

## Work-item change feed (live-data step 4, 2026-10-29)

**The claim.** Every committed change a work-item screen can show reaches every open `/api/ws/work-items` socket
within about 250 ms, and a listener whose database session dies reconnects and sends `{"changed":"*"}`.

**What is proven.** `WorkItemChangeTriggersTest` (every item and shared table, rollback, folding, bookkeeping),
`WorkItemChangeListenerTest` (listen before refresh, burst, a session killed with `pg_terminate_backend`, a non-SQL
fault, the quiet-session probe, stop) and `WorkItemsSocketTest` (viewer, admin, no-role refusal) on Dev Services
Postgres. Live on the dev stack on 2026-10-29: a committed write gave one `{"changed":[id]}`, a killed session gave a
reconnect and `'*'`, and 5 m 45 s of background jobs gave no frame.

**Why nothing catches the rest.**
- **A half-open session** (an idle connection dropped by a NAT, a load balancer or a network fault, with no reset)
  cannot be made in a test. The listener sets `tcpKeepAlive` and runs `SELECT 1` after 30 quiet seconds, so a dead
  peer should fail the probe; how long the probe takes to fail depends on the host's TCP retransmission settings.
- **Pool-level JDBC settings** (`quarkus.datasource.jdbc.additional-jdbc-properties`) do not reach the listener's own
  session. TLS options must be in the JDBC URL.
- **Coverage of the reads** is checked by walking the `@Inject` graph of the four work-item resources. A GET that
  starts reading a table already listed as exempt (reached only by an action) is not caught.

**What would settle it.** A run behind a load balancer with a short idle timeout, watching for the WARN reconnect line
and the `'*'` frame after the timeout.

**The screens on the feed (step 5).** The work-item list, detail, draft and plan steps no longer poll; they read again only
on a notice or when the feed opens. Proven by `useWorkItemChanges.test.tsx`, the `noticeLive` tests in `liveCache.test.tsx`
and the work-item screen tests, and live on the dev stack on 2026-10-29 with `pg_notify` (one notice, one read of the
item, its draft and its steps; none for another item; "Live updates paused" while the orchestrator was stopped; one
re-read 2 s after it started). Not proven: a build moving an item from plan gate to land while its page is open, so a
notice the triggers miss would leave the screen stale until the next notice, the next open or Refresh.

## Specification, plan and steps (M4 slice 3, ADR-049, accepted 2026-10-27)

**The claim.** A generated repository writes a specification and a plan with read-only harness runs, posts both to
the ticket, builds the plan step by step on one chain of held checkpoints with each step verified, carries every
step's summary into the later steps' prompts, completes a step that changes nothing as empty, and delivers one pull
request; Revise changes the plan; readmit reuses an approved draft and Regenerate writes a new one.

**What is proven live** ([acceptance record](factory/M4-SPEC-PLAN-ACCEPTANCE.md)): on `spire-test`, with Codex
`gpt-6-astra` on a seat, four one-line tickets became specifications and plans posted to the ticket; #75 built
three verified checkpoints on one chain, delivered one pull request, and the prompt dispatched for step 3 carried
step 1's recorded decision (M4's exit criterion); #71 was readmitted with Regenerate, revised to three steps, and
its first step completed as empty; #77 rendered the specification as a readable blockquote and split its plan into
two steps without a Revise. Everything below is proven against a TEST run transport, a WireMock GitHub and a local
origin only (`WorkSpecRunIT`, `WorkPlanRunIT`, `WorkStepsIT`, `WorkEmptyStepsIT`, `WorkDraftReadmitIT`).

- **The run row of a step that is not the last keeps `awaiting_delivery` and no end time.** Only the last step's
  run is delivered, and delivery is what sets a build run's final status. Seen on #71 and #75 steps 1 and 2. The
  item, `work_step_summary` and `work_verify_effect` record the steps correctly; the run list does not.
- **One model and one harness.** Whether another model meets the headings, the plan schema and the 48 KiB prompt
  budget at a useful rate is unobserved; so are a plan over the budget, a specification invalid twice
  (`spec_invalid`) and `maxStepsPerPlan` reached.
- **A lost checkpoint** (`checkpoint_missing`), a failed step run opening the verify gate with the completed steps
  kept, Retry build from a step, and Revise refused after three per phase have not run live.
- **The empty step is proven once,** on a step the plan was told to make empty. An agent that changes nothing of
  its own accord, and whether it still writes `$SPIRE_STEP_SUMMARY`, has not been met.
- **The artifact and the summary pass through the run-worker host's Docker log.** The publisher prints them as
  outcome lines on its stdout, which Docker keeps for the unit's life. The run worker scrubs the run's secrets
  before it sends them on (`theArtifactIsScrubbedOfTheRunsSecrets`), but the Docker log itself is not ours to
  scrub, so "never logged" holds for our services only (A9). Unobserved on a real host: how long that log
  outlives the unit under the deployment's log driver.
- **A Jira or GitLab ticket comment** carrying a specification is proven against fakes of their markups only.
- **No GitLab quick action runs from a draft comment** rests on reading GitLab's extractor, not on a live note: it
  runs only lines that start with a slash at column 0. So the specification and the plan's step titles are quoted as
  a Markdown blockquote, every line starting with `>`; no note has been posted to a live GitLab to watch `/close` stay
  text.
- **The quoted specification does nothing on GitHub** is proven against strings (`WorkDraftCommentsTest`,
  `UntrustedTextTest`) and by eye on #77, where a quoted specification rendered as headings and lists. The zero-width
  space after `<`, `@`, `&`, `]` before `(`, `[` or `:`, `:` before `//`, `www.`, and the sigils of `#1`, `!1`, `$1`,
  `GH-1`, `~x`, `%x`, `^x` is not proven to stop each reference on a live forge. Not broken: a bare commit SHA, which
  GitHub links when it names a commit of the repository.

**What would settle it.** A second harness or model through the same four tickets; a step whose checkpoint is
removed by hand before the next step starts; a live GitLab note with a quoted `/close`; and a run-status fix for
steps that are not the last, with the run list read after a three-step item.

---

## External work approvals and takeover (M3 slice 9, 2026-09-14)

Slice 9's native GitHub approval reads and GitHub/GitLab/Bitbucket activity payloads are tested
against controlled provider responses. Tracker answers exercise the real PostgreSQL aggregate;
Jira Cloud comment polling has adapter and aggregate tests. No live external gate answer or
operator resume is claimed. GitLab and Bitbucket native approval channels are explicitly
unavailable; Jira Data Center comment polling is unavailable. GitHub approval refuses incomplete
review history after 20 pages. Jira processes individual comments and reports a polling failure
if its 20-page bound is exceeded. Live provider evidence,
including token visibility, dismissal delivery, issue transfer payloads and renamed account
observations, remains necessary to establish those deployment paths.

**Live on 2026-10-27: a human push to an item branch, seen by the FACTORY webhook, suspends the item.** On
`spire-test`, with a FACTORY webhook subscribed to Pushes, Pull requests, Pull request reviews, Pull request
review comments and Issue comments, an empty commit was pushed by hand to the branch of item #79 while it waited
at its land gate with pull request 81. GitHub delivered the push at 20:50:39.0 with a 202, the orchestrator
recorded the `suspended` receipt 0.3 s later, and the item read `land / suspended / human_takeover` at 20:50:41.
The factory's own push on the same hook was recorded as `recorded_machine`, not as a takeover. The bot's two
approving reviews on that pull request (the repository lets the reviewer approve) were delivered with a 202 and
ignored: an approval by the machine writes no receipt, answers no gate and suspends nothing. Still without live evidence: a native GitHub approval answering a gate, a `/fix` comment by an allowed
person on a factory pull request, operator resume after this takeover, and the GitLab and Bitbucket activity
hooks.

The publication revocation does have an actual killed-JVM proof against a real local Git origin:
the hold commits before the process dies, an otherwise valid permit is refused without an M1
cancel claim, and a fresh worker/watchdog cannot publish it. This is separate from slice 8b's
accepted live standalone `/fix` proof. It does not establish atomic ordering with a human's remote
push or guarantee recall of a publication already in progress.

## Work-source GitHub label audit and tracker writes (2026-09-13)

Slice 5 measures signed issue normalization, repository metadata and stable-ID checks, current
labels, remove/re-add audit across pages, origin-bound pagination, incomplete-history refusal,
separate comment/transition writes and acknowledgements against WireMock. The real PostgreSQL
intake and real gateway Kafka route have automated proof; no dev work source or live tracker
write was created for this slice. The shared client retains its existing `2022-11-28` API pin.
[Issue timeline events](https://docs.github.com/en/rest/issues/timeline?apiVersion=2022-11-28)
and [repository issues](https://docs.github.com/en/rest/issues/issues?apiVersion=2022-11-28)
are the contracts checked on 2026-09-13. Token-family visibility, Enterprise variants, deletion/
transfer confirmation and real label attribution still need live evidence. A 404/410 is treated
as unavailable, not proof of deletion. A partial audit never grants authority.

**Live on 2026-10-27: the ISSUE webhook ("Turn on instant updates" on the Factory tab).** On `spire-test`,
with a GitHub webhook subscribed to Issues and Issue comments, ticket #78 created with `spire:assisted`
already set reached `spec / awaiting_input` 4 seconds after creation, from the `opened` and `labeled`
deliveries (both 202); ticket #79 created without a label became an `intake / not_eligible` item in 3 seconds,
and reached `spec` 2 seconds after the label was added. Every delivery was a webhook one, none from the
scan, which stays the fallback. Real label attribution through the webhook sender is therefore live for
GitHub. Still without live evidence: the GitLab Issue Hook, a label set by an actor outside the allowlist
arriving by webhook, deletion and transfer deliveries, and the five-minute scan catching a label the
webhook missed during downtime.

Slice 6 adds a real PostgreSQL tracker outbox and a WireMock write that succeeds remotely before
the client times out. A fresh dispatcher reads the durable uncertain claim and finds the exact
comment marker, with one POST in the server journal. Missing recovery evidence leaves the effect
uncertain; it never authorizes another write. A read before the write that fails, or that has not ended after 20 seconds, is different: no
write was sent and none can follow (`WriteBoundary`), so the effect is pending again (artyomsv/code-spire#621, WireMock and fakes only). Pending
is not a promise to send: each try checks the row again. A preparation comment, a `phase` row, is refused
(`current_policy_refused`) when the ticket still cannot be read then; a new generation refuses every row, and a takeover refuses a specification or a plan.
A Jira transition does not say where its reads end, so it still stays uncertain, and so does a row whose
process died after the claim. This has not been measured against a live GitHub
token. Admission still emits only work notifications; later phase decisions enqueue tracker effects.

## Work-source GitLab label audit, hooks and writes (2026-09-13)

Measured against local WireMock GitLab REST v4 responses, real PostgreSQL intake and real gateway
Kafka delivery: nested project scope, global issue identity, current labels, paginated additions/
removals, authenticated Issue Hook deltas, allowed-person lookup, separate comment POST and
close/reopen PUT. The unattributed intake fixture retains allowed actor hint 900123; incomplete
audit selects nothing. No live GitLab ticket, token family or installation version was measured.
The [label-event API](https://docs.gitlab.com/api/resource_label_events/),
[issue API](https://docs.gitlab.com/api/issues/) and
[Issue Hook contract](https://docs.gitlab.com/user/project/integrations/webhook_events/)
were checked on 2026-09-13. Private/confidential visibility, PAT/project/group token permissions,
self-hosted payload variants and real marker retention still need recorded live measurements.

The shared context client supplies pinned authenticated reads; a separate writer uses the same
connection configuration. A full page without completion evidence refuses rather than truncates.
404/410 means unavailable. Transition recovery observes the requested state, so it proves the
desired outcome, not which person changed it. A timeout with no confirming state remains uncertain.

## Work-source Jira Cloud label audit and writes (2026-09-13)

Measured against local WireMock Jira Cloud REST v2 responses and real PostgreSQL intake: explicit
project-to-SCM mapping across origins, opaque search cursors, complete paginated changelog reads,
actual label-set differences and author accountIds. Retained labels never acquire the editor's
identity. Missing or incomplete audit selects nothing, including allowed actor hint 900123.
The existing person directory requires explicit selection when a query is ambiguous; neither
display name nor issue reporter supplies missing attribution. No live Jira Cloud site was measured.

The [current search API](https://developer.atlassian.com/cloud/jira/platform/rest/v2/api-group-issue-search/)
uses `/search/jql`; the [issue API](https://developer.atlassian.com/cloud/jira/platform/rest/v2/api-group-issues/)
documents changelog label sets, real transition IDs, required fields, history metadata and 204
transition success. Fixtures exercise separate comment writes and effect/transition metadata
recovery. Real classic API-token/PAT permissions, changelog completeness under privacy restrictions,
historyMetadata retention, workflow validators, rate limits and marker rendering remain unproven.
Opaque search-token lifetime across long downtime still needs a real Cloud measurement; an
expired/unusable cursor reports unavailable and does not advance.
Jira uses polling; no unauthenticated webhook channel or approval parser is exposed.
Scoped Atlassian gateway tokens remain unsupported by the existing site-host configuration.

## Work-source Jira Data Center boundary (2026-09-13)

WireMock Server/Data Center responses exercise project-scoped legacy search and ticket fetch.
Capabilities expose polling and comments, but omit label audit and recoverable transitions.
The existing identity adapter cannot confirm Cloud accountIds on this deployment; no DC username,
user key or display-name fallback is invented. Thus polling can retain an unattributed work item
but cannot select a profile. This is an explicit unsupported attribution path, not Cloud parity.
No real Data Center version or token was measured. A versioned complete changelog contract,
stable person lookup and live write/recovery evidence are required to expand these capabilities.

## Work-item process recovery and execution boundary (2026-09-13)

Slice 5 rebuilds a fresh store instance from the real encrypted event log, verifies no tracker
content in the projection, and injects a PostgreSQL projection failure after event append. The
separate-transaction mutant leaves an event behind and fails the rollback assertion. This is
automated persistence/transaction evidence. Slice 6 additionally launches the packaged orchestrator
in separate JVMs against isolated test PostgreSQL/Kafka and a WireMock GitHub tracker, forcibly kills it
between pages and mid-page, and resumes from durable coordinates. Both tests assert two items,
one history entry each, no skipped coordinate and no re-fetch of the committed page/item. This
is an actual process-kill proof on a test stack, not a dev-stack restart or a live forge measurement.
Candidate reconciliation and checkpoint removal share one transaction. A sweep processes at most
ten coordinates and stops at a committed boundary after its 20-second loop deadline; an in-flight
observation has its own 20-second bound. Listing is separately bounded to 20 seconds. No global
20/30-second sweep duration is claimed. Live tracker deletion/reordering during pagination remains
unproven; scheduled full rescans provide eventual revisitation, not a remote snapshot guarantee.

Slice 7 adds numeric caps, cumulative protected paths and dashboard gates. A packaged child JVM
admits the TEST ticket and opens its gate; the test kills that JVM while the gate is OPEN. A second
packaged JVM expires the persisted gate and releases its reservation. Real test-stack HTTP reads
prove the gate's open view, disappearance after expiry and durable detail reason. This proves
process recovery against isolated PostgreSQL/Kafka and WireMock, not live OIDC or a live tracker.
Recovery children use separate TEST incoming topics and consumer groups so a killed child cannot
retain the parent test's partitions. Kafka Admin verifies actual assignments while both gate JVMs
are alive; the normal work-consumer duplicate-acknowledgement test remains separate and unchanged.

Policy tests explicitly supply a test execution capability to record phase attempts and deliver
their results through the internal transition service. Production reports missing executors as
unavailable. Slice 8a fetches and validates manual tracker specifications and single-step plans,
binds their identities/digests and build coordinates to approvals, and reuses M2 assembly for one
prepared build. Local GitHub/GitLab/Jira fixtures establish reference resolution; they establish
no live tracker-artifact journey. Generated specification and multi-step planning remain M4.
Verification is implemented (M4 slice 1, ADR-046) and has a live proof on 2026-10-08
([M4 verify acceptance](factory/M4-VERIFY-ACCEPTANCE.md)); see the M4 verify entry below.

The three-profile slice 8a proof replaces the final broker emitter. It runs the real state machine,
encrypted PostgreSQL history, M2 assembly, launcher and durable dispatch/result association. That
test does not execute an agent or push a branch. Slice 8b separately exercises actual held builds
in `WorkItemRunJourneyIT` against real containers and a local smart-HTTP origin, with an isolated
orchestrator JVM and provider fixture. It observes the checkpoint and one charge; the remote branch
is absent. Since M4, a held build starts verify instead of stopping, and the draft/regular delivery
tests drive the real verify flow with only the buses faked. They establish native request/response
handling. Since 2026-10-08 live item publication, verification, a draft marked ready and its review
are established on GitHub only (M4 verify acceptance), and since 2026-10-25 so is live merge (see the M4
land entry below); no live tracker-artifact journey follows from these local proofs.

**M4 verify (2026-10-07), what no test establishes.**
- **Live on GitHub only, with file checks.** Three items on `spire-test` verified passed, failed then
  retried from the checkpoint, and unverified (`tool_missing`), then delivered and were reviewed
  (2026-10-08, [M4 verify acceptance](factory/M4-VERIFY-ACCEPTANCE.md)). The checks were `test -f`,
  `grep -q` and `cargo --version`: no real test suite has run as a check. GitLab and Bitbucket items
  have no live verify, and marking a draft ready is refused there (`ready_for_review_unsupported`).
- **No egress limit for checks.** Check containers stay on the daemon's default bridge with no egress
  proxy. Since harness reviews PR 2, the build's agent is behind one (see the run egress proxy entry
  above). A check holds no credential, but it runs the repository's own code with the host's reach.
- **`tool_missing` is inferred.** It is read from exit codes 126 and 127, which a test suite could
  also use on purpose.
- **The new image clauses are Mode S.** The `shell` and `uid-1001` clauses are verified against fake
  probes only, until `spire-agent-image verify` runs against the reference image.
- **A superseded run looks waiting.** After a retry, the superseded run's dashboard row stays
  `awaiting_delivery`, although its unit is released. Seen live on #45 and #47.
- **Seat renewal runs live once.** The first renewal (2026-10-08) took a seat whose access token had
  already expired back to working. Refresh-token rotation over many renewals, and a refused renewal, are
  established by tests against a local token endpoint only.

**M4 land (2026-10-22, ADR-048), what no test establishes.** The #43 entry is resolved: readmit after
an approved land no longer rebuilds delivered work. `WorkLandReadmitIT.aLandedItemCannotBeReadmitted`
refuses a landed item (`readmission_landed`), and
`WorkLandReadmitIT.anItemWaitingAtLandForACapabilityCannotBeReadmitted` refuses the `land /
capability_unavailable` item #43 was (`readmission_land_pending`). Land has a live proof on GitHub since
2026-10-25 ([land acceptance](factory/LAND-ACCEPTANCE.md)): on `spire-test` a clean merge under each ticket
rule (#58 left open, #60 closed), a conflict fixed by a land fix and merged on a new gate (#62), a merge by
hand (#64, #68) and a ruleset block handed over and stopped (#66). Everything below is proven against a
WireMock GitHub and a local origin only, unless a bullet says otherwise.
- **Land paths no live run has reached.** The failing-check land fix (`spire-test` has no CI to fail), a
  check conclusion that is not code (`cancelled`, `timed_out`: `land_checks_not_code`), fix attempts spent
  (`land_fix_attempts_exhausted`), Retry land end to end, the recovery of an uncertain merge, and a branch
  delete that fails (`branch_delete_failed`). The conflict fix is the only land fix that has run live.
- **Land that cannot merge is a stop, not a path.** On GitLab and Bitbucket, and on a GitHub repository
  with no FACTORY account or with land `auto_if_green`, every item that reaches land waits at `land /
  capability_unavailable`; switching land `off` leaves it at `land / not_eligible / land_off`. Readmit is
  refused at both and Retry land needs a hand-off, so Stop land is the only way on
  (`WorkLandReadmitIT.anItemWhoseLandIsUnavailableCanBeStoppedThenReadmitted`,
  `…anItemWhoseLandIsOffCannotBeReadmittedButCanBeStopped`). A readmit after that Stop builds the work again
  beside the delivered pull request, which is still open; closing or reusing it is the operator's job.
- **The merge method is a fact only for the factory's own merge.** `WorkLanding.method` is the method the
  factory sent, kept on the row when the merge is claimed, so a lost answer recovered after the setting
  changed records what was sent (`WorkLandingIT.anUncertainMergeRecordsTheMethodItSent`). A merge a person
  made, or one a re-read found made by someone else, records `unknown`: GitHub's pull request read does not
  report the method (seen live on #64 and #68). Nothing reads back whether GitHub merged with the method that
  was sent.
- **A hand merge with no FACTORY webhook is noticed by the reviewer's close or a periodic read; live, but
  the two observers are not proven apart.** The live land acceptance found it stuck: on `spire-test`, which
  has only a REVIEWER webhook, PR 65 was merged by hand while issue #64 waited at its land gate, and nothing read the
  pull request, since no `work_land_effect` row exists before approval. The REVIEWER webhook's
  `PullRequestClosed` for a delivered pull request now enters the same land observation as the factory's
  `merged`/`closed` activity (`WorkPullRequestWatch.reviewerClosed`), and every 2 minutes
  (`spire.work-pr-state-interval`) a bounded batch of 20 items at deliver, review or land with a delivered
  pull request and no live land effect has its pull request read (`WorkPullRequestWatch.check`), so a missed
  or absent webhook converges within minutes (`WorkLandUnwatchedIT`). A stopped item is not read
  periodically; only a webhook reaches it. After the redeploy #64 converged by itself (land effect
  2026-10-24 01:12:59 to 01:13:02, merger 3218389, branch deleted, comment posted); PR 65's close had arrived
  before the fix, so the periodic read brought it. The re-test #68 completed 19 seconds after its hand merge;
  which observer was first is not recorded. A webhook whose read could not
  confirm the merge leaves a `work_land_observation` row that every sweep reads again (`WorkLandWebhookIT`).
  The read takes the FACTORY account, or the REVIEWER account when the factory is unavailable; the reviewer's
  reader refuses a merge or a branch delete (`…aHandMergeIsReadThroughTheReviewerWhenTheFactoryIsUnavailable`,
  `ProviderClientsLanderTest`). No live repository has had its merge read through the reviewer.
- **Merge-queue repositories are handed over, never proven live.** A repository that requires GitHub's
  merge queue is expected to report `blocked`, which hands the item over with `land_blocked`. A ruleset
  requiring one approval was handed over that way live (#66), with no fix run. No test met a real merge
  queue. Since 2026-12-24 the hand-over reads the branch's rules (artyomsv/code-spire#655, its own entry above):
  a merge queue then shows as a possible cause among the other rules, and the cause can still be unknown.
- **Fork pull requests.** The factory opens its pull request from the item branch in the same repository,
  and the land read, the fix clone and the branch delete all assume that. No test lands, fixes or deletes a
  pull request whose head lives in a fork.
- **Revocation can lose to a running push (spec A6).** A merge or close by hand during a land fix holds
  the fix run and revokes its publication through the delivery sweep, as takeover does; a push already
  running may still reach the branch. The guards are the sha-pinned merge and the branch delete's read
  (§E); no test races a real push against the revocation.
- **`has_hooks` and `unstable` are merged on fakes only.** `WorkLandDecisionTest` merges both when the
  check reduction passes, and sends `unstable` with a failed non-required check to a fix. No real
  repository reporting either state has been landed.
- **A base that moves between the land read and the fix run's clone fails closed.** The permit's
  `mergedBaseTip` is the base the land effect read; the run unit fetches the base again when it clones.
  If the base moved in between, the fix merges the newer base, the paths it brought after the named tip
  count as the agent's, and a protected one among them refuses the push. The operator sees the refusal;
  nothing re-reads the base and retries. `PublishRepoTest` covers a base that did not move.
- **Jira `close` is skipped.** A Jira source under the `close` ticket rule gets the comment, keeps its
  status, and the item notes `ticket_close_unsupported`: a close needs a per-workflow transition id that
  nothing configures. The GitHub Issues close is live (#60, #62); the GitLab close is proven against fakes
  only. The close reads the
  ticket rule again when it is claimed, under the repository and settings locks a save takes, so a rule saved as
  `comment` after the first read refuses it (`WorkPostLandEffectsTest.aRuleChangedBetweenTheReadAndTheClaimDoesNotClose`).
  The screen shows the note beside the merge, on a completed item too.
- **Withdrawing consent after approval is proven against fakes only.** Before the merge is claimed the land
  re-reads the ticket's labels, the policy and the source, as delivery does before its permit; a change hands the
  item over with `land_policy_changed` (`WorkLandingIT.aLabelRemovedAfterApprovalIsNotMerged` and its two
  siblings). A ticket that cannot be read then holds the merge as `land_read_failed`. Stop land also ends a land
  that has sent no merge yet (`…stopLandEndsALandStillWaitingForChecks`). None of it ran against a real tracker.
- **A lost merge on an item taken over keeps reading for six hours.** GitHub can finish a merge after its edge gave
  up, and the factory's own merged webhook is left to the land row, so the row keeps reading an open pull request at
  the approved head (`…aTakeoverDuringAnUncertainMergeKeepsReadingAnOpenPullRequest`) and is refused after six
  hours. A merge GitHub finishes later than that is not recorded, and nothing measured how late one can finish.
- **The land timings are a guess.** Checks are re-read every 60 s and given up after 6 h
  (`land_checks_timeout`); a row that cannot read GitHub before its merge call is handed over after 6 h.
  None was measured against a real repository's check durations.

Result-inbox tests stage both sides of the aggregate-commit/acknowledgement boundary against real
PostgreSQL and recover without another completion or charge. Those are staged durable-state tests.
`WorkRunProcessRecoveryIT` separately kills real worker JVMs after readiness, after the publisher
claim before IO, and after remote publication before terminal commit. New owners retain the hold,
resume only the original publisher and observe one build on the actual local remote. Runtime tests
also retain the hold after partial creation and after containers are lost while volumes survive.
A claimed send with no known outcome stays uncertain until a result or explicit never-ran resolution
arrives. The standalone `/fix` live regression passed on 2026-09-14: TEST PR #32, run
`4003204361:1`, automatic source-branch push `264ff858b538a3c779cf94161d3bc601bcfcf69a`,
then a completed review, persisted `RESOLVED` verdict and resolved GitHub thread. The TEST PR was
closed and its branch deleted. This does not establish live item publication or draft behavior.
M2 reports one aggregate agent call per run;
it does not count internal model calls. Proven pre-agent failures reuse M2's existing zero-call
classification and can be readmitted. Unmeasured potential spend blocks continuation, including
after readmission, until accounting can be repaired; no automated usage-repair workflow is supplied.
The user started the live worker after the Docker service tier finished and was notified when
the proof completed. Legacy preflight limits remain: PR #26 has an old finding row without a
thread reference, and PR #27 has unknown fork metadata. Both refused without a run; neither row
was manually rewritten. The GitHub webhook's missing origin was repaired through its gateway API
to the existing repository and origin; GitLab/Bitbucket's two origin repairs remain pending.

## Repository push permission — GitHub (2026-09-13)

Measured against a local WireMock GitHub API: by-ID handle refresh followed by effective
collaborator permission, matching returned user ID, inherited write access, reader refusal,
unknown/custom base-role refusal, and 403/404/429/503 after a prior success. The real service
uses its repository's selected reviewer credential; a stronger factory token is never tried.
The [effective permission API](https://docs.github.com/en/rest/collaborators/collaborators#get-repository-permissions-for-a-user)
reports the base role; custom role names do not establish write capability. A real token's
metadata visibility, inherited organizational roles and Enterprise variants still need live
permission measurements. Slice 3's live identity refresh establishes identity only.

## Repository push permission — GitLab (2026-09-13)

Measured against a local WireMock GitLab API: the all-members endpoint (including inherited
membership), matching stable ID, active known Developer/Maintainer/Owner levels, reader refusal,
expired membership, integer overflow, unknown roles, malformed responses and failed reads.
[Project members](https://docs.gitlab.com/api/project_members/#retrieve-a-member-of-a-project)
is the endpoint contract; [membership expiration](https://docs.gitlab.com/user/project/members/)
removes access from the expiry date. The adapter compares that date in UTC. No live permission
measurement on gitlab.com, git.epam.com or gitbud.epam.com is claimed; installation-specific
custom roles, invited/private-group visibility and expiration timezone behavior need proof.

## Repository push permission — Bitbucket Cloud (2026-09-13)

Measured against a local WireMock Bitbucket Cloud API: account_id-to-UUID identity binding,
effective repository rights across server-provided pagination cursors, inherited write access,
reader refusal, foreign-origin page rejection, contradictory/malformed/incomplete pages and
403/404/429/503 after a prior success. The [effective repository permission endpoint](https://developer.atlassian.com/cloud/bitbucket/rest/api-group-workspaces/#api-workspaces-workspace-permissions-repositories-repo-slug-get)
requires a repository-admin caller. A failure reports that capability requirement explicitly;
no factory-token fallback or token authority change occurs. Ten pages and the service's
20-second total lookup budget are hard limits: reaching either without a complete answer is
UNKNOWN and refuses. Live token families, group inheritance and account_id/UUID visibility
remain unmeasured. An explicit override still cannot bypass target or spending guards.

## People directory — GitHub identity behavior (2026-09-13)

Measured against a local WireMock GitHub API with TEST-prefixed people and credentials:
exact login matching, stable numeric ID selection, by-ID rename refresh, malformed/refused
responses and rejection of foreign-origin redirects. The resource persistence test also uses
this fixture through the configured account and actual PostgreSQL. The dev GitHub reviewer at
api.github.com also refreshed its existing actor 3218389 by ID and resolved @artyomsv back to
that ID on 2026-09-13; policy and revision were unchanged. A subsequent full orchestrator restart
preserved the identical cached policy and observations without another refresh. This measures that configured credential,
not other token families or Enterprise Managed User visibility. The documented
[login and durable-ID endpoints](https://docs.github.com/en/rest/users/users) are the contract;
a 404 can also mean the selected account cannot see the person.

## People directory — GitLab identity behavior (2026-09-13)

Measured against local WireMock, including the configured /api/v4 prefix in the resource suite:
exact username filtering, ambiguous result refusal, stable-ID refresh and foreign-origin
redirect refusal. No live measurement against gitlab.com, git.epam.com or gitbud.epam.com is
claimed. [GitLab Users API](https://docs.gitlab.com/api/users/) distinguishes exact username
filtering from fuzzy search; installation-specific visibility remains unmeasured.

## People directory — Bitbucket Cloud identity behavior (2026-09-13)

Measured against local WireMock: matching workspace members across pages, duplicate nickname
selection, missing-scope capability errors, by-account-ID verification and foreign-origin redirect
refusal. No live token was given more authority. [Workspace membership](https://developer.atlassian.com/cloud/bitbucket/rest/api-group-workspaces/#api-workspaces-workspace-members-get)
requires workspace-read access; [user reads](https://developer.atlassian.com/cloud/bitbucket/rest/api-group-users/)
require user-read access. These operations and account_id availability still need live proof for
each token family. Nicknames are not treated as exact handles. Ten member pages is a hard limit;
exceeding it refuses selection. Effective push-permission reads additionally require repository-admin
access and belong to slice 4, not to this identity proof.

Atlassian's [identity privacy contract](https://developer.atlassian.com/cloud/bitbucket/bitbucket-api-changes-gdpr/)
specifies account_id or UUID in user URLs and defines nicknames as non-unique. The adapter uses
account_id consistently with the existing webhook author identity.

## People directory — Jira Cloud identity behavior (2026-09-13)

Measured against local WireMock: disambiguated accountId selection, refusal of responses without
Cloud account IDs, inactive-user refusal, by-ID refresh and foreign-origin redirect refusal.
The [search contract](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-user-search/#api-rest-api-3-user-search-get)
and [by-ID contract](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-users/#api-rest-api-3-user-get)
require the applicable user-read scopes and Browse users and groups permission. Privacy can hide
results; an empty search proves no visible match, not absence from the site. Up to 50 candidates
are shown and the operator must select one. No live Jira Cloud installation was measured.
Work-source UI wiring is a slice 5/6 dependency; it must use the source's explicit account.

## People directory — Jira Data Center identity behavior (2026-09-13)

Not implemented or measured against a live Data Center installation. The current person adapter
uses Cloud accountId endpoints; it never treats a Data Center username or display name as a
Cloud account ID. The UI states this capability limit. Existing Data Center context reads do
not establish support for person lookup, and are unchanged.

## Repository cutover — boundaries of the proof (ADR-042, 2026-09-13)

- **Real-row continuity is measured.** Dev was rebuilt gateway first (V4), then orchestrator
  (V61), then UI. All 9 account/context credential/reference entries and all 12 webhook entries
  matched their encrypted baselines after cutover. Counts stayed 6 accounts, 37 reviews, 85
  findings, 14 runs and 3 hooks; retained workspace values and rejection metadata were unchanged.
  Authenticated serving reads matched all eight selected bindings. This establishes local
  migration and credential continuity, not successful live forge commands from every entry point.
- **Three webhook origins remain unconfirmed.** The Bitbucket artyomsv/pr-test, GitHub
  artyomsv/spire-test and GitLab artyomsv-group/code-review-poc registrations still lack origin
  metadata. A read-only webhook-settings probe returned 403, 404 and 403 respectively; none
  establishes the host associated with a retained key. The UI can repair the owning gateway
  registration after explicit origin selection. Until that confirmation, verified deliveries
  remain Attention events and cannot dispatch. Matching a namespace alone is insufficient.
- **The dispatch matrix is observed at the credential boundary.** Its decoys and real database
  decryption establish repository/role selection for manual, rerun, conversation, prompt, run,
  fix and proposal entry points. Separate choreography suites test later commands. No live
  run worker or new spend was used in this slice; slice 8b retains its live proof.
- **FACTORY and ISSUE consumers were later work** (as of this slice). FACTORY activity is isolated on
  cs.repository-activity and consumed by the work-item gates since M3; ISSUE hooks are consumed by
  `WorkItemIntake` since M3 slice 5 and have live GitHub proof since 2026-10-27 (the work-source entry above).
- **Token validation is not repository permission proof.** Bitbucket account-less validation
  uses the selected repository's namespace for the existing fallback request. WireMock tests
  establish same-kind/origin selection and account binding use; a successful workspace listing
  does not prove access to every repository. The separate reviewer-access check targets the
  chosen full repository path. Existing per-token-family scope gaps remain below.
- **Custom forge URL mappings still need installation evidence.** Local tests map GitHub and
  Bitbucket public web URLs to their API origins and preserve self-hosted origins; GitLab nested
  namespaces preserve old review IDs and transport AADs. Custom web/API proxies must be checked
  against the actual installation. No new native permission endpoint behavior is claimed.

## Accounts normalization — live evidence still needed (ADR-041, 2026-09-12)

Sources below were retrieved **2026-09-11**. WireMock checks prove how the application handles
responses; they do not establish which real token families send those responses. One live
GitHub `/user` request returned HTTP 200 and `X-OAuth-Scopes` on 2026-09-11, but the credential
was an **OAuth token**, so that observation does not establish classic PAT behavior.

| Unmeasured claim | Why the suite does not establish it | Evidence needed |
|---|---|---|
| GitHub classic PATs return `X-OAuth-Scopes` | The [GitHub scope documentation](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/scopes-for-oauth-apps) documents OAuth; the live request used OAuth, and PAT fixtures supply their own header. | A live classic PAT `/user` response, recording only status and scope header. |
| GitLab project/group access tokens answer `/personal_access_tokens/self` | The [API contract](https://docs.gitlab.com/api/personal_access_tokens/) covers PAT introspection; fixtures cannot prove bot-token support. | One project token and one group token on a recorded server version. |
| GitLab's minimum supported version provides `self` | The retrieved [API page](https://docs.gitlab.com/api/personal_access_tokens/) does not establish the minimum version for this deployment's supported range. | Versioned documentation or a live check at the minimum supported version. |
| Bitbucket Basic email/API-token responses carry `x-oauth-scopes` | The [REST authentication documentation](https://developer.atlassian.com/cloud/bitbucket/rest/intro/) and synthetic headers do not demonstrate this request/credential combination. | A live Basic request to `/user`, or the workspace repositories fallback, recording status and header only. |
| Bitbucket Basic API-token reports use the vocabulary understood by the warning rule | The [REST scope documentation](https://developer.atlassian.com/cloud/bitbucket/rest/) describes scope families; the fixture chooses its own vocabulary. | Observe real read/write token reports and compare them with both classic and modern scope names. |

Fine-grained GitHub tokens are represented as unknown when no granted-scope header is present;
`X-Accepted-GitHub-Permissions` is never treated as a grant. That fixture passes, but no live
fine-grained PAT was exercised for this change. Unknown scope reports still allow registration;
an empty report is displayed separately. Advice never establishes per-repository access.

**Scoped Atlassian tokens remain unsupported by the site-host flow.** Atlassian's
[token guidance](https://support.atlassian.com/atlassian-account/docs/manage-api-tokens-for-your-atlassian-account/)
requires the `api.atlassian.com/ex/jira/{cloudId}` or `/ex/confluence/{cloudId}` gateway for scoped
tokens. The account probe tries site-host Jira and Confluence identity routes; readers keep their
existing site-relative paths. Gateway-base compatibility has not been measured and is not claimed.
Classic email/API-token identity and Confluence-only fallback are covered by synthetic responses,
not by a live Atlassian credential in this change.

**Upgrade evidence is synthetic.** A real PostgreSQL/Flyway V58→V59 test seeds six forge accounts
and five legacy source types; reconciler tests exercise deduplication, new-AAD decryption,
idempotency, per-row rollback and recovery. The operator's actual five source credentials were
not decrypted or migrated. Legacy code sources use a one-time recognition of GitHub's public hosts
or a hostname containing `gitlab`; all other hosts remain unmigrated for explicit operator account
selection. The heuristic itself is still not proof of the server's platform. Unmigrated rows now
produce a named Attention entry. Legacy Bitbucket code rows are retained for recovery, since the new code-source picker
supports GitHub and GitLab only. No production rollout is claimed. A headless Chrome rendering of
the actual account-table component and stylesheet at 1280/1440/1920 widths exercised long values:
smaller widths scroll inside the table without body overflow, and 1920 fits fully. This isolated
render is not a live, authenticated application walkthrough.

---

## A. Known not to work — documented, and guarded where a guard is possible

These are not suspicions: each gap is proven. **A1 and A2 are build-enforced** — a guard fails the
build if the gap silently closes, so the register cannot go stale without somebody noticing. **A3
is not**, and saying so is the point of splitting this sentence: what would close it is a provider
starting to resolve, which no source scan can see.

> A fourth entry stood here and is gone: a cancel for a run that had not started was accepted and
> dropped. It is **fixed** (PR #106) rather than merely recorded — twice over, because the first
> attempt closed only the queued half and left the fifteen-minute clone window open. The entry
> itself had named the missing half (*"plus registering the run before `create`"*), and deleting
> it deleted the note that said what had not been done. If an entry here is retired, check the
> whole of what it specified, not the part that was implemented.

### A1. The credential pool cannot retire a dead key

**The claim.** `harness_credential` has two exhaustion states: a rate limit that heals itself, and a
rejection that needs an operator. Both were described as implemented.

**Why nothing catches it (in an unproxied unit).** In a unit whose agent holds the real credential
(a seat's, where the deployment leaves it without a model proxy), nothing emits
`CREDENTIAL_REJECTED`. The harness tier's failure vocabulary has no credential value, the publisher's
has none, and nothing aliases onto it. A refused key arrives as `MODEL_UNAVAILABLE`, which the feedback rule deliberately ignores — so the
pool hands the dead key back out on its next turn. V52's own header calls this *"how a pool quietly
stops rotating while looking healthy"*, written in the change that shipped it. The test passed
because it constructed the wire string by hand.

**Evidence needed.** One real run with a deliberately invalid model key, capturing the agent
container's actual output and exit code. Then the mapping is written *from the observation*, in the
harness adapter. Guessing the pattern is worse than the gap: it would pass a test built from the same
guess and retire nothing in production.

**Guarded by** nothing any more: `spire-arch`'s `CredentialRefusalHasNoProducerTest` failed the build when a
producer appeared, and was deleted with the first one (harness reviews step 3). **Narrowed:** a unit whose
credential sits in a model proxy (every unit by default) now reports `CREDENTIAL_REJECTED` when
the model proxy saw a 401 on a model call path and the agent failed (`ModelProxyResults`). The worker
half is proven by `RunLauncherModelProxyTest`, the orchestrator half (marking the run's pool member) by
`RunResultSagaTest`. **Proven live once, for an API key** (2026-11-09,
docs/factory/HARNESS-REVIEWS-3-ACCEPTANCE.md): the stored key `factory-openai` was invalid at OpenAI, and review run
`review-99-517cb4764848-60948e1e:1` on `spire-test` failed `CREDENTIAL_REJECTED` after six `POST /v1/responses -> 401`
lines, and the pool member was marked `rejected_at` 2026-11-09 11:58:13 UTC. A seat's refusal
(`/backend-api/codex/responses -> 401`) has no live run and is proven against fakes only. An unproxied unit still has
no producer.

**Tracked in** `techdebt/spire-orchestrator/4-2-no-harness-reports-a-rate-limit-so-the-pool-only-heals-by-hand.md`.

### A2. The rate-limit half has no producer either

Same shape, same fix, same evidence — a provider response that states a retry-after. Until then
`SPIRE_RUN_CREDENTIAL_RATE_LIMIT_DEFAULT_SECONDS` applies only when an operator rests a member by
hand.

### A3. Code context resolves nothing in the containerised e2e stack

**The claim.** `spire-context-code` contributes resolved definitions to a review.

**Why nothing catches it.** Context providers fail **soft**, so a provider that resolves nothing and
a pull request with genuinely no context are indistinguishable. The e2e probes are disabled with the
failure unexplained. The first diagnosis offered — an SSRF guard refusing site-local addresses — was
**false**, and reached five documents before anyone read the guard.

**Evidence needed.** A reproduction in the e2e stack with the resolution step instrumented. The
operator-facing risk outlives the specific bug: a silently failing context provider looks exactly
like a repository with nothing to retrieve.

**Tracked in** `techdebt/global/3-3-code-context-resolves-nothing-in-the-e2e-stack.md`.

### A5. A finished sign-in can be lost silently in a broker outage (M3.5 part F, 2026-09-17)

**The claim.** When an operator approves a subscription sign-in, either it becomes a credential or the
screen says why it did not.

**Why nothing catches it.** The worker publishes the completed sign-in and waits for the broker. If that
wait fails, the credential is discarded on purpose — a lost sign-in costs another sign-in, while a
credential left in a stopped container is readable by anything that can reach the daemon until somebody
notices. A compensating failure IS then sent, and it travels the SAME broker path that has just failed,
so in the outage this exists for it fails too.

What the operator sees depends on WHEN the outage began, and the two are not the same:

- **After the prompt was stored** — the row is PROMPTED and carries an expiry, so the screen counts down
  and then shows a code that has plainly run out. Two minutes past that expiry the orchestrator closes the
  row itself as expired (`HarnessSignIns.resendUnclaimed`, 2026-09-23).
- **Before it** — the row stays PENDING. Since 2026-09-23 (review of PR #168) the orchestrator re-sends
  an unanswered start every 30 seconds, and closes the row as
  `sign_in_not_started` if no worker has shown a code within six minutes (a four-minute start window, carried in the start itself, plus two for the code to cross the bus). A worker that cannot
  start a unit reports nothing, because another worker may hold it. So the screen no longer says "starting the sign-in" for ever; it ends within
  the wait.

Both now end on their own, without the broker. What is still lost is the credential itself: a finished
sign-in whose result cannot be delivered is discarded, and the operator signs in again.

**Evidence needed.** None — this is a deliberate trade, not a suspicion. Closing it means a durable
terminal record the screen can read without the broker, which is the same transactional-outbox treatment
A4 names and which M3.5 does not build.

**No credential is exposed in any of these paths.** What is lost is the sign-in and the operator's time.

### A4. The comment the factory writes on a prepared ticket can be lost (M3.5 part C, 2026-09-16)

**The claim.** When the factory prepares a task from a ticket, it comments on that ticket saying what
it prepared, so a person reading the ticket alone learns the task exists.

**Why nothing catches it.** The comment is posted AFTER the transaction that registers the
preparation, and is best-effort by construction. A process death, a tracker outage or a source without
the COMMENT capability leaves the item correctly prepared with no comment on the ticket. Nothing
retries the CREATION of that intent, and nothing records that it was skipped — a ticket with no comment
and a ticket the factory never reached read the same on the tracker. Once an intent does exist it is
handled durably: the outbox records refused and uncertain states and recovers uncertain writes. The
missing durability is the creation, not the delivery.

Two things bound the damage. The comment is a courtesy: the factory's own screens hold the authority,
and the preparation, the gate and the stored texts are all durable. And the comment's text and the
revision it is enqueued against come from ONE history read, so a replacement landing between them cannot
put one preparation's words under another's authority.

**A posted comment can still describe a composition that is no longer current**, and an earlier version
of this entry said otherwise. The outbox permanently refuses an enqueued comment after any item-revision
or phase change, so a quick approval suppresses a valid notice; and a preparation replaced after the
comment was written leaves the older text already posted. The screens are the authority; the ticket
comment is a note about a moment.

**Evidence needed.** None — this is a deliberate omission, not a suspicion. Closing it means giving
the tracker write the transactional-outbox treatment the other uncertain tracker writes already have
(§"Work-source GitHub label audit and tracker writes"), which M3.5 does not do.

---

## B. Works in tests, never proven on a live deployment

Each has a runbook mode. None has been run by an operator.

| What | Runbook | Why a test cannot settle it |
|---|---|---|
| The corporate CA bundle and proxy reach all three containers | `SMOKE-TEST` **Mode R** | The unit tests prove trust against a *self-signed* endpoint. Only a real TLS-inspecting proxy exercises the JVM half, the `NO_PROXY` list, and a proxy that authenticates |
| `spire-agent-image verify` against a real image | **Mode S** | The IT builds a minimal image around the real entrypoint. A real Codex image with a toolchain is a different size, a different base, and a different `PATH` |
| The whole M1 lifecycle against a real forge | **Mode Q** | Cancel, steer, the watchdog, the push gate and the charge ledger have only ever met a WireMock LLM and a local origin |
| Corporate-only bundle → the failure it produces | Mode R §5 | The documented trap (internal forge works, model API fails) is asserted nowhere; it is the mistake an operator will actually make |
| A private-registry pull | Mode S §4 | Nothing pulls from a private registry in any test. `authFor` and the attachment are unit-tested; the *pull* is not |
| **Codex CLI 0.156.1 in the agent image** (2026-09-23) | none yet | Raised from 0.146.0 so the model list includes the gpt-6 models. Re-checked on 0.156.1: every flag the adapter passes, the API-key login, and the shape of the file it writes (`auth_mode=apikey`). The device sign-in output was then proved by a real sign-in (2026-09-25), and one live `codex exec` on a subscription produced the same `--json` event types and the same five usage buckets. A live API-key build with 11 tool calls (work item 38, 2026-09-27) was parsed end to end, and its usage was the first with a non-zero `cache_write_input_tokens`. The Codex session log's own `total_tokens` equals input plus output, so the cache write is part of input, not extra to it. The adapter had read it as extra and billed those tokens twice (that run recorded about 43% above its cost); it now subtracts both parts from input. Still NOT re-checked: a run whose parts exceed input on a real vendor, which the adapter degrades to an unreconciled total |
| **Codex CLI 0.174.0 in the agent image** (2026-12-07) | none yet | Raised from 0.156.1 so the model list includes gpt-6.1-sol, gpt-6.1-terra, gpt-6.2-sol and gpt-6.2-astra (`codex debug models` on 0.174.0 lists them, API-usable and visible; 0.156.1 did not). Checked on the host's win32 build of 0.174.0, no model call: `codex exec --help` and `codex login --help` keep every flag the adapter passes (only `--remote`, `--remote-auth-token-env`, `--cyber-access-program` and `--trust` are new), `codex features list` still has `plugins` and `apps`, and the binary still carries `project_doc_max_bytes`, `model_reasoning_effort`, `requires_openai_auth`, `chatgpt_base_url`, `wire_api`, `env_key` and `analytics`. NOT checked: the `--json` event types and usage buckets, the device sign-in output, the sign-in file's shape, the model proxy's declared paths on an API key and on a seat, and whether `project_doc_max_bytes=0` still loads no `AGENTS.md`. The next paid run on each payment kind settles them |
| **Codex CLI 0.177.4 in the agent image** (2026-12-15) | none yet | Raised from 0.174.0 so the model list includes gpt-6.3-astra: with an empty `CODEX_HOME`, `codex debug models` on 0.177.4 lists it, API-usable and visible, and 0.174.0 does not (a run on it reports "Model metadata for `gpt-6.3-astra` not found"). gpt-6.3-astra adds a thinking level `persistent` after `ultra`; its model page says "Omit reasoning effort when you use persistent reasoning", and what the adapter's `model_reasoning_effort="persistent"` does is not observed. Checked on the host's win32 build of 0.177.4 against a local listener that answered 401, no paid call: `codex exec --help` and `codex login --help` keep every flag the adapter passes (new: `--cloud`, `--env`; `-c` is now described as "Deprecated. Override a legacy configuration key." but still applied, with no warning on stdout); with every `-c` key the adapter sets, a key run's provider posted to `/v1/responses` with `Bearer TEST-PLACEHOLDER`, the `--json` event types and the `turn.failed` message matched 0.174.0's, and with `project_doc_max_bytes=0` a canary in the workspace's `AGENTS.md` was absent from the request (present without it). NOT checked: a real model answer's events and usage buckets, the device sign-in output, the sign-in file's shape, and a seat run's paths through the model proxy. The next paid run on each payment kind settles them |
| **Codex CLI 0.180.0 in the agent image** (2026-12-30) | none yet | Raised from 0.177.4 for its bug fixes; `codex debug models` lists the same models and levels on both. Both versions ran in `node:22-trixie-slim` as a non-root user against a local fake Responses API, no paid call, with the adapter's flags. Same on both: a key run posts only to `/v1/responses` with `Bearer TEST-PLACEHOLDER`; no other host is called; a canary in `AGENTS.md` is in the request without `project_doc_max_bytes=0` and absent with it; a branch's `.codex/config.toml`, hooks, MCP server and skills are not loaded; the usage keys and the `turn.failed` message of a 401 match; the API-key login file and the device sign-in text (link and code) have the same shape. Different on 0.180.0: a seat run also calls `POST /backend-api/wham/statsig/bootstrap` with the CLI's version and system, which `features.statsig_gates=false` stops (0.174.0 and 0.177.4 accept the key); `--json` adds `tool_call` items around a command, which the adapter puts on the timeline as state changes, and a `severity` on `error` items; `-c model_reasoning_effort` prints a deprecation warning on stderr and still applies (its replacement, `--effort`, is not in 0.177.4). NOT checked: a real model answer, a run through the real model proxy, and a real device sign-in. The next paid run on each payment kind settles them |
| **The rail shows the deployed version** (PR #534, 2026-12-11) | none yet | With authentication on, `OperatorAuthTest` and `AuthResourceRecordsOperatorTest` prove `/api/me` sends `quarkus.application.version` to a viewer or an admin and nothing to anyone else; with it off, `AuthResourceRecordsOperatorTest` proves everyone gets it. And `RailFoot.test.tsx` proves the rail renders it. No packaged image has been seen to show its application version in the rail: a release image should show `v<tag>`, an edge image from docker.yml `v0.0.0-edge.<sha7>` (not its `sha-<short>` image tag), and an image built without `SPIRE_VERSION` `v0.1.0-SNAPSHOT`. The rail keeps the version it read at page load until a reload, and the compact rail (900px or less) hides it with the rest of the foot |
| **Shallow review clones and spread units** (2026-12-15) | none yet | `WorkspaceCloneShallowTest` proves the deepening against a local JGit origin: a merge base below the first depth, a cut above a common ancestor that is not the merge base, a merge base past the 1,600 cap, a deleted head branch; a fork keeps the whole clone, because JGit's object check on its pull ref refuses a shallow fetch. Not seen live: JGit's shallow fetch and deepen against GitHub, GitLab or Bitbucket over smart HTTP and through the fetch proxy; the native `git` in the agent image reading JGit's `.git/shallow`; the time saved (the estimate is half of a 58 s clone, since one commit's files are 290 MB of the 216 MB packed history); and whether an agent misses history below the merge base. `UnitPlacementTest` proves the proxy pod's anti-affinity term; no cluster with several nodes has been seen to spread units with it, and the scheduler weighs it against image locality and free requests |
| **Changelog and What's new** (PR artyomsv/code-spire#570, 2026-12-16) | docs/CICD-AND-PACKAGING.md §12 | `tools/changelog/test/` proves the grammar, the gate, `release` and `check-release` against temporary directories; `ReleaseChecksTheChangelogTest` and `ReleasePrUsesItsOwnTokenTest` read the workflows as text; the dialog, the page and the marker are proven by vitest and `AuthResourceChangelogSeenTest`. Not seen live: the `release-pr` workflow (it can be dispatched only once it is on master) and its `RELEASE_PR_TOKEN` scope, CI starting on the pull request it opens, release.yml's `check-release` on a real tag and its `body_path` release body, and the dialog's corrected place. The dialog opened on `spired.dev` after a real upgrade on 2026-12-16, but at the top of the page with its first lines cut off. It is now drawn on the body (PR artyomsv/code-spire#583); a test proves only its place in the DOM, because jsdom has no layout. Evidence: the dialog seen in the center of a real browser window |
| **Big GitHub diffs** (2026-12-14) | none yet | `GitHubPagedDiffTest` proves the paged read against a WireMock GitHub: three pages for 305 files, no `/files` call when the one-call diff works, a pure rename with no hunks, a no-patch file with changed lines as `tooLarge`, and the refusal above 3,000 files. Nothing was measured on GitHub: that a file-count refusal is HTTP 406 (the adapter's older assumption, kept), that `/files` serves every file of a 305-file pull request with `changes` 0 on a pure rename, that a too-large patch arrives as a missing `patch` and never as a cut one, and that 30 paged calls fit the worker's ack budget and the rate limit. A cut patch would read as a whole one. Nor was it measured that `changed_files` equals the number of distinct paths `/files` lists for an unchanged pull request: if GitHub counts them differently, every paged review is `truncated` and never approves. The first live case is a Re-run of the 305-file pull request that failed on 2026-12-14. On GitHub Enterprise Server the limits may differ. The default of 500 for "Max changed files" is proven by `CapPolicyTest` only; no upgraded deployment has been seen to refuse on it |
| **Runs pinned to the image their model list came from** (M3.5 part M, 2026-09-23) | none yet | Choosing the pin is unit-tested against given daemon answers, and one real-daemon test pins a LOCAL build by its image id. No test pulls a registry image and pins it by its registry digest, and none runs two workers. So "two workers holding different images under one tag run the same one" is argued from the code, not watched. A local-only image is pinned by an id that exists on one daemon only: on a second worker such a run fails to pull — by design, but unobserved |
| **A build paid by a Codex subscription** (M3.5 part F, 2026-09-25) | none yet | Tests prove the emptied refresh token, one seat per account, seat rotation, the unmetered charge lines and the file the adapter writes. One live `codex exec` accepted a file with its refresh token emptied, three hours after sign-in with the id token expired. One item build then ran on a seat (work item 37, 2026-09-27, [M3.5 acceptance](factory/M35-ACCEPTANCE.md)): real token counts, recorded `UNMETERED` at cost 0. It reported no cache write, so whether a subscription run reports one is not established. NOT observed: two builds using one seat at the same moment (seats are shared by the operator's decision of 2026-09-26; whether the vendor accepts two sessions of one account at once is unknown), a run that outlives the access token (10 days; the orchestrator now renews a seat 3 days before expiry — tests use a local token endpoint, and the first live renewal is recorded in the M4 verify acceptance), whether the vendor's CLI ever tries to refresh mid-run with an empty refresh token, and whether `tokens.account_id` is stable across sign-ins of one account |
| **Run-worker log lines are scrubbed of run secrets** (review of PR #178, 2026-09-25) | none yet | `SecretLogFilter` is unit-tested on a JBoss log record and its console configuration is asserted. Not observed: the filter on the JSON console handler of a running worker. And by design it cannot scrub a unit this process did not start: after a worker restart, the watchdog's log lines about an older unit carry that unit's secrets unscrubbed, as `RunFailures` already states for failure details |
| **GitHub review fallbacks and the dismissal** (ADR-047, 2026-10-15) | none yet | WireMock and fakes prove the self-authored refusal (422 "own pull request" → posted again as Comment), the rejected anchor (body only, then inline one by one, then a body update), the dismissal of the bot's own standing Request changes when the setting is off, the crash window between a review post and its idempotency mark (the review is found again by head and header), and the reviewer request refused for a non-collaborator. The dismissal met GitHub on 2026-10-18: on `spire-test` PR 55 a re-run with the setting off posted Comment review 5563717456 and dismissed the bot's own Request changes 5554693017 with a message naming the new review (`factory/GITHUB-REVIEWS-ACCEPTANCE.md`); the look-first on a redelivery is proven by the same re-runs. The rest has not. Evidence needed: a PR opened by the reviewer account; a finding whose anchor GitHub rejects; a worker killed between the post and the mark; a reviewer login that is not a collaborator. Whether a dismissal needs write access is API knowledge, not measured. GitLab and Bitbucket native reviews are absent by design. A legacy summary issue comment posted before this slice stays on the PR unchanged beside the new review; nothing edits it (M-10) |
| **The factory land gate at Block approval at Major or Minor** (PR #420, 2026-11-14) | none yet | `WorkReview` tests prove a MAJOR-only review holds land at Major and completes at Blocker. The verdict at both levels is live on `spire-test` #106; no factory item has landed, or been held, at a level other than Blocker. |
| **Verdict labels on GitHub** (V120, 2026-11-24) | none yet | A WireMock GitHub proves the label calls: the target added, other `review: ` labels removed, unrelated ones kept, a missing label created after a 422 or 404, nothing written when the label is already alone. Fakes prove the worker labels from the decided verdict only when the setting is on, and that a label failure leaves the review posted and raises `REVIEW_LABEL_FAILED`. The once-per-run record that stops a redelivery from labelling again is proven against an in-memory claim store; a claim or record that the store refuses is proven against a fake that throws (the review is still reported, with the label failure); a worker that dies between the label call and the record, or whose record cannot be written, labels again on redelivery, which is argued, not exercised against a real database. Not observed on a real forge: whether GitHub answers 422 or 404 (or creates the label itself) for an undefined label, the reviewer account's permission to create a label, and the ordering of two reviewers labelling one pull request. Live proof pending on production (`spired.dev`, `artyomsv/code-spire`): a pull request with `review: requested` ends with only `review: approved` after an approving review, and one with a blocking finding ends with only `review: changes-requested`. |
| **The review waits for required checks** (2026-12-13) | the main path, 2026-12-14 | WireMock tests prove the GraphQL rollup read with its pages: the required checks counted when there are any and every check of the same answer otherwise, an EXPECTED status as pending, a replaced cancelled run dropped within one workflow only, a missing field, list, commit or page, fewer checks than GitHub's own total, a check sent twice, or a cursor that does not move failing the read, a changed target branch failing it, a refusal falling back to the REST read and a fault not. `ChecksReaderTest` proves the wait counts those checks through the real `ReadOnlyLander`. Read live with an owner's token on 2026-12-14: the query on two pull requests, and the rollup's runs equal to the REST read's on five commits (one with a re-run job, one with ten replaced cancelled runs), and GitHub's total equal to the checks it sent on seven pull requests (the longest 329 checks on four pages). Live on 2026-12-14 on the dev stack with the reviewer's own token (spire-test #120, API review): with a ruleset requiring one Actions job, the review started one second after GitHub's `check_run` webhook for that job, with an optional job red, another running and a status pending; with the ruleset gone, the next head waited for every check and was skipped on the red one, with `review: ci-failed`; with the ruleset back, the same head was revived and reviewed with no new commit. Not proven live: classic branch protection, a required status (not a check run), a rollup of more than one page through this code, and which error type GitHub gives a token that may not read the rollup (`FORBIDDEN`, `INSUFFICIENT_SCOPES` and `undefinedField` are named from memory, not seen in an answer; a refusal of any other type would hold the wait to its timeout). Known gap, closed 2026-12-20 (the row below): a required check that has reported nothing is not in the rollup and is not waited for (as before this change). Known gap, still open: a status GitHub evaluates on the test merge commit rather than the head is not seen; since 2026-12-20 a required one holds the wait to the timeout instead of being ignored. Known gap: a pull request moved to another target branch with the same head after its checks were read is reviewed, and may be approved, on the first branch's required checks; the GitHub ingress makes no review event of a retarget, so this holds at any time during or after a review, and GitHub's own merge box still enforces the new branch's required checks. |
| **A required check that has not reported is waited for; "Wait for"** (V151, 2026-12-20, artyomsv/code-spire#627) | none yet | WireMock tests (`GitHubRequiredChecksTest`) prove the requirement read and its use: a ruleset context with no report counted pending in the total and named, an empty rollup with a requirement pending rather than check-free, a check-free head on a branch that requires nothing counting none, a late report counted once, "Required" counting the required checks and "All" the optional one too, "All" counting a missing requirement too, a check from another app than the pinned one not meeting it and one from the pinned app meeting it, GitHub's own `isRequired` still counted, classic protection's contexts required and `enforcement_level` `off` requiring nothing, a protected branch with no protection in the answer and a refused rules read failing the read (no fallback to every check), and the target branch the same answer names (a slash in it encoded). `GitHubRequiredChecksStrictTest` proves a flagged run of another app not meeting a pin, two pins on one name counted and named apart, a line break in a name read as a space, and a `workflows` rule, a rule with no type, a pin that is not a number and a flagged commit status under two pins on its name failing the read (one pin: GitHub's flag meets it). `GitHubReviewFallbackTest` proves the REST fallback counting a missing requirement pending in both settings, a run of the pinned app meeting it, a branch with no requirement counting every check, a commit status under a pin failing the read (REST names no app for it), and a refused rules read failing the read. Fakes prove the wait: the repository's choice is what the forge is asked, on every read of one reader, and a save during a read is read again in the new setting; a claim made after a save of another setting is refused (in memory, and against Postgres for a repository with no row), the counted set and the missing names reach the verdict, another head's missing names are dropped, an empty rollup with a requirement keeps waiting past the grace, a required check that never reports holds the wait at 1 of 2 and at the timeout starts one review that never approves and whose `ChecksTimedOut` line names the head and the check (a comma in its name included) and does not say "finished", and a late report that completes the checks starts it as usual. Quarkus tests prove the setting through the API (default, round trip, kept across "Immediately" and an older client, per repository, a refused unknown value) and the counts' set stored. Dashboard tests prove the control, its save and reload, and the list naming the set on load and through a live re-read to the end of the wait. **Not proven live:** that the reviewer account's token may read `/rules/branches/{branch}` and `/branches/{branch}` (a refusal holds every wait to the timeout, raising `REVIEW_CHECKS_UNREADABLE`; the fine-grained permission each needs is not measured); that GitHub's branch read reports `protection.required_status_checks` to an account without admin rights; a ruleset in evaluate mode, a bypass actor or a merge-queue rule; a branch that requires a workflow (its waits are unreadable by design and start at the timeout without approving; never run live); a pinned app on a commit status (a status names no app here, so it meets a pinned requirement only through GitHub's own flag). The acceptance run the issue asks for (a fresh head on `master` after the ruleset change, its job completion times against the review's start, with an optional CodeQL job still running) has not run. The REST fallback's requirement read has never met GitHub. |
| **Review waits for CI** (V121, 2026-11-24) | none yet | Fakes prove the rule, each resolution run to completion: a wait instead of a start under "After checks finish", green starting the review, a repeated (sequential) wake-up starting one review, red skipping it through the commit-guarded `SkipReview` with no run and nothing sent (no label with Verdict labels off; with them on, the `review: ci-failed` row below), a new commit waiting again, supersede and close ending the wait, the 60 s grace for a head with no checks, and the 60-minute timeout starting a review that ResultSaga posts as a Comment with the "CI had not finished" notice and no `review: approved` label. Interleavings are proven against fakes by placing the second actor inside the first one's read or send (ChecksWaitRaceTest): two red readers skip once, a timeout and a red reader never both act, a re-run on the same head during a red read or after a claimed skip is never cancelled, a push during a failed send keeps the new head's wait, a paused re-run never overwrites a later push's wait, a late reader's stale snapshot never drops the winning claim, a recovered start of an earlier round sends nothing after a re-run of the same head, an "Immediately" repository takes no lock or row, a waiting run paused before begin never resets a re-run of its head started at once, an admitted run is read by nothing until its header is set up and begun (the caller's begin and the sweep's recovery share one statement that readies the run and sets its header up, so the second, or a paused one, writes nothing, which ChecksWaitStoreTest proves against the real schema; a caller that only ran late finds its own header write fenced, which ReviewHeaderFenceTest proves; the recovery writes the head, status and run token, not the title), an earlier round's timeout hold never holds a later run of the same head, and a round that cannot be read during the verdict never approves or labels approved, a paused re-run begins nothing after a newer run of the same head started (the reviewer's interleaving with the newer row completed), an admission that failed after the aggregate accepted its run is recorded by the event's redelivery, and a claim left by a lost broker ack (start, timed-out start, skip) is finished by the next sweep. That is single-threaded: no test runs two resolvers on two threads or two orchestrator replicas against one database, and no test kills a real process; the store's claim, round guard and due-time SQL are proven sequentially against the real schema (ChecksWaitStoreTest). A restart can send a run's FetchDiff twice (after the send, before the claim completes), relying on the stale-run guard. The header fence (`review_status.run_round`, initialised once per round) is proven against the real schema: a readying never replaces a header a later round wrote (ChecksWaitReadyFenceTest), including with two real connections where the readying waits on the newer run's uncommitted header write and, once it commits, writes nothing; the caller's header write for the same round, blocked on two real connections while another connection held the row with that round readied and skipped (written as the readying and the skip write it, not by the production readying), writes nothing once it resumes, and done afterwards writes nothing either; a readying after the caller's header keeps its token; an earlier run's late header write never replaces a later run's (ReviewHeaderFenceTest); the event-log round fence on readying, claims and the waiting status (ChecksWaitStoreTest). The opposite order, a readying that holds the row while a newer run's header write waits and then replaces it, rests on PostgreSQL's row-lock re-check and is not driven by a test, and no test runs the whole saga on two threads. A failed check read is recorded on the wait (ChecksWaitStoreTest, against the schema) and raises `REVIEW_CHECKS_UNREADABLE` (AttentionChecksWaitTest), and the timeout's notice then says the checks could not be read (ResultSagaChecksTimeoutTest); which token scopes a real GitHub refuses is not observed. Known follow-ups, not fixed: (L2) a redelivered pull request event after a switch to "After checks finish" can record a wait for a run that already started at once; (L3) check events of unregistered repositories write a "not registered" row and refresh the bell; (L4) a started wait's "reviewing" status is written after the round lock and unfenced, so a crash or a new commit in between can leave the wrong status; (L6) "all checks finished" is one snapshot, so a workflow that starts after another finished can be missed; (L7) every status event, and since 2026-12-13 every finished check run, reads the forge on the ordered repository consumer, with no debounce: one query for each event while a review waits for that head (a busy head with twenty jobs makes about twenty), so a pull request event behind a burst waits for them; marking the wait due and leaving the read to the 30-second sweep would join them (deferred in the review of artyomsv/code-spire#544). Not observed on a real forge: GitHub delivering `check_suite` and `status` to a repository webhook with those events selected, the reviewer account's token reading statuses and check runs (the land path's read, so far run with a factory or reviewer token on spire-test), and the timeout firing up to 5 minutes after 60 (the sweep's interval). Live proof pending on production (`spired.dev`, `artyomsv/code-spire`): a pull request with a green build is reviewed only after CI finishes, and one with a red build shows "Skipped: checks failed" with no review and no charge. |
| **A red build sets `review: ci-failed`** (`LabelChecksFailed` / `ChecksFailedLabelled`, 2026-11-27) | the label, 2026-12-14 | Fakes prove the orchestrator sends one label command for a red skip with Verdict labels on and "After checks finish", none with labels off or after the repository switched to "Immediately", and none from a recovered skip whose run was already ended; and the worker sets the label and drops the other `review: ` labels while the head is the skipped commit, writes nothing when it moved or cannot be established (absent, blank, short or a different full SHA), never calls the forge twice for one run (a recorded stale or failed outcome stays), and reports a forge failure by kind and HTTP status without its response body. Quarkus database tests prove the label failure is written only for the run's own `run_round`, and that a dashboard Re-run keeps the run's `LABEL_CI_FAILED#<round>` receipt while clearing the other claims, so a replayed old command reports its recorded outcome. Applied live on 2026-12-14 on spire-test #120 (a red head with Verdict labels on). Not run live: a push or a Re-run after it. The head read and the label call are separate requests, so a push between them can still be labelled (the next review's verdict label replaces it). **Known window:** a dashboard Re-run on the same commit while an older ci-failed write is still in flight can land the label after the new review's verdict label (the head did not move, so the head check passes); the next review or label fixes it. A crash after the skip ended its run and before its label command was sent loses the label (best effort; the recovered skip sends none). Evidence needed: after a live red build with Verdict labels on, a push, then a Re-run. |
| **A green re-run of a skipped head reviews it** (ADR-047 amended 2026-12-10) | none yet | Fakes prove the revival (SkippedRunRevivalTest, SkippedRunRevivalGatesTest, SkippedRunRevivalRecoveryTest; the author check in PullRequestAuthorsTest and PullRequestAuthorsStoreTest): a green webhook read of a skipped head of an open pull request revives it through the aggregate (`ReviveReview`, trigger `checks-passed`), clears the worker's claims on that head, and the new round waits for its own checks and starts on their green read; the sweep does the same with no webhook; red, pending, or a green read of a closed pull request leaves the skip; two resolvers revive it once (the `reviving` claim); a dashboard Re-run or an archive placed inside the forge read is never followed by a revival (the checks under the round lock); an operator's Stop, a new commit, a closed pull request on the review row, an archived review, Observe mode, an author no longer allowed and a missing reviewer account revive nothing; past 24 hours the sweep stops reading and a webhook still revives; under "Immediately" the round starts at once. A crash after the aggregate accepted the round, before its wait or its start was recorded, is finished by the sweep, in the start mode fixed at admission and only for a round a revival started (a dashboard Re-run on the same head is never taken); an immediate start is sent under the lock only while its round is current. The decider's condition is ReviewLifecycleReviveTest. Against the real schema: the claim, the first recheck 15 minutes after the skip, the window and the moves (ChecksRecheckStoreTest), the narrowed claim clear, the round-fenced skipped status and the revived round's header naming its own head (RevivalWritesTest). Single-threaded, like the rest of the CI wait; the round lock and the claim are not raced by a test. **Known costs:** every `check_suite completed` or final `status` on a skipped head reads the forge once more (worsens L7 above), and a skipped head is read up to 96 times a day by the sweep, a closed pull request included until the read sees it closed. The `review: ci-failed` label stays until a later round sets a verdict label; a revived round whose assessment is Comment sets none, so the old label remains, and the label window above is now reachable with no person in the loop. A flap (red, green, red, green) charges nothing until a review runs. A recovered "Immediately" start may be sent twice when the crash came after the send; the stale-run guard and the worker's claims keep it from running twice. Evidence needed: live on `spired.dev`, a pull request whose only red job passes on a re-run is reviewed with no dashboard click. |
| **A cancelled run replaced by a newer run of the same check is not counted** (PR #537, 2026-12-11) | none yet | SupersededCancellationsTest proves the shapes read live from stukans/monorepo `af8bbec` (ten workflows, each with a cancelled and a passing workflow run of the same `workflow_id`): an older cancelled run beside a newer run of the same workflow and job name is dropped; beside the same name in another workflow, beside another name, or as the newest run it stays; an older failure stays; an Actions run whose workflow is not known is never dropped; another app is keyed by its id and name. GitHubLanderSupersededRunsTest proves it against a WireMock GitHub: the workflow read, a refused read (403) that keeps the cancelled run red, a 502 or a rate-limited 403 that fails the read, and no workflow read without a cancelled run. Not proven: that a run id always grows with creation (observed on that commit only), that the spired.dev reviewer token holds `actions: read`, and a head with more than 100 workflow runs (the rest stay red). Evidence needed: live on `spired.dev`, a pull request whose workflow run is cancelled by a newer one on the same commit is reviewed after the newer run passes, with no dashboard click. |
| **A failed job of a cancelled workflow run is not counted** (branch `fix/lifecycle-follow-ups`, 2026-12-14) | none yet | SupersededCancellationsTest and GitHubRollupChecksTest prove the shape read live from artyomsv/code-spire `18f64dc5`: a job that sums up the others failed in a cancelled workflow run 11 minutes before the newer run started the same job. It is dropped beside its newer run, read as still running while the newest run of the workflow works, and kept when that run ended without the job, when nothing newer runs, and when nobody cancelled its own run. Not proven: the moment in which GitHub already shows the failed job and not yet the workflow run as cancelled. Evidence needed: a pull request whose workflow run is cancelled by a duplicate on the same commit gets no `review: ci-failed`. |
| **Repository agents in Economy** (review agents increment 1, 2026-12-05) | none yet | Unit tests prove the classification (`kind: agent` is never a rule; another kind is skipped), validation, path selection, the cap of 4 (now the General setting "Max repository agents per review", 0 to 16, default 4: increment 2), the budget order, the locked lead in the API system text and in `/inputs/agents-<name>.md`, the unchanged prompt with no agent, and the severity cap failing closed on an untagged or unknown finding. Not observed: a live review with an agent file on a forge, and whether a model tags its findings with the agent's name reliably. **Known residual:** in one combined call the `agent` tag is model text, so a repository agent's finding the model tags `security` or `correctness` escapes the cap; separate runs (increment 2) tag in code. Evidence needed: a TEST migrations agent on `spire-test`, one API review and one harness review, and the findings' tags read back. |
| **Review agents' building blocks for separate API runs** (review agents increment 2a, PR #501, 2026-12-06) | none yet | Unit tests prove the agent plan per depth and `run:`, the diff and rule slices, the separate agent's prompt (system and first user message equal across agents, the agent's text last), the merge and dedupe, the comma tag in the agent cap, the `agent_failed` hold, and that the setting caps the agents once on both paths. Nothing calls the plan, the slice, the agent prompt or the merge yet (2b does), so none of it has run in a review. **The second user message and the Anthropic cache marker are proven against a fake `ChatModel` only:** the request LangChain4j builds is captured, never sent. That LangChain4j 1.24.0 maps `UserMessage.attributes()` `cache_control=ephemeral` to a cache breakpoint on the message's last content, and sends two consecutive user messages as two messages, was read in its sources (`AnthropicMapper.toAnthropicMessageContents`, `toAnthropicMessages`), not observed. Not known: whether Anthropic, an OpenAI-compatible endpoint or Gemini answers as well with the agent's text in a second message, and whether the cache is read (`cache_read_input_tokens`) by the agents of one review that start in parallel. Evidence needed: 2b's live Standard review on Anthropic with the usage read back per agent, and 2c's replay. |
| **Separate review agents on the API** (review agents increment 2b, PR #502, 2026-12-06) | artyomsv/spire-test#120 on the local dev stack, Thorough, 2026-12-17 | CI proves the depth and failure settings, the lead's plan (Economy with no `run: separate` file is today's single call, claim and charge ref), each agent's claim, tag, caps and encrypted answer, the fan-out row, per-agent charges, the spend gate per dispatch, one retry, the deadline sweep, the merge and the failure policy, all against fakes and a test database. **Live at Thorough on 2026-12-17** on the local dev stack: "Re-run as full review" of artyomsv/spire-test#120 on the API path (Anthropic `claude-sonnet-5-5`) ran four agents (security, correctness, rules, tests), each charged on its own: `REVIEW` @security 2,229, @rules 2,457, @correctness 2,675, @tests 2,868 millicents, then `RECONCILE` 456 and `VERIFY` 921, 11,606 in all. The review completed in about 20 s with 0 new findings and posted `APPROVE`; the body named "Agents: security 0, correctness 0, rules 0, tests 1", and the self-check removed 1. The same body printed the agents line under the heading "Rule files:"; it now has its own "Agents" heading (proven by tests only). **No live review has run at Standard:** there only repository agents run separately (`AgentPlan.forApi`), and spire-test has none. Known limits: N agents of one review pass a spend gate that sees none of their charges yet, so a cap can be overshot by N−1 calls; two copies of one attempt find one claim and pay once; a worker crash mid-call fails that attempt: its copy after the lease settles it as `the call's outcome is unknown`, not retryable, without another request (the dead request may still have been billed by the provider, uncharged here); the agents start in parallel, so the first wave writes the prompt cache rather than reading it (measured live on 2026-12-17: each of the four agents wrote the same 7,964-token cached prompt and none read it, about 1,991 millicents per agent, about 69% of the review); on Gemini the agent's text is appended to the one user message; a `MergeFindings` sent again fetches the compare diff for the scope bound again (only the first `FindingsMerged` is applied); `cs.agent-reviews` is created by the broker's topic auto-create, as `cs.review-runs` is. A worker that stored an answer and died before announcing it is recovered by a replay-only `GenerateAgentReview` (`replayOnly`, no credentials), sent a claim lease after the deadline (`spire.review.agent-claim-lease-seconds`, default 900, which must match the worker's LLM timeout plus 300 s), when no call can still store an answer, and again each lease while the entry stays silent, up to the ceiling three leases after the deadline (a replay is a send, not a delivery); it passes no spend gate and no provider or account check, and the worker only announces what its claim keeps for that attempt, never claims and never calls the model. The agent lane acknowledges a record only after its answer or failure was announced: a failed read or announcement nacks it to `cs.dlq`, and the next replay asks again. A sent entry fails at the ceiling once its last replay is a lease old, or a lease after the ceiling if no replay could ever be sent. The paid re-send 120 s before the deadline stays, gated, and is never sent past the deadline. So a dead agent now fails three leases after the deadline (6,300 s at the defaults). Proven against fakes (a stand-in worker in `AgentRecoveryTest`, the real worker in `AgentReviewWorkerClaimTest`) and a test database only. **Assumed, not enforced:** the worker's store lands within its claim lease, the two clocks agree within the LLM timeout, and a replay waits less than a lease in the agent lane's queue; a replay answered later is charged but its findings are not merged. A worker that is slow, not dead, and finishes after a copy settled its claim stores nothing: the store is a compare-and-set on its own attempt's unposted claim (`storeOwned`, issue #503), so the settled failure stays, the late answer is never announced, and its usage is not charged although the provider billed it (proven by fakes and a test database only). A paid answer whose store fails is tried three times (`AgentOutcomes.STORE_TRIES`), and a store that committed before its connection failed is recognised by its own ciphertext, never overwritten; one that still cannot finish keeps the paid claim, announces nothing and nacks the record, so a later copy replays a committed store or, after the lease, settles the claim as `the call's outcome is unknown` (that answer and its usage are then lost; proven by fakes only). A failed attempt keeps its failure on the claim and a copy of the same command re-announces it (even a large-prompt timeout marked not retryable); the claim records its owning attempt (worker V6), so only the next attempt the orchestrator dispatches calls again, an older attempt's late copy never takes the claim back, and its delayed cleanup never deletes a newer claim; a closed fan-out is kept (V133 `closed_at`) so a plan redelivered after the merge was handed on opens nothing. Fan-outs closed before V133 were deleted and keep no receipt. Proven by fakes and test databases only. A worker from before `replayOnly` reads a replay as a paid command; sent a lease past its `notAfter`, it replays a stored answer or answers "expired" and makes no call (by reading, not by a test). **Upgrade order: roll the orchestrator before the review worker.** A worker plans separate agents only when the `GenerateReview` says its orchestrator holds a fan-out (`ReviewAgents.separateRuns`); from an older orchestrator it reviews in one call with every agent combined, so a mixed rollout never leaves a review waiting (proven by tests only). Evidence needed: a Standard review on `spire-test` with a repository agent and each agent's charge read back, and the 2c replay's recall and cost per depth. |
| **Review agents on a harness, the worker half** (review agents increment 3a, 2026-12-07) | none yet | Unit tests prove the harness plan per depth behind `ReviewAgents.separateRuns`, each entry's input files (every rule file; only its own agent file; `reported-findings.md` for a separate agent on a re-review), the entry finish (tag set in code, rule and agent caps, no 7a), the encrypted answer under `harness:agent:<name>#<round>` and `harness:lead#<round>`, the merge reading them, and the per-agent prompts. **No orchestrator sends an entry yet (3b does), so none of it has run in a review.** Not known: how git's `:(glob)` pathspec treats a rename whose old path is inside the agent's slice and whose new path is not (the API slice matches either path); whether a model asked for one lens keeps to it; and whether the replay's token line (`tokens used`) is what every Codex CLI prints. The replay's de-duplicated count uses `agents.mjs`, a port of `FindingMerge.sameDefect` that can drift from it; only the cases shared with `FindingMergeTest` pin it. Evidence needed: the per-agent replay (owner-approved run count), then 3b's live Thorough review on `spire-test`. |
| **The API replay's reasoning effort override** (`REVIEW_EVAL_REASONING_EFFORT`, PR #511, 2026-12-08) | none yet | Unit tests prove the setting's reading, its refusal on `anthropic` and `gemini` before anything is read, the profile and the effort recorded (none on a native provider), the refusal of a tag holding another effort (a file without the field is refused because its effort cannot be established), and, against a local HTTP stub, `reasoning_effort` in the request body from the environment setting. **No replay has run with an override**: whether a vendor accepts each effort on each catalog model, and what it changes in cost and findings, is unmeasured |
| **OIDC sessions actually renew instead of re-authenticating** | **Mode J check 11** (2026-09-10) | The bug it fixes needs a real browser, a real Keycloak and **fifteen elapsed minutes**. No suite here has any of the three: there are zero WebSocket client tests, and nothing observes a token reaching its `exp`. `OidcSessionsAreRenewedTest` asserts the four `application.yml` files *say* renewal is on — it cannot assert Quarkus *does* it |
| **Operator names on a live realm** (2026-11-15) | none yet | `/api/me` recording the operator and dropping an email `preferred_username` is proven by a unit test with a hand-built JWT and a `@TestSecurity` test that has no JWT; no real Keycloak token has been through it. |
| **A declined reply clears "responding"** (`FollowUpDeclined`, 2026-11-26; per reply, V122 `review_answering`) | none yet | Worker tests prove each quiet exit of `FollowUpWorker` and of `HarnessReplyWorker`'s prepare emits the event with its reason; saga tests with fakes prove the orchestrator finishes the decline's own reply (and a `FollowUpPosted`'s own reply, or every mark for one with no triggering comment), files the line under the root (none for `ALREADY_ANSWERED`) and counts no turn, and that a close or merge clears `answering`. `AnsweringMarksIT` proves the reply set against Postgres: with A and B outstanding, B's decline (through `FollowUpEndings`) keeps the mark and A's posted answer takes it down, in either order; a repeated ask or result changes nothing; a mark with no reply row is ended by any result; a clear naming no comment and a new run drop every row (the trigger), so a stale row cannot raise the mark later. `ReplyEndingsIT` proves the history and the `updated_at` bump against Postgres (a timestamp, not the frames a dashboard receives or how many): B's decline while A is answered files one line, keeps the mark and bumps `updated_at`; a repeated decline, one after the posted answer, one after a newer ask and one after the close file nothing (and the repeat bumps nothing); `ALREADY_ANSWERED` ends its reply with no line and is broadcast; a posted answer while another reply is outstanding and a cap notice are broadcast; a decline line that fails to insert rolls the reply's removal back (no broadcast), and the redelivered decline then files exactly one line, naming its comment. `ReplyEndingBroadcastsIT` counts the frames: a posted answer, a refused launch, a refused result and a failed result run on the real `AnsweringMarks` and `ReviewProjection`; only the socket is a stand-in, and it counts a frame when the `Uni` its `sendText` returns is subscribed, as Quarkus writes it (`CountedReviewFeedTest`: never subscribed counts none, subscribed twice counts two). Each of the four pushes exactly one review frame with the reply row present and again after a close removed it first (the refused launch while another reply keeps the mark, and after a close that removed both); a posted answer with no row ever stored pushes one; a rolled-back ending pushes none. This proves the frames one orchestrator pushes to the dashboards connected to it: a dashboard connected to another replica is not told (the push is process-local), and a crash between the commit and the push loses that frame (the committed state is still served by the next REST read). Render tests prove a conversation ends its pending reply at a decline and shows the reason, stays pending when the first reply's decline lands after a second reply, and, with comment ids, stays pending for C after ask A, ask B, B answered, ask C and A's late decline. Known gaps: two concurrent finishes are serialised by the `review_status` row lock, proven by reasoning only (no concurrent test); a `FollowUpPosted` dead-lettered before the upgrade names no triggering comment and still clears every mark on replay; a decline of a reply asked before V122 has no row and files no line; a harness reply's refusal or failure files its line on every delivery; the dashboard pairs a reply with its ending by `review_event.comment_id` (V122), so replies stored before V122 fall back to the order rule (any later answer ends every earlier one, any later decline one of them, whichever reply the ending names, so a legacy reply redelivered after the upgrade and stored again with its id ends with that id's answer; render and unit tests only, code-quality/M-6); a redelivered `AuthorReplied` whose comment already ended is not pending again, but one stored without an id is. The orchestrator still appends a redelivered reply's line again: the legacy line has no id to match it by. Not observed: the production case (a third person replying without a mention) on a live forge, the event crossing a real `cs.results`, and the dashboard dropping the icon on the broadcast. A reply that dead-letters still keeps the mark until the next review run |
| **The compact reviews list** (2026-11-26) | none yet | Testing Library proves the accessible names (the row's own name carries the status, PR state, responding and findings split), the tooltips on hover, the detail header's marks taking real focus and opening their tooltips, and the row's focus line holding every dropped word. The row is the keyboard stop (`tabIndex` 0, `role="button"`, nothing focusable inside). With index.css parsed in jsdom, the line has exactly one reveal rule (`.row:focus-visible .row-focus-summary { display: block }`) and none of its rules clips, shrinks, positions it out of flow or hides it; with the sheet applied, the line has no `sr-only` class, its computed `display` is `none` before focus, `block` while the row has focus (with no clip, clip-path, absolute position, 1px size, hidden visibility or hidden overflow) and `none` after blur. jsdom 31 matches `:focus-visible` on any focus, so a test cannot tell keyboard focus from a click. The severity badges' text contrast is computed from the theme tokens (`sevbadge.contract.test.ts`: at least 9.9:1 on the panel and a hovered row in both themes; a faded archived row is not computed). Not seen in a browser: the focus line appearing on Tab and not on a click, its laid-out size on screen, the row growing by one line while focused, the icon colours in both themes, the 5px segments' hover area and highlight, the row's width at 900px and above, and how a screen reader announces the marks inside a row that is itself a `role="button"` (the marks are not tab stops; their names are `aria-label`s, and the tooltips show on mouse hover only) |
| **Lens additions reach a review** (review quality increment 2b, 2026-12-03) | none yet | CI proves, against fakes and a test database, that a repository's addition resolves (its row, else the global one, a blank repository row hiding the global), rides `GenerateReview`, reaches the worker's prompt under its lens, the harness prompt on a first review and a re-review, and the Review page's preview; and that a new worker reads an old command without the member as none. Not proven: an older worker receiving the new command (the claim that it ignores the member rests on the services' Jackson setting, not on a run), any live review with an addition on the API path or a harness, and whether a model follows the locked lead line when an addition contradicts its lens (the lead is an instruction, not a guarantee). Evidence: one live review per path on `spire-test` with a repository addition whose check the diff breaks, the finding cited, and a mixed-version run with the worker one release behind. |
| **The re-review scope bound** (review quality increment 3, 2026-12-03) | none yet | Unit and worker tests prove the rule against fake compares: an added line, a removal point, a rename, a binary file parsed from its diff marker, the same head, a model range ending at the largest integer, an unreachable head, and the harness prepare/finish hand-off; WireMock tests prove a GitLab compare that timed out, has no diff list, or has an empty diff on a changed file (flagged or not) is no compare, and that only a deletion with an empty diff still compares (an empty rename may be an edited rename whose patch was pruned, so it fails open). Not proven: a live re-review on any forge, what each forge's compare returns for a force-pushed prior head (assumed: an error, read as unreachable), a merge from the target branch (no longer widens the bound: since PR #531 the compare is intersected with the pull request's own changed lines; proven by tests only), and a raw GitHub compare on a very large change (the path reads the diff media type, not the 300-file JSON list; a read of 371 changed paths returned all 371 sections, but no completeness check exists, so a missing section would read as unchanged and drop findings below Major). Evidence: a live re-review per forge with a force push, a target-branch merge and a large change, reading the posted summary. |
| **Declined findings** (2026-12-10) | none yet | Unit and test-database tests prove the declined findings on the prior run (newest 40, cut, one line each), their lines in the API review prompt, the harness file and its rule, and that a clipped reconcile keeps `acknowledged`. Not proven: that a model follows the new reconcile rule and marks a decline `acknowledged` (a prompt change; measure it on the next declines in production), that a model reporting a declined finding again is stopped by more than the prompt (no output filter; a cut prompt slot or file can drop the oldest declines), and any of it on a separate agent run (not sent). Evidence: the `review_finding` verdicts of a pull request where the author declines findings with a reason, before and after the deploy. |
| **Round-aware re-review, slice 1** (PR #531, V134, 2026-12-10) | none yet | Built and proven in CI, not live-proven. Unit, worker, saga and test-database tests prove the round count, the setting (default 3, kept by an update that omits it), the level raised from Minor to Major in the verdict, the land gate and the review page, the round line, the late-round filter with its Blocker exception, the delta intersection and the ancestry check (WireMock for GitHub and GitLab). Not proven: any of it on a live forge; the count on a pull request reviewed before the deploy (by a test-database row only); a degraded or partial review counts as a round (deliberate in slice 1; slice 4 decides); the ancestry call against the real GitHub and GitLab APIs (none on Bitbucket); the extra pull request diff read on the harness and merge paths, which fails open. Evidence: a `spire-test` pull request at "Block approval at: Minor" taken to round 3 with one open Minor, and a force push in a late round. |
| **Automatic restart of failed reviews** (V139, 2026-12-12) | artyomsv/spire-test#119 on the local dev stack (Docker), Codex on a seat, 2026-12-12 | Unit and test-database tests over hand-written fakes cover the classification, the schedule, the sweep, the gates and the recovery after a crash. Live on 2026-12-12 on the dev stack (Docker, branch commit `e4102f73`, the run worker from an earlier build) with artyomsv/spire-test#119, a Codex re-review on a subscription seat and "Start review: After checks finish": the agent container was deleted by hand, the run failed about 5 minutes later (`MODEL_UNAVAILABLE`, exit 137), the restart was due 5 minutes after that (the interval was set to its minimum), was admitted 26 s after its due time as a new round, waited for the checks and posted its review with no person acting. A second failure was stopped with Cancel restart: nothing started in the 2 minutes after its due time, and the bell named the review only then. The settings screen refused 4 minutes and saved 5 and 15. Not proven: a restart on Kubernetes or after a real lost node or model outage; a restart of an API review or of separate agents; a second and third restart and the end at the maximum or the window, on a live stack; either switch turned off on a live stack; two orchestrator replicas sweeping at once. Accepted, not tested: a late result of the failed round that arrives after the restart was admitted is told apart only by its round, and the API path's `ReviewFailed` and `ReviewGenerated` carry no round, so it would be applied to the new round (the interval is at least 5 minutes, which makes it unlikely); which failures go away is a judgement, not a measurement; with the defaults the three restarts are used up about 45 minutes after the first failure, so a longer outage still needs a person |
| **Round-aware re-review, slice 4: the round limit and Re-run as full review** (PR artyomsv/code-spire#539, V138, 2026-12-12) | artyomsv/spire-test#119 on the local dev stack, API path (`claude-sonnet-5-5`), GitHub, 2026-12-12 | Live on artyomsv/spire-test#119, which had 7 posted reviews when V138 landed (round_base 0): a push of a Major bug was round 8 at the default limit 8; the Major and two Minors were listed, not posted, and the review posted a Comment with `round_limit` (assessment approve), marked the head and raised `REVIEW_ROUND_LIMIT` (seen in the bell). A plain Re-run on the same head was round 9, made no model call and posted the same Comment; the row was not raised again. The Settings field refused 1 and saved 0; the next Re-run (round 10) approved and released the hold, and the row left the bell. With the limit back at its default, Re-run as full review set round_base to 10 before its run, called the model (with its verify pass), wrote no round line and posted the Major inline with Request changes, the two declined findings kept. A retarget to a copy of main followed by a push was a `retarget` request: round_base 11, `round_target_branch` moved, and the round reviewed the whole change. The posted body's "**Verdict:** approve" line names the assessment, as every hold does today. Not proven live: a retarget on GitLab or Bitbucket, a factory land waiting on the hold, a Blocker posted at the limit, the harness path, and a retarget with no push, which is seen only at the pull request's next webhook (GitHub's `edited` is not read). Unit, worker, saga and test-database tests prove the `LIMIT` mode and its scope on every diff case, the held-back count, the Comment with `round_limit` and the mark before the post, the hold on a later round, the label withheld, the attention row (once, cleared by a reset, gone when merged), the land wait on the held head, the round base and the target branch column, Re-run as full review resetting before its request, and the retarget reset even when the run is declined. A late post of an earlier run on the same head completes no round under V201. A result lacking a matching posting token cannot complete a round. While a reset run is in flight, or after it failed, the review page and the land gate count at the repository's own level until the reset round posts. |
| **Round-aware re-review, slice 3: declined findings** (PR artyomsv/code-spire#538, V137, 2026-12-11) | artyomsv/spire-test#119 on the local dev stack, API path (`claude-sonnet-5-5`), 2026-12-12 | Live on artyomsv/spire-test#119: a reply naming a wrong method got an answer that kept the finding and showed no `DECISION` line; a second reply with the reason the bot asked for was withdrawn and recorded as `FindingDeclined` (reply, stable id), `review_finding` ACKNOWLEDGED/REPLY. The owner resolved the MAJOR thread without a fix; round 6 still sent it to the reconcile, which did not find it fixed, so it was recorded THREAD_RESOLVED, and round 6 approved with "Declined (2)" naming both, handles in code spans. A Re-run on the same head with nothing open posted round 7 with no model call (no new charge row) and the same approval. Not proven live: a reconcile `acknowledged` decline, a withdrawal or a resolve on a harness, a BLOCKER refused, the match filter dropping a finding on a real round. THREAD_RESOLVED is GitHub only: GitLab and Bitbucket return no resolutions. The match compares the line where the finding was declined, not the forge's current line, so a match by place needs 50 % shared words. Thresholds tuned on 18 collected pull requests without line numbers (the place rule unmeasured): 1 repeat among the 20 closest pairs. A harness Re-run with nothing open still makes a paid run. The decline's handle is the one seen when it was declined. Until branch `fix/decline-keeps-open-findings` (2026-12-15) a decline dropped every other open reconciliation entry, so artyomsv/spire-test#122 approved with two MAJOR open; the fix is proven by `ReviewProjectionDeclineIT` only, not live. |
| **Round-aware re-review, slice 2** (PR #535, V136, 2026-12-11) | spire-test #119 on the local dev stack, 2026-12-11 | Live on spire-test #119 (four rounds): a Codex seat review read `git diff <prior head> HEAD` beside the whole-PR diff in round 2, resolved the fixed finding, kept the two open ones and reported one new finding only in the new file; round 3 deleted that file again and the agent read both diffs and closed its finding; round 4 on the API path (`claude-sonnet-5-5`) reported one new Major on the new hunk only. The same test found the "Reviewed the changes since" line missing (now written from `ReviewResult.deltaFrom`, proven in CI only), and a model that graded a `double` money type MINOR although the repository rule calls it a BLOCKER (one sample; the BLOCKER valve depends on the model's grade). Before the live test: built and proven in CI. Unit, worker and test-database tests prove which change each round reads (the delta from round 2 only after a complete posted review, the whole change otherwise), the round text in both system messages and the separate agents' shared one, the harness preamble per round with its fallback line, the launch reading the round itself, the prepare's `deltaFrom` (ancestor confirmed, pull request files touched), the commit-id check before a head reaches a prompt or a shell command, and V136's two flags. Not proven: that the model reports fewer findings off the delta (the slice's purpose; measure new findings per round and the "not posted" counts on the next long pull requests), that it follows the "as written" reconcile rule, a live harness agent running the delta command or its fallback, each agent's own compare under a fault (that agent then reads the whole change, a cache miss), harness agent-entry runs (they keep the merge-base command), and Bitbucket (no ancestry read, so no path ever gets a delta there). Known gaps: after an incomplete round the model reads the whole change, but the slice 1 filter still lists, rather than posts, a new finding off the lines changed since that round's head, also on a file that round never read (slice 4 decides with the reset); a path-limited repository agent whose files did not change reads its whole slice, so before the threshold it can still raise new Majors off the delta every round. After the review of PR #535 (proven against fakes and the test database only): the forge-cut and other-run completeness checks, the target head kept per posted head and its ancestry check (a Re-run clears the worker's claims, so the round after it reads the whole change; a target branch moved back between a review and its post is not seen), the delta's patches cut to the pull request's own hunks, and the harness agent following the overlap rule of its two diffs (a prompt rule only; the finish still bounds the answer to the pull request's lines). The whole-change harness command shared by the first review, agent entries and replies still puts the target ref in the shell unquoted, as before this slice. After the second review of PR #535 (fakes only): a change since the last head that is not all the pull request's own (a target merge, or an undone change) sends no delta, so a round after a merge from the target branch reads the whole change; renames and deletions made in both diffs are sent; the target head read is one try outside the host's circuit. Known gap: completeness reads the forge cut that `DiffFetched` measured; a forge that cuts the same commit's diff only at generation is not seen (one round then reads the delta). A rename counts as the pull request's own only when its diff shows the same rename. |
| **Repository rule files** (review quality increment 4a, 2026-12-04) | none yet | Unit and WireMock tests prove the header (selection, blocking, every malformed form), each forge's folder listing (files only, paging, 404), the fetch limits and budget order, the API rules slot (own budget, whole files, appended to an override without `{{rules}}`), the harness `/inputs/rules-*.md` files and their cap, and that a message from before `ruleFiles` still delivers `.codespire`. Not proven: a live listing on any forge (the GitHub contents answer for a folder, GitLab's tree on a self-managed instance, Bitbucket's `src` listing for a branch with a `/`), a model applying the rules, and the Kubernetes arm with 320 KiB of inputs. A re-review's reconcile and a reply get no rules. Evidence: one live review per forge with a scoped, a blocking, an over-limit and a malformed file, reading the posted "Rule files" note and the agent's `/inputs`. |
| **An API review verifies its findings** (review quality increment 7c, 2026-12-05) | none yet | Unit and worker tests prove the prompt (numbering, INFO and NIT left out, the caps, fenced findings), the answer's parse (only an explicit false drops), the drop count, the fail-open paths (diff, call, answer, cap, model, credential), one paid call per commit and run on redelivery, the VERIFY charge keyed to the sending run outside the stale-run guard, the deadline fallback (one post between the answer and the sweep, on fakes and on V129), and that a harness outcome is never verified. CI's database tests prove V128 admits VERIFY. Not proven: any live verify call, whether a model's check drops the right findings (a check that drops true findings cuts recall), its cost and latency per review, the e2e suite with the new mapping, and a rolling upgrade (an older worker ignores the command). Evidence: a replay of the evaluation set on the API path comparing the rejected share and recall with 7a's, and one live API review on `spire-test` reading the VERIFY charge and the summary note. |
| **A harness review checks its own findings** (review quality increment 7b, 2026-12-05) | none yet | Unit and worker tests prove the prompt text and its place on a first review and a re-review, the count's parse (absent, negative, fractional or unreadable is 0) and that it reaches the result and the posted summary. Not proven: whether an agent follows the step, whether it removes the right findings (a check that removes true findings cuts recall), whether the count it reports matches what it removed (nothing can check it), and the extra run time the step costs. Evidence: a replay of the evaluation set comparing the rejected share and recall with 7a's, reading `verifyDropped`. |
| **Findings carry a failure scenario** (review quality increment 7a, 2026-12-04) | none yet | Unit and worker tests prove the parse, the drop on both paths (MINOR and above without a scenario, INFO and NIT kept), the count in the summary and the scenario in the posted comment. Not proven: how often a real model leaves the field empty (a high rate would cut recall), and whether the scenarios it writes are concrete. Evidence: a replay of the evaluation set reading `scenario` and `unprovenDropped`. |
| **A harness review run scales with its diff** (review quality increment 6c, 2026-12-04) | none yet | Unit and database tests prove the formula (base, 3 s per KiB, ceiling, truncated, unknown), the startup bounds, that the scaled clock reaches the run command, that the size is read only for its own commit, and that REVIEW_STUCK waits while a review run is in flight but not for a finished one or past the ceiling. Not proven: a live review of a large pull request that needed more than 900 s and finished inside the scaled clock (the spec's "no timeouts on the three largest PRs"), whether 3 s per KiB is the right rate, and a Claude Code thinking level, which stays refused. A live orchestrator restart with a changed ceiling during a run, and a re-armed send that changed the wall clock, are proven by database tests only. |
| **Thread replies only from people with push access** (review quality increment 6b, 2026-12-04) | none yet | Unit and worker tests prove the filter (push access kept, everything else replaced by a fixed line, the bot unmeasured, each author measured once, at most 10) on the harness prepare, and that each forge's thread read carries the author's stable id. Not proven: a live re-review where a maintainer's "won't fix" is weighed and a non-collaborator's is not, and how many extra permission reads a long thread costs on a rate-limited token. |
| **CI checks and scanning alerts as review inputs** (review quality increment 6a, 2026-12-04) | none yet | WireMock tests prove the GitHub reads (check runs paged and deduplicated with statuses, an Actions job's log by the numeric job id in the check run's job page link (`details_url`, its form not measured live), a tail read that drops a cut character and stops at its cap, alerts on the merge ref, 404 as no alerts, 403 thrown), and worker tests prove the caps, the fork rule, the notes and that both paths carry and render the items. Not proven: a live GitHub answer for any of the three reads (the field names are from GitHub's REST documentation, not measured), the log redirect to blob storage (the client never sends the token there, but no test follows a real redirect), whether a fine-grained token or the GitHub App grant has the three permissions, whether a model cites a failed check (the spec's "worked if"), what the merge-ref alert read answers before the first analysis of a pull request (a 404 is read as no alerts, which also hides a missing analysis), and how a rate-limited read behaves (it is retried as any read, then a note). Evidence: a live review of a pull request with a red Actions job and an open CodeQL alert on a changed file, reading the context and the posted findings. |
| **The rule severity cap** (review quality increment 4b, 2026-12-04) | none yet | Unit and worker tests prove the cap on both paths (RULES and cited-file findings, blocking only for a sent blocking file, never raised, never BLOCKER, a model-invented name non-blocking, an older round capped as non-blocking) and that the repository's own rule file headers read. Not proven: how often a model fills `rule` (the cap logs RULES findings that cite no file at debug level only; there is no stored count), whether a model reports a rule break as CORRECTNESS without a `rule` and so escapes the cap, and the posted comment does not show the cited file. Evidence: a replay or live review on a change that breaks a blocking and a non-blocking rule, reading the answer's `rule` fields and the posted severities. |
| **Factory answers after scans** (2026-12-20) | none yet | `WorkAcceptedStepsIT` uses simulated tracker and worker evidence. On a deployment, save review harness settings while a generated step 1 build waits at verify. Check the original deadline and answer before scanning and, on a second item, after repeated scans. Confirm one acceptance with its note, an unchanged unverified result and one step 2 start without cancelling or repeating step 1. |
| **Replacement verify decisions** (2026-12-20) | none yet | `WorkVerifyGateEvidenceIT`, `WorkVerifyGateReplacementIT` and dashboard tests exercise separate parts of this path. A Retry build while the inbox has not applied the result is refused `verify_result_pending` (503); the window is set by hand in the test, never seen live. With a live tracker, worker and browser, change the allowlist or label applier while retaining eligibility, then scan. Check that concurrent stale answers report a conflict, one fresh gate appears, and the held run receives no cancellation. Check the dashboard with live updates both connected and interrupted. Open the new gate, enter a fresh note and confirm continuation exactly once. Separately revoke eligibility or change the checkpoint and verify that no replacement reuses the build. |
| **Release promotion** (PR artyomsv/code-spire#628, 2026-12-20) | the next real tag | A dry run pushes nothing, so it never joins, tags or signs. `promote.sh --self-test` proves the order and the refusals against stub `docker` and `cosign` only. After the first tag: `docker buildx imagetools inspect ghcr.io/artyomsv/spire-orchestrator:<version>` lists linux/amd64 and linux/arm64, `cosign verify` passes for an index, `:latest` equals `:<version>`, and the run's length is measured. The gate's reuse of docker.yml's images is unproven until then too |

**Evidence needed.** An operator pass per mode. These are cheap and the runbooks are written.

**The renewal row is the newest and the least settled**, so it says what would settle it precisely.
Two things are asserted by nothing:

1. **That `token.refresh-expired` applies at all under `application-type: hybrid`.** The Quarkus
   reference scopes the option to `ApplicationType#WEB_APP`; all four services are `hybrid`. Hybrid
   is web-app plus service and the web-app leg *should* honour it, but this project has twice shipped
   a setting that read as applied and was not — the `${VAR}` with no default, and the `ARG` BuildKit
   ignored. Both were green.
2. **That the session cookie still fits.** Renewal requires the refresh token in the cookie. The
   phase-0 spike measured the cookie **already chunked** with two roles and no custom claims
   (`docs/D10-AUTH-PLAN.md:239-240`), and proxy buffer sizing is itself unchecked
   (`techdebt/global/4-3-…`).

**Pass looks like:** dev stack up with authentication on, a value typed into a Settings form, the tab
left alone for **15 minutes**, and afterwards the value still present *and*
`docker logs spire-orchestrator-dev | grep "no longer valid"` showing no new line in that window.
Until that has been run, the reload fix is a config change nobody has watched work.

---

## C. Paths no test reaches

Real code, exercised by nothing. Each is a place where a regression would be silent.

- **The run event stream's live tail.** Three of the plan's seven Task 2 scenarios remain unwritten,
  including the one that would have caught both of that task's criticals. It needs a *real*
  subscriber: a faked connection returns whatever endpoint id the test chooses, so it cannot catch
  the defect that mattered. — `.claude/reviews/global/m1-task2-run-event-stream.md`
  *(The socket's unknown-run guard was also listed here and did not belong: it was not untested,
  it was DEAD — `countFor` ran `SELECT count(*)`, which always returns a row, so the `-1` its
  javadoc promised was unreachable. Fixed; recorded here because "untested" and "cannot work" are
  different claims and this page exists to keep them apart.)*
- **A lease with no unit is reclaimed by nothing.** `WorkspaceLeases.staleLeases` was written for
  exactly this, with a javadoc naming the watchdog, and has **no production caller**. The run's row
  stays `queued` forever. — `techdebt/spire-run-worker/3-3-a-lease-with-no-unit-is-reclaimed-by-nothing.md`
- **Migration row rewrites.** Both are exercised by no test; two review lenses verified them by hand
  on a real Postgres. — `techdebt/spire-orchestrator/4-3-migration-row-rewrites-are-verified-by-hand-only.md`
- **The attention panel's overflow rows** are untested, for the run and review halves alike.
- **`RunEventRecord` is outside `ContractSchemaSnapshotTest.ROOTS`**, so a renamed component breaks
  the wire silently — and the snapshot already **does not recurse into nested wire types**, which is
  a wider blind spot than this one field.
  — `techdebt/spire-contract/3-2-contract-snapshot-does-not-recurse-into-nested-wire-types.md`
- **WebSocket behaviour under auth, from a browser.** Measured from `curl` only.
  — `techdebt/global/4-2-websocket-behaviour-under-auth-is-unmeasured-from-a-browser.md`
- **Proxy buffer sizing.** Reproducing it needs a real chunked session from a live identity provider,
  which neither `deploy/e2e.sh` nor the chart tests have.
  — `techdebt/global/4-3-proxy-buffer-sizing-is-unverified-by-any-check.md`
- **`ReviewRetryScheduleIT` races the live 5-second retry sweep**, which calls the same method the
  test calls. Deterministic in itself, so it fails only under load — and names the wrong cause when
  it does. — `techdebt/spire-orchestrator/4-2-the-retry-schedule-test-races-the-live-scheduler.md`
- **The review fix loop** (artyomsv/code-spire#623; built, not live-proven). With Review `auto` a blocking review
  starts one fix batch per reviewed head. Proven against WireMock GitHub and a bus run worker only
  (`WorkReviewFixIT`, `WorkReviewIT`, `WorkLandFixIT`): no live model has fixed a real finding, written a
  `LEFT T<n>:` line, or been reviewed again live. Unproven: whether a model follows the `LEFT` convention at all
  (a fixer that ignores it pushes a partial fix, which the next review sees); a batch waits
  (`review_fix_waits_for_manual_fix`) while a `/fix` run of the review is queued, running, uncertain or awaiting
  delivery, and a `/fix` is refused while a batch is fixing; both take one lock per review, but no test runs the two in
  parallel; the 30-minute withdrawal of a `/fix` queued and never started assumes a run worker takes a run sooner, and the wait is re-read only when the item is observed again (a `/fix` that pushed hands the item over
  with `review_fix_manual_fix_pushed`); Stop at a review fix hand-off, from the dashboard; a review fix on Kubernetes;
  and the same-model warning against a harness review.

---

## D. Claims that need a corpus, money, or elapsed time

A test cannot settle these. They belong in issues, where results accumulate.

- **Does retrieved code context make reviews better?** ADR-026 §9's gate returned a **null** on this
  repository, and the null is *corpus-limited*: 3 code findings against 15 documentation findings,
  against a noise floor of five differing findings when the identical arm was run twice. The gate
  established that this corpus cannot measure the feature, **not** that the feature does not help.
  Needs a majority-code corpus with cross-file dependencies. — issue
  [#89](https://github.com/artyomsv/code-spire/issues/89), harness at `docs/superpowers/gates/`
- **Is rung 2's citation worth anything?** `callersOf` naming a real caller is a fact and is proven —
  precision 6/6, recall 46% after one review. That a cited caller makes a review *better* is not.
- **Does learned memory hide the right findings?** The suppression mechanism is tested; whether the
  proposals it generates are ones a team would accept needs a real corpus of accepted and rejected
  findings, which only accrues from here (`review_finding` has no backfill, deliberately).
- **Under-reported token usage.** Nothing inside a run unit can distinguish an honest small usage
  report from a dishonest one. Only reconciliation against the provider's own billing or usage API
  can. The call-count axis is the partial mitigation that already exists.
- **Fleet spend caps on an UNMETERED deployment.** A money-denominated cap is inert by design where
  every charge is an asserted zero; the call-count axis carries it. Whether that is sufficient in
  practice is unmeasured.
- **Caps bind API-paid work only (2026-12-02), proven in CI only.** A seat run skips the caps (`RunFundingCapsTest`)
  and a seat's charge is in neither axis of the window (`SpendWindowSeatIT`); no live deployment has yet reviewed on a
  seat over the call cap. A seat charge is told by a `credential_ref` naming a `SUBSCRIPTION`
  member: one with no `credential_ref` still counts, and no live run is known to have charged a seat without one.
  A seat review run cancelled with no usage is now an asserted zero (`ReviewRunChargesTest`); the two live rows
  charged `UNKNOWN` on 2026-12-02 are excluded by their seat, not rewritten. A seat BUILD run with no usage still
  charges `UNKNOWN` (`LlmModelPricer.priceUnmetered`, unchanged).
- **The call cap and the spend cap name themselves (2026-12-02), proven in CI only.** `deployment_call_cap_reached`
  and `deployment_spend_cap_reached` with the measured figure on a harness review's note; not yet seen on a dashboard.

---

## E. Accepted and unverifiable — recorded so nobody re-derives them

Not work. Written down because each has been rediscovered at least once.

- **The agent can read the proxy credential.** Every container must route through the proxy, so the
  URL — basic auth included — is in the agent's environment, and the agent runs untrusted model
  output at full shell access. A deliberate trade; give the proxy a scoped service account. What *is*
  guaranteed is that it never reaches anything stored.
- **Docker socket access is root-equivalent on the host.** Stated in `SECURITY.md` rather than
  mitigated; the Kubernetes arm removes it.
- **The bundle path is validated in the worker's filesystem and resolved in the runtime's.** The same
  one while the worker runs on the host, which is how it runs today. Packaging the worker inverts the
  guard in both directions.
- **A rotation mutation is uncatchable.** Dropping `last_used_at` from the pool selector's `ORDER BY`
  changes no query plan, because V52's partial index carries that column as its second key. Two
  reviews independently failed to kill it. The use stamp is the mechanism rotation actually rests on,
  and *that* mutation does fail.
- **One SCM token serves the clone and the push.** `Credentials.scm` packs the machine
  account's single secret into both slots, so the init container holds a token that can write —
  while six places describe a read-only clone token. The agent is unaffected and that is the
  isolation that matters: it gets no git credential, JGit persists none under the workspace, and
  the remote is removed after the clone. What is missing is the second line of defence. Closing it
  needs a forge-specific read scope, which is a product decision rather than a code change; the
  six documents now say what the code does.
- **Every per-forge string in SCM-MAPPING §8 is read from vendor documentation, not measured.**
  The pull-request-open mapping — endpoints, field names, and especially the quoted error wordings
  for "nothing to propose" and "already exists" — has met no live API. `GitHubPullRequestSinkTest`
  drives a WireMock stub this repository wrote, so it establishes what the adapter does with a
  given response and nothing about what GitHub actually sends. The adapter is built so a wrong
  guess degrades safely: an unmatched 4xx stays a fault rather than being reported as "the agent
  changed nothing". **All three cloud columns now have adapters** (83 + 87 + 75 tests) — driven by
  the same locally-written stubs, so all three are established against this repository's idea of
  each API and none against the API. The Bitbucket DC column has no implementation at all.
  *(This line previously said the GitLab and Bitbucket rows had no implementation, which was true
  for one commit and false for the next — the doc-vs-code drift this page exists to catch, caught
  by a review rather than by me.)*
- **`GitLabPullRequestSink`'s nothing-to-propose arm may be unreachable, and the adapter and the
  mapping table disagree about it.** SCM-MAPPING §8 lists GitLab's "nothing to propose" as
  `409 "branch conflicts"` or an empty-diff 400; the adapter matches `409` + `"no changes"`, a
  phrase neither cell contains, and the test that covers it stubs a body this repository invented.
  Two reviewers flagged the contradiction independently, and one raised the stronger possibility
  that GitLab CREATES a merge request with no commit difference rather than refusing — in which
  case the arm never fires. **The failure direction is why it ships anyway:** if the phrase never
  matches, a no-diff run reports the forge's own error, which is honest; the status gate makes a
  wrong match much harder. One measurement against a live GitLab (SMOKE-TEST Mode G) settles it,
  and nothing should depend on this arm until then.
- **~~The M2 loop has no joined live proof~~ — CLOSED 2026-09-12.** On the live GitHub pull
  request `artyomsv/spire-test#31`, runs `3987682681:1` and `3987682176:1` traversed finding → fix
  run → push → reconciliation. The review threads were resolved and verdicts persisted. This
  observation closes the live-chain claim; it does not establish an automated GitLab loop.
- **The automated GitLab M2 loop still cannot join dispatch, push and reconciliation.**
  `FixRunDispatcherTest`, `Adr040ExistingBranchTest` and `ReviewChainTest` cover those legs
  separately. A run unit cannot resolve the e2e stack's `gitlab` service: `RunUnitSpec` has no
  network field and `DockerRunRuntime` never sets one. Rebinding GitLab off loopback would undo a
  deliberate security control in `compose.e2e.yml`, so it is not the answer.
  — `techdebt/spire-runtime-docker/2-3-a-run-unit-has-no-network-so-it-is-neither-isolated-nor-reachable.md`
- **~~The publisher's trunk floor is not exercised end to end~~ — CLOSED 2026-09-11.**
  It now is. This entry said the run died as `RUNTIME_UNAVAILABLE, init container failed with exit 1`
  before the publisher was consulted, because `WorkspaceClone.populate` called
  `checkout().setCreateBranch(true)` and a clone has already materialised the remote's default
  branch locally — so deleting `PublisherConfig.looksLikeATrunk` left `Adr040ExistingBranchTest`
  green. The clone fix (#150) replaced that checkout with a branch create and a reset for an
  unrelated reason, and the side effect is that the clone succeeds and the run reaches the publisher.
  Measured: the refusal is `PUBLISHER_MISCONFIGURED`, naming the trunk, and the test now asserts that
  cause by name. Two things made this visible and are worth carrying: the entry was only true while
  an OUTER guard fired first, and the test had also been passing on a leftover workspace volume from
  its own previous run — see `TestImages.clearUnit`.
- **`/fix` trusts the pull-request state the deployment last saw, not the one that is true now.**
  `pr_state` is set to `OPEN` by every pull-request event, so a redelivery after a merge flips a
  closed pull request back to pushable in `FixTargets` — the row is the KEY to the target, never
  the PROOF of it. The same is true of `from_fork` and of `source_branch`. Closing it needs a
  dispatch-time re-read from the forge, which the orchestrator may do and the publisher (ADR-039)
  may not; it is the same re-read the shared-branch gap wants, so the two want one design.
  Recorded here because it lived only in a javadoc on the class that has it, where nobody
  planning the next slice would find it.
  — `techdebt/spire-orchestrator/3-3-a-long-lived-shared-branch-passes-every-fix-check.md`
- **The spend cap is soft, and softer than this page first said.** Charges land only when a call
  completes, so overshoot is bounded by **queued + in-flight** runs × per-run cost — not by
  in-flight alone, which is what an earlier version of this line claimed. The worker consumes one
  command at a time and never re-checks the cap at consumption, so N dispatches accepted while the
  window reads empty become N sequential paid runs after it has tripped. A live-run cap at dispatch
  (`SPIRE_FACTORY_MAX_LIVE_RUNS`) bounds the queue; the residual softness is the in-flight half.
- **The land branch delete is check-then-act, not a compare-and-swap (M4 land, 2026-10-22).**
  `GitHubPullRequestLander.deleteBranch` reads `GET /git/ref/heads/{b}`, compares the sha, then sends
  `DELETE /git/refs/heads/{b}`, which takes no expected sha. A push landing between those two calls
  is deleted with the branch and the method reports `DELETED` — the case a cancelled land-fix run's
  late publisher push could hit. A push before the read is caught (`MOVED`, no delete sent). A real
  compare-and-swap needs a git receive-pack push with the old oid (`--force-with-lease`), which the
  orchestrator has no git transport for, or GraphQL `updateRefs` with `beforeOid`, whose availability
  on the supported GitHub and GHES versions nobody has confirmed. Nothing may rely on the delete to
  stop a late push (spec A6). Closing it means one of those two paths, measured live.

---

## How to use this page

**Before claiming something works**, check whether it is listed here. If it is, the claim needs
evidence, not a re-read.

**When you ship a claim you could not test**, add a row. The cost of an entry is two minutes; the
cost of the alternative has now been measured three times.

**When evidence lands**, delete the entry in the same commit — and if it disproves the claim, say so
in the commit rather than quietly narrowing what was promised.

## Factory protected path prompts

On a live generated item, request a workflow edit alongside a permitted change. Check the
specification, revised plan and retry prompts for both CI and repository patterns. Confirm the
agent skips the edit and names the omitted path in the step summary.

Include a ruleset action and a fresh pull request check in the plan. Confirm the tracker and
dashboard show them separately, only executable steps run, and the live forge renders the
outstanding actions and reported omissions safely in the pull request.

## Factory plan review warnings

On a live repository with automatic plan approval, name a workflow in Markdown and a configured
protected path in another step. Confirm the dashboard and tracker comment identify both and
that no build starts. Revise the plan to move both edits into manual actions and confirm the
clean revision proceeds. Check a supplied tracker plan also waits for explicit approval.

With five runs left, compare a five-step plan with four steps plus a manual action. Confirm
only the first shows the no-retry warning on the dashboard and tracker.

Readmit a generated item after adding a protected pattern that matches its approved plan.
Confirm the decision shows all steps and the reduced run allowance, and explicit approval
uses the existing plan without another drafting run.

## Live protected-path refusal and Stop

On a disposable repository, observe a real worker refuse a workflow change on step five
of five with no builds left. Confirm the dashboard updates without refresh, lists the
modified path and four accepted steps, and still shows the same decision after restarting
the orchestrator and waiting past the normal approval deadline. Check the fourth bundle
remains readable, usage appears once and no verification or push starts for step five.
Choose Stop, replay the answer and confirm the worker releases the held workspace without
a pull request. Repeat a refusal on step one with no earlier checkpoint.

## Live retry after a protected-path refusal

On a disposable plan with spare runs, retry a refused first step and a refused later step.
Confirm the worker uses the original base and the accepted bundle respectively. Inspect
the prompt for the actual exclusions, replay the decision, and check that only one new
run starts. Confirm a second refusal waits again. On success, check verification, the
next step's starting head and the omitted edits in the real pull request. Repeat with a
bundle removed after dispatch and confirm the worker never builds from the base.

## Live delivery of accepted steps after a protected-path refusal

On a disposable five-run plan, have the fifth build touch `.github/workflows/ci.yml`.
Restart the orchestrator, confirm Retry is disabled and choose Deliver accepted steps.
Replay the answer and terminal result. Confirm the real worker publishes the fourth
head once, the forge opens one pull request and no sixth build runs. Inspect the diff
and rendered body for completed steps, the omitted workflow edit and manual actions.

Repeat with an earlier refusal after an accepted unverified change and an empty step.
Check the latest bundle publishes the earlier head, the acceptance remains visible and
the pull request identifies every unbuilt step. Remove a held bundle before publication
in a separate run and confirm the worker fails closed without pushing or rebuilding.

### Review fix history after a failed push (V156, unverified live)

On an authorized upgrade, compare existing findings, leftovers, counts and run links before and
after migration. Observe a review fix push that fails CI.
Record the pull request and both SHAs. Confirm the round updates without a reload, shows
`ci_failed` with the pushed SHA and an unknown remaining count, and keeps its verify result.
Check that the next round names checks and exposes no job logs in the API or dashboard.

### Conflict repair in the review step (V158, one conflict live)

artyomsv/code-spire#664. Live on 2026-12-22 on the dev stack (orchestrator from
this branch, run worker on the local kind cluster, Codex `gpt-6-astra` on a seat), with a required check that nothing
reports: `artyomsv/spire-test#184` conflicted from its first read, one batch merged the base's current commit and kept
both sides of a one-line conflict, and the review started when the check was set green by hand and approved it;
`artyomsv/spire-test#185`, not made by the factory, was named as conflicting and got no batch. Proven against a WireMock
GitHub and fakes only: a repair that fails or meets a limit, a conflict together with failed checks, and Review
`approve`. After the release, watch the items of
artyomsv/code-spire#641, artyomsv/code-spire#642 and artyomsv/code-spire#646 without repairing their pull requests by
hand: the first continues by itself, the other two after Recheck, and each pull request gets a CI run on a head without
conflicts and a review. Unproven: that a model resolves a larger conflict well; a base branch that moves between the read
and the push (the run merges the commit that was read, so the push can conflict again and gets its own batch); two
stuck items whose repairs conflict with each other. A repository that starts reviews at once has no wait: its review
runs on the conflicting head and land repairs the conflict.

**The merge made by init (2026-12-23, artyomsv/code-spire#694): built, not live-proven.** The first live repairs of
artyomsv/code-spire#642 and artyomsv/code-spire#646 failed: the base changed 15 protected files, so one agent put the
old ones back and the other did not merge. `BaseMergeRepairTest` runs init's merge, a git agent and the held gate on
a local origin. Not proven: a model that resolves the marks; a merge of a large history inside the run unit; Recheck on
those two items, which must push and get a CI run; a land fix on the base branch's current commit (its `base.sha` was
measured stale on 2026-12-22). Known limits: JGit follows no rename in a merge, so a file one side moved is a "no
marks" conflict. The gate knows this merge's end mark for certain, and an opening or separator line only by its count in a file that conflicted (one that
was renamed and also rewritten beyond recognition is not matched), so an
agent that removes a separator the file had by itself can hide one that is left. It cannot tell whether a "no marks" file was looked at, unless the
file is protected. A protected file that both sides changed always needs a person.

### Check repair evidence and fallback (unverified live)

Confirm that multiple pytest nodes from one related job appear only as a single tracked file
in the target and prompt, with no node suffixes.
When a log times out after reporting a confirmed failure, verify that a stalled annotation
request, related-job lookup or repository tree read each triggers a retry before repair.
Check that a failed summary stays blocking when a dependency has a source annotation
and its log is unavailable or access is denied.

Use an authorized factory pull request with Review `auto`
and “After checks finish”. Record the pull request, heads and round outcomes. Confirm the
bound reviewer can read the job logs. Check that two failed jobs retain their distinct test
or compiler details, a failed status without a log stays visible, and a passing rerun replaces
its earlier failure. Confirm the same batch reaches the build once, the repair passes CI and
review runs on the next head without intervention. Check that no sensitive values appear in
history, events, logs or hand-off reasons. Use synthetic markers only.

The proposed fallback still needs live validation with missing log access and real log formats.
Confirm that a mixed batch can proceed with one useful error and that no useful diagnostics
or an incomplete inventory leads to hand-off. Pattern-based filtering may miss unfamiliar
secrets or discard useful errors. Do not record log contents in the acceptance report.
The structured facts were written from the known output of javac, Gradle, Maven, tsc, Go, Rust, pytest and
Vitest, not from collected CI logs: another tool's failure gives no fact and the item is handed over.
The live checks for the new default and existing saved limits are under **Forward reads of failed job logs** below.

Synthetic streams, WireMock and a loopback socket fixture use shortened GitHub job-log deadlines.
The socket tests simulate recovery on one fresh GET and two consecutive stalls ending in 408.
A synthetic blocked DNS lookup tests redirect deadline expiry before the next GET.
Live recovery and DNS timing remain unverified. The historical cause is unknown and the HTTP/2 upgrade hypothesis
is unproven. Slow headers and redirects can still consume the shared 20 seconds.

On a live forge, verify that a stalled body ends within five seconds of successful headers and that
the same logical read retries once if time remains and the caller has not cancelled. If the retry succeeds, check that it alone
supplies the facts and size. If the forward read times out, check that only confirmed failures from
the longest delivered prefix survive (first on a tie). Expect no facts before the first byte and no
size measurement for a timed-out log, even with a declared length. Expect one warning per expired body, even on
recovery, with numeric job ID, HTTP version, actual status, bytes consumed and declared length or `unknown`. Check the
separate `CheckRead` warning for an unanswered read. Record only timings and sanitized metadata,
without log text, tokens or signed URLs.

The failed-step and annotation rules from artyomsv/code-spire#663 were
run by hand on the collected logs of artyomsv/code-spire#650 and artyomsv/code-spire#651; no repair has started from them
live. Open: Recheck on the items of artyomsv/code-spire#646 and artyomsv/code-spire#642 after the release. A step that
prints its own `##[group]Run ` line hides what it printed before it, and an error beyond the scan budget from the start is not seen; the item warns of such a log, seen by tests only.
The two queue workers, the one-minute interval, two checks with one name, a changed "Wait for" setting, a refused gate
read, a check list over one page, a withheld job name and a moved page boundary are proven by tests only. A gate that is unreadable for another lasting reason, such as a
branch rule that requires workflows, is not told apart from a passing fault: the item stays at `review_skipped`.

With required-only waiting and automatic repair enabled, verify that a generic failed summary and a failed
Java job dispatch one repair on the reviewed head. Check that the single summary target includes the safe
test fact and verified job name. Confirm the reviewer can read the complete Git tree at that head. Confirm that an optional failure alone starts no repair. Record the pull
request, head, run and outcome without raw logs or encrypted reports.

For related job discovery, verify with the bound reviewer on a live Actions run that the check-run link,
run ID, head and attempt agree across the job detail and latest jobs endpoints. Repeat after a partial rerun
and confirm that the superseded job contributes no evidence. Check that a tracked failure still reaches
the summary when four untracked diagnostics follow it in the log or precede it in the annotations.
Record only the pull request, head, run and outcome.

### Blocked check repairs (unverified live)

On an authorized repository, confirm that missing diagnostics
and a used-up repair limit dispatch nothing. Check that the round names the limit. For a failed,
cancelled or explicitly unresolved repair, confirm one charge for work performed, no push, no
round still fixing and a visible reason at review awaiting input. Confirm Stop leaves the pull
request open. Record the heads and outcomes without including diagnostics or fixer text.

### Automatic review after a CI repair (unverified live)

With Review `auto`, “After checks finish” and verdict labels off, observe a findings fix push
that fails a repairable check on an authorized repository. Record the pull request, original,
failed and repaired heads and round outcomes. Confirm one check batch, verification under the
item policy, one push to the same branch and a green review run without manual intervention.
Confirm a green rerun claimed before the decision starts no repair and Review `approve` waits.

## Factory activity polling and request volume (2026-12-21)

Race a human takeover with a delivery claim and with a completed push. Check that
neither transaction deadlocks and that takeover still prevents a new proposal.
During a rolling upgrade, finish a run on an older worker while the migration waits.
Check that the item leaves polling when that run was its last outstanding work.

Run the [request comparison](factory/REQUEST-BASELINE.md) twice at its pinned revision
and twice on the finished implementation. Require matching repeats and publish the
per-item deltas. Check the polling control separately from GitHub
HTTP calls. Confirm on a polling tracker that an active gate receives its answer on the
first sweep behind 20 idle items and the idle timestamps stay unchanged. On Jira, leave a human
comment while idle, admit the issue, then verify the new gate survives the first poll
and accepts a fresh answer. Repeat with the old response held until readmission.
Check that a comment during a live run or pending delivery still gets its receipt after
another policy observation. Since artyomsv/code-spire#614 it no longer suspends work.

Check that both unchanged baseline cycles show repeated idle requests from reconciliation
before attributing a reduction to filtering. Compare the same fixture rows after the
change, including the two list pages and the active audit. Verify restart inside a mixed
page and discovery after a skipped page. Java, PostgreSQL and packaged recovery tests
could not run in the implementation environment.

Before rollout and again afterwards, record comparable complete windows (preferably
24 hours each), UTC bounds, versions, item mix and sweep cadence. For the same bot
account, sum `forge_api_usage.calls` across instances and status classes for GET
`/repos/{}/{}/issues/{}` and GET `/repos/{}/{}/issues/{}/timeline` separately.
Both totals and caller attribution remain pending. GitHub already bypasses activity
client creation, so this batch change alone establishes no reduction in those reads.

Run the admission suite and verify both routes live on disposable items. Deliver an
authorized label to one idle item and withhold delivery for another until the list
scan finds it. Replay each route and check for a single gate under an approval
policy. Confirm a denied actor cannot admit either fresh control item. Record both
account windows in the [live table](factory/REQUEST-BASELINE.md#live-account-comparison).

## Review repair publication refusals (2026-12-23)

Live verification is pending. The forge fault on artyomsv/code-spire#648 has not been reproduced.
Leave the item for artyomsv/code-spire#641 untouched until deployment. An operator will then select
Recheck and record the observed transition and round without manual cleanup or a forced push.

The one- and two-second pauses, the lease race, and read-only recovery after a worker restart
still need live verification on Docker and Kubernetes. Observe the permit deadline, push count,
destination head and single return to review on a disposable repair. Also check explicit Stop
during a pause and a failed branch read followed by recovery.

Live verification is pending for an unread Kubernetes publisher log. Confirm that recovery waits
for permit expiry, keeps the claim on an inconclusive read and records non-delivery only when
the original head is observed. With more than 20 pending claims, verify that inconclusive reads
on the first page leave later claims reachable on the next pass.

Live proof of parking is pending. On a disposable repair, exhaust retries with the original head
unchanged. Restart the worker before notification and again after acknowledgement. Verify the
same retained checkpoint, one charge, one hand-off and no new writer. Check storage loss and Stop
separately on both runtimes, including cleanup after an in-flight write settles.

Also pending live verification are delayed acknowledgements after renewal, a returned pre-upgrade permit,
store-only recovery on Kubernetes with and without the bound anchor, cancellation from another host and Recheck after a policy save.

Live proof of Push again is pending. After a permit returns unused and its publisher is removed,
verify that a renewal can publish or expire once with the original lease. Also verify an unclaimed permit after expiry, a lost
acknowledgement and read-only recovery after the build storage disappears on each runtime.
Confirm that a permanent refusal allows Recheck only with evidence of the unchanged branch.
On a disposable repair, restart the worker, then have
two administrators submit the same offer. Check for one accepted delivery, one original build
charge and one review of the delivered commit. Repeat with a matching remote head, a changed
path rule and a second exhaustion. Check the dashboard after storage loss and Stop. On
Kubernetes confirm the previous writer pod is absent before the permit annotation changes.

Live proof of same-head Recheck is pending. On disposable items, test both a parked repair
and a conflict repair refused before publication. Race Recheck with Push again and Stop.
Confirm a single decision, release of the old hold, retained usage and a fresh assessment of
the current checks, findings and conflict. Verify the limit hand-off on an exhausted item.
Leave artyomsv/code-spire#641 and artyomsv/code-spire#648 for operator verification after deployment.

**0.3.6 upgrade proof pending, operator only.** After deployment, open the existing item for
artyomsv/code-spire#641. Record its generation, usage and eight-target round at `379ecd36`.
Choose **Recheck and resume** once. On artyomsv/code-spire#648 record the observed transition,
current head, replacement round ID and repair kind. Verify that the old round is superseded,
the generation and earlier charges remain intact and only one new repair starts. If blocked,
record the reason and leave the proof pending. Do not readmit, delete rows or force the branch.
Keep remote messages and credentials out of the evidence.

## Request use of a tracker scan (2026-12-24, artyomsv/code-spire#638)

Proven in CI against WireMock and PostgreSQL only. No deployment has run V179, and no account window was measured before or
after. To close it, compare `forge_api_usage` of one bot account over comparable hours, and look at Work items after the first scan.

- **`since` of the real forges.** That GitHub, GitLab and Jira list a ticket after a label change alone is taken from their
  documents. Ten minutes of overlap is a choice, not a measurement. A forge that shows a change later than that is seen by the full pass,
  up to six hours later; a webhook does not wait for either. The Jira query names a time in whole minutes and is
  widened by twelve hours for the account's time zone; the `updated` time of each found issue, which has a zone, then decides.
- **A ticket between two pages.** When a ticket is closed while a pass reads, the later ones move up by one, and one may be skipped. The next full pass reads it.
- **A renamed label** is not known to change its tickets. It is seen at the next full pass.
- **A source whose label audit always fails,** or with a ticket that can never be read, never gets a time, so each pass lists every ticket. It costs
  more and loses nothing; the budget still bounds it.
- **An item whose ticket is gone** after a failed read stopped it costs one request on every pass, and nothing ends that but a person who
  retires the item. Going on by itself after a good read is proven for an item at verify; the other phases use the same transition.
- **The low mark** uses the last reported count, up to about a minute old, and exists for GitHub only. GitLab and Jira have no
  meter, so their scan stops at the budget or at a refusal. A real rate-limit answer of any of the three was not seen.
- **The budget** (100 requests in five minutes for each source) is a constant. The scan stops at 95 (94 for Jira) and leaves the rest for the title checks. It is
  asked before each ticket, so one ticket with a long label history, at most 22 requests, can pass both numbers. It is counted per source: several sources on one account add up.
- **What still counts as a failure at a rate limit:** the dispatch of a build, a verify, a land read and a gate answer. A specification or a
  plan, and the copy of a ticket as a task, wait. For a build the item then waits as `tracker_rate_limited` or is stopped, and the scan moves only the first on.

## Suspended work recovery (2026-12-23)

**Live proof pending.** Use the [before-and-after recording template](factory/AUTONOMY.md#live-verification-of-continue-at-review).
`WorkResumeMatrixIT` exercises 18 scenarios with a simulated forge, including four refused
restarts during delivered fixes. `WorkResumeStepsIT` covers four completed builds at the limit
and `WorkResumeBuildIT` covers a parked predecessor before publication. These checks cannot
establish that a real reviewer receives the request.

The administrator preview has not been observed against a live forge. Compare the displayed branch,
base, pull request and remaining runs with a suspended delivered item and verify that repeated reads
leave its history and runs unchanged. Continue at delivered review is unverified. A person with dashboard
and forge access must record generation, pull request, head, reviewer request and build count before
and after Continue. Confirm a fresh review at the current head on the same generation and pull request
with no new build. Repeat after a published fix and on a forge without land support. Recovery after
a missed checks registration or failed reviewer notification and Retry land under automatic policy
also await live verification. Keep this entry until that evidence is recorded.

Pre-publication build recovery also needs live proof. Suspend during step two after a verified change
in step one. Record the prepared base, parked run and commit, cursor, generation and runs spent.
Confirm the worker reads that bundle for a new attempt, the run count increases by one and a passing
verification advances the cursor once. Check cancellation of the interrupted worker and refusal
after the required bundle disappears.

Delivered fix recovery needs live proof for both a review finding and a failed check at land. Record
the pull request, generation, targets, step cursor, plan builds and repairs. Check that the retry
adds one repair and leaves the plan build count unchanged. Repeat with a human commit before
Continue. Confirm one retry starts at the displayed tip, verifies and pushes to the original pull
request, then returns to review. Push again after dispatch and confirm the lease protects that commit.

Land continuation still needs live proof. Record the generation, pull request, head, gate ID and
build count before and after Continue under approval and automatic policy. Check that no merge occurs
and the new gate has a different ID even with zero builds remaining. Repeat after a human push.
Confirm fresh review and passing checks on that commit are required, then push again before answering
and verify the stale answer cannot merge.

Returning to plan approval before publication needs live proof. Suspend a generated build during
step two and record its generation, artifact digests, parked checkpoint, configured base and usage.
Cancel at both screens and check that nothing changed. Confirm a restart and verify one new generation,
unchanged digests and usage, checkpoint release, one fresh plan decision and no draft or forge write.
Approve and check that the first build starts at step one on the displayed configured commit.

Start over before publication still needs live proof. Suspend a generated multi-step build, edit the
ticket and record the configured branch, head and remaining runs. Cancel confirmation and check that
nothing changed. Confirm once and check for one new generation, released checkpoints, fresh drafts
reflecting the edit and unchanged build usage until approval. Verify the previous gate cannot approve
the new plan. Confirm the first build uses the configured base on a new branch and counts one run.

Delivered restarts still need live proof on GitHub, GitLab and Bitbucket Cloud. For each choice,
record the original number, branch, human commit, configured base, generation and runs. Cancel first
and verify no change. Confirm once, interrupt the response and reopen the preview. Verify one close,
no branch deletion, one generation change and no build before the required approvals. Confirm the
new build starts on the configured base and a different branch, with a new pull request only after
success. Check that a failed close blocks competing work. The close APIs have no expected-head
condition. A push between the final inspection and the write can leave the old request closed at
a different head. Verify that the restart stays blocked and the human commit remains on the branch.

The follow-ups of artyomsv/code-spire#774. Seen live on 2026-12-27 on a local kind cluster with a stand-in agent and real pull requests of artyomsv/spire-test. GitHub could not reach that cluster, so the webhooks were signed and sent by hand. At `21fcd9290`, unless a point names another commit:

- A person's commit, taken over at review with Continue, was refused at land while it had no check, and merged after one check succeeded.
- A commit that came while a review decision waited after Continue gave the item to the operator.
- A commit that came between a refused reviewer request and the next one did the same, at `b712c88f7`, with one orchestrator. At `21fcd9290` with two orchestrators the reviewer was asked without a look at the branch; the repair moved that look behind the claim.
- A reviewer that GitHub does not know: the item said `reviewer_not_added`, at `b712c88f7`.
- A refused request (422) was repeated 10 minutes later with the corrected login. Two orchestrators ran, and GitHub got one request. The pull request webhook started the review, not the request.
- `/approve` alone was refused with the complete command in the reply, after Continue at review and at land. The complete command was accepted.
- A takeover in `verify`: Back to plan and Start over each led to a new pull request that merged. A check that ended after the restart was recorded once and did not change the new plan decision. The kept work of the old build was removed by the retention.
- A takeover right after an empty step kept the checkpoint, and Continue went on from it to the merge.

Not seen live:

- **Skipped checks at land.** A repository where every check is skipped. Check that the approval is refused.
- **A takeover while an API key pays the build.** Seen live: the cancelled run reported no usage, and all three choices were refused `usage_unknown`. There is no way out but a new ticket. Not tried: that new ticket, and a takeover while a seat pays, where the code makes no such mark.
- **A reviewer account that exists and has no access** (`reviewer_not_collaborator`). Nobody measured whether GitHub limits repeated requests.
- **The race of two orchestrators around the moment a refusal gets old,** after its repair.
- **A restart that must close an open pull request**, for these follow-ups.
- **What happens between two steps of the first review after Continue:** a push that wins against it, a crash after its round was accepted, and a takeover while the forge answers. Tests make these moments.
- **A land after a failed fix** of a person's commit: Retry land after a land fix that failed, and a Recheck after a review fix that failed. Check that the approval is accepted when a check succeeded.
- **The added time of a check that ends after a restart.** One late result was seen; the seconds were not compared.
- **Real webhooks** for all of this.

## Work-item subscription prices

After upgrading the orchestrator through V164, compare both work-item GETs for an existing seat-paid
item with the stored prices of its specification and build runs. Check that the item total agrees with
the individual runs without rerunning them. On a mixed item, confirm the API subtotal and budget usage
exclude subscription prices. Watch the work-item feed during a new run and confirm its item refreshes
after the charge commits without a workflow event. Check that the list and detail show the same blue
subscription price and tooltip, with real spend above it on mixed items. For incomplete prices, hover
over each subtotal or dash and check the missing-call count. Confirm any unknown usage warning remains
visible alongside the price.

On the detail page, follow the links of the Build step's run table for specification, plan, build and retry runs across
attempts. Compare each price and tooltip with Runs, including an unlisted subscription run. Check
that pending dispatches have no price and held builds retain their links. When a missing price
arrives, verify the row and the item total refresh together without a manual reload.
Check that a missing charge marks only its payer incomplete both while a build awaits delivery
and after the run finishes. In a test deployment,
reassign a run before a price edit commits and verify the new owner refreshes after publication.
Confirm a failed publication leaves spend intact and a retry delivers the queued change.

### All-checks summary grouping (unverified live)

On an authorized GitHub pull request with all checks counted, record the reviewed head, workflow
run and attempt. Confirm the bound reviewer can read both parents' workflow files and GitHub returns
the expected job and failed-step names. Check that the gate counts the summary and failing shards,
while the repair numbers only the actionable shards when they explain the entire summary. Confirm
an unresolved shard blocks publication and addressing every blocker allows verification and delivery.
Record outcomes without raw logs or encrypted reports.

### Recheck after a held checks-left build (unverified live)

Check that a diagnostic outage allows another explicit attempt after recovery and that a completed
same-head review can advance without replacing the held round.

On a human-managed pull request with automatic review, use a small CI log limit that hides one of two
failed tests. Confirm the fixer leaves that check unresolved and the worker holds the checkpoint without
publishing. Raise the limit, select Recheck and resume, and confirm exactly one new repair sees the
previously hidden test on the same head. Verify the earlier round retains its reason, unresolved numbers
and usage, and the held build never pushes. Record the pull request, head, workflow run and outcome
without copying raw logs or encrypted reports. Restore any temporary settings.

## Factory takeover during a live scanning review

During active review, have an external bot push a different commit. Confirm the open pull request
shows that commit and the item enters `review / awaiting_input / review_fix_head_moved` on the
original commit. Replay the push and check for one `ignored_bot` receipt and one handoff.

On a suspended test item, push a new head during resume, first as a person and then
during a separate attempt as an external bot. Check for one `ignored_bot` receipt after bot delivery
and replay. Confirm a stale resume
is refused and the original takeover account and action remain visible.

Pending human verification on a deployed build. Record the build version, factory pull request,
work item, scanning account and UTC times. Capture the item's phase, status and reason before
a real code-scanning bot submits a commented review and again after the review and its inline comments.

For each delivery, record the delivery ID and processing time. Check the verified sender ID, login,
bot flag and action, and confirm one `ignored_bot` SCM receipt per delivery for the unrelated app.
Confirm the item stayed active throughout, with no takeover event or manual resume, and that normal
review processing continued without duplicate fix targets. Record the observations and result here.
Omit comment bodies and credentials.

On a separate test item, have a person comment on the linked pull request. Confirm the login,
action and publication warning appear beside **Recheck and resume** with **Full history** closed.
Have a second person leave an inline comment, then reload and confirm the original cause remains.
Record the item, accounts, actions and UTC times. After an operator checks the head and resumes
with a note, redeliver both webhooks and verify the item stays resumed and the cause is gone.

## Items the factory prepares by itself (artyomsv/code-spire#613)

An item that waits for the factory's own next step is listed as `preparing` and not under "Needs you". Tests cover the
filter, the counts, the row and the bell against a test database, and the banner in a component test. Not proven live:

- **No flash on a real item.** Label a ticket in a repository that writes its specification, with Spec and Plan on `auto`,
  and keep Work items open from the label to the first build. The automatic waits must leave "Needs you" and the bell as
  they were. A plan that needs a manual review, one that changes a CI workflow for example, opens a gate under `auto` too, and that
  gate must appear in both. Repeat it in a repository that copies the ticket.
- **The two seconds in the ticket were not reproduced.** The report names `waiting_approval`. In the code an `auto` phase
  opens no gate that the factory then answers; the item stands at `awaiting_input / plan_to_write` until the next sweep, and
  that is what was changed.
- **A failed step shows again.** Switch the work source off before the specification starts and check that the item comes
  under "Needs you" with its reason, and leaves when a later try works.
- **A sweep that does not run at all** leaves its items at `preparing`. Only a try that failed brings them back.
- **The banner in a browser**, with a long title, on a narrow window and in both themes.

## A lost close webhook (artyomsv/code-spire#777)

A review whose "closed" webhook was lost is ended by an event that the hourly check or the wait for checks sends. Tests cover the rules with fakes, the GitHub reads with WireMock and the
two statements on a test database. No test sends the event through a real broker and reads it back.

Proven live on 2026-12-27, on a local kind cluster with real pull requests of artyomsv/spire-test. The gateway was off, so each close webhook was lost. The check ran every minute, and a stand-in agent called no model.

- At `850f5c9df` and again at `686507a3a`: a merged pull request (with a failed review and a planned restart, which ended `moved_on`), a closed one, one that stayed open, one merged while its round waited for checks (no run
  started), one merged while its review ran (the run was cancelled and its pods went), a wrong token (HTTP 401: nothing ended until it was repaired), and the bell row, which went away.
- At `686507a3a` only: a late close of a pull request that was opened again ended nothing, two times. This was no real race: the stored event of an earlier close was sent again. The same close sent twice, and two orchestrators that each sent the
  same five closes, gave one history line for each close and one cancel for each run. No dead letter.

Not proven live:

- **A check that is really pending.** The rounds above waited in their first 60 seconds. The mark on the waiting row (V193) came after these runs: only tests cover it, one database and one process.
- **A real race** of the check with a reopening, and a real close webhook with this code.
- **A failure in the middle:** a failed send to Kafka, a close that stops half way, an orchestrator that stops during a close.
- **A work item** behind a found close, a list of more than one page, a pass with more than one account or with more than 100 closed pull requests, the default interval and `off`, the bell row of a review with no usable result, and the dashboard in a browser.
- **A reopening on the same commit starts no review** when the close cancelled the running one. The review stays `cancelled` until a Re-run or a new commit, because the aggregate asks for no second run on its current commit (`ReviewLifecycle.decideRequestReview`). Seen live; it was so before this change, for a webhook's close too.
- **GitHub only.** GitLab and Bitbucket reviews stay open after a lost close.
- **A lost "reopened" webhook** is not found. The review stays closed until the next push or a new event.
- **A close that fails half way** goes to the dead letters, as a webhook's does, and its replay finishes it. When the state was already stored, the hourly check does not see the review any more, so only the replay does. Tests repeat the close with fakes.
- **A rollout.** An old orchestrator beside a new one does not look at the mark on the waiting row. It can start such a round, as before, and the close then cancels the run.
- **A cancel that is shown late.** The status of a review follows `cs.events`, a second line. A cancel of a round that was closed can be shown after a reopening started the next round. This is so for each close, a webhook's too, and was so before.
- **A partial GraphQL answer.** That GitHub gives the pull request beside an error of its checks is assumed from the GraphQL rules, not seen.
- **A real rate limit during the check.** Tests show it with fakes: the account is asked nothing more, its next pass begins with the review that was refused, and other accounts go on.

## Dead-letter encryption (V210)

The following checks remain unverified on a live stack. Use a controlled environment and safe synthetic
messages, including a `ReviewGenerated` with distinctive whitespace and non-ASCII text.

- Follow the [upgrade procedure](HISTORY.md#encrypt-new-and-retained-dead-letters-v210) with legacy rows
  in all three statuses. Interrupt the sweep after a committed batch and restart with the same keyset.
  Confirm committed ciphertext stays unchanged and messaging waits for completion. Expect zero from
  `SELECT count(*) FROM dlq_entry WHERE payload_encrypted IS FALSE`.
- Simulate a late previous-release insert after startup. Verify the next scheduled sweep encrypts it
  and the legacy count stays zero after old writers stop.
- As `spire-admin`, inspect the pending review with `GET /api/dlq` and replay it with
  `POST /api/dlq/{id}/replay`. Compare the Kafka key and exact UTF-8 bytes on `cs.results` with the input.
  Verify the retained PostgreSQL row contains ciphertext and no synthetic finding before and after replay.
- Corrupt a synthetic ciphertext. Confirm the administrator can still inspect healthy rows, see the
  unreadable marker and discard the damaged UUID. Verify replay never publishes the marker.
- Race two replays of one pending entry. Expect one confirmed send and one HTTP 409. Separately, force
  a send failure and verify the entry remains pending. Check downstream delivery before retrying if the
  acknowledgement or commit was uncertain. Confirm a successful retry removes it from pending attention.

## Model proxy image diagnostics (2026-12-30)

On a deployed Kubernetes worker, sustain a registry 503 and then a connection loss before headers through all attempts.
Compare each stored `IMAGE_UNAVAILABLE` detail with the single WARN for that run ID in collected
logs. Check for HTTP 503 only in the first case and verify that neither output contains test
credentials, signed addresses, reply text or a stack trace. Check the startup log separately.

Repeat with a single 503, a truncated config body and a 429 with `Retry-After` in seconds
and as an HTTP date. Verify the original pin and labels, one unit start and no terminal
WARN. Check the registry logs for credential-free redirect retries and at most three sends
per request. Confirm 250 ms then 750 ms fallback waits, two seconds of total sleep and
immediate failure on an excessive hint. Stall bodies across stages and verify the slot stays
occupied during the check, with 30 seconds per attempt and 90 seconds overall.

On a live orchestrator, verify that generated specification and plan failures retain the
first cause and classification across a restart and redelivery. Check for one usage charge,
including a failure received after suspension, and confirm that a rejected credential leaves
the item waiting for manual recovery without another dispatch.

For each generated phase, keep a registry outage through three runs. Confirm another item
can use the slot between runs. Restart during the first wait and run two orchestrators at
the second deadline. Compare timestamps and run IDs for one start per deadline, after one
minute and five minutes plus sweep and queue latency. Verify the third failure leaves
`draft_run_failed`, Regenerate works and older parked items stay put. Repeat with recovery,
revision and validation feedback, then stop or suspend during a wait and confirm the old
schedule never runs after resume. Interrupt a tracker read at a due start and check that
the new earliest start survives a restart without a new attempt or slot reservation.

The integration and dashboard test cases cover stored outcomes, notices and the page
with simulated failures. Live verification remains outstanding. Keep the page open through
a specification retry and a plan retry. Check the earliest local time against the stored
schedule, the absence of a request for intervention during the wait, and the new run link
after dispatch without a refresh. Verify that success and cancellation remove the time.
Compare a rejected credential at zero of two with exhaustion at two of two. Follow each
run link, match its ID to the worker log, and verify that an administrator can stop or
re-admit with **Regenerate specification and plan**. Confirm the validation retry does
not change the transient count and the list agrees with the detail after reconnecting.

## External ticket closure (2026-12-29)

**Pending operator check after deployment.** The automated fixtures use synthetic tickets.
After a successful full pass, check artyomsv/code-spire#627, artyomsv/code-spire#645,
artyomsv/code-spire#623 and artyomsv/code-spire#620 without editing tickets, answering
decisions or manually changing any item. Each must appear in **Finished** with **Completed**
and “The ticket was closed outside the factory.” on the list and detail. Verify the last
phase and history, no pending decision, no approval alert, and neither **Resume** nor
**Raise limits**.

Keep a filtered list and a detail page open during the pass. Verify that **Needs you**,
**Stopped**, **Finished**, the bell count and **Past decisions** update without a reload.
Check that viewers cannot re-admit and that an administrator sees the re-admission action.

Close a ticket during preparation and another while a stopped item has an open pull
request. Restart the orchestrator, let preparation finish and close the pull request
without merging. With no new tracker changes, check that incremental scans read each
ticket once and complete eligible items. Repeat with a temporary read failure, then
with a ticket reopened before the retry. Verify that reopening preserves the decision
and ends targeted reads. Check that a merge keeps the normal land result and effects.

Check an enabled source whose open list is empty. Confirm the full pass reads each
unlisted unfinished ticket once, including after a budget pause and orchestrator restart.
Compare tracker and proposal requests with scan spending. Check that a factory account
near its limit pauses proposal reads and that the candidate survives a rate limit.
During repeated incomplete passes, confirm that a newly confidential title disappears.
Before a scan observes closure, verify that an administrator cannot re-admit a stopped
item while its ticket is closed. At a verify gate, check that closing the ticket releases
the parked build and preserves the failed check in history. Count both reads and the audit pages
for open recovery tickets. Confirm a refused ticket hides its title and keeps its decision.
After a successful full pass, verify completion for artyomsv/code-spire#627,
artyomsv/code-spire#645, artyomsv/code-spire#623 and artyomsv/code-spire#620.

On each tracker, let a full pass finish, disable issue notifications and close a waiting
test ticket while removing its factory label. Confirm the next incremental pass completes
it with one ticket read and no label audit. Check request counts for unchanged tickets
separately from the three title checks and failed-read recovery. Repeat with a ticket
reopened before the current read and verify that its decision stays open. Restore
notifications and overlap a close delivery with a scan to check for a single completion.

The adapter fixtures cover ticket state. Live reads still need checking against open and closed
issues on GitHub and GitLab and against Jira projects with custom or localized status names.
Check that the account can read the Jira category key and that an absent category stays unknown.

On GitHub and GitLab, close an eligible test issue without changing labels between scans.
Confirm the authenticated notification alone completes its item. Redeliver it and check
for a single completion. On another issue, delay delivery until after reopening and
check that its approval stays open. Repeat with tracker access refused, then restore
access and redeliver while the issue is still closed.

Verify that overlapping observations of one closed ticket
add a single completion, remove the approval from attention and keep it in decision history.
Check that late answers and expiry leave the item completed and that the factory sends no
build, merge or tracker request as a result of completion. Check a stopped review with a
reopened pull request and again after it closes without a merge. Verify that takeover during
a plan run preserves its late usage. With the land rule set to close, check that the returning
ticket notification leaves one landing, one post-land comment and one ticket close.

On test tickets, verify that reopening and relabeling leave the earlier generation
completed. Try ordinary readmission and regeneration as a viewer and as an administrator.
Check refusal during a tracker outage and with a reopened pull request. After restoring
access and closing the pull request without merging, confirm that the administrator can
start exactly one generation under the current policy and still see the earlier history.

Verify that a second close during administrator readmission prevents both reuse and regeneration until a fresh open read.
On each forge, use a test item with 100 closed, unmerged pull requests. Verify that other
tickets advance. Pause the retry after its first bulk request and reopen an early pull
request. Check that the next attempt reads it again and leaves the item unchanged.
Close it without merging and confirm that a fresh check of both batches completes the item.

## Repository policy saves with an open decision (2026-12-30)

On a test repository, open a plan decision and record its ID and the policy revision.
Save the same ceiling and mappings in a different order. After a tracker scan,
refresh the item and confirm the revision and decision ID are unchanged. Approve
the original decision and check that the plan starts once. In two browser sessions,
add an unused mapping in one and confirm the other must reload before saving,
even if it submits the same pins.

## Replace a stale land decision (2026-12-30)

On a test repository, open a land decision for a green reviewed pull request.
Add an unused policy mapping, let a scan finish and approve the original decision.
Check for HTTP 409, one supersession and one new waiting decision on the same head.
Confirm the build, reservation and review survived with no thread writes or merge.
Replay the old answer, a pull request approval and a bare ticket approval. Check that
the new decision still waits. Approve it separately on the dashboard and verify
the listed threads and exactly one merge. Repeat after Retry land with an allowed
actor change and a different label applier. Try a moved head and an unavailable
forge and confirm neither opens a replacement.
Retarget the pull request before replacement, recovery and merge. Confirm each
refuses the different base branch. After approving a replacement, retarget the
pull request and fail a check. Confirm land hands back control without spending
a repair attempt. Check that late draft usage survives recovery
and that exhausting the spending limit leads to a hand-off.
Edit a specification before refresh and verify the error names it while the gate
stays open. Check the warning after a refusal revision change and confirm that
Stop remains final. Check that a stopped repair points to its land hand-off.

Repeat with land off and with the last eligible label removed. Confirm the
original 409 reason, supersession and a policy hand-off with neither an open
gate nor a merge. Check the explanation and both administrator actions. Retry
while restricted, then after restoring permission with a moved head. Neither
should open a gate. Restore the reviewed head and retry twice at one revision.
Expect one decision requiring a separate answer. Repeat with Stop and confirm
the pull request stays open. Check that automatic policy allows this explicit
retry only after Continue. Simulate an unreadable ticket during approval and
confirm the original decision remains open.

On a test repository, watch the same decision in the item and list dialog in
two sessions. Check that a policy edit reaches both without polling. Repeat
with account and label actor changes, including after a scan. During a tracker
outage, check that the warning distinguishes known changes from unreadable
evidence. Verify that repeated reads leave history and forge actions untouched.
Undo a label change before requesting a new land decision and confirm no merge
or approval. Race a live update with a conflict and check for a separate review
with an empty note, or a hand-off with Retry land and Stop land.

On an upgraded test installation, use a pre-upgrade land stop with a superseded
decision. Confirm that only an administrator can request recovery. Race two
sessions at the same revision and verify one outcome, the operator and note,
the original head and unchanged build count. Confirm no merge before a separate
answer. Repeat with restricted policy and verify Retry land and Stop land.
Check a moved or closed pull request and an outstanding merge for refusal.
Recovery of any affected production item remains an operator decision.

## Stale plan and review decisions (2026-12-31)

On a test repository, open each kind of plan decision in the [gate assessment](factory/AUTONOMY.md#why-plan-and-review-decisions-still-stop).
Include a protected reference under automatic policy and a reused plan after
Back to plan. Repeat at review after delivery and after Continue. Add an unused
mapping, scan, and check the item and dialog for a warning without land recovery
actions. With all other evidence unchanged, approve and verify HTTP 409, one
supersession, a released reservation and no new gate, build, review round or
merge. During a land repair, check for the existing land_fix_stopped hand-off
after the review stop. Compare with a held verify result and an eligible land
decision, each of which should open a separate decision under the new rules.

## Check tool images (2026-12-31)

The pull request part of the workflow `tools` built the base and all 12 tools of `deploy/tools`, checked their layers and
ran them, on amd64 (CI run 52950437057, 2026-12-31). `tools.sh --self-test` proves the order and the refusals of a publish against stub `docker`,
`curl` and `cosign`.

**Published on 2027-01-01** from master (run 53147551312), all 13 images. In that run each image was built and its tool ran, on amd64 and on arm64 runners. GHCR took the new packages. Each index was
signed, and `cosign verify` accepted each one before the catalog was printed. Afterwards each index of the catalog was read from GHCR with no login: its bytes have the digest in the catalog,
and it holds amd64 and arm64. The scan reports are in Code scanning. **All 12 published tools ran in real checks on that day**, on amd64 and on build 1 of the base (docs/factory/CHECK-TOOLS-ACCEPTANCE.md, part 3).

JDK 21, Maven 3.9, Node 22 and Yarn 4 did so on local kind and on Docker, on good and on broken code. The other eight ran once each, on kind, on good code.

**Build 2 of the base** (`debian13-2`, with `libatomic1`) was published alone on the same day (run 53211912648). The printed catalog differs from the one before in the line `base` only. The index was read from GHCR with no login.
It is for repositories that pin pnpm 11. `reduxjs/redux` at `96510da0fd16671815fa1d8d2890192fe224acd2` pins `pnpm@11.23.0`. It was tried on Docker, amd64, as user 1001, with the published base, `node24` and `pnpm12` by digest.
A Dockerfile copied them together, not the app:

- Old base: pnpm stops with code 127, because `libatomic.so.1` is missing.
- New base: `pnpm --version` gives 11.23.0, the install passes, and 18 test files with 119 tests pass.

A ticket that was prepared with build 1 keeps it until it is prepared again (deploy/tools/README.md, "A fresh base", names the actions that do so; a plain re-admission does not).

On 2026-12-31 the same recipes, built on a PC (amd64), ran on a local kind cluster (Kubernetes 1.37) in a namespace that enforces
`restricted` pod security. Each of the 12 tools started in a pod of its own, on the base and with the tools it needs, as user
1001 with no capability; it could write the cache folder and not the tools. Two real projects passed there, each in two ways: Spring Petclinic
with Maven and with Gradle 9 on JDK 17 (84 tests each, 4 of them skipped in the Maven run), and Express with npm and with
pnpm on Node 24 (1234 tests each). The pods were written by hand in the shape of `VerifyPods.checks`: no seal, no network policy
and no proxy, so the downloads went straight to the internet. `check-block.sh` stacked the images, not the application.

Not tried or not settled:

- A check on arm64.
- On Docker, or on broken code: JDK 17 and 25, GraalVM, Gradle 8 and 9, Kotlin, Node 24 and pnpm.
- A native image made with GraalVM. Only its JDK was used in a check.
- One tool alone in a later publish. The base alone was published in that way. `tools.sh plan base`, by hand against GHCR, refused the tag that exists; the workflow never had to.
- A run that stops half way, and **Re-run failed jobs** after it.
- **Build 2 of the base in the app, and a project that pins pnpm 11 on arm64.** No check of the app has run on this base yet.
- **The scans report faults in Node.** On 2027-01-01 the copy of npm inside Node 22.24.0 had 1 critical and 34 high findings, and the one in Node 24.24.0 had 23 high ones, most of them in `tar`.
  Both have a `fault` sentence, which the form shows. Nobody has looked yet whether a newer Node repairs them.

## Check images made from published layers (2026-12-31)

`spire-image-store` puts the layers of tools on a base image and saves the result in a registry. Its tests use stand-in
registries over HTTPS, one real `registry:2.8.3` with a password file, and the Docker daemon of the test machine.
Checks ran on its images on 2027-01-01 (docs/factory/CHECK-TOOLS-ACCEPTANCE.md), with a local `registry:3`, first with tool images made on the PC and then with the published ones.

Not tried, so check these at the first use:

- A save in GHCR, Docker Hub, and each other registry that an operator names. They give tokens, name upload places and
  refuse a deletion in ways that only a stand-in showed. ECR and similar registries need a repository before the first save, and
  that is `REFUSED_WRITE`, with no word about the reason.
- The test of a login in a real registry other than `registry:2.8.3` and `registry:3`. It writes a tiny image with an index into `spire-check` itself,
  with a tag of its own, and has 3 seconds to delete it. Where deletion is refused or slow, each test leaves that image of a few bytes
  there, and its tag can keep it from the registry's own clean-up. Its config says `created` 1970-01-01 and it has one layer with one file,
  `test`, so a person can find and delete it. A registry that deletes no tag by its name must remove it with its index.
- A tag in a registry that reports no `Docker-Content-Digest`. It is written again by each save. A registry with fixed tags may
  refuse that, and then the save reads the tag and accepts it when it holds this very image. Only a stand-in did so.
- A registry with a certificate of a private authority. Only the authorities of the Java runtime are trusted, and there is
  no setting. It works when the authority is added to the trust store of both service images, as the live proof did.
- A site that reaches registries only through an HTTP proxy. The client uses none.
- A layer of some hundred megabytes: the limit for one copy is 30 minutes, and a token may end meanwhile.
- An arm64 image that runs on an arm64 node, and an archive that a daemon with the containerd image store loads.

**The tools of a check in the build setup** (V222, V223). Every test uses a catalog with false
digests, so that no test depends on a release. `ToolCatalogTest` reads the shipped one. The API ran on 2027-01-01 (docs/factory/CHECK-TOOLS-ACCEPTANCE.md): saves and two refusals with a catalog of four tools, then saves, the binding and the approval of a plan with the shipped one.

- The screens (the checks of a build setup, the plan decision, the verify step) were never used with a real tool: the tests give them
  tools with false names. Nobody listened to the tool picker with a screen reader.
- The plan decision and the verify step show the short name of a tool (`JDK 21`), from the catalog of the release that runs now. Only the
  digest in the preparation says which exact version was approved, and no screen shows it.
- The form reads its options again when a person comes back from the tab with the image registries. A test sends the browser's event; nobody
  did it with two real tabs.
- The result `check_image_unavailable` does not say which check or which cause it was. The screen says what the causes can be.
- No old orchestrator ran beside a new one on a setup with tools.

**The images of checks in the run worker** (`CheckImages`, `WatchedWork`, `VerifyWork.images`). Its tests use a store, a daemon and a registry that are
stand-ins, and false digests. A whole verify is live-proven on 2027-01-01 on Kubernetes with a registry, and on Docker with one and without one: the second verify uploaded nothing
(docs/factory/CHECK-TOOLS-ACCEPTANCE.md; in part 3 the worker copied the published tools from GHCR, with no login). Not tried:

- A run worker on Docker that saves a new image in a registry, and a registry that is off there.
- That a loaded image is known again by its id, on both image stores of Docker. The live proof did it on one, `docker:29-dind`. Read in the source of Docker 29.4.2: the containerd image store, the
  default of a new installation, gives the digest of the manifest that our archive lists, and the older store gives the digest of the configuration.
  `ImageStoreRegistryIT` loads an image and finds it again, but only on the one store that the CI machine has. With another form each check with
  tools is `check_image_unavailable`, and the log says `AnotherImageException`.
- A stop of the worker and a cancel of the item while a large layer is copied. The worker leaves at once, and the copy is told to end.
- Two workers that save the same new image at the same moment in a real registry. Both write the same bytes.
- A fleet with one old and one new worker. The check goes to the new one only and waits for its slot, and it is `check_image_unavailable` when no worker at
  work can make the image (`SlotNeeds`). Only tests with rows in place of workers did that. A restart of the one new worker beside an old one ends a waiting check
  in this way too. With no worker at work at all the check waits, as all other work does.
- Known limit: a broker that does not say how many partitions the topic has, while an older worker is at work beside the new one. The check waits with no time limit, and the
  screen shows no reason when the new worker has a free slot (`KnownPartitions.target`). It goes on when the broker answers, or ends or goes on when one of the two workers is gone.
- Known limit: an older and a new worker on one host. The slot that a finished build keeps for its check does not know of tools (`SlotCount`), so a new build can take the slot of the
  new worker first. The check then waits for that build.
- An old worker that gets a check with tools after all. Its code refuses the time limit before it makes a container; that was read at each release
  with a verify (v0.1.0 to v0.9.4) and never tried with an old image. A test sends the number to the same rule in this version.
- A database that is away for longer than about 5 questions in a row while images are made, or at the one question after that. The verify is then
  `verify_could_not_run`. The images that are finished stay, so the next try is short.

**The login for the images of a check** (`VerifyUnitSpec.pull`, `VerifyRun.imageUnavailable`, `LocalImages`). The Docker daemon of the test
machine pulled from one real `registry` with a password, over HTTP on a loopback port. A kubelet of Kubernetes 1.37 on local kind pulled with the
login, named by host and path (`PullSecret.nameFor`), on 2027-01-01 (docs/factory/CHECK-TOOLS-ACCEPTANCE.md). Not tried:

- The same on another Kubernetes version. The rule was read in the source of 1.29 to 1.35, and a short copy of it is in a unit test.
- A kubelet that refuses the login for an image beside it. The agent image of the live proof came from a registry with no login.
- Known limit: the kubelet compares the start of the path. An image of the same pod whose repository begins with the same text, for example
  `…/spire-check-old` beside `…/spire-check`, can get the login too. It was read in the source, and no test pulls such an image.
- A private image on Docker Hub, on both arms. A daemon gets the login under the one address that it looks for (`https://index.docker.io/v1/`), and a kubelet
  under `docker.io/<path>`. Only tests of that text say so.
- A registry that accepts the call and never answers. Only stand-ins did that. On Kubernetes a node that stops to report looks the same for the
  start timeout, and is then `imageUnavailable` too. On Docker a full disk during a pull also reads as an image that is not there.
- An older run worker that removes an attempt of a newer one. It does not know the name of the pull Secret. The Secret has the claim of the attempt as its owner, so
  it goes with the claim. A kind test deletes the claim by hand; no older worker ran.
- A private agent image on a cluster whose service account has the login, beside checks with tools. A kind test reads the names in the pod; nothing was pulled with them.
- A stop during a pull on Docker. The worker asks whether it may go on before the pull and after it, and the pull can take 10 minutes. Somebody
  else who wants the build waits 3 minutes and then gives up. It was so before, but a large private image makes it more likely.
- An archive of some gigabytes, and a daemon with the containerd image store.

**The saved registries** (V221, Settings API `/api/settings/image-registries`). Its tests put a stand-in in place of the call. On 2027-01-01 a wrong and a right login were tested
through this API against a local `registry:3`, and the run worker opened the login of a real command (docs/factory/CHECK-TOOLS-ACCEPTANCE.md). Not tried:

- A slow registry that works but needs more than 30 seconds for the test. It is reported as `timed_out`, and the test image can stay
  there, with or without its tag.
- The page Settings → Image registries against the real API. Its tests use a stand-in for it, and so did the look at it in Chrome on
  2026-12-31, at 390 to 1280 px wide. Nobody listened to it with a screen reader.

## Forward reads of failed job logs (2027-01-01)

The adapter tests use generated bodies and a local HTTP server. Live verification is outstanding.
On a real failed GitHub run, set a small limit and check that an early confirmed failure survives
a cutoff, the job shows the size warning and unconfirmed output stays out of the prompt.
Compare measured and unknown sizes on the item. Clear the saved limit for a log that fits in 16384 KiB,
then verify the next repair includes a late failure and clears the warning. Live checks of stalled
downloads and logs larger than 16 MiB remain outstanding. At the maximum, check that the item
gives no advice to raise the limit and reports an unknown size without estimating it.
The 8 MiB case in `WorkReviewCheckLogLimitIT` uses synthetic output. On a live failed run, compare
a blank setting, a saved 4096 KiB and a cleared setting without restarting. Expect early and late
failures at the default, and only the early failure with a size warning at 4096 KiB. Record only
the pull request, head, workflow run and outcome. Keep raw logs and reports private.
On a slow live run, check that a stalled direct or related job shows a time warning beside
confirmed failures, pending output stays out and a previous size warning remains. Check that
a successful retry shows only the successful attempt and that a stall without usable evidence
follows the normal retry window and hand-off.
On a live run with repeated failures and competing annotations, verify that each job lists
up to 16 distinct tests in encounter order before up to four source diagnostics. Check that
a test shared by two jobs appears in both and an annotated test file keeps its name.
With 19 distinct failures and repeats across steps, check for three omitted names on that job
and no count on a job with 16. Verify that pending steps at a size or time cutoff add nothing
to the count and the cutoff warning remains visible.

## Check tools and image preparation (artyomsv/code-spire#854, 2027-01-01)

The decision box and dialog tests use fake tickets. On a live installation, open a factory-written plan and
a prepared ticket with tools. Check the wording in both views, then update the app to a release that supplies
different versions of those tools before approving. Confirm that registration uses the new digests for the
factory-written plan and preserves the original digests for the prepared ticket.

The worker tests use a simulated clock and fake images. On a live worker, check a verify that times out
during image preparation and one that finishes preparation with less than a second left. Confirm each
reports `timed_out` with no checks and logs one warning naming the run and elapsed preparation seconds.
If the final ownership check reduces the remaining time from at least a second to less than one,
confirm the warning names that check and reports only the time spent preparing images.
Check that the warning contains no image, registry, credential or exception details.

The Docker timing tests use fake operations and a controlled clock. On a live Docker worker, run a short
check with a slow image pull followed by a check that times out. Compare each reported duration with
the interval from the start request to exit or timeout. Confirm the pull reduces the time left for the
second check and that cleanup and log collection add nothing to either duration.
Confirm a slow container start reduces the wait budget and a successful exit observed after the
deadline still reports a timeout. Delay the Docker wait response for a failing check until after the
deadline. With worker and daemon clocks synchronized, confirm that a failure recorded before the
deadline retains its exit code and a failure recorded after it reports a timeout.

Queue tests count slot reads with fake workers and simulate changes in availability before refusal and claim.
On a live queue, keep the only worker that can make check images busy while several checks wait.
Repeat with a spare slot on a worker that cannot make images. Trace the planning and settlement queries
separately from claims and screen refreshes. Confirm one planning count and no extra counts for these
waiting checks. Confirm that a capable worker arriving before the refusal check prevents an unavailable
answer and that two orchestrators cannot claim the same last slot.

Dashboard tests simulate HTTP 409 responses, and the edit test uses fake saved rows. On an installation
that already has both `docker.io/x` and `docker.io:443/x`, try saving each without changing its address or
path. Check that Address is marked, the message explains how to retry, and both rows remain unchanged.
Try moving a test login to an occupied address and path. Confirm the page asks for a correction
without suggesting deletion. Try adding the same registry and check that the page suggests editing
the saved entry or changing the path.
No deletion is needed for these checks.
