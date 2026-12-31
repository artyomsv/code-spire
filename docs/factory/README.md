# The Software Factory

> **Status: M0 to M3.5 delivered; M4 next.** Written 2026-09-01 as the agreed design for extending
> Code Spire from a reviewer into an automated software factory, after a research pass over the
> running prior art. **M0** (the walking skeleton, PR #95), **M1** (the lifecycle, PR #96), **M2**
> (delivery, PR #119), **M3** (work items, labels and gates, [acceptance](./M3-ACCEPTANCE.md)) and
> **M3.5** (one ticket to a build, [acceptance](./M35-ACCEPTANCE.md), 2026-10-07) are built and
> merged; M4–M6 remain design. The build order and what each
> milestone actually taught are in [ROADMAP.md](./ROADMAP.md); the delivery log is in
> [`../HISTORY.md`](../HISTORY.md). **Read a design claim here against the code before relying on**
> **it** — this directory was written before any of it existed.

## When a ticket closes outside the factory

In **Work items → Finished**, the list and detail show **Completed** and “The ticket was closed outside the factory.”
The last phase shows where work ended. Completion here says nothing about delivery or a merge.
Open **Full history** to see earlier outcomes. An unanswered decision moves to **Past decisions**
as **superseded**. An expired decision stays expired. The item leaves **Needs you** or **Stopped**,
and its approval alert clears from the bell. These updates arrive without a page reload.
Neither **Resume** nor **Raise limits** is available.

GitHub and GitLab issue webhooks prompt a fresh ticket read even when no label changed.
An eligible waiting, suspended or stopped item can finish as soon as the tracker confirms
closure. Active work, open pull requests and uncertain delivery or merge results block
completion. Intake skips admission and scan recovery when the ticket is closed.
Re-admitting stopped or externally completed work requires a fresh read that confirms
the ticket is open. A newer confirmed close invalidates that read, even if the item was already completed. The factory
keeps earlier decisions in history and sends no merge, close or comment for this completion.

If a confirmed close is blocked, later incremental scans check that ticket again, even
when the tracker reports no changes. Once the work settles or the pull request closes
without merging, the ticket must still be closed to finish the item. A merge follows
the usual land rule. Reopening cancels the pending check. Full scans also check unfinished
items that discovery omitted, including tickets whose close notification never arrived.
For long pull request histories, the scan moves on to other tickets first. A retry reads the
ticket again and checks up to 50 pull requests per forge request. After a pause it starts
from the first pull request, since an earlier one may have reopened. If the whole history
cannot fit in one fresh scan window even in batches, the item stays pending and the scan moves on.

A delayed notification after reopening uses the current ticket state. If the tracker
cannot confirm the state, the decision stays in place. After restoring access, redeliver
the issue notification to request another read. Deletion and transfer follow the existing
retirement rules.

## Re-admit an item after an external ticket closure

Reopening the ticket or changing its labels leaves the completed generation in history.
To start work again, an administrator must reopen the ticket in the tracker, check that
its labels still authorize work under the current policy and verify that any previous
pull requests are closed without a merge.

Open the completed item under **Finished** and choose **Re-admit under current policy**.
The factory checks the ticket again. If the tracker cannot confirm it is open, the
completed item stays in place.

To use the API instead, follow these steps.

1. Read `GET /api/work-items/{id}` and check that the reason is `ticket_closed_externally`.
   Copy the current `revision`.
2. As a signed-in administrator, send `POST /api/work-items/{id}/resume` with a JSON body
   such as `{"expectedRevision":17,"readmit":true}`. Replace `17` with the revision you read.
   For a generated item, add `"regenerate":true` to write the specification and plan again.
   Otherwise the usual rules for reusing approved work apply.
3. Check the new generation and its policy in **Work items**. **Full history** keeps
   the earlier completion and decisions. If the revision changed, review the item again
   before retrying. If the tracker or forge cannot confirm the required state, wait
   until it can. The completed generation stays in place.

## Save a repository policy with decisions open

Saving the same ceiling and label mappings keeps the policy revision. You can still
answer an open decision if its other checks pass. Mapping order does not matter.
Check both the profile ID and the pinned version for the ceiling and every label.

Adding or removing a mapping, even for a label absent from the ticket, or changing
any pin advances the revision once per save. This can invalidate an open approval
request. If the policy changed while you were editing, reload it and review the
current pins before saving again.

The work item and the decision dialog compare the current rules, account,
permissions and applied labels (including who applied them) with the decision
as it opened. A scan does not reset that comparison. If a check is unavailable,
you may still see confirmed changes. Choose **Check decision again** to repeat
the read. Reading the warning never changes the work. The factory checks every
answer again, even when the screen showed no warning.

For a changed land decision, choose **Request new land decision**. This cannot
approve or merge, even if the change has since been undone. If you see **Review
the new land decision**, open it and review it separately. Your old note and
answer do not carry over. If the factory hands land back to you, open the item
to see the restriction and the available actions.

For a stale plan or review decision, approval while the change persists stops the
item. A held verification result may instead get a new decision. A refused push
has its own actions and can reopen for a separate answer.

If approval reports a change to policy, the source account, allowed people or
applied labels, refresh the work item. When land still requires approval and the
same reviewed commit is on the open pull request, look for a new land decision.
Review the current rules, commit and listed threads before answering it separately.
Use the dashboard or copy the new full ticket command. The earlier answer never
merges the pull request. You do not need to readmit or rebuild for this replacement.

If the item waits at land without a decision, check the displayed policy and labels.
Restore a qualifying label and mapping or enable land approval as needed. Enter a
**Land note** and choose **Retry land**. The factory checks the current rules and
the open pull request again. Only the same reviewed commit can get a new decision.
To end the wait without merging, enter a **Stop note** and confirm **Stop land**.

## Recover an earlier land stop

Older versions could stop land when policy, approval authority or applied labels
changed before an answer. An administrator can open the stopped item and check
**Full history** for the superseded decision. When the history confirms the
original decision and the same work, enter a **Land note** and choose **Recover land**.
Re-admission would start a new generation.

Recovery checks the current rules, review and open pull request on the original
commit. It never rebuilds, approves or merges. Review and answer the new decision
separately, or follow the restriction shown with **Retry land** and **Stop land**.
If another operator acted first, check the refreshed item before doing anything
else. Rejected, expired and unrelated stops have no recovery action.

## Stop a stranded work item

As an administrator, open **Work items** and select the item. Enter why work should end
in **Stop note**, then choose **Stop work item** (or **Stop land** at a land hand-off). Check the ticket, revision and note.
Choose **Confirm stop** to end work or **Cancel** to leave it unchanged. If a live update
changes the revision, review the new state and enter the note again. **Full history**
shows the reason, operator and note for each Stop.

This action is available until the item is completed or stopped, even without a branch
or an open decision. It requires no answer to a gate. At a land hand-off, **Land note**
belongs to **Retry land**. Use **Stop note** to end work instead.

If the plan still has an open decision after a profile save, open **Review the plan
decision** and choose **Reject** to record your answer and end the work. Changes to
policy, applied labels or who may decide do not by themselves prevent rejection.
You must still have permission and the unexpired decision must still match the item,
generation, phase and artifact. If the factory cannot check the decision, an
administrator can still use **Stop work item**.

After either action the item leaves **Needs you** and its count updates. Look under
**Stopped** to reopen the item and read **Full history**. Under **Past decisions**,
Reject shows who answered. Direct Stop marks any open decision as superseded.
If a specification or plan comment was queued before you rejected the decision,
it can still appear on the ticket. A comment prepared for sending after rejection
omits the approval and rejection commands.
Other sessions follow the change automatically. A disconnected dashboard catches up
when it reconnects, and an open preparation form keeps its snapshot until closed.

An administrator can use `POST /api/work-items/{id}/stop-land` even when a plan is invalid, the
admission label is gone or the tracker or forge is unavailable. Send the revision from the item
detail and a nonblank note explaining why the work should end.

```json
{"expectedRevision":17,"note":"Delivered manually after the plan failed validation."}
```

Stop records the signed-in operator and note in history, releases the slot, supersedes the open
decision and queues holds for the item's builds. It leaves an open pull request open. A hold
can take time to reach a running process. Removing a label or delivering manually does not stop
the item automatically.

A stale revision returns HTTP 409. Read the item again before deciding whether to submit a new
command. Only completed and already stopped items refuse Stop on status alone. Retry land
remains a separate command for a hand-off.

If the tracker confirms deletion or transfer, you can still stop the retired item locally.
Full history keeps the retirement evidence and the later Stop with its own operator and note.
The status becomes **Stopped**, but the original ticket identity stays retired. Scans skip
that identity even if it reappears. You cannot resume it, re-admit it, regenerate its plan
or prepare it again. An eligible stopped item without a retirement can still be explicitly
re-admitted under current policy in a new generation.

Stop takes effect locally. It withdraws queued work, including a draft, build, verification,
push, pull request or merge prepared for dispatch. Once the sender has permission, the call
can still finish. Check the run and pull request before doing the work by hand. A late result
can add usage, a pull request link or a merge commit while the item stays stopped. The factory
does not open a pull request from a late push, send another merge, start a fix or delete the
branch after a stopped merge. It leaves published changes in place.

Check **Build** for confirmation of a push that finished after Stop. If the pull request
merged, **Land** shows the merge commit, who merged it and that the branch was kept.
The item stays **Stopped**. To prepare an eligible stopped item again, re-admit it first.

Readmission waits while a push, proposal or merge is unresolved. If Stop overlaps pull request
creation, the link can appear before the forge confirms whether the request is still open,
closed or merged. Readmission waits for that check too. A confirmed merge rules out
readmission. See [Stop during land](LAND-ACCEPTANCE.md#stop-during-land) for recovery details.

## What this is

Code Spire today **reads and comments**. It receives a pull-request webhook, fetches a diff,
assembles context, calls a model, and posts findings it then tracks across rounds. It never writes
to a repository, never runs a command, and never holds a workspace.

The factory gives it **hands**. A work item — a tracker issue — becomes a specification, then a
plan, then one or more agent runs inside an isolated sandbox, then a pushed branch, then a pull
request that the existing reviewer reviews. A human approves at whichever phases the work item's
own autonomy label says they should.

```
tracker issue
     │
     ▼
 intake ─► spec ─► plan ─► build ─► verify ─► deliver ─► review ─► land
     │       │       │       │        │         │          │         │
     └───────┴───────┴───────┴────────┴─────────┴──────────┴─────────┘
              each phase is a gate the work item's autonomy profile
              may set to auto, approve (human), or off
                                  │
                                  ▼
              guaranteed output: a branch that PASSED the push gate
              everything past it is policy, not the kernel
```

## Work item filters

Work items opens on **All**. It includes every workflow status except **Not eligible**.
Choose **Not eligible** to inspect those tickets. Share `#/work-items?filter=ignored`
to open that filter on page one. Switching filters always starts on page one.
Choosing **All** clears both `filter` and `page` from the URL.

For `GET /api/work-items`, omitting `status` or leaving it blank selects All. An explicit
status or comma-separated list matches any named status, including `not_eligible`.
The server filters before paging, newest update first and then by ID.

The pager uses `total`, the number of matching items across all pages. The chips use counts
for the selected repository scope that stay the same across status filters and pages on unchanged data. `counts.all` excludes
`not_eligible`, and `counts.not_eligible` counts those tickets separately. An older server
may omit `counts.all`, in which case the dashboard leaves All unnumbered.

## The one-sentence division of labour

> **Code Spire executes agents. Policy decides what runs, how far it may go, and what it costs.**

The kernel owns the run lifecycle. Autonomy, budgets, gates and merge authority are policy read at
dispatch time — never inferred from a credential, never granted by a repository.

## What already exists, and what is new

The factory is not a new product bolted on. Most of the hard parts are shipped.

| Already shipped | Genuinely new |
|---|---|
| Provider-neutral SCM seam, 3 forges, build-enforced (ADR-020) | A **workspace** and a **sandbox** |
| Priced charge ledger + spend caps (ADR-023, ADR-025) | A **harness** — an agentic tool loop, not one LLM call |
| Encrypted provider registry, SSRF-guarded | **Writes**: branch, push, pull request |
| Operator auth + RBAC (ADR-022) | A **work source** — the tracker as a queue, not as context |
| Event store, sagas, idempotency claims, DLQ | **Gates** — durable human approval points |
| Findings corpus + analytics + learned memory (ADR-027) | **Autonomy profiles** driven by ticket labels |
| Attention panel, packaged deploy (Compose/Helm/kustomize) | A second, high-volume **run event** tier |

The single largest asset is the one nobody else has: **the reviewer reviews the factory's own
output**, and ADR-019 reconciliation already handles the second round. That closes a measurement
loop — *an agent wrote this × the reviewer found N × a human dismissed M × it cost X* — that the
closest prior art (Warren's corpus-flywheel record) describes at length and lists as unscheduled.

> **Reviewed 2026-09-01.** An adversarial pass over this document set produced 24 findings — 2
> critical, 6 high, 11 medium, 5 low — and verified 17 load-bearing claims about the existing codebase
> as correct. All 24 are resolved in the current text; the two critical ones added ADR-037 (the push
> gate) and ADR-038 (the factory identity). The review record is in the design spec.

## Filter Work items by repository

On **Work items**, viewers and administrators can open **Repository** and choose a
`workspace/slug`. When two names match, the menu adds the forge type, and the forge host
when the type is the same too. The menu includes every repository with a configured work source, even if all its
sources are disabled or it has no items.

Choosing a repository or returning to **All repositories** (the default) starts at page one
and keeps the status filter. Changing status keeps the repository. If nothing matches,
the selection stays in place. Try **All** to see all items except **Not eligible** in that repository, or
**All repositories** to see that status across repositories.

Copy the page address to share the selection, status and page. For example,
`#/work-items?repo=<key>&filter=running&page=2` opens the second page of running items
for the repository with that UUID. Reload, Back and Forward restore the view.

The page total counts matches for the current status. **All**, the grouped status buttons and
**Needs you** count across every page in the repository, even when the chosen status has no
matches. **Show them** opens that repository's items waiting for a person. Refresh and live
updates keep the same filters.

### Repository choices

Viewers and administrators can call `GET /api/work-items/repositories` to list every repository with
at least one configured work source. Each appears once, even if all its sources are disabled or it
has no work items. The page, status and repository filters do not affect this list.

Each entry contains only `key` (the repository UUID as a string), `workspace`, `slug`, `providerType`
(the repository's forge type) and `forgeHost` (the forge's host, with its port when it has one).
Entries sort by workspace, slug, forge type, forge origin and UUID. Work source
settings remain available only to administrators through `/api/work-sources`.

Pass a choice's `key` to `GET /api/work-items?repo=<key>&status=active&limit=1&offset=0`.
Omit `repo` or send `repo=` for all repositories. A key that is not a full UUID, an unknown
key or a repository with no items returns an empty page, zero `total` and `counts.all` of zero.

The server applies the repository and comma-separated status filters before pagination. It returns
the newest updates first, breaking ties by item ID. `total` counts all matches across pages.
`counts` gives the number of items in each status in the selected repository across all pages, even
when the requested status has no matches.

One status is made by the list and is not a workflow status: `preparing`. It holds the
`awaiting_input` items whose next step the factory takes by itself: a ticket to copy as a task, a
specification to write, or a plan to write after the profile approved the specification. They are
filtered and counted as `preparing` and never as `awaiting_input`, so **Running** shows them and
**Needs you** does not. When the last try to start that step failed, the item is `awaiting_input` again
and `preparationHealth` says why.
Each row, and `GET /api/work-items/{id}`, says the same in `preparing`; `workflowStatus` keeps the
workflow's own status. An open gate is never `preparing`, also when its phase is `auto`: such a gate
opens only because a person must decide.

## Reading order

| Document | Answers |
|---|---|
| [PRD.md](./PRD.md) | Who it is for, functional requirements FR-F1..F32, NFRs, success criteria |
| [ARCHITECTURE.md](./ARCHITECTURE.md) | Planes, seams, services, topics, identity, data tiers |
| [MODULES.md](./MODULES.md) | Every new module: purpose, interface, dependencies, licence |
| [AGENT-IMAGE-CONTRACT.md](./AGENT-IMAGE-CONTRACT.md) | The published contract any agent image may satisfy, and why its report separates what was verified from what the image merely declares |
| [EXECUTION-LAYER.md](./EXECUTION-LAYER.md) | Harnesses, vendor terms with quotes, credential pooling, agent images |
| [RUN-TOPOLOGY.md](./RUN-TOPOLOGY.md) | **What runs where.** Measured spike results, the pod layout, the handoff protocol, continuous checkpointing, and how the gate actually works |
| [AUTONOMY.md](./AUTONOMY.md) | The eight phases, autonomy profiles, gates, and the label threat model |
| [PACKAGING.md](./PACKAGING.md) | Product capability packs, entitlements, per-capability metering |
| [RESEARCH.md](./RESEARCH.md) | The prior art this design is built on, with sources |
| [ROADMAP.md](./ROADMAP.md) | M0–M6 build order, and what is deliberately not built |

Decisions are recorded as **ADR-029 through ADR-040** in [`../DECISIONS.md`](../DECISIONS.md),
alongside every earlier decision. The design record for the session that produced this directory is
[`../superpowers/specs/2026-09-01-software-factory-design.md`](../superpowers/specs/2026-09-01-software-factory-design.md).

## The rule that recurs

Two existing defences — one this project built, one found in another vendor's tool — turn out to be
the same rule, and the factory needs it twice more:

- `.codespire` is read from the **target branch, never the reviewed commit** — a pull request must
  not rewrite the instructions of the reviewer judging it.
- Codex CLI ignores `model_provider` in a repository's own config file, in its own words *"to
  prevent repositories from secretly changing the machine's model provider."*
- An agent image named by a repository would decide where the operator's credentials get injected.
- An autonomy label applied by anyone with tracker write would decide what the factory may merge.

> **Repo-supplied configuration may narrow behaviour. It may never redirect where compute or
> credentials go, and it may never widen authority.**

This is ADR-036. Every new repo-readable setting is checked against it.
