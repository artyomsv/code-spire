# Data Model

## Work-item bookkeeping (M3)

V63 adds `scm_provider.revision` for credential-authority rechecks. V64 introduces `work_source`
(explicit account/repository, immutable tracker scope, health and scan cursor), source-owned
stable actor IDs, immutable `autonomy_profile_version` definitions, repository ceilings and
label mappings. It also introduces `work_item`, delivery dedupe, encrypted work outbox and the
reserved work gate table, plus nullable work coordinates on `factory_run`.

`work_item` contains coordinates, generation, admission profile/version, workflow phase/status,
policy revision and reason. It contains no body or tracker status. Those are fetched for
each detail request and are not copied into events or outbox payloads. `WorkItemEvent` retains
the combined mode vector at admission, effective modes, applied/ignored label provenance and
authority revisions. Its event-store and outbox encryption use distinct AADs.

The item ID is a versioned SHA-256 digest of eight length-prefixed, normalized SCM/repository
and tracker identity components. Mutable issue keys, account credentials and display names do
not change identity. Redelivery records, event append, projection and outbox share one JTA
transaction; a failed projection rolls all of them back. A scan page advances its cursor only
with the reconciled page. Source failure records health and preserves existing workflow.

V172 adds `work_item.title_changed_at` and `work_item.title` (BYTEA, artyomsv/code-spire#643, ADR-043 amended): the ticket's title when it was last observed,
**Tink-encrypted**, AAD `work-item:<id>:title`. NULL until a scan or a label delivery observes the ticket after the
upgrade; there is no backfill. `WorkItemTitles` is its only reader and writer: it keeps the stored bytes of an unchanged title, because
the same title encrypts to other bytes and any other value of the column sends a `work_item_changed` notice (V104).
`title_changed_at` is the tracker's own time of the ticket's last change when that title was read; a read with an older time, or with none,
does not replace the title. It is in the clear and sends no notice.
`title_account` (`<scm_provider.id>:<bot_account_id>:<SHA-256 of the encrypted token>`, in the clear) names the account and the token that saw the
title. A title is served only while the source reads its tracker with both; after a change of either it counts as none until the ticket is observed again.
The title is not served either after the tracker refused the present account the ticket, or the whole
repository or project (401, 404, a 403 that is no rate limit, or a 410 of a ticket or of the ticket list), until that account has seen the ticket again. It stays stored; the times of V180 below decide. It is
not served while the source, its repository or its account is switched off. On GitHub the scan lists open tickets only, so the list never gives the title of a closed
ticket. A read of that ticket does: its turn in `WorkTitleRecheck`, a label delivery, or its page.
`work_item.title_checked_at` (V172) is when a scan's list or a read of the ticket last answered for the title, or when its last check failed for another
reason than access. After each scan pass `WorkTitleRecheck` reads 3 tickets that the pass did not return, first the ones with no time, then the ones with the oldest (an item with `left_out` and no title has no turn), or it does so before a scan when a new window of the scan's request budget begins or the last round is 5 minutes ago. A hidden title has its turn too. A refusal also moves this time. It is in the clear and sends no notice.

V180 adds `work_item.labels` (BYTEA, artyomsv/code-spire#644, ADR-043 amended): the names of all labels of the ticket when it was last observed, a JSON array,
**Tink-encrypted**, AAD `work-item:<id>:labels`. It is no part of a decision: the policy still reads the labels, and who added them, from the tracker. The same reads that give the title give
the labels (the scan's list where it names them all, else the full read of the ticket), so `title_account`, `title_checked_at` and the three times of the next paragraph hold for both, and `WorkItemTitles` is the only reader and writer. Unchanged labels keep their bytes; changed ones send a `work_item_changed`
notice, so an open search runs again. NULL until the ticket is observed after the upgrade; there is no backfill. An empty array says that the ticket has no label.

**When a title and its labels are shown** (V180, `TitleReadOrder`). `work_item.title_seen_at` is the newest good read of the ticket, `work_item.title_refused_at` the newest refusal of
it, and `work_source.titles_refused_at` the newest refusal of the whole source. They are served only while the first is later than both others (SQL function `title_shown`). A list that names
the ticket is a good read of it; a list that leaves it out says nothing about it. So a source that comes back shows each ticket only when the account has seen it again. Each time is
when the read began, by the database's clock, and only moves forward, so two reads can be noted in any order; of two that began together the refusal wins. They replace the flags `title_refused` and
`titles_refused` of V172, which V180 drops: what was shown at the upgrade stays shown, and the rest waits for its next good read. `-infinity` says never.

**Which read replaces a stored value** (V180). `work_item.title_read_at` and `labels_read_at` are when the read that gave the title, or the labels, began. `labels_changed_at` is for the labels what
`title_changed_at` is for the title. A read replaces only what it carries, and only when it is older in neither time. So a read of the ticket that stores nothing, or a list without labels, discards no labels.
All these times are in the clear. A time sends a `work_item_changed` notice only when it shows or hides a title.

The search of the list (artyomsv/code-spire#644) adds no index or hash. `WorkItemSearch` reads `id` and `issue_key` of every item that the
status and repository filters select (never one that is `left_out`), then decrypts in memory, 500 items at a time and in the snapshot of the list: first the titles,
then, for the items still not found, the label names. The words are
never sent to the database. What cannot be decrypted is passed over. **The cost of one search that finds nothing,** which is the most:

| Items that the filters select | SQL statements of the search | Titles decrypted | Label lists decrypted | Estimate, not measured |
|---|---|---|---|---|
| 600 | 5: 1 for the items, 2 for titles, 2 for labels | up to 600 | up to 600 | 0.02 to 0.05 s |
| 10,000 | 41: 1 for the items, 20 for titles, 20 for labels | up to 10,000 | up to 10,000 | 0.2 to 0.8 s |

The estimate assumes 10 to 40 µs for each value. The page itself, its counts and the queue cost what they cost without a
search. An item that its number finds is not decrypted, and one that its title finds needs no labels. The search runs again after
each pause in the typing and at each change notice, once for each open screen that has it. Each one holds a database connection while it runs, so
`WorkItemSearchSlots` lets 4 run at the same time in one orchestrator. One more waits up to 3 seconds without a connection and is then refused with a 503.

V65–V71 add staged source pages and recoverable tracker effects, clamp and gate projections,
phase attempts and reservations, prepared artifact references, run dispatch/result inboxes and
delivery claims. Preparation records references, digests and base coordinates, never artifact
bodies. WorkControl preserves recorded factory/reviewer/tracker IDs and takeover/resume facts
inside encrypted workflow history. V71's work_activity_receipt deduplicates channel deliveries;
work_run_hold_outbox durably repeats exact-binding revocations until the run ends.

The runworker schema separately stores encrypted work execution, retained topology, readiness,
publication permits and terminal acknowledgements. V4 adds work_publication_revocation keyed by
run ID and binding digest. It deliberately has no execution-row FK: a hold may arrive before the
execution command. Its durable refusal is independent of the M1 cancel claim. In-flight publication
outcomes remain recorded without completing a suspended work-item phase.

V179 is for the request use of a scan (artyomsv/code-spire#638). `work_source.scan_pass_*` and `scan_incomplete` are the pass in
progress, `scan_watermark` with its `scan_watermark_basis` the start of the last complete pass and what it was read under,
`scan_full_at` the last full one, `scan_full_requested_at` the time a person asked for one (empty again after a complete full pass that began later),
`scan_spent` with `scan_spent_since` the request budget, `scan_resume_at` a wait, and `scan_bot` the forge account that the
budget and the wait were measured for: another bot on the same account row starts without them. The change feed ignores all of them. `work_scan_candidate.failures` counts failed reads of a staged ticket, and
`stopped` marks one that is there for its stopped item and not from a list. `work_item.left_out` hides an item of a
ticket that never had a factory label from the lists. `waits` on `work_item_preparation_attempt` and `work_prepare_effect` counts the
waits for a rate limit, which are not tries, so `attempts` may be 0.

## Land (M4 slice 2, ADR-048, orchestrator V90–V95)

V90 adds `repository_land_settings`, one row per repository with `revision`, `updated_by` and `updated_at`
like `repository_build_defaults`: `merge_method` (`merge`, `squash`, `rebase`), `ticket_rule` (`comment`,
`close`) and `fix_attempts` (0..10). No row means merge, comment, 3, read in code, so no backfill. It is not
part of `work_repository_policy`, because a label may never choose what a land spends or does to a ticket.

V91 adds `work_land_effect`, one row per approved land attempt (`effect_id` is the attempt), written in the
same transaction as the `PHASE_STARTED` that enters land, bound to item, generation, revision, pull request
and `approved_head`. `state` runs `pending`, `checking`, `waiting_checks`, `merging`, `uncertain`, `merged`,
`cleaning`, `done`, or ends `handed`, `fixing`, `closed`, `refused`. `detail` (GitHub's message and the check
summary) and `fix_payload` (what a land fix run is told) may quote source and are Tink-encrypted under AADs
`work-land-detail:<effect_id>` and `work-land-fix:<effect_id>`. `merged_by` is `factory` or a stable provider
id, never a login. A partial unique index allows one recorded merge per item, generation and pull request.
V92 adds `failing_since`, the start of a row's current run of failed reads; a row before the merge call is
handed over six hours after it. V93 adds `ticket_note` (`ticket_close_unsupported`), kept apart from `note`
(`branch_delete_failed`).

V93 also adds `work_tracker_outbox.effect_class`: `phase` rows (every row before it) are sent only while the
item is still at their revision and phase; `post_land` rows are enqueued with `WORK_ITEM_LANDED` and drained
whatever the item's phase or status, matched on generation only, and a close is sent only while the ticket
rule is still `close` and after the comment. Invalidating milestones refuse only `phase` rows.

V94 adds `work_land_observation`, keyed by item, generation and pull request: a merge webhook whose pull
request read failed or did not show the merge yet. It is written with the delivery receipt, read again by
every land sweep, and deleted once settled or once the item is retired, completed or in a newer generation.

V174 adds `work_item_gate.land_threads` and `work_land_effect.land_threads` (encrypted JSON: the thread's reference, its place, the severity, and whether
the finding does not block because it is in a document; never its text). The gate's list is written once, when a land gate opens, and the
approval copies it as it is when it was given in the dashboard. Null means that none was recorded, and nothing is resolved then, as with a list that cannot be read. `threads_settled_at` says when the
threads were answered. `threads_resolved` holds the references of those the attempt resolved, and the item's next land gate leaves them out.
`threads_claim` and `threads_claimed_until` name the pass that may write on the threads, for two minutes at a time, so two instances never do.
`threads_failing_since` is the start of the 10 minutes that a fault on the threads may hold the merge. The encrypted `detail` also holds the rules that blocked the merge (`MergeBlocks`).

V95 lets `work_land_effect.method` be `unknown`. The method is written when the merge is claimed, so a
recovered merge records what was sent; a merge the factory did not make records `unknown`.

## Specification, plan and steps (M4 slice 3, orchestrator V96–V103)

V217 adds `work_check_handoff` for failed checks handed over without a batch. Each row belongs to a
work item, generation and review attempt. These keys, the repository ID, PR number and reviewed SHA bind
the encrypted JSON list of check numbers, safe names and cause codes. It contains no diagnostic text.
The item decision and its row commit together and the trigger sends `work_item_changed`. Deleting the
item removes its rows. Older hand-offs can have no row. Log sizes remain in `work_check_log_notice`.

V215 adds `repository_id` and `pr_number` to `work_check_rerun`. A partial unique index allows one new claim per
work item, repository, PR number and head SHA. The attempt and try still identify the row that receives the answer.
Both new columns stay null on V200 rows, including second tries. The reader recovers their PR from encrypted item
history for that attempt and SHA. Missing or contradictory identities count against every PR for that item and SHA.

V200 adds `work_check_rerun`, one row for each time the factory asked the forge to run the failed checks of an item's head again
(review attempt, try, head, `asked` / `started` / `refused` / `partly_refused`). It holds no text of a check.

V198 adds `work_pull_request_state`, one row for each item and pull request: what `WorkPullRequestWatch` read of it last (state, `merged`,
`draft`, head, branches, `conflict`, the counts of the checks, the size, `opened_at`). It goes with its item. It is
for the item page only: nothing decides on it. NULL means that the read did not say. `read_at` is when the read began, by the database's
clock: an older read never replaces a newer one, and a change of `read_at` alone sends no `work_item_changed`.

V199 adds `title` (Tink-encrypted, AAD `work-item:<id>:pull-request:<number>:title`; an unchanged title keeps its bytes), `merged_at` and `is_final` to it.
`is_final` means that the pull request was merged and the title is kept, so `WorkFinishedPullRequests` does not read the pull request of a completed item again.

V152 adds `work_review_fix`, one row per review fix batch (artyomsv/code-spire#623): `fix_id`, `work_item_id`,
`generation`, `pr_number`, `review_id`, `reviewed_head`, `state` (`fixing`, `done`, `handed`, `ended`: the item
went on another way, a close, a merge, a land fix, a readmission or a Stop, and `reason` is that fact's reason), `reason`, `note`
(the limit an item limit named), `target_count`, `targets` and `left_targets` (Tink, AAD `work-review-fix:<id>` and
`work-review-fix-left:<id>`: they quote finding messages and agent text), `same_model`, `fixed_head` and `still_open`
(written when the next review of a later head is observed). Unique on `(work_item_id, generation, reviewed_head)`, so
one head is fixed at most once. Its triggers send `work_item_changed`.

V156 adds `work_review_fix.target_kind` (`findings`, `checks`; every earlier row is `findings`) and the state
`ci_failed`: CI failed on the round's push, so the review was skipped, `fixed_head` is that push and `still_open` is
null. `still_open` is null for a `done` round of checks too: a review does not say which failed checks are left.

V162 adds `work_review_fix.superseded`: a Recheck set aside this handed-over round of a base merge and may make another on
the same head (artyomsv/code-spire#694). The unique index on `(work_item_id, generation, reviewed_head)` now covers only
rows that are not superseded.

Since artyomsv/code-spire#754 a round is superseded in one more case, with no migration: a new round that merges a base commit which this one did
not merge replaces it. The older row is set in the transaction that inserts the new one, because the index needs that. When a limit
stops the start, nothing is inserted beside it and the older row stays. Such a row still counts as the one repair of its head once the conflict is
gone: a superseded row with no `base_tip` and no limit note counts while a later row of the same head has a `base_tip`. Rows that
were superseded in the other cases do not count. The mark of an automatic try, `AUTOMATIC_RETRY`, is an event of the item only: no table, no
column and no new component of `WorkItemEvent`.

V157 adds `work_check_log_notice`, one row per `(work_item_id, generation)`: the latest read of failed checks met logs
longer than the CI log limit. `head_commit`, `limit_kib`, `logs` (read), `oversized`, `largest_bytes` (null when unknown).
Sizes only, so nothing is encrypted. A read whose logs all fit deletes the row; one that fetched no log leaves the row of the same head. Its trigger sends `work_item_changed`.

V171 adds `repository_build_defaults.toolchain` (null, or 1 to 40 characters): the name of the listed agent image that builds and `/fix` run in. Null is
the harness's own image. A save that leaves the field out keeps the stored name while the harness stays the same; a blank one clears it. `harness_catalogue.harness` holds `harness/name` for the answer of such an image. A preparation has the name in
its own `toolchain` field, which is part of its binding only when it is set.

V225 separates two receipt times in `harness_catalogue`. An `OK`, `NO_CATALOGUE` or `UNREADABLE`
answer replaces the status, models, pin and `observed_at` together and clears `failed_at`.
`IMAGE_UNAVAILABLE` sets `failed_at` and preserves that whole observation only for an `OK` row
with the same key and exact image reference. Otherwise the row has no models, pin or observation
time. V225 moves existing unavailable rows' timestamps from `observed_at` to `failed_at`.

GET `/api/repositories/{repository}/factory/build/options` returns two nullable UTC instants
on each entry in `models[harness]` and `toolchainModels[harness][name]`. `observedAt` is the
receipt time of the current authoritative image answer, including a missing or unreadable
catalogue. `failedAt` is the receipt time of the latest outstanding `IMAGE_UNAVAILABLE`
answer. A retained list stays `OK` with both times. A failed first read has only `failedAt`,
and an unread image has neither time. An absent catalogue yields `UNKNOWN`. Catalog-backed
offers can be `OK` without an image observation, so check `failedAt` independently of status.
The response omits image references and pins.

`asked_at` tracks the newest accepted request, including failures. For the same reference only
a strictly newer request can supersede a timed row. A timed answer for the configured image
can replace a legacy untimed row or a different reference. Untimed answers can only insert.

V226 adds `retry_count` and `retry_due_at`. An unavailable image becomes due one minute after
the latest accepted failure, including failures outstanding at upgrade. Every 15 seconds the
orchestrator checks configured keys and exact references. It claims all aliases of the same
harness and reference together before sending. Each claim consumes one of three extra requests
even if delivery fails. The next is due at least one minute later. Further failures can delay
that deadline and never replenish the count. After three claims the deadline stays null until
an authoritative answer or a reference change resets the streak.

Startup and regular refresh continue independently at `spire.harness-catalogue-interval`
(default ten minutes). Setting it to `off` disables startup, regular refresh and retries.

Reviews, replies, builds, drafts and `/fix` check the model and thinking level against the same
snapshot that supplies the run image. A retained list pins runs even without a requested level.
Hidden models remain valid by name. The picker still uses vendor visibility and priority, enabled
model resolution and API key pricing. An unknown model returns `model_not_run_by_harness` and
an unsupported level returns `effort_not_offered`.

Changing a harness or toolchain tag immediately hides that key's old list and pin. Until the
new image supplies a list, an image-based check returns `effort_unverifiable` for a requested
level. Without a level it can use the configured tag if there is no pin. Harnesses that take
their offers from the model catalog can still verify levels without an image label. Their
projected `OK` describes the offer. The pin and both timestamps come only from the matching
image row, so an unread image has no observation time.

V222 adds `repository_build_defaults.verify_tools` (JSON): the ids of the tools of each check, one list for each of `verify_commands`. `[]` means
that no check has tools. The table refuses another number of lists. The row has ids only. The digests are in the preparation
(`checkImages`), so a later release does not change what was approved.

V149 adds `repository_agent_internet`: `revision`, `mode` (`installed`, `off`, `hosts`, `open`), `hosts`, `updated_by` and
`updated_at`. No row is `installed`. `run_egress` gains `source` (`model`, `web`; part of its key) and `unreached`.
V169 adds `repository_fix_settings`: `revision`, `enabled`, `updated_by` and `updated_at`, one row for each repository whose `/fix` switch
was saved. No row is off. What a `/fix` runs with is in `repository_build_defaults`. The first start after V169 writes the key
`factory-fix.switches-seeded` to `app_setting`, and rows with `updated_by = 'upgrade'` when the two old variables are set. It has no work-item trigger:
no work-item screen shows it.

V96 adds `repository_build_defaults.preparation` (`composed`, `generated`), default `composed` for every
existing row; a repository with no row reads `composed` in code. A save that omits it keeps the stored value.
Admission reads it for an item not admitted before (ADR-049); the feature flag that kept it dark until slice 11
is gone. V96 also adds `factory_run.step_index` (null, or 0 and up): the plan step a
run built. There is no `phase` column: verify is not a run, and `kind` already names spec, plan, build and fix.

V97 replaces the `factory_run_failure_cause_closed` CHECK with V46's set plus `ARTIFACT_MISSING`: a specification
or plan run that handed over no artifact. A run that did hand one over is `succeeded` with a null `pushed_ref`; the
artifact's text is not stored on `factory_run`.

V98 adds `work_prepare_effect`, one row per specification or plan attempt (`attempt_id`), inserted with the
`PHASE_STARTED` that enters spec or plan for an item carrying a draft (`WorkDraftProjection`, `ON CONFLICT DO
NOTHING`). `kind` is `SPEC` or `PLAN`; `state` runs `pending`, `uncertain`, `sent`, `done`, or ends `refused` (the
invalidating milestones refuse a pending row with `work_item_invalidated`, as for the run and verify effects).
`provisional_digest` and `setup_revision` are written by the dispatcher's claim; `note`, `validation_error` and
`result_payload` are Tink-encrypted under AADs naming the attempt. V98 also adds `work_item.preparation_mode`
(`composed`, `generated`), projected from the item's draft: the mode it was admitted under, which the copy sweep
(`composed`) and the draft sweep (`generated`) select on, so a repository switched later changes only items admitted
after the switch (A16). It widens the V93 `work_tracker_outbox.effect_class` CHECK with `draft`: a ticket comment
carrying a written specification or plan, bound to the generation and the draft attempt, never the item revision.
The plan named this migration V97; slice 4 took that number for `ARTIFACT_MISSING`.
V175 widens the same CHECK with `reply`: the answer to a refused ticket command, bound to the generation. Its id is derived from the
item, the channel and the delivery, and it commits with that delivery's `work_activity_receipt`, so there is one reply per delivery at most:
a comment that is restricted, or whose readers are not known, has the receipt and no row, and so has a command on a pull request whose
readers are not the ticket's. V175 also adds `work_tracker_outbox.reply_comment_id`: the comment a reply answers, null in every other class. The tracker is
asked about it just before the write. When the comment is no longer open to every reader of the ticket, or the column is null, the row
ends `refused` with the reason `comment_not_open`, and the receipt stays as it is.
A comment that offers commands keeps them apart in its encrypted payload (`invitation`: the gate, its version and the text). The outbox adds
them when it sends the row, while that gate is open, and stores the final text in the same transaction.

What the row holds (slice 6): the dispatcher's claim writes `run_id`, `provisional_digest` and `setup_revision`
before the send. The automatic retry is a new row, inserted with `DRAFT_RETRY_REQUESTED`, whose `retry_of` names the
refused attempt and whose `validation_error` is encrypted under `work-prepare-error:<attempt>`; `note` is encrypted
under `work-prepare-note:<attempt>`. A terminal result is stored once in `result_payload`, encrypted under
`work-prepare-result:<run_id>`, then applied and marked `result_processed` (`done`, or `refused` with the reason when
the item no longer runs that attempt); a scheduled recovery applies any stored result a crash left unapplied. The
written specification itself is a `work_item_artifact` row of kind `SPEC`, encrypted under its own id, and its ticket
comment is a `draft` outbox row whose id is derived from the attempt, so a redelivered result enqueues nothing new; a
takeover refuses it while it is still pending.

V99 adds `work_prepare_effect.deferrals` and `retry_after`. A remote read before the claim that did not answer (the
tracker's evidence or ticket read, or the base branch head) leaves the row `pending` with that read's reason, counts
a deferral and sets `retry_after` 30 seconds out, doubling each time; the dispatcher drains only rows whose
`retry_after` has passed. The fifth deferral in a row refuses the row and stops the item with the read's reason. A
refusal the setup settles (`build_defaults_missing`, `repository_account_missing`, a changed policy) stops at once.

V100 adds `work_step_summary`, keyed by `(work_item_id, generation, step_index, run_id)`: what a build step's agent
said it decided (slice 8). The row is written when the run's ready result is applied, in the transaction that
acknowledges it, so a replay inserts nothing (`ON CONFLICT DO NOTHING`). `summary` is the `StepSummary` JSON,
Tink-encrypted under `work-step-summary:<item>:<generation>:<step>:<run>`; a ready without one is state
`summary_missing` with no summary, so the steps view (`GET /api/work-items/{id}/steps`, admin only) can say the
step recorded no decisions. The steps view returns the newest run's row per step of the current generation.
`step_index` is the plan step the run was dispatched for (`factory_run.step_index`), 0 for a build that is not a plan
step. The plan named this migration V98; earlier slices took V98 and V99.

V101 adds `work_item.step_index` and `step_total` (slice 9, A17), the plan cursor projected from `WorkItemEvent.steps`
when each event is appended: the next step (0-based, `step_total` once done) and the approved plan's step count, both
NULL for an item without a cursor. V102 adds `work_run_effect.required_start_run_id` and `required_start_head`, written
with the dispatch claim of a later plan step whose start is required: the orchestrator refuses a ready naming another
start, and a `CHECKPOINT_MISSING` failure records that run as lost. V103 replaces the
`factory_run_failure_cause_closed` CHECK with V97's set plus `CHECKPOINT_MISSING` (before it an alias of
`CLONE_FAILED`) and `START_NOT_DESCENDED`. The plan named the cursor migration V99; earlier slices took V99 and V100.

The draft itself is a fact on the item event, `WorkItemEvent.draft` (`WorkDraft`): the mode, the stored specification
and plan references, the revision counts, the two approvals, the base commit the specification read and the setup
revision. It holds references only; the text is stored encrypted, as a composed task's is.

Raised limits are a fact on the item event too, `WorkItemEvent.raise` (`WorkLimitRaise`, artyomsv/code-spire#755): the total of the builds of the plan and
the total of the repairs granted to this item, whether the latest raise adopted the current limits, the seven numbers before and after it (the six limits and the repairs), the operator,
the note, and the name and version of each profile that took part. `policy.extraRuns` is the grant inside the effective limits. In the
database both are in the encrypted event only: no table, no column and no migration. The event also goes to `cs.work-events` as JSON that
the application does not encrypt, with the operator and the note, as every other operator note does. There the short retention and the
disk encryption of the broker protect it (ADR-014). An event from before reads as no raise and 0. An older orchestrator ignores both, and its next event
of the item loses the grant.

The repairs of an item are counted in `WorkItemEvent.progress.repairs`, beside `runs`, which counts the builds of the plan only (artyomsv/code-spire#767). There is no
table, no column and no migration. An event from before reads as 0 repairs, and its `runs` hold the repairs of that time. An older orchestrator drops the count and the
granted repairs with its next event of the item, and counts a repair as a build again.

## M3 repository ownership (ADR-042, slices 1–2)

V60 adds `repository` (UUID, kind, canonical forge origin, workspace, slug, enabled, revision)
with unique `(scm_type, forge_origin, workspace, slug)`, and `repository_account` with a repository
FK, account FK and one row per REVIEWER/FACTORY role. `review_status.repository_id` and
`factory_run.repository_id` are nullable during the bridge. Existing history keys stay intact.

Three settings live on the repository row. V88 adds `reviewer_may_approve` (boolean, default true,
ADR-047): off, every review there is posted as a Comment. V115 adds `block_approval_at` (text, not null,
default `BLOCKER`, checked to `BLOCKER`, `MAJOR` or `MINOR`; ADR-047 as amended 2026-11-14): an open finding at
or above it makes the review Request changes and holds a factory land. V120 adds `verdict_labels` (boolean, not
null, default false; ADR-047 as amended 2026-11-24): on, each posted review sets one `review: ` label from its
decided verdict, and `review_status.label_failure` (text, nullable) holds why the last label call failed: the last
posted review's, or a skipped run's `review: ci-failed` (written for that run's commit and `run_round` only). It is
the failure's kind and HTTP status, never a forge response body. V121 adds `start_review` (text, not null, default `IMMEDIATELY`, checked to `IMMEDIATELY` or
`AFTER_CHECKS`; review waits for CI): with `AFTER_CHECKS` a review of a new head waits in `review_checks_wait`
(one row per review: repository, head, the run's round, fork flag, stage, the wait's start, the sweep's next read,
a skip's failed checks, why the last read of the checks failed, and since V140 the check counts of the last read
that gave them, `checks_done`, `checks_failed` and `checks_total`, null when unknown and cleared by a later round, and since V193 `ended_read_at`:
when the newest read that found the pull request merged or closed began, by the database's clock; while it is set nothing claims the round, and a later read that finds the pull request open or a later round clears it; FK to `review_status` with ON DELETE CASCADE) until its checks finish. The stages are
`admitted`, `waiting`, the claimed `starting`, `starting_unfinished` and `skipping` (the recoverable intent of an outcome the sweep
finishes after a crash), and the terminal `started`, `skipped` and `timed_out` (the last also the hold that keeps the
review started on the 60-minute timeout from approving). The row is the review's latest admitted run of a repository that
waits for checks, written `admitted` in the round lock that admits it, made `waiting` once the review header is set up,
and never replaced by an earlier round; a repository that starts reviews at once writes no row. The read model shows `waiting_for_checks` and
`skipped` (a red build: no review and no charge; with Verdict labels on, the pull request is labelled `review: ci-failed`
while its head is still exactly the skipped commit, best effort; docs/UNVERIFIED.md, the ci-failed entry). V121 also adds `review_status.run_round` (int, nullable): the round
of the run whose header the row holds. Every accepted run's header write sets it (a run started at once, a re-run, a
waiting run's header and its readying). A run's header is initialised once per round, only while the row holds an
earlier round, evaluated on the locked row: whichever of a waiting run's caller and its readying comes second keeps
the first one's token (the readying then only shows the run waiting), and a paused run never replaces this or a later
run's status, posted verdict or run token. V136 adds `review_status.outcome_complete` and `posted_complete` (boolean, not null, default FALSE) and `outcome_run_token` (text): whether a review outcome read the whole change (not degraded, no file left out of or cut from its diff, no failed agent, and a forge diff of that commit that was not cut, `diff_truncated`), with the run that wrote it, and that flag copied when the same run's post arrives (another run's post copies FALSE); the next round's `PriorRun.complete` reads it, and only a complete posted review lets that round read just the delta (round-aware re-review, slice 2). V105 adds nullable
`review_llm_provider_id` (FK to `llm_provider`, no ON DELETE action): the LLM provider the
repository's reviews and replies use, null meaning the global default. Deleting a provider a
repository names is refused (409); a switched-off one refuses the repository's reviews rather than
falling back to the default.

The review model is chosen where it is used, not on the provider (2026-11-20,
docs/superpowers/specs/2026-11-20-llm-provider-without-model-design.md). `llm_provider` is a connection
(name, type, base URL, temperature, max tokens, enabled, default); V119 drops its `model`
column, and V159 moves its key to the shared pool ("Provider keys and budgets", below). The global default model is the app setting `llm.default-model` (`app_setting`, V7), written
together with the default provider in one transaction and cleared when the default provider is deleted;
it counts only while a default provider is enabled. V118 adds nullable `repository.review_llm_model`:
the model a repository's reviews use with `review_llm_provider_id`. V118 copied the default provider's
model into the setting and each repository's provider model into its column. A model name in either
place is a bare string, not a foreign key; deleting, renaming or retyping a manual model is refused
while either names it.

V109 adds the harness half of that choice (harness reviews, step 5): nullable `review_harness`,
`review_harness_model`, `review_harness_effort` and `review_harness_pay_with` (`API_KEY` or
`SUBSCRIPTION`). The CHECK `repository_review_harness_whole` keeps them whole or absent: all four null
(review on the API), or a non-blank harness, model and payment with the effort optional, and then
`review_llm_provider_id` must be null, so a repository reviews with an API provider or a harness,
never both. Saving the repository with no harness clears all four. V119 extends the CHECK to the API model: on the
API, `review_llm_provider_id` and `review_llm_model` are both null (the global default) or both set with a
non-blank model; beside a harness both are null. The harness is checked against the
deployment's agent images (`spire.factory.agent-image.<harness>`) before the write, which the schema
cannot see. V109 also adds nullable `review_status.harness_refusal`: why a review's harness start was
refused, in words, for its attention row; null means none.

`repository_legacy_account` is immutable migration evidence: account UUID, kind, base URL,
workspace and role, without credentials or an FK that would erase evidence on deletion.
`repository_registration_bridge` stores the latest registration revision, metadata, selected
repository or named reconciliation problem. Duplicate/stale revisions cannot overwrite it.
Operators repair pending mappings through `/api/repositories/pending`.

Gateway V3 adds nullable `webhook_repo.forge_origin` and `repository_snapshot_outbox`. Triggers
enqueue create/change/delete metadata atomically, including a bootstrap row for each existing
registration. The outbox stores a global monotonic revision, registration id, JSON and `sent_at`;
it contains neither `webhook_key` nor `webhook_secret`. Account/context ciphertext and UUID/AAD
are unchanged. The gateway API accepts/returns an optional canonical `forgeOrigin`; old clients
that omit it on update preserve the recorded origin.

Gateway V4 adds repository UUID, event kind, optional work-source UUID and current revision.
UNIQUE(repository_id,event_kind) enforces one hook per kind through the real registry; a partial
legacy index retains scoped uniqueness for registrations awaiting explicit association. Revision
triggers include these metadata fields. Existing webhook keys, encrypted secrets and rejection
counters are unchanged. ISSUE is a reserved source-bound kind, not an SCM review route.

Orchestrator V61 drops the former account (type,workspace,role) UNIQUE and workspace-by-role
CHECK while retaining scalar role checks and, through slice 9, the populated scm_provider.workspace
column. Account DTOs and runtime reads/writes stopped using it in the cutover. V72 explicitly drops
only that column after the final pre-migration backup. Account IDs, ciphertext/AAD, bindings,
context references and repository_legacy_account evidence remain. repository_unregistered_event
records verified but unregistered deliveries without payload
or secrets, coalesced by registration and full repository identity; its Attention action prefills
registration. Review dispatch requires review_status.repository_id; factory_run.repository_id
is written atomically with queueing. Unmapped legacy rows remain readable but cannot dispatch.

> Defines the actual data: (1) the **domain value types** that flow through events & ports, and (2) the
> **persistence model** — the event store (the versioned source of truth), the blob store, and the
> read-model projections, with relationships and encryption. Companion to [CONTRACT.md](CONTRACT.md)
> (which names these types) and [SECURITY.md](SECURITY.md). Status: **for review** — §7 lists the open
> decisions I want your call on.

## Round threshold (orchestrator V134, round-aware re-review)

V134 adds `repository.major_blocks_from_round` (int, not null, default 3; 0 = never, or 2 to 6): from this round of a
pull request's review only open findings at Major and above block. Every repository, existing ones included, got 3; V146
moves the default, and every stored 3, to 2.
The round is derived from the review's `ReviewCompleted` events in `event_log`; nothing stores it.

V138 (round-aware re-review slice 4) adds four `review_status` columns. `round_base` (int, not null, default 0) is the
count of `ReviewCompleted` events when the round count last started again (Re-run as full review, a retarget): the round
of a review being made is `max(1, completed - round_base + 1)`, a column because the event payload that names the
trigger is encrypted. `round_target_branch` is the target branch the count belongs to, written by the first admitted run
and by a reset, never by a header refresh. `round_limit_head` and `round_limit_raised_at` held the round limit's hold
until 2026-12-16; V144 cleared them. For one release (v0.2.18) `round_limit_head` marked the head of an older review
worker's held post, and a factory land waited on it. V144's own header, which says no code reads or writes them,
predates that and is left as applied (editing it would change its checksum). V145 drops both
(docs/superpowers/specs/2026-12-16-round-limit-blockers-and-majors-design.md). The round
limit itself was the app setting `review.round-limit`; V146 replaces it.

V146 (severity ladder, docs/superpowers/specs/2026-12-17-severity-ladder-and-follow-up-issue-design.md) adds `repository.blockers_from_round` (int, not null, default 4; 0 = never, or 2 to 20): from
this round a new finding is posted only when it is a Blocker. It also adds `repository.documents_may_block` (boolean,
default false). A stored round limit of 0 becomes 0 for every repository; any other is dropped, and the row is deleted.

V147 adds `review_deferred_finding`: the new findings a round did not post, for the review page. `review_id`, `round`,
`commit_sha`, `path`, `start_line`, `end_line`, `severity`, `category` (nullable), `message` (**Tink-encrypted**,
AAD = `review_id`) and `created_at`. A redelivered result replaces its own round. It is apart from `review_finding` on
purpose: nothing counts these rows as open, reconciles them or learns from them.

V139 (automatic restart) adds `review_restart`, one row per review: the restart of its last failed round that may start
again. `head_commit` and `round` name the failure, `number` is this restart's place in its series, `series_since` is when
the series' first failure was recorded, and `due_at` is when the sweep claims it (a lease of 5 minutes once claimed).
`state` is `scheduled`, `starting`, `started` or `ended`, the last with an `end_reason` (`maximum`, `window`,
`switched_off`, `cancelled`, `moved_on`). `starts_waiting` is the start mode, fixed before the aggregate accepts the
round. A row is replaced only by a later round's, and a person's Re-run deletes it. The settings are one app setting,
`review.automatic-restart`, a JSON object of five values: no row is the defaults, and a damaged row or a failed read
starts nothing.

V142 stores one pending `PostComments` per review in `review_post_pending`. The command contains the
publishable findings without the forge credential or diff. Tink encrypts it with `review_id` as associated
data. The decrypted review ID, destination, commit and run token must match the claimed run.

V201 adds `review_status.post_state`. A null value means posting has not started. The first hold atomically
sets `pending` and saves the encrypted command before dispatch. A two-minute lease in `retry_at` covers
a lost dispatch until the broker acknowledges it. Each posting retry claims a fresh lease, checks the
aggregate and run under the round lock, and packs the current credential. A storage outage defers the
claim. If the saved command is missing or unreadable, the run fails with a safe explanation.
Each sweep also clears pending state and deletes the matching encrypted post for cancelled or
superseded reviews and closed or merged pull requests, even if the lease has yet to expire.

V202 adds `post_revision`, `post_part`, `post_resume_at` and `post_wait_reason` to this row.
A matching `PostProgress` advances the revision and records the settled part, deadline and
`pacing` without changing the failure attempt. The scheduler leases the due revision in
`retry_at`. A lost dispatch can be reclaimed with that same revision. Broker acknowledgement
clears the visible wait. The lease remains until a result arrives so a lost result can be replayed. A scheduled failure advances the revision too. Old results cannot complete,
fail or delay a newer dispatch. Supersession resets all four fields.

Failure waits use `content_creation` or `backoff`. Both deadline columns take the latest of any
outstanding pacing deadline, policy backoff and valid provider delay. A terminal posting failure
sets `failed`, clears `retry_at` and retains the encrypted command and recovery deadline in
`post_resume_at`. The failure and aggregate transition commit together. A failed row cannot be claimed automatically.

Manual recovery compares the displayed review, commit, run token and failure revision under
the round lock. The conditional update requires an open, unarchived failed posting row with a
known round and no scheduled attempt. It locks and validates the matching encrypted command
and appends `ReviewPostingResumed` in the same transaction. A refusal rolls back the update.
The winner sets `post_state=pending`, `status=reviewing`, `attempt=1`, increments `post_revision`
and schedules `retry_at` no earlier than `post_resume_at`. The run token, settled part, wait
reason and worker receipts (including the smaller plan) survive. Completion or replacement retires the matching command.
Before a run starts, observe-only registration changes the repository claim from `received` to `observed` and tracks the PR head.
A metadata refresh or observe-only registration keeps the current run’s commit, token and posting deadline.
The scheduler also discards a matching pending command when its round has ended.
V204 saves the original outcome in `review_post_pending.outcome_note` so completion can restore it. A dispatch lease can outlast the displayed minimum.

For an active work item in review, the detail GET reads the delivered PR and head.
The list uses the latest workflow event and cannot supply a live posting deadline.
The current run supplies `reason` (`review_post_pacing`, `review_post_content_creation` or
`review_post_backoff`) and `postNextAttemptAt` (an ISO instant). The Review step shows the
time in the browser's time zone. Dispatch, completion and supersession clear the display.
A terminal failure has no scheduled attempt. It reports `review_post_failed` for an open, unarchived
round with a readable matching command and no scheduled retry. Otherwise it reports `review_post_unavailable`.
The recovery minimum stays private. V203 sends committed changes to the work-item feed
for active reviews in the repository, including when only the deadline changes.

Matching completion sets `posted` and removes the command. A change of head or run token retires the
previous run's hold and resets the phase and due time. The migration recognizes matching V142 holds
and scheduled post failures. It schedules no historical failures and cannot restore discarded commands.

## Separate review agents (orchestrator V130, review agents increment 2b)

V130 adds two columns to `repository`: `review_depth` (text, not null, default `ECONOMY`; `ECONOMY`, `STANDARD` or
`THOROUGH`) and `agent_failure` (text, not null, default `POST_WHAT_FINISHED`; or `FAIL_REVIEW`). Every repository
that existed before reviews as it did.

A review whose agents fan out is held in two tables until its merged result is posted. `review_agent_fanout` has one
row per review, commit and run: the pull request, the lead's context ref, depth and repository agent cap (so a retry
plans alike), the reconcile's verdicts (JSON, **Tink-encrypted with AAD = review_id**: they quote prior findings), the
failure policy pinned when the row opened, the deadline (every agent command's `notAfter`) and `merge_sent_at` (when the
`MergeFindings` was last sent; the sweep sends it again after a 120 s lease). It references `review_status` with ON
DELETE CASCADE. `review_agent_call` has one row per entry (`agent` `''` is the combined group): state
(`OUTSTANDING`, `ANSWERED`, `FAILED`), attempt, `dispatched_at` (set after the send, so an entry is sent once),
`retry_at`, the failure reason (one of a fixed set, never an exception's text), V131's `resent_at` (when the sweep last
sent a dispatched but silent entry its paid command again, through the spend gate, from 120 s before the deadline and
never past it) and V132's `replayed_at` (when the sweep last sent it a replay-only command: a claim lease after the
deadline, then each lease while it stays silent, up to three leases after the deadline; no gate, no credentials, and
the worker only announces what is already stored, so a worker that stored its answer and died before announcing it is
recovered whatever the caps say, and a lost replay is followed by the next; a sent entry fails at the ceiling once its
last replay is a lease old, or a lease after the ceiling if no replay could be sent); it goes with its fan-out row. The row is closed (V133 `closed_at`), never deleted,
once the merged review was handed on (post or verify sent), when the review fails, or by the sweep when its run is no
longer current: the closed row and its entries are the receipt that keeps a redelivered `AgentsPlanned` from opening the
run again, and a closed row is never dispatched, swept or merged. Both go with their review (ON DELETE CASCADE).

Each agent's answer is not stored here: the review worker stores it in `comment_idempotency` under its claim
(`LLM:agent:<name>#<run>`, `LLM:combined#<run>`), as the serialized `ReviewResult` **Tink-encrypted with AAD =
`review_id|commit|claim key`**, so a stored answer cannot be read under another slot. An attempt that fails keeps its
outcome on the claim instead, in the clear as `FAILED|<attempt>|<retryable>|<reason>` (a fixed reason, never an
exception's text), so a second copy of that command re-announces the failure without a call. The worker's V6 `attempt`
records the attempt that owns the claim (NULL reads as 1): only the orchestrator's next attempt takes a kept failure
over, an older attempt's copy never takes the claim back nor reads a newer attempt's outcome, and its cleanup deletes
only its own unposted claim. A claim whose owner died mid-call is never claimed again by its attempt: once its lease
passed, a copy settles it as `FAILED|<attempt>|false|the call's outcome is unknown`. A dashboard Re-run deletes these claims with the others.

## Forge API usage (orchestrator V148)

V148 adds three tables for the GitHub request monitoring
(docs/superpowers/specs/2026-12-19-github-request-monitoring-design.md). None holds a token, a repository, a branch
or a path, so none is encrypted. A **source** is the account the forge counts against:
`scm|<api host>|<forge user id>`, `context|<api host>|<context provider id>` or `unidentified|<api host>`.

- `forge_api_usage`: key (`instance_id`, `window_start`, `source`, `method`, `path_template`,
  `status_class`), values `calls` and `limited_calls`. A write keeps the larger value of the row, so a message delivered twice
  counts once and a window sent again with more calls wins in any order. Read as sums over instances and windows. `path_template` has the names replaced by `{}`, by position (`GitHubPathTemplate`). Rows older
  than 90 days are deleted daily.
- `forge_api_limit`: key (`source`, `resource`), the forge's own `limit_value`, `remaining`, `used`,
  `reset_at` and when it was `observed_at`. Never added up; a write applies only when it is newer. No row for an
  unidentified source, which may be several accounts.
- `forge_api_refusal`: key (`source`, `resource`), the newest request the forge refused for a limit:
  `refused_at`, and `retry_after_seconds` and `reset_at` when the forge sent them. `resource` is `unknown` for a
  secondary limit.

## Seat limits (orchestrator V126)

V126 (PR #485) replaces the `factory_run_failure_cause_closed` CHECK with the V103 set plus
`CREDENTIAL_RATE_LIMITED`, and adds two nullable columns to `harness_credential`: `usage_observed_at` (timestamptz)
and `usage_numbers` (jsonb). They hold a pool member's last reported vendor usage as plain text: a name-to-number map
of at most 16 entries (percentages and times), no source and no secret. Only the last report is kept, a report older
than the stored one is refused (newer wins), and deleting the member erases both with its secret. The Usage page reads
them; they are not part of any key or sign-in file. It also adds `factory_run.credential_feedback_at` (timestamptz,
nullable): a rate-limited run's claim on its seat rest, written in the same transaction as the rest (`SeatRestClaims`).
A replayed `CREDENTIAL_RATE_LIMITED` finds it and rests nothing; a failed rest write rolls it back, so a redelivery
rests the seat once.

## Review prompt safety refusals (orchestrator V218, V219)

V218 adds `PROMPT_SAFETY_REFUSED` to the V126 `factory_run_failure_cause_closed` check.
`factory_run.failure_cause` still accepts every earlier cause and null. Existing rows keep their
original cause. The run detail endpoint derives the title from the stored name when it reads the row.

V219 adds `review_safety_restart`. Its primary key is (`review_id`, `head_commit`) and `round` identifies
the failed round that first scheduled a safety restart. The table starts empty. The scheduler inserts
the key and writes the pending `review_restart` row in one transaction. If an equal or newer round
blocks the write, the transaction rolls back. Cancelling, replacing or deleting the ordinary series
leaves this key in place, including when a person selects **Re-run**.

## The factory queue (orchestrator V160)

V160 adds `run_worker`: `worker_id` (key), `arm` (`DOCKER`, `KUBERNETES`), `build_slots` (0 and up), `sequence` (the
worker's own count of its statuses; a status that is not higher is dropped) and `seen_at`, the
database's time when the worker's last `RunWorkerStatus` was stored. An empty table means that no worker ever reported,
and then nothing waits for a slot. Rows not seen for 24 hours are deleted when another status is stored, so the table never
becomes empty by itself.

V184 adds `host` to it: the host that the worker names, `<arm>:<name>`, null from an older worker. It also adds to `work_run_effect` the build that
this one starts from, `start_run_id`, and `start_known`. The queue writes them before it looks at its rows (`WorkStarts`). Known and null: the build
starts from the base or from the branch of its pull request. The claim makes the same choice again and decides.
`factory_run.held_host_order` is the number of the look that found `held_host` (`RunWorkHeldElsewhere.placeOrder`). A place with a lower number, or with none, does not replace one that has a number.
Null: the end of the build said it, an older run worker, or a worker of another arm after the disk was dropped.

V223 adds `tool_images` to `run_worker`: how the worker makes the image of a check with tools, `LOCAL` or `REGISTRY_REQUIRED`. Null is an older worker, which
cannot make one and gets no check with tools.

V185 adds these two columns to `work_run_effect` and to `work_verify_effect`. `waits_for_host_since` says since when the waiting row's host takes no work while
another one does; null when it does not wait for a host. `given_back_at` says when a run worker gave the work back last: while no worker reports its status, the
row is sent again only a minute later. A build that waited too long is `refused` with the reason `host_away`, or it starts from the base; then the build that it
leaves has a row in `work_run_hold_outbox`, which also says that nobody starts from it again.
It also adds `work_run_effect.dispatched_at`: the send that the row is at, the same moment as `factory_run.started_at` and `ExecuteWorkRun.dispatchedAt`. The claim writes both rows in one commit.
The answer of the broker changes the row only while it has that send. Null: no send, the build came back, or an older orchestrator sent it. That orchestrator settles its own send and does not look at this column.

V183 adds to it `partitions` (of `cs.run-commands`; null from an older worker, empty when it reads none) and `is_stopped` (it said its last
word; a worker in a drain did not). `run_worker_hold` has one row for each id that a worker listed: `worker_id`, `hold_id` (a run, or the attempt of a
check), `is_held`, and `seen_at` (when it was listed last, or when it left the list). A row stays after the id left, for 24 hours and for as long as its run or check is open, because a run that left its worker
is not one that no worker took. The rows go with their worker, and the worker stays as long as such a row. `dispatched_partition` of `factory_run` and
`work_verify_effect` is the partition that the command was sent to. The slots count the command for the worker that reads this partition now. Null means
that it went by its key, because the broker did not say what the topic has. `dispatched_to` beside it names the worker that was chosen, for a person who looks: nothing counts by it, and it
is null when none was chosen.

V160 also adds to `work_verify_effect`:

- `sent_at` (nullable): when the check was claimed for its send. Its deadline counts from it, or from `created_at` for a row from
  before V160.
- `sent_limit_seconds` (nullable): the time limit that was sent (`VerifyWork.limitSeconds()`), which is shorter than the preparation's when the item had less
  time left. The deadline uses it; a row from before V160 counts with the preparation's limit.
- `needs_slot`: false for a check with no commands, which is answered without a run worker. True for every row from before V160;
  the claim of such a row still answers it without a slot.

V224 adds `needs_images` beside it: true for a check with tools, which only a worker with `run_worker.tool_images` can take. False for every older row. The queue, its line on the
screen and the wait for a host read it, because the item's history is encrypted. It is a hint for the order: the claim decides from the command itself (`VerifyWork.hasTools()`), so a wrong
value cannot send a check to a worker that makes no images. It is written once, with the row. A check that a run worker gives back keeps its row, and a new attempt gets a new one.

V181 (artyomsv/code-spire#678) adds `expires_at` (nullable): when the orchestrator stops waiting for the check, by the clock of the database, set with the claim and sent with the check. A row
from before V181 has none, and its end is counted from `sent_at` as above.

It also adds `run_cancel`, the cancel of a run that somebody asked for: `run_id` (key, deleted with its `factory_run`), `reason`, `requested_at`, `next_try_at` (when it may be sent, and its place in the line: each try moves it), and `sent_at`, which is null while the
broker has not taken the cancel since it was asked for or since the run was told as started. A row stays after the end of its run and is then not read. And `factory_run.cancelled_before_start`: true
only when the run worker said that it refused the cancelled run before it made anything. False also means that nobody said it, so such a run counts for the caps of `/fix`.

`factory_run.slot_ack_at` is when a person dismissed the bell's row about a run past the slot limit. It is not `attention_ack_at`,
which dismisses a refused push.

## Build storage (orchestrator V161, ADR-053)

Where finished builds are to be kept while they wait. Not the `BlobStore` of §4, which holds review context in Postgres.

`build_store` has one row for each place that was ever saved. A place is `endpoint`, `bucket` and `path_prefix` (unique
together), stored in one normal form: lower-case scheme and host, no default port, no slash at the end.

- `region`, `path_style`: may change without making it another place. Another `path_style` needs new keys, because it changes
  the host that is called.
- `access_key_enc`, `secret_key_enc`: encrypted with the AAD `build-store:<id>:<access-key or secret-key>:<place>`. The place is `endpoint`,
  `bucket`, `path_prefix` and `path` or `host` for `path_style`, each with its length in front (`11:test-bucket`), so two places
  never give the same text. The issue names only `build-store:<id>`, which leaves two holes. A secret key that was moved to the
  other column would be read as the access key, whose end is shown and which is sent as it is. And a person who can write to
  the table could change the address, so that Test sends a signed request there. Now a change of any part outside the app makes
  the keys unreadable. `path_prefix` does not change the host, but it says which builds the keys work on, and a row never
  changes it. `region` is not in the AAD: it does not change where a request goes. Every save encrypts both keys again.
  **Only `BuildStoreCipher` may open these keys,** also for the tasks that will use the store (artyomsv/code-spire#674 and
  later). It takes the whole row, so the place cannot be left out.
- `revision`: raised by each save of the row, so a reader can tell that its keys or its region changed.
- `retired_at`: set when another place or disk is selected. The row and its keys stay. A save of the same place clears it.

`build_store_selection` has one row: `selected_id` (null is disk, the default) and `revision`, which each save raises. A save
locks this row and is refused when it carries an older revision, also while disk is selected.

**V163** adds `build_store.deleted_at`. An admin deleted the place: both keys are null (a CHECK ties them to it), and the row
stays, so every `BuildStoresCurrent` can name its id. A place is unique only among the rows that are not deleted; saved again it
is a new row. `factory_run` gets `asked_store_id` (the store that was selected when the build was sent), `held_in` (`DISK`, `STORE`, or
`NONE` for a plan step that committed nothing), `held_store_id`, `held_host` and `held_why`, as the run worker said them. One
`held_why` is written at the dispatch: `keys_unreadable`, when the saved keys could not be opened and the build was sent without a store. No foreign keys, because the ids come back in a
message. A place cannot be deleted while a build of an item that has not ended is held in it, or was sent with it and has not
said where it is. An upload that was not confirmed leaves only `asked_store_id`; the settings page warns about it before a delete, and
does not refuse the delete. A delivery that waits for a store has `work_delivery_effect.reason = 'build_store_unavailable'`, one whose publisher could not be made ready has `'publisher_not_ready'`, one whose host has no run worker at work has `'build_host_away'`, and
`not_before` says when a pass looks at it again (one minute later), so it does not take a place from other deliveries. Its `permit` holds no store.

**Run worker V8** (schema `runworker`). `build_store` is this worker's copy of every store: `id`, `revision`, and `connection`
encrypted with the AAD `worker-build-store:<id>`. When the orchestrator says that the store was deleted, `connection` becomes null and
`deleted_at` is set. The row stays, so a command that was sent before the delete does not bring the keys back.
`work_publication_declined` has one row for each permit that was not taken because the store gave no answer, or that was taken and given back because its publisher could not read the store: `attempt_id` and
`issued_at` name the permit, and `reported_at` is null until the broker has the report. Rows go a day after the permit expired.
No row of this schema holds a command with a store: `work_run.execution`, `work_run.permit` and `work_verify.command` are saved without it. `work_verify.command` is saved without its image registry too.
`work_run` gets:

- `store_id`, `object_key`, `data_key`: written with the claim, before anything exists, so an uploaded object always has a row
  that names it. `data_key` is the random key of this one build, encrypted.
- `stored_at`, `stored_bytes`: the store confirmed the object with this size. The run worker writes them after the store
  gave the same size as the gate (artyomsv/code-spire#682). A reader asks the store first and the disk second; with
  an `http` store the disk first.
- `handoff_dropped_at`: the disk of the build was removed because the object holds the build (written on Kubernetes since
  artyomsv/code-spire#683, on Docker since artyomsv/code-spire#675, where the containers and networks go too). From here the object is the only copy. A CHECK allows it only after
  `stored_at`. With an `http` store it comes 45 minutes or more after `stored_at`, when no new upload can start with the link that wrote the object.
- `object_checked_at`, `object_deleted_at`: the object is a debt of its own. `released_at` is about the disk and does not wait
  for it, so a store that is down holds up no disk. The least recently tried object goes first.

**Run worker V9** (artyomsv/code-spire#675) adds three columns to `work_run`. Each arm writes the first one. Only an arm that keeps no unit of a stored build writes the other two, so today the one on Docker, with Disk selected too:

- `permit_issued_at`: with `permit_id` it names the one permit of a publication, because one delivery attempt can get several permits.
- `publish_from` (`DISK` or `STORE`): where the publisher of this permit reads the build. Written once: for a build that a store has before the publisher is made,
  for every other build with the mark.
- `publisher_started_at`: written after a publisher was made, just before it is started. From here it may have pushed. A CHECK allows it only
  with `publish_from`.

The claim of the next permit sets `permit_issued_at` and clears the other two. A `publishing` row without `permit_issued_at` was claimed by an older worker and counts as marked.
A `ready` row with a `permit_id` is a build whose permit was given back and whose publisher the arm may still have; `permit_id` becomes null when that is removed.

**Run worker V14** (artyomsv/code-spire#680) adds the sequence `held_place_order`. A run worker takes a number before it reads where a build is, and sends it with the answer, so a later look always has a higher one.

**Run worker V13** (artyomsv/code-spire#680) names the hosts that used a build. Null in the row of an older worker, and then the arm of the build decides, with one exception that `published_on` has:

- `work_verify.ran_on`: the host whose worker claimed the check. Only a worker of that host ends the check when it is silent, waits for it, or records that nothing of it is left.
- `work_run.published_on`: the host whose worker claimed the last permit. Only a worker of that host looks for the publisher. Null again when the permit was given back. The start names it in an open publication of an older worker, under the same condition as `held_on`, but on Docker only when the publisher reads the disk: where one that reads a build store is, the build does not say. A recovery that takes one over writes its own host, when no publisher was started and the disk was not chosen. On an arm that keeps no unit of a stored build, another host ends the row after 12 stale times without a sign of life of the row and its lease, and only when `run_host.seen_at` of that host is older than one stale time. When it is null and the publisher reads the disk, the host of the build (`held_on`) settles the row, and another host of the arm only after the same 12 stale times. When it is null and the publisher reads a build store, each host of the arm looks for the publisher. The one that has it reads it. One that does not find it calls it gone only after the 12 stale times, and only once it wrote its own heartbeat for one stale time.
- `work_run.given_back_on`: the host that had the permit which was given back last. Only a worker of that host removes what is left of its publisher. Null in the row of an older worker, and then the host of the build decides. The claim of an older worker writes neither column, so `published_on` must not keep the old name.
- `work_guest` (`host`, `run_id`): this host may have containers of a stored build beside the build itself. Written in the transaction that claims a check or a permit, or that names the host of a recovery, also on the host that made the build, and only on an arm that keeps no unit.
  A worker of that host removes the containers and the row when nothing there uses the build. On the host that made the build it waits until the disk was dropped or the build was released. The disk decides too: while the handoff volume of a build is on this host and was not dropped, nothing is removed, because the host may have had another name.

**Run worker V12** (artyomsv/code-spire#680) adds `held_on` to `work_run`: the host that made the unit, as `<arm>:<name>` (the id of the Docker daemon or the run namespace, or `SPIRE_RUN_HOST_ID`). Null in the row of an older worker, until a
worker names it at its start or in a cleanup: each row whose unit its runtime lists, and every row of its arm while no other host of that arm is known. V12 also adds `run_host` (`host`, `arm`): each host whose worker has started, with a build or without one. A name in it is never removed. V13 adds `seen_at` to it, which each start and each heartbeat of a run worker of that host writes.
A worker may record that a build is gone, drop its disk or end it at once only when it is on its own host. For a row without a host nobody may. The one exception is a build whose disk was dropped on an arm that keeps no unit: any host of that arm closes it.

**Run worker V11** (artyomsv/code-spire#676) adds `cause` to `work_publication_declined`: null when the store gave no answer and in each row of an older worker, else the cause that the report names
(`publisher_not_ready`, `fault_before_the_claim`, and `held_elsewhere` since artyomsv/code-spire#680; only the first makes a drained worker wait longer for a sibling). A report that is sent again says the same.

**Run worker V10** (artyomsv/code-spire#677) adds three columns to `work_verify`:

- `owner_id`: the process that runs the check, the same id as in `run_lease`. Null when an older worker claimed the check, or when its owner
  stopped and gave it up. Only the owner writes the end of the row.
- `owner_seen_at`: the last sign of life of the owner. `-infinity` says that it gave the check up. A row without a value is judged by `created_at`.
- `removal_began_at`: a next user of the held build began to remove the check while it ran, in this worker or in another one. An exit code of a kill
  then says nothing of the code.

**The object** is `<path>/<sha256 of the run id>/handoff.v1`: one git bundle, the one that the gate proved, encrypted with Tink streaming AEAD
(`KeptWorkCipher`, `AES256_GCM_HKDF_1MB`) under the key of its row, with the run id as associated data. One bundle is enough:
it holds everything from the base to the approved head, also after several plan steps (`OneBundleIsEnoughTest`).

## Image registries (orchestrator V221)

`image_registry` has one row for each registry whose login an admin saved. `host` and `path_prefix` are unique together and in
one form: a lower-case host, with its port when it has one, no scheme, no slash at an end of the path.

- `username`, `secret`: the login. `secret` is encrypted with the AAD `image-registry:<id>:secret:<login>`. The login is `host`,
  `path_prefix` and `username`, each with its length in front (`4:team`). So a secret that was moved to another row, or whose
  address or user name was changed in the table, does not open, and no login is sent anywhere. Every save encrypts it again.
  **Only `ImageRegistryCipher` may open it.** A row whose address the app does not accept, after a change by hand or a stricter rule, is
  treated as one whose secret cannot be read: it is listed as it is, sent nowhere, and can be edited and deleted.
- `selected`: the one registry that gets the images. A partial unique index allows one row at most. The first row is selected; a
  delete of the selected row leaves none.
- `revision`: raised by each save of the row, not by selecting it. An edit or a delete with an older one is refused, by the `UPDATE` or the `DELETE` itself too.
- `updated_by`, `updated_at`: who saved or selected it last, as the stable subject.

Every change takes one advisory lock first (`ImageRegistryRows.lockForChange`), so two first registries cannot both be selected.

## Provider keys and budgets (orchestrator V159)

`harness_credential` is now the one table of vendor keys, for reviews and runs. V159 adds:

- `provider_id` (UUID, `llm_provider`, set null when the provider goes): the provider an API key belongs to. The CHECK
  `harness_credential_key_has_provider` lets only a seat or an erased key have none.
- `budget_millicents` (above zero, and at most 2^53 - 1 through the API, so a browser reads it exactly; null is no budget) and `budget_reset_day` (1 to 31, default 1).
- `base_url` of an API key has a new meaning: the address its secret was accepted at. No statement picks a key whose
  `provider_base_url(type, base_url)` differs from its provider's (`UsableKeys`). V159 sets it to the address of the
  provider each key is joined to; adding, replacing and a passing Check set it later. The address a key is sent to is read
  from the provider. A seat's `base_url` is not touched.
- `llm_provider.api_key_base_url`: the address of a provider's own key that is still to move. It is kept apart because the
  move can wait for a restored keyset, and the provider can get another address meanwhile.
- `key_changed_at`: when an operator last replaced the secret of an API key.
- `secret_version` (1 for every row at first): counted up by a trigger each time `api_key` changes, a seat's renewed
  sign-in included. `factory_run.credential_version` is the version a run was given, so a run's 401 marks the key only
  while it still holds that secret. Null for a run from before V159, which is judged by `key_changed_at` and its start.
  The mark takes the run's claim `credential_feedback_at` in the same statement, so one run refuses a key once.

The first orchestrator start after V159 compares all keys with each other, names copies in its log, and writes the app
setting `provider-keys.copies-compared`. Later starts decrypt the keys only while a provider's old key is still to move.

`review_key_use` (`review_id`, `slot`, `credential_id`, `chosen_at`; key `review_id` + `slot`) holds the key that one
review round or one reply uses now, under the slot of `CallRefs`. It does not say who paid: each answer names the key of
its call (`ModelUsage.paidBy`), and the row is the fallback for an older worker. A separate review agent has a slot of its
own for the key its call was sent with, which is the key to check when that call fails. A key named here is erased and not
deleted, so a late charge still has its name.

`key_budget_start(day, at)` and `key_budget_next(day, at)` give the first instant of the period that holds `at` and of
the next one. What a key spent is a sum over `llm_charge`, never a stored value; the index
`llm_charge_credential_idx (credential_ref, priced_at) INCLUDE (cost_millicents)` serves it without a read of the table.

`llm_provider.api_key` is nullable. V159 links each live API key to a switched-on provider of the same type and base URL,
and makes one that is not the default where none exists. SQL cannot move the provider's own key, because a ciphertext is
bound to its row. `ProviderKeyMove` does it at startup, in one transaction under an advisory lock, and empties the
column. A secret it cannot decrypt stays in the column and is named in the log at every start.

## 1. Two layers of data

| Layer | What | Where it lives |
|---|---|---|
| **Value types** | Immutable records that are event payloads and port arguments | in-memory / serialized in events & blobs |
| **Event store** | The append-only, versioned log of events — **source of truth** | `spire-orchestrator` Postgres |
| **Object store** | In-flight large payloads (assembled context), **encrypted client-side** | Postgres today (`PostgresBlobStore`); S3-compatible (Garage, SeaweedFS or a cloud store) is possible via the `BlobStore` port |
| **Read models** | Disposable projections rebuilt from events | owning service's Postgres (e.g. `spire-ui`) |
| **Symbol index** *(P3, rung 2)* | Code structure — identifiers and paths, never content | `spire-review-worker` Postgres (ADR-026) |

## 2. Domain value types (records)

Identity & SCM primitives (provider-neutral — mappings verified in [SCM-MAPPING.md](SCM-MAPPING.md)):
```java
record RepoRef(String workspace, String slug)                       // {workspace}/{slug}
record Author(String providerUserId, String username, String displayName, String email)
//   providerUserId = STABLE key (BB account_id / GH id / GL id / DC id); username is mutable;
//   email is OPTIONAL (only Bitbucket DC exposes it) — never logged or persisted.
record DiffRefs(String baseSha, String startSha, String headSha)    // GitLab needs all 3; others populate what they have
enum   Side { OLD, NEW }
record InlineAnchor(String path, String srcPath, Integer oldLine, Integer newLine, Side side)
//   derived from a DiffLine; each adapter maps it to its provider's anchor (see SCM-MAPPING §4)
record ThreadRef(String value)                                      // OPAQUE: comment id (BB/GH/DC) or discussion_id (GitLab)
enum   CommentKind { SUMMARY, INLINE, REPLY }
record CommentRef(String commentId, ThreadRef thread, CommentKind kind)
```

Pull request & diff:
```java
record PullRequest(RepoRef repo, long prId, String title, String description,
                   String sourceBranch, String targetBranch, DiffRefs diffRefs,
                   Author author, String htmlUrl)                   // prId = BB id / GH number / GL iid / DC id
enum   ChangeType { ADDED, MODIFIED, DELETED, RENAMED, COPIED }
enum   LineType   { ADDED, REMOVED, CONTEXT }
record DiffLine(LineType type, Integer oldLine, Integer newLine, String content)
//   carries BOTH line numbers -> this is what makes inline anchoring work on every provider
record Hunk(int oldStart, int oldLines, int newStart, int newLines, List<DiffLine> lines)
record FilePatch(String oldPath, String newPath, ChangeType change, String language,
                 boolean binary, boolean tooLarge, List<Hunk> hunks)
record Diff(DiffRefs refs, List<FilePatch> files, boolean truncated)
```

Review output:
```java
enum   Severity { BLOCKER, MAJOR, MINOR, INFO, NIT }
record Finding(String path, LineRange range, Severity severity, String message,
               String suggestion)                                   // suggestion = proposed replacement, nullable
record ModelUsage(String model, List<TokenCount> counts, int reportedTotal, boolean reconciled,
                  String paidBy, Integer run)  // paidBy: pool id of the API key, run: the review run that sent the call; both nullable. NO money: ADR-023 removed the cost field, pricing is the orchestrator's (ADR-018)
record ReviewResult(List<Finding> findings, String summary, ModelUsage usage)   // rides inline in events (ADR-011)
```

Context:
```java
enum   ContribStatus { OK, EMPTY, ERROR }
record ContextItem(String kind, String title, String body, String uri)     // kind: JIRA_TICKET|CONFLUENCE_PAGE|ISSUE|PULL_REQUEST|EPIC|RULE|CODE_SNIPPET|MEMORY_NOTE
record ContextRequest(String reviewId, RepoRef repo, long prId, String commit,
                      Set<String> ticketKeys, List<String> links, Set<String> expectedSources)
record ContextContribution(String source, ContribStatus status, List<ContextItem> items, long latencyMs)
record AssembledContext(String contextId, List<ContextItem> items,
                        Set<String> contributingSources, Set<String> missingSources)
```

LLM:
```java
record Prompt(String system, String user)                           // rendered from Qute
record ModelParams(String model, double temperature, Integer maxTokens)
record Completion(String text, ModelUsage usage)
```

**Event payloads are records too** — the envelope (CONTRACT.md §3) wraps a typed payload. Example:
```java
record ReviewGenerated(String reviewId, long prId, String commit,
                       List<Finding> findings, String summary, ModelUsage usage,
                       Integer run)  // findings INLINE (small), not a blob — ADR-011; run nullable: whose command it answers
```

## 3. Persistence — the event store (versioned source of truth)

`event_log` — append-only, never updated or deleted:

| Column | Type | Notes |
|---|---|---|
| `global_position` | BIGSERIAL PK | monotonic; the dispatcher reads by this |
| `event_id` | UUID UNIQUE | dedup key |
| `stream_id` | TEXT | aggregate id, e.g. `review::ws/repo#42` |
| `sequence` | BIGINT | per-stream, 0-based |
| `event_type` | TEXT | e.g. `ReviewRequested` |
| `event_version` | INT | schema version |
| `payload` | BYTEA | **Tink-encrypted** JSON |
| `key_id` | TEXT | Tink key id (rotation) |
| `correlation_id` | TEXT | = reviewId |
| `causation_id` | UUID | parent id |
| `actor` | TEXT | system/bot/webhook/operator |
| `occurred_at` | TIMESTAMPTZ | producer clock |
| `recorded_at` | TIMESTAMPTZ | append time |

- `UNIQUE(stream_id, sequence)` → **optimistic concurrency**: appending with an already-taken sequence
  fails; the writer reloads and retries.
- Indexes: `(stream_id, sequence)` for aggregate load, `(global_position)` for the dispatcher.
- **Aggregate load** = `SELECT … WHERE stream_id = ? ORDER BY sequence` → fold via `evolve()`.
- `snapshot(stream_id PK, sequence, state BYTEA enc, key_id)` — optional, added later when streams grow.
- The `event_log` **doubles as the transactional outbox**: the dispatcher tails `global_position`,
  publishes to Kafka, and advances a checkpoint (no separate outbox table for the orchestrator).

## 4. Persistence — object store (S3-compatible)

Large **in-flight** payloads are encrypted objects, referenced by `…Ref` (the object key) in events.
The design is **S3-compatible object storage** (Garage or SeaweedFS for self-host) behind a `BlobStore` port
(swappable to AWS S3 / GCS). Established from v1 (not Postgres) to avoid a later migration.

- **What's stored:** the **assembled context** only (transient; can be large — Confluence pages, code
  snippets). **Diffs are NOT stored** (decision 1 — re-fetched by commit). **Findings are NOT objects**
  — they go to a read-model table (§5).
- **Client-side encryption:** payloads are **Tink-encrypted before upload**, so the store only ever holds
  ciphertext; `key_id` travels in object metadata.
- **Object key:** `CONTEXT/{reviewId}/{uuid}`.
- **Lifecycle:** a bucket **TTL rule auto-deletes** context objects shortly after a review completes.
- **Port:** `BlobStore { Ref put(Kind kind, byte[] plaintext); byte[] get(Ref ref); void delete(Ref ref); }`
  — Tink encryption lives inside the adapter.

## 5. Persistence — read models (projections, disposable)

Built by consuming `cs.events` / `cs.results`; **no FK to the event store** (decoupled, rebuildable).

`review_status` (per PR):
| Column | Type |
|---|---|
| `review_id` TEXT PK · `repo` TEXT · `pr_id` BIGINT · `author` TEXT · `title` TEXT | |
| `status` TEXT · `current_commit` TEXT · `phase` TEXT (diff/context/generate/post) | |
| `findings_count` INT · `last_summary_comment_id` TEXT | |
| `started_at` · `updated_at` TIMESTAMPTZ · `source_position` BIGINT (last applied) | |

`review_thread` (per conversation): `thread_id` TEXT PK (a `ThreadRef` value), `review_id` TEXT, `pr_id` BIGINT,
`status` TEXT, `last_comment_id` TEXT, `updated_at`.

`review_answering` (**V122**, review of PR #457): `review_id` (FK to `review_status`, ON DELETE CASCADE), `comment_id`
TEXT, `started_at` TIMESTAMPTZ, PK the first two. One row per human reply the bot is answering; several can be
outstanding at once. `review_status.answering` (V21) stays the flag the dashboard reads, true while any row is left:
`AnsweringMarks` adds a reply's row and sets the flag, or removes its own row and sets the flag to whether any is
left, in one transaction under the `review_status` row lock. Removing the row consumes the reply: only the finish
that removed it records the reply's ending (a decline's history line), inserted in that same transaction, and any
write that changed a row or the flag broadcasts the review after the commit. A clear that names no comment (a new run, an archive, a
closed pull request, a `FollowUpPosted` from before V122) sets the flag false, and the `review_answering_cleared`
trigger drops the review's rows in the same statement.

`review_thread_turn` (**V110**, harness reviews step 7): `review_id` TEXT, `thread_ref` TEXT, `comment_id` TEXT,
`counted_at` TIMESTAMPTZ, PK all three. One row per bot answer counted as a turn, written in the same statement that
raises `review_thread.turn_count`, so a resent or replayed `FollowUpPosted` (A, B, A) never counts an answer twice.
V110 records each thread's last answer counted before the table existed, and **V111** every earlier one, from the
answer's own `review_thread` row (`root_ref`). **V112** files a receipt under the conversation root for a pending
`FollowUpPosted` with all three identifiers, skipping invalid JSON. It treats the answer as counted because a
failure between the count and its row leaves no evidence. Replaying that answer counts nothing.
Which other old answers may already be in the count is named nowhere, so the boundary is on the event: a
`FollowUpPosted` emitted since the receipts exist says `countsTurn` and is counted once (`bumpTurn`); one recorded
before them does not, and is filed here without a count or a change of `last_comment_id` (`fileAnswer`), whatever path
brings it back and in whatever order. A receipt therefore means "seen", not "counted". **V113** created a per-thread
greatest-answer-id cutoff, which the greatest surviving id could not establish; **V114** drops it.

`dlq_entry` (**V15**, **V210**) retains the Kafka value in `payload TEXT NOT NULL`. New rows store base64
Tink ciphertext bound to `dlq-entry:<canonical UUID>:payload` and set `payload_encrypted BOOLEAN NOT NULL`
to true. V210 keeps a false default for one release to cover older writers. Only the startup and periodic sweeps read
false rows as plaintext. In UUID order it locks up to 100 rows per transaction across all statuses and
replaces each payload, identifiers and flag together. It preserves the UUID, routing, reason, status and both
timestamps. Lists mark remaining false rows as awaiting encryption. Replay rejects them.
The UUID, Kafka key, message type, original topic, reason, status and timestamps remain readable.
Before encryption of a `FollowUpPosted`, the orchestrator extracts `reviewId`, `threadRef.value` and `commentId`
independently into nullable TEXT columns `review_id`, `thread_ref` and `comment_id`. Missing or unusable
identifiers stay null. Invalid JSON still gets encrypted. The sweep uses the stored `message_type`.
For pending follow-ups, left join `review_thread` on review and thread and use `COALESCE(t.root_ref, d.thread_ref)`
for the receipt thread. V112 still runs on plaintext before V210. No new lookup needs to parse the payload.

Replay locks the row with `SELECT ... FOR UPDATE` and checks for pending status before decrypting.
The lock spans Kafka confirmation and the pending-to-replayed update. Other replays and discards of
that row wait. After a successful commit, another replay returns HTTP 409. A send failure rolls back
the transaction so the entry can be retried. Both transitions retain the ciphertext and refresh
attention after commit. Attention reads only the pending count and latest creation time.

Kafka delivery and the PostgreSQL commit are separate. If Kafka accepts the record but confirmation
is lost or the transaction rolls back, the row stays pending. Check downstream processing before
retrying because the same record can be delivered twice.

`review_finding` (the review output — the durable corpus the dashboard and learned memory read, P4 /
ADR-027, **V36**): `id` BIGSERIAL PK, `review_id` TEXT, `round` INT, `commit_sha` TEXT, `path` TEXT,
`start_line` INT, `end_line` INT, `severity` TEXT, `category` TEXT (nullable), `origin` TEXT
(`review` | `conversation`), `message` TEXT (**Tink-encrypted**, AAD = `review_id` — may quote
source), `suggestion` TEXT (**encrypted**, nullable), `thread_ref` TEXT (nullable), `verdict` TEXT
(nullable), `verdict_at` TIMESTAMPTZ, `suppressed_by` BIGINT (nullable), `created_at`; **V137**: `declined_source`
TEXT and `declined_by` TEXT (nullable; set with `verdict = ACKNOWLEDGED` when a person declined the finding —
`RECONCILE`, `REPLY` or `THREAD_RESOLVED` — and who, the forge's stable user id, never a handle or an email;
round-aware re-review slice 3).

Four of those columns carry decisions rather than data, and this file is where they are recorded.
**`round`** is in the row because `review_status` overwrites per round, and a corpus with the same
amnesia cannot answer "did this get fixed". **`category`** is nullable for real rather than in
theory: prompts are operator-customizable per repository (E16), so a customized `REVIEW` template
never asks for it. **`verdict` null means NOT YET JUDGED**, which is a different fact from "judged
and unchanged" — conflating them would count every unreconciled finding as a dismissal.
**`thread_ref` null means generated but never posted**, which happens on a degraded run or a
per-finding post failure.

There is deliberately **no unique constraint**: `category` is nullable, Postgres treats NULLs as
distinct, so a key would fail to deduplicate exactly the uncategorized rows — and it would
simultaneously drop two legitimate findings of one category on one line. Redelivery idempotency is
delete-then-insert per `(review_id, round)` instead.

**No backfill.** Rows accrue from the day V36 shipped. Findings had only ever lived inline on Kafka
integration events (short retention, ADR-014) and in one overwritten `review_status` column, so
there was no history to recover — the same honest shape as the symbol index.

**Unused since 2026-12-14:** nothing reads or writes `operator_identity`, `scm_oauth_app` (V40) or
`oauth_connect_state` (V40) since the My activity page and the operator sign-in were removed (ADR-028). **V141** deletes
every row of the two OAuth tables, because the first held client secrets; `operator_identity` keeps its rows. All three
tables stay; dropping them is safe.

`operator_identity` (which SCM account an operator is, P4 / FR-11, **V37**): `oidc_subject` TEXT,
`provider_type` TEXT, `author_id` TEXT, `created_at` — PK `(oidc_subject, provider_type)`. Keyed
with the platform because a bare `providerUserId` is not a person: the same id on two SCMs belongs
to two unrelated humans. Admin-managed; inferring the link by matching usernames is refused, since
a coincidental match shows one person another person's performance data with nothing on screen
looking wrong. **V116** adds `author_handle` TEXT NULL: the login the forge reported when the operator
proved the account by signing in (never an email address), null for a link made by hand. Display
data only; `author_id` stays the key.

`review_event` (flattened timeline for the dashboard): `id` BIGINT PK, `review_id`, `type`,
`at`, `summary` — non-sensitive projection of the log for the UI (no payloads). `comment_id` TEXT (**V122**,
nullable): the person's reply a conversation event belongs to (`AuthorReplied`, and the `FollowUpGenerated` or
`FollowUpDeclined` that ends it), so the dashboard pairs each reply with its own ending; NULL on older rows.

Infra tables (per consuming service):
- `projection_checkpoint(name PK, last_position BIGINT)` — projector/dispatcher progress.
- `consumed_event(consumer TEXT, event_id UUID, PRIMARY KEY(consumer,event_id))` — idempotency dedup.

Operational state (not projections — ADR-013 guards):
- Review worker V7 adds `review_part(review_id, head, run_token, part, receipt)`. The first four
  columns form the primary key and bind the Tink ciphertext to its row. A transaction-scoped
  advisory lock on the primary admits one writer per run. The encrypted primary holds the
  rendered pages, current part, dispatch revision, earliest next write and accumulated thread
  references. The worker saves the smaller queue, body entry boundaries and refusal together.
  A failed bounded submission replays its failure until a new revision arrives. After an interrupted
  write the worker checks for remote acceptance first. A definite miss on the same dispatch
  conservatively reduces the request because the original response is unavailable.
  Separate commits save the intended anchor groups and
  body findings, fallback rung, accepted review ID, URL, verdict and thread receipts. No diff or
  credential enters this table. A completed row keeps the final `CommentsPosted` event across
  Re-run so an old delivery can replay its own result without writing to the forge. These rows
  never enter the ordinary comment claim map.
- `comment_idempotency(review_id TEXT, commit TEXT, anchor_key TEXT, posted_ref TEXT NULL,
  posted_at TIMESTAMPTZ NULL, attempt INT NULL, PRIMARY KEY(review_id, commit, anchor_key))` — owned by
  `spire-review-worker` (`comment_id` was renamed `posted_ref` by V4). `commit` is `<commit>#<round>` for the model calls and the post
  of a round that started afresh on a commit (`ClaimSpace`, artyomsv/code-spire#783), and `<commit>#posting` for the rounds that
  posted on it (`PostingRound`). Row inserted **before** the external post;
  `posted_ref` filled on success. A row that holds a review payload rather than a ref (`LLM`, `LLM@<head>`,
  `LLM:reconcile`, `harness:prepare#`, `harness:finish#`, `harness:declined#`) is Tink-sealed, AAD
  `review_id|commit|anchor_key` (`SealedPayloads`, artyomsv/code-spire#529); a plain JSON row from before reads as it
  is, and `SealedPayloadBackfill` seals it once it is a day old;
  on retry, existing rows (reconciled against the PR's bot comments) are skipped — prevents duplicate
  comments under at-least-once. `anchor_key` = `SUMMARY` or `path:line:side` for inline; `LABEL:<runToken>` (legacy `LABEL`) is a posted review's
  verdict label attempt, `LLM:agent:<name>#<run>` and `LLM:combined#<run>` a separate review agent's encrypted answer
  (V130 section above), and `LABEL_CI_FAILED#<round>` a skipped run's ci-failed label receipt, its outcome (`applied`,
  `stale` or `failed:<reason>`) in `posted_ref`. A dashboard Re-run deletes the review's rows except the
  `LABEL_CI_FAILED#` receipts, which live as long as the review: a replayed command of an old run finds its receipt
  and never labels over a later verdict, while a new skipped run has a new round and labels. The head read and the
  label write are separate requests, so a push between them can still be labelled.
- `context_deadline(review_id TEXT PK, expected_sources TEXT[], received_sources TEXT[],
  deadline_at TIMESTAMPTZ)` — owned by `spire-context-worker`. The **DB-backed timeout sweep**: a
  scheduled job emits `ContextAssembled` for rows past `deadline_at`; survives rebalance/restart
  (no in-memory timers).

### Machine accounts and context sources (V59, ADR-041)

`scm_provider` owns machine credentials for GitHub, GitLab, Bitbucket Cloud and Atlassian.
`role` is non-null (`REVIEWER | FACTORY | CONTEXT`). V61 removes the former workspace-by-role
constraint and `(type,workspace,role)` uniqueness; repositories explicitly select accounts.
The populated legacy workspace column is retained without runtime use until slice 10.
`reported_scopes TEXT NULL` distinguishes unknown from an empty report; `scopes_checked_at
TIMESTAMPTZ NULL` records the last completed registration/Check scope observation. Failed probes
preserve both values; they do not replace a prior report with NULL. Both are advisory metadata.

`context_provider.account_id UUID` references `scm_provider.id` with an index and restricted
deletion. Source URL, project keys and code path allowlists stay on the source. Runtime reads
join the account's current credential and require an enabled account; batch resolution also
requires an enabled source. Views expose account id/name/enabled state, never credentials.
The unused `is_default` column and its index are removed.

Machine-account encryption has one AAD prefix: **`provider:<account-id>`**. The retired
`context-provider:<source-id>` prefix is used only to read legacy ciphertext during startup
reconciliation. V59 retains nullable legacy `auth_*` columns for one release, with exactly one
of `account_id` and `auth_secret` present. A failed migration preserves the old row for retry;
it is not a runtime credential fallback. Successful rows clear their legacy authentication
columns in the same transaction as account insertion; retaining the columns does not permit
downgrading the application after successful migration. The worker's encrypted credential bundle
includes the account platform separately from the source type.

## 6. Relationships (logical ERD)

```
 event_log (source of truth, append-only)
    │  payload.contextRef ─────────►  S3 object (encrypted; CONTEXT; transient, TTL)
    │
    │  (dispatcher tails global_position → Kafka → projectors)
    ▼
 review_status ─(1)─(N)─ review_thread
       └──(1)──(N)── review_finding          review_event (timeline)
    (projections owned by spire-ui; rebuildable; source_position = replay cursor; NO FK to event_log)

 code_symbol (P3 rung 2)    ── standalone; (repo, symbol, path, role). Structure only, never content;
                               a hint confirmed at citation, never an answer (ADR-026)
 diffs: NEVER stored — re-fetched from Bitbucket by (repo, commit)
```

- **No hard FKs cross the event-store → projection boundary** — event sourcing decouples them; a
  projection is rebuilt by truncating and replaying from position 0 (or a snapshot).
- Within projections, relationships are *logical* (by `review_id`), not enforced FKs, so a projector
  can upsert out of order and self-heal on replay.
- `event_log` ↔ `blob` is a **soft reference** (id string in the payload), not a FK.

## 7. Decisions — RESOLVED

1. **Persist diffs? NO.** Re-fetched from Bitbucket by `(repo, commit)`; `DiffFetched` carries
   **metadata only** (files/languages/size), never diff content. No source in our storage.
2. **Object store? S3-compatible now** (not Postgres) — established from v1 to avoid a later migration; holds
   only transient encrypted assembled-context with TTL auto-delete.
3. **DB topology? One Postgres, schema-per-service** for v1.
4. **Snapshots? Deferred** until streams grow.
5. **Retention/GC?** Source: not stored → nothing to GC. Context objects: auto-expire (TTL). Events:
   permanent. Findings: retained for dashboard/memory.
6. **Read-model owner? `spire-ui`** owns/projects the dashboard read models (status/thread/finding/event)
   — simplest (build + serve collocated). The context-aggregation view lives in `spire-context-worker`
   (operational state). No dedicated projection service.

## 8. Encryption at the data layer (recap, see SECURITY.md)
- **Encrypted:** `event_log.payload`, `snapshot.state` (Tink AES-GCM envelope, `key_id`, rotation);
  **S3 objects** (client-side Tink before upload); `review_finding.message`/`suggestion` (may quote source);
  `work_item.title` (AAD `work-item:<id>:title`, V172) and `work_item.labels` (AAD `work-item:<id>:labels`, V180).
- **Cleartext (queryable):** read-model status/counts/ids/branch names, severities, timeline summaries.
- **Encrypted credentials:** machine accounts in `scm_provider.auth_secret` (AAD
  `provider:<id>`); vendor API keys and seats in `harness_credential.api_key` (AAD `harness-credential:<id>`, V159);
  the keys of a build store in `build_store.access_key_enc` and `secret_key_enc` (AAD `build-store:<id>:<access-key or secret-key>:<place>`, V161; opened only by `BuildStoreCipher`);
  the secret of an image registry in `image_registry.secret` (AAD `image-registry:<id>:secret:<login>`, V221; opened only by `ImageRegistryCipher`).
- **Never stored:** diffs/source (re-fetched by commit). Bootstrap encryption and service secrets
  come from the deployment secret store; registered account tokens are encrypted in PostgreSQL.

## Resolved policy actors (orchestrator V62)

`provider_author.author` remains the stable-id account policy key. V62 adds `observed_handle`,
`display_name`, `resolved_at` and `refresh_failed` as display observations; `scm_provider.actor_policy_revision`
protects account list edits. Credential-only updates preserve these observations and policy.

`repository_fix_actor` has primary key `(repository_id,actor_id)`, closed `ALLOW|DENY` effect,
observed display metadata and a sequence-assigned revision. Contradictory edits compare the
stored revision; deletion followed by recreation cannot reuse an earlier revision. Repository
binding changes and actor writes serialize on the repository row. Account writes serialize on
the account row so resolution cannot race credential/origin replacement.

An unresolved observation, one older than 24 hours, or a failed refresh is labelled stale.
Refresh failure persists across reloads; a successful read of the same stable ID clears it.
Display freshness never supplies authorization evidence.

Migration grants only legacy numeric GitHub/GitLab ids or ids already observed as stable review
authors on that exact registered repository. Other legacy strings remain in the account list for
explicit re-resolution and do not acquire new fix authority. The account workspace rollback
column and all credential ciphertext are untouched. No runtime INSERT or UPDATE may name that
retained column, as enforced by `AccountWorkspaceIsUnusedTest` alongside its read checks.
