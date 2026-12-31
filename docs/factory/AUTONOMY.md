# Software Factory — Phases, Autonomy and Gates

How much a work item is allowed to do on its own, who decides, and where a human sits.

The governing idea: **autonomy is a property of the work item, not of the deployment.** A typo fix
and a change to an authentication path are not the same risk, and forcing one setting on both means
either the typo waits for a human or the auth change does not.

---

## 1. The eight phases

```
intake ─► spec ─► plan ─► build ─► verify ─► deliver ─► review ─► land
```

| Phase | What happens | Output |
|---|---|---|
| **intake** | eligibility, labels, ceiling, actor allowlist, budget reservation | admitted or refused |
| **spec** | vague ticket → outcome, context, acceptance criteria — *a read-only harness run* (ADR-049) | specification commented back to the tracker |
| **plan** | specification → ordered steps, each a vertical slice — *a read-only harness run* (ADR-049) | plan, ready for a gate |
| **build** | one sandboxed run per step, each on the previous step's checkpoint — *harness* | commits on a branch |
| **verify** | the repository's own back-pressure runs — *harness* | pass / fail / **unverified** (fails the step, never the item) |
| **deliver** | push and open a pull request | pull request URL |
| **review** | the existing reviewer reviews the delivered pull request | findings, reconciled across rounds |
| **land** | merge the delivered pull request at the approved head, delete its branch, tell the ticket | merged, or handed to a human |

Delivery precedes review because the existing reviewer consumes an actual pushed pull request
(ADR-045). M3's [prepared task handoff](PREPARED-TASKS.md) accepts existing specification and
single-step plan references, and stays the path of a `composed` repository; a `generated` repository
has the factory write both (ADR-049), and verify runs the repository's own checks (ADR-046). Missing
phases never report completion.

Spec and plan run as written above only for a repository whose build setup says `generated` (M4 slice 3,
ADR-049, which supersedes the "one model call, no sandbox" of the first draft). Each is a short read-only run
on the repository's build harness, model and payment; under `approve` its gate approves the written artifact,
and the dashboard may also send it back once per revision with a note (three per phase). A plan builds step by
step on one chain of held checkpoints: each step verifies, a step that changes nothing completes as empty, and
the last change is delivered as one pull request. No gate opens between passing steps, even under a build or
verify `approve`, which asks before the first step only: that is the author's call, and the land approval
remains the human check. A `composed` repository, the default, copies the ticket as one step as M3.5 did.
Readmit reuses an approved specification and plan; Regenerate writes them again.

Even under `plan: auto`, an executable step that names a protected path requires human review.
See [plan review warnings](PREPARED-TASKS.md#plan-review-warnings) for the path and retry checks.

Land's "merged, or handed to a human" is literal on GitHub since M4 slice 2 (ADR-048). An approved land
merges at exactly the head the gate approved, with the repository's merge method. A refusal caused by code (a
failed check, a conflict, a branch behind its base) goes back through build, verify, deliver and review to a
new land gate, within the repository's fix attempts; the build and deliver gates are skipped on that loop
because the new land approval is the human check. Anything else is handed to the operator with GitHub's
reason, and the operator retries land or stops the item. The ticket gets a comment and keeps its status
unless the repository chose to close it. Other forges, and a GitHub repository with no FACTORY account or
with `auto_if_green`, normally end at `land / capability_unavailable`. Continue after suspension can
open an explicit decision under automatic policy with a working FACTORY account. An operator can also stop there. A
readmit after that builds beside the pull request that is still open.

### Why steps are vertical slices

Models build **horizontally** — the whole data layer, then the whole API, then the whole UI — so
nothing is runnable until thousands of lines exist, and by then re-steering is expensive because the
decisions are already embedded. A **vertical slice** ends at something that can be executed: a stub
endpoint that returns, a screen that renders, a test that runs.

This is what makes `verify` meaningful. Without it, verification happens once at the end, which is
the same as not having it.

### How step N learns what step N-1 decided

Fresh context per step is the point — it keeps every run inside the model's good zone. But the
repository carries **what** was done, never **why**. Step 3 ("wire the API") needs step 1's choice
("envelope shape X over Y, because Z"), which is invisible in the diff and predates the plan.

So **each step's run ends by writing a structured summary** — decisions taken, alternatives rejected,
deviations from the plan — stored on the work item and prepended to the next step's prompt (FR-F31).
Without it, later steps re-derive or contradict earlier choices, and the completion gate has no record
to judge against.

The prior art names this problem and does not solve it — *"a killed script restarts from the beginning
unless the script owns checkpointing"* — and the same research praises a run ledger as shared memory
elsewhere. This is that ledger, applied where it was needed.

### Why `unverified` is a distinct outcome

A step whose tests could not be run — missing toolchain, missing service, missing fixture — must
report **unverified**, never *passing*. Zero failing tests and zero runnable tests produce the same
green if the distinction is not modelled. This project has already shipped one bug of exactly this
shape, where a review that produced nothing was indistinguishable from a clean review.

**With no check commands and `verify: auto`, verification is skipped** (ADR-046, amended 2026-12-20). There is nothing
to run and the profile asks for no person, so the item goes on by itself after each build. The result stays
`unverified`, no operator is named, and the history and the pull request say that nothing was checked. With `verify:
approve` a person is still asked. This is the only unverified result that goes on by itself: a missing tool, a time
limit and a verify that could not run always ask.

**Any other unverified build needs a person to accept it** (ADR-046, amended 2026-12-20,
artyomsv/code-spire#615). A repository with no check commands gives `unverified` on every build, so Retry build
could never help and the item could only be stopped. The verify decision now has a third answer, **Accept
unverified**:

- Only a verified administrator on the dashboard gives it, and only with a note. A ticket command and a pull
  request review cannot: they carry no note.
- Only for checks that did not run on a build that is there: no checks declared, a probable missing tool, the time
  limit, or a verify that could not run. Never for a failed check, a missing checkpoint or a failed step run.
- The result stays `unverified`. The execution records the acceptance beside it (who, when, the note, the gate), and
  that record is what lets the step complete and the build be delivered.
- The item goes on as after a pass: the next plan step builds, or delivery starts; a delivery gate still asks.
- The item's history and the pull request body say that the build was not verified, who accepted it and why.

## 2. Autonomy profiles

A profile is **a vector, not a level**: a gate mode per phase, plus caps.

```yaml
# operator configuration — stored in the registry, NOT in a repository file
factory:
  ceiling: assisted                       # no work item in this repository may exceed this
  profiles:
    suggest:
      intake: auto
      spec: auto
      plan: auto
      build: off
      deliver: off
      land: off
    assisted:
      intake: auto
      spec: auto
      plan: approve                       # a human approves the plan
      build: auto
      verify: auto
      deliver: draft_pr
      review: auto
      land: approve
    autonomous:
      intake: auto
      spec: auto
      plan: auto
      build: auto
      verify: auto
      deliver: pr
      review: auto
      land: auto_if_green                 # top rung; unwired until explicitly enabled
  labels:
    "spire:suggest":   suggest
    "spire:assisted":  assisted
    "spire:auto":      autonomous
  caps:
    maxRunsPerItem: 5                     # builds of the plan; repairs of the pull request have 15 of their own
    maxStepsPerPlan: 20
    maxWallClock: 2h
    maxCostUsd: 20
    maxCallsPerItem: 40                   # the live cap on an unmetered deployment
    protectedPaths: ["**/security/**", ".github/**", "deploy/**"]
```

### Gate mode vocabularies are per phase

The first draft declared one closed set — `auto | approve | off` — and then used `draft_pr`, `pr` and
`auto_if_green` in the example above it. That is the closed-set-versus-runtime-value failure this
document set lectures about elsewhere, committed three paragraphs apart. The vocabularies are:

| Phase | Modes |
|---|---|
| `intake`, `spec`, `plan`, `build`, `verify`, `review` | `auto` · `approve` · `off` |
| `deliver` | `off` · `draft_pr` · `pr` |
| `land` | `off` · `approve` · `auto_if_green` |

`auto` proceeds; `approve` waits for a human; `off` does not run the phase.

**A phase omitted from a profile defaults to `off`, not to `auto`.** The `suggest` profile above omits
`verify` and `review`, and defaulting an unnamed phase to "proceed" would mean a profile grew new
autonomy every time a phase was added to the pipeline.

## 3. The four rules that make labels safe

A label is **untrusted control** arriving from a system Code Spire does not administer. Fencing it as
untrusted *data* — the defence used for ticket bodies, review comments and `.codespire` — does not
help, because control is not quoted into a prompt; it is obeyed.

### Rule 1 — the ceiling is operator-owned and does not live in the repository

Profiles, the ceiling and the label mapping live in the registry, not in `.codespire`.

This follows a distinction the project already draws: a per-repository **prompt** is an
operator-owned change to the reviewer's instructions, while `.codespire` is contributor-owned
**data** that can only add text into a fenced slot. Autonomy is instructions with authority attached.
It belongs on the operator side.

**A version of a profile never changes, and a repository never follows a new one by itself.** The ceiling and each
label name one version. The administrator who creates a version can move the repositories that use the profile to it
in the same step, or move them later to the newest version. Both are one transaction (`WorkProfileVersions`):

- Only the repositories in the request move, each at the policy revision that the administrator saw. When one of them
  changed since then, nothing is saved, the new version included.
- Every older version of this profile moves, in the ceiling and in the labels. Other profiles stay. The policy revision
  goes up by one.
- Only the newest version can be a target. To go back, create a new version from the old one.
- A move acts on running work as any policy change does: an open approval must be answered again, and a build that
  waits to start can be refused. An admitted item never gains rights.

### Rule 2 — a label may only lower

If a label names a profile above the repository's ceiling, the selection is **clamped to the
ceiling** and the clamp is recorded as a timeline entry and an attention row. Visibly, always; never
silently, and never upward.

### Rule 3 — the labeller must be allowed, and must be knowable

Anyone with tracker write can apply a label, so the label is an authorization decision made outside
Code Spire's trust boundary. **A label applied by an actor outside the allowlist does not select a
profile.** Without this rule, a drive-by contributor opens an issue, labels it `spire:auto`, and the
factory writes and merges their code using the operator's credentials.

A review found the first draft got both halves of this wrong.

**The allowlist is per work source, not the SCM author allowlist.** Reusing the SCM allowlist compares
across identity spaces: a Jira labeller has a Jira account id and no SCM provider row at all. This
project has already been bitten by that class — one workspace name registered on two SCMs cross-wired
them until `ReviewProviderResolver` disambiguated by stored provider type — so each work-source
registration carries its own allowlist of tracker actors.

**An unattributable label selects nothing.** A set of label strings has no author. Only a webhook
`labeled` event names a sender; a label discovered by **polling** — after downtime, on a backfill, on
the first scan of an existing backlog — has no actor unless the adapter reads the tracker's own audit
trail. So `WorkSource` exposes label *events with actors* (FR-F16a), and a label whose applier cannot
be established selects **no profile at all**. Degrading quietly to "webhook-observed labels only"
would leave the exact attack above working through every label the webhook did not witness — the rule
would look enforced and not be.

### Rule 4 — policy is re-resolved at every phase transition

Reading policy once at intake leaves a work item running for hours under a decision that may no longer
hold. Five concrete bypasses, all closed by a registry read per phase:

| Situation | Without re-resolution | With it |
|---|---|---|
| operator lowers the ceiling | in-flight items keep the old profile | next transition clamps |
| label removed mid-flight | automation continues | next transition finds no profile and stops |
| two profile labels at once | undefined which wins | **lowest wins** |
| profile definition edited | resolved gates proceed under an unknown version | the item carries the **version** it was admitted under; moving it is an explicit re-admission |
| issue transferred to another repository | identity key changes; item orphaned and re-admitted fresh | the item is **retired**, not silently continued |

ADR-024 had to enforce retirement at **six** separate paths because no single choke point saw them
all. The same is true here, and the read is cheap.

**One exception, for numbers only: Raise limits** (artyomsv/code-spire#755, ADR-045; live-tried only for a stop at build). When an item
stopped at a limit, an admin can choose **Raise limits** on its page and enter a note. The item then takes the current limits of
its profile and the ceiling, or gets more builds or repairs for itself only, or both, and goes on where it stopped. The generation, the
branch, the pull request and the completed plan steps stay.

- More builds may go over the profile and the ceiling. They are added on top, so a ceiling that you lower later still lowers the
  sum: 15 and 5 more becomes 10 and 5 more. A maximum of 0 still stops the item.
- An item that waits for a repair gets more repairs, and any other gets more builds of its plan. The page shows the right field. Each item has 15 repairs
  of its own (artyomsv/code-spire#767), and no profile and no ceiling changes that number.
- Modes, gates and the protected paths pinned at admission do not change.
- A higher limit in the profile alone still changes no admitted item.
- The history of the item names the person, the note, and the old and the new numbers.
- It is not offered while a decision is open or while the item's usage is unknown. At a verify decision, choose **Retry build**
  first: at the limit it stops the item, and then Raise limits is there.
- A finished build of an item that stopped at a limit is kept for the item's approval lifetime. After that a plan can still go on at
  its next step while the kept checkpoint is there, but an item that stopped at verify or deliver needs a readmission. So does a plan whose
  checkpoint is in a build store that an admin deleted.

### The rule these rules generalise

All three are instances of ADR-036:

> Repository-supplied configuration may **narrow** behaviour. It may never redirect where compute or
> credentials go, and it may never widen authority.

The same rule already explains why `.codespire` is read from the target branch rather than the
reviewed commit, why Codex ignores a repository's own `model_provider` setting, and why a per-repo
agent image must come from an operator allowlist.

## 4. Gates

### A gate is a durable state, not a blocking call

An `approve` phase persists a `work_item_gate` row. Nothing waits in memory, nothing holds a
connection, and a control-plane restart loses nothing.

An open gate appears in the **attention panel** — the existing one, whose contract is that every row
is a condition true right now, so resolving the gate removes the row with nothing to dismiss.

A gate's item revision locates the event that opened it. An unchanged scan, repeated scans or
late usage accounting leave the same gate ID, version and expiry in force. At answer time the
orchestrator checks the opening decision against the locked item and fresh tracker evidence.
It checks applied labels and who applied them even if a scan already recorded the new selection.

**Reject** (called **Stop** on a verify result) ends the item even if the policy revision,
applied labels or decision authority changed since the gate opened. The ticket can have lost
its admission label. You must still be authorized now, and the factory must be able to read
the required evidence. The same unexpired gate, version, item, generation, phase, preparation,
artifact and attempt must still match. The factory records the rejection and its resolver,
releases the slot, withdraws queued work and holds the runs. It leaves any pull request open.
There is no replacement verify decision or hand-off during a fix. Repeating the same answer
has no further effect.

This exception applies only to Reject. Approve, Retry build, Revise and Accept unverified
keep their existing checks. Protected-path refusals have their own actions, described below.

The item and dialog check the decision against its opening event before you answer.
A warning can list several changes even if the ticket cannot be read. **Check decision again**
repeats the read. **Request new land decision** asks the factory to replace a stale land
decision or hand land back to you. It cannot approve, even if the warning has cleared.
If the work or its artifacts changed, the request explains what changed and leaves
the decision open. Check the named ticket and its registered revision before retrying.
For a stale protected-path refusal, Retry or Deliver requests a fresh decision.
Stop still ends the plan and releases accepted work.
Replacement and recovery require the prepared base branch as well as the reviewed commit.
The factory checks the base branch again before merging or starting a repair.
Exhausted spending limits
hand land back to you without opening a decision.

A stale decision to continue returns HTTP 409 and records why the gate was superseded. A new generation or
phase takes precedence over changes that follow from moving the work. A policy revision change,
a change of authority, changed labels and changed artifacts each have a distinct reason. Changing
the work source's bound account or its set of allowed tracker IDs requires fresh authorization.
Saving review harness settings or renaming the source or account leaves the gate and its expiry
intact, even if a scan records the new revision. For gates opened before tracker permissions were
recorded, the source revision must still match to establish that the allowlist is unchanged.
A save during a live read requires another read before approval. A pull request review is
measured against the repository's reviewer binding and the reviewer's ALLOW/DENY override when
the webhook arrives; a save of either after that measurement makes the answer wait for the
webhook's redelivery, which measures it again.

A different question, step, build, commit head, verification attempt or result invalidates the
decision. The same applies if the opening event is missing or inconsistent. An expired gate or an
answer for a different gate ID or version cannot authorize progress.

### When an answer is refused

Read the reason beside the decision. A conflict from Approve, Reject, Retry build, Stop, Revise
or Accept unverified refreshes the item and its open decisions. If current evidence is unavailable,
retry when the source is available. Retry build on a result the factory is still recording is
refused with "The verify result is still being recorded": try again in a moment.
The item's **Full history** keeps the supersession reason even when a new gate has already opened.

- **Review the new verify decision** appears when the factory has opened a replacement. A change
  to policy, authority or applied labels can leave the same build eligible. The factory checks
  that the ticket still qualifies, verify is enabled and the same generation, step, preparation,
  build, checkpoint and result still match. It keeps the run parked and opens a separate gate
  under the current rules. No answer carries over.
- Open the new decision and review the checks and current limits. For an eligible unverified
  result, enter a new decision note and choose **Accept unverified**. This continues from the
  held build without rebuilding that step. The result stays unverified. A failed check still
  requires **Retry build** or **Stop**. You can also open the current decision from the item's
  **Review the verify decision** button.
- If no decision is open, follow **View the item and its available actions**. Changed artifacts
  leave the item awaiting input. Use **Prepare the task** only when offered. If supersession
  stops the item, the factory queues cancellation of its held builds. **Re-admit under current
  policy**, when available, starts another generation. It cannot restore a cancelled run.

### Why plan and review decisions still stop

If a warning appears on **Plan** or **Review**, choose **Check decision again** and
check the current rules before approving. If the policy, decision authority or applied
labels still differ and the other checks pass, approval returns HTTP 409. The factory
supersedes the decision, releases its reservation and records a stop. Check **Full
history** and the available actions. An open pull request can prevent readmission.
During a repair, the existing repair hand-off can follow the stop. **Recover land**
cannot recover a superseded review or plan decision.

The scope decision on offering fresh decisions for these phases is pending. The
assessment below concerns reusing evidence for a **new question**. Consent never
carries over. Every candidate would need the original opening and an unchanged
item, generation, phase, attempt, step and artifacts. Under lock, recheck the
observation, current authority, applied labels and actors, effective mode within
admission limits, usage, capabilities and reservation before offering a decision.
If the evidence is incomplete, leave reuse unavailable.

#### Plan

`WorkItemLifecycle.enter` can ask permission through `WorkGateOpenings.approvalGate`.
An unwritten generated draft instead waits for the draft sweep. After writing,
`WorkDraftLifecycle.afterWritten` can ask about the result. `WorkGate.artifactOf`
distinguishes the following cases.

| Plan decision | What the opening proves | Could the evidence be reused under new rules? |
|---|---|---|
| Permission to start plan without a preparation or draft | `approval_required` with a null artifact identifies the phase and attempt context only. | Insufficient for approving any text. A new permission request would need independently established inputs, executor availability and permission to start that phase. |
| Generated result under `approve` | `plan_written` binds the plan SHA-256. The draft snapshot carries the approved specification, stored artifacts, base commit and setup revision. | Candidate for the same text only. Read and hash both stored artifacts, validate the specification link, step count, runs left and prompt budget, and check the current base tip and locked setup revision before registration. |
| Generated result flagged by `PlanReview`, even under `auto` | Same result gate and digest. The hash alone cannot establish which paths the current rules protect. | Conditional on the generated checks above. Inspect every executable step again under current protections and show the findings for explicit review. Approval cannot waive the push gate. |
| Supplied plan under `approve` | The preparation binding covers specification and plan identities and digests, base branch and commit, and versioned execution settings. | Candidate for the same preparation. Re-read tracker bodies or immutable stored bytes by origin, verify both digests and the full preparation, and validate steps, current base and execution settings. Establish setup revision separately where required. |
| Prepared plan forced to review under `auto` | `PreparedPlanReview.needsPerson` can find protected references or have no readable steps. Both use the permission gate. | For findings, repeat the supplied checks and recompute protections. Missing steps give insufficient evidence until read and validated. A prepared, already approved draft can still bind just its plan hash, so compare the complete opening preparation too. |
| Reused generated plan with approval cleared, including **Back to plan** | A preparation plus an unapproved draft takes precedence over the draft hash. The binding covers the reused artifacts and newly prepared base and settings. | Candidate only within the restart generation. Verify both stored identities and bytes, draft approvals, reset cursor, protections and remaining budget. Preserve the live branch-tip check and locked setup revision check in `WorkGateAnswers`. A matching binding alone proves neither is current. |

On a successful answer, `WorkGateAnswers.approved` routes a written result through
draft approval and registration. A reused plan regains its draft approval before
prepared entry. Supplied artifacts go through `enterPrepared` without starting a
plan run. A permission to start an unprepared phase cannot substitute for any of
these artifact checks.

#### Review

Review uses the ordinary permission gate. It authorizes entering review. There is
no separate gate approving the reviewer's verdict. `WorkGateEvidence` compares
the execution in history with the locked item, but the gate artifact is the
preparation binding, or null without a preparation. Neither proves the live head.

| Review entry | What else the opening records | Reuse assessment and missing checks |
|---|---|---|
| After delivery | The execution snapshot can name a run, build attempt, pull request and delivered head. | Insufficient alone. Match the delivered run to the item, generation and preparation. Verify the repository, open pull request, branch and current head against that execution. Refuse missing or uncertain delivery. |
| After **Continue** | Continue at review, or at land without a reusable reviewed head, records the chosen branch tip and clears the review ID. A changed tip also loses prior verification and acceptance. | Insufficient alone. Repeat delivery checks, confirm ownership and the saved target, and preserve the fresh round required by `WorkContinuedReview` even on an unchanged head. Check again for movement before the round starts. |
| After a review or land repair when review needs approval | The preparation can stay identical across pushes to the same pull request. | Insufficient alone. Also match the active repair, its published execution and new head, exclude competing work and preserve the appropriate repair hand-off. An earlier result cannot clear the repaired head. |

Re-entry through **Raise limits** still uses the phase permission rules. The
check-repair restart in `WorkReviewRecheck` requires automatic review and starts
no approval gate. For all review entries, keep the later checks in `WorkReview`. Before using a
result, match the review ID, pull request, head, applicable round and posted run
token. Require a completed, non-degraded result and evaluate open findings under
the applicable blocking rule. A pending result cannot authorize land.

### Three answer channels

A human should never have to learn a new tool to unblock work:

| Channel | Shape |
|---|---|
| **Dashboard** | Approve / reject with a note |
| **Tracker** | A command in a comment on the ticket, from an allowlisted actor ([what it needs](#comments-and-commands-on-the-ticket)) |
| **Pull request** | A current human approval can answer a land decision when the dashboard lists this channel as available |

Accepted answers record their channel on `GATE_RESOLVED`.

If a land approval conflicts with the policy revision, decision authority or applied labels
(including who applied them), check **Full history** and refresh the open decisions. When the
same reviewed head is still eligible, the factory supersedes the old decision and opens a new
one with a fresh deadline. This also applies after **Retry land**. Review the new decision
separately. A pull request review identifies only the head, and a bare `/approve` could refer to
the previous decision. Use the dashboard or the complete ticket command for the replacement
and any later retries on that head in the same generation. The usual review, check and merge
requirements still apply.

If no profile applies or land is off, the old decision is superseded and the item
waits for an operator. **Retry land** checks the current selection within the
admitted limits. It requires **Approve** for ordinary land. After **Continue** at
land, **Auto if green** also allows a new decision that you must answer explicitly.
**Stop land** ends the wait and leaves the pull request open.

### Comments and commands on the ticket

A person answers a decision on the ticket with a command that is the whole comment. The person must be on the source's
list of allowed people.

| Form | What it needs |
|---|---|
| `/approve <gate-id> <generation> <artifact>` or `/reject` with the same values | The values of the open decision. `-` stands for no artifact. The dashboard shows the command. The factory's comment with a specification, a plan or a preparation ends with both, when that text opens a decision |
| `/approve` or `/reject` alone, in lower case | Exactly one open decision on the item, and a comment written more than 30 seconds after that decision opened. It answers the version and the artifact that are open when the factory reads the comment |

On a decision about a failed or unproven check, `/approve` means **Retry build** and `/reject` means **Stop**.
Ordinary words never answer a decision, and no comment on the ticket suspends the item (artyomsv/code-spire#614).

| Item | Any other comment | Command of an allowed person | Command of another person |
|---|---|---|---|
| Never admitted (`not_eligible` at intake) | recorded | recorded, no reply | recorded, no reply |
| At work, no open decision | recorded | refused with a reply | recorded, no reply |
| `waiting_approval` | recorded | answers the decision, or refused with a reply | recorded, no reply |
| `suspended`, `stopped`, `failed`, `completed` | recorded | refused with a reply; it does not resume the item | recorded, no reply |
| `retired` | recorded | recorded, no reply | recorded, no reply |

"Recorded" is a receipt of the delivery. The state, the generation, the open decision and the reservation do not change.
A deleted or moved ticket is not a comment: it still retires the item in every state.

**Which form to use.** The short form trusts two clocks, the tracker's and the factory's. The 30 seconds cover a normal difference.
The complete command names the exact text, so it is the safe one when the decision has just changed. To approve a merge after a person took the
item over at land, or a merge of a commit that a person pushed, only the complete command works: the short form does not say which commit its writer read. `/reject` alone still works there.

**The account that the factory writes with.** If a person writes as the account the source uses now, or as the one recorded with the item,
only the complete command counts, and only when that account is on the list of allowed people. The short form is recorded as a comment of
the factory, and a refused command from that account gets no reply. Give the factory its own account.

**An edited comment on Jira** counts only when its author wrote the last text too. GitHub and GitLab report an edit as an edit, and the factory
does not read it.

**Jira Cloud** sends no signed comments, so the factory reads them itself, and only while an item is at work or waits. A comment on a
completed, retired or idle `not_eligible` item is not read, and neither is one written before the item last became
active. Such a comment gets no receipt and no reply. A comment on another Jira product is never read.

**A refused command** gets one reply on the ticket with the reason and, while a decision that a ticket can answer is open,
the right command to copy. Reasons are a command that is not complete, a decision that is answered, expired or not of this item, another
generation or artifact, no open decision, more than one, a comment that is not more than 30 seconds newer than the decision or that has no
time, a short approval of a merge after a takeover or replacement, a protected-path decision (dashboard only), a build store that gives no answer to Retry build, and `/fix`, `/review` or `/finding`, which work on the pull request. The
reply never quotes the comment. The factory never replies to its own account, and never twice to one delivery.

**A comment that only some people can read gets no reply** (artyomsv/code-spire#621). Everyone who can read the ticket can read a reply,
and the reply names the command. So when the comment is restricted, or the factory cannot tell who may read it, its command does what it does
in any comment, or is refused with its receipt, and the ticket says nothing. The person sees the state on the dashboard.
A reply can wait, for example while the tracker is down. So the factory asks Jira and GitLab about the comment once more, just before it posts. When
the comment is restricted or deleted by then, when its GitLab issue became confidential, or when the tracker refuses to show it, the reply is never sent. An outage only
delays it. A comment that is restricted or deleted after the reply was posted keeps its reply; a person must delete that.

**A command on the pull request** gets its reply on the ticket, so the ticket must have the same readers. That is so only when the ticket is an
issue of the same GitHub repository. In every other case the command is refused with its receipt, does not suspend the item, and nothing is
posted: a ticket in Jira or in another repository can have other readers, and on GitLab a guest of a private project reads its issues and not its
merge requests.

| Tracker | A restricted comment | What the factory does with its command |
|---|---|---|
| Jira Cloud | A comment for a role or a group, or an internal comment of a service project | reads it; no reply |
| GitLab, ticket | An internal note, and every note on a confidential issue. GitLab sends both as **Confidential Note Hook** | does not read it, so the command has no effect |
| GitLab, merge request | An internal note | reads it when the webhook sends confidential comments; no reply, as for every merge request note |
| GitHub | There is none | replies as usual; for a pull request only when the ticket is in the same repository |
| Bitbucket, pull request | There is none | reads it; no reply, because its tickets are in Jira |

A comment that waits while its decision is answered, replaced or expired is sent without the commands. A tracker
to which the factory cannot write comments gets no reply.

### Approval deadlines and protected-path refusals

A protected-path refusal during a plan build opens a dashboard decision. The refusal itself
never expires: the decision has no deadline, and a settings save that makes it stale opens the
same decision again (`refusal_rebound_requires_new_decision`). The run keeps its
`push_gate_refused` evidence. Earlier completed steps and their held checkpoint stay while
the decision is open, even when the build allowance is exhausted. Three things release that
work through terminal cleanup: **Stop** on the decision, a takeover of the item, and the
item's retirement, for example when its ticket is deleted. Retry is offered only while one build
run and one step of the step limit are left for each step that remains (`retry_runs_short`,
`retry_steps_short`). See [Prepared tasks](PREPARED-TASKS.md).

A plan awaiting approval for thirty days is dead work holding a budget reservation. Expiry is a
normal terminal state — `WorkItemRefused(gate_expired)` — with its own status, not a failure and not
a silent drop. Expiry windows are per-profile.

### Human takeover

A person pushing to the work branch, editing or synchronizing the linked pull request, submitting
a commented review, or leaving an inline or conversation comment suspends automation with
`human_takeover`. The factory supersedes any open gate and releases the reservation. An operator
must review the current head and explicitly resume the item. Publication already underway may finish.

Look beside **Recheck and resume** for the account and action that paused work. For example,
the dashboard may say that a person left an inline comment. Later pull request comments and
pushes during that suspension leave the first cause in place. If the login is unavailable,
the dashboard shows the recorded actor ID or **Unknown actor**. Older suspensions retain their
original note. The factory stores no comment text for attribution.

Check the branch before continuing, even if the displayed cause has not changed. Enter a resume
note and choose **Recheck and resume**. The factory checks the item revision and reads the
live branch head. A later push or pull request branch update from a person or an external bot
changes the item revision without replacing the original takeover cause.
If resume reports that the item changed, review the new head before trying again. An upgrade leaves existing suspensions in place.

For verified GitHub deliveries, the factory checks the acting sender. A Bot account does not
trigger human takeover. Only when the account type is absent does the factory also
recognize a login ending in `[bot]`. An explicit User takes precedence. Unknown senders receive no
exemption. Recorded and current factory and reviewer identities still qualify by account ID.

If an external bot pushes during active review and the live pull request confirms a different
commit, the factory keeps the reviewed commit and hands the item to the operator at **Review**.
Finish the pull request by hand or stop the item. A delayed push that leaves the reviewed commit
in place does not interrupt review.

The factory checks commands, approvals, merges and closes separately (ADR-048). A bot label
grants no permission to run `/fix` or approve a gate. Approval requires a live human review on
the bound head and the required permissions. A confirmed external merge completes the item with
the recorded merger, and a close stops it. The factory handles its own merge through the land effect.

External comments never become factory fix targets. The review loop continues to use the factory's
findings and existing check reporting.

**A command in a pull request comment is not a takeover.** `/fix`, `/review`, `/finding`, `/approve` and `/reject`
from a person with push access leave the item as it is (artyomsv/code-spire#621). `/approve` and `/reject` there answer nothing: the
factory says so on the ticket and gives the right command. If the forge does not answer when the factory asks for the
person's access, the command is recorded and gets no authority, and work goes on. A person who is known to have no push
access has no commands, so such a comment is a comment like any other.

GitHub reports a comment in a review thread twice: as the comment and as a review without a text. The factory reads the
comment and ignores the empty review, so the FACTORY webhook must send **Pull request review comments**. A command in the summary
of a review does not pause work either, but the reviewer does not read summaries: write it as a comment.

A comment on the **ticket** is never a takeover: see [Comments and commands on the ticket](#comments-and-commands-on-the-ticket).

### When someone closes the ticket outside the factory

A successful read of the same ticket must confirm closure. A ticket missing from discovery
says nothing about its state. An item waiting for input or approval, suspended, stopped,
failed or lacking a capability can complete once the factory has no work left in progress.

- Preparation, queued builds, draft runs, checks and active repairs keep their place.
  A takeover can leave a worker running. The factory waits for its result and keeps its usage.
- Stop can leave a pull request open. The factory checks every delivered pull request again
  on the forge, including one reported after Stop or hidden by a later build. Each
  must be merged or closed without a merge. Large histories follow the same rule in
  batches of up to 50. After a pause or failed read, the factory reads the ticket
  again and restarts delivery verification without reusing earlier results. A merge still blocks re-admission.
- A pending restart closure, an uncertain dispatch, publication or merge, or a failed pull
  request read leaves the item and its decisions alone. An open pull request can still go
  through review, repair and land.

The factory rechecks the item revision before recording completion and superseding open
decisions. External completion preserves the phase history and sends no merge, ticket close
or post-land comment. A factory land keeps its recorded merge and the ticket actions chosen
by the repository's land rule, even when the tracker reports that close back to the factory.

The item moves to **Finished** as **Completed** and no longer offers **Resume**.
The detail page explains that the ticket closed outside the factory. It lists the
pull requests merged outside the factory and those closed without merging, including
earlier deliveries. Older completions without saved outcomes keep the ticket explanation alone.

### Preview recovery after takeover

As an administrator, open **Recheck and resume** on a suspended item. Check the pull request number,
current work branch head, configured base and remaining runs. The same information is available at
`GET /api/work-items/{id}/resume-preview`. **Continue** is available during ordinary builds
before publication, delivered review and land, and interrupted review or land fix builds.
Before publication, **Go back to the plan decision** is also available during an ordinary build
with a registered, approved generated specification and plan. An unconfirmed delivery blocks restart.
While a build is checked, both restarts are available and **Continue** is not, because the takeover released
that build. During delivery no choice is available.

At suspended review or land, both restart choices close the identified open pull request before
starting a new generation. Check the number, source and target branches and current commit in
the confirmation dialog. A human push stays on the old branch. The rebuild starts separately
from the configured base and opens a new pull request only after success. Choose **Continue** to
keep working on the original request. A competing fix or pending merge blocks restart.

If a close fails or the response is lost, reopen **Recheck and resume**. Check whether the
original request closed without merging. The factory will only read it again. If still open,
first check that the original command has ended and verify the factory author, repository,
number, branches and exact head against the confirmed preview. Only then close that request
manually, leaving its branch in place. Refresh and confirm the reserved choice to finish.
If the target changed or a merge is possible, leave the item blocked and investigate.
Save the preview, timestamp and forge activity for the administrator. A push between the final
read and the close can leave a request closed at another commit. The factory cannot safely
start the next generation in that case. Do not delete the branch or clear the reservation.

Choose **Start over** if the ticket has changed and you want fresh drafts. Enter a note and choose
**Resume work**. Before choosing **Confirm restart**, check the new generation, configured base
and remaining runs. Cancel leaves the item suspended. Confirmation discards the old drafts, approvals,
execution, steps and checkpoints. The specification run reads the current ticket and configured base
when it starts. The plan and build use that commit. Normal approval settings apply, including automatic
approval where configured. The build gets a new branch.

Drafting costs no build runs. The total is unknown until planning. The new plan must fit the remaining
runs and the step limit. Start over requires specification and plan generation to be enabled and
available. An item admitted in composed mode copies the ticket into one step and cannot start over.

To rebuild, select **Go back to the plan decision**, enter a note and choose **Resume work**.
Check the configured branch and commit, the new generation and the minimum total before choosing
**Confirm restart**. Cancel at either screen leaves the item suspended. Changed evidence requires
another selection. The full plan must fit the remaining runs, including steps already built.

Confirmation releases parked checkpoints and clears execution and step progress. The factory keeps
the stored specification and plan, opens a new plan decision even under automatic policy and spends
no build runs yet. Check the base and build settings before approving. Step one starts on a new branch
after plan approval and any required build approval. If the approved texts cannot be verified or
delivery is uncertain, the factory refuses reuse without drafting replacements.

To keep progress, select **Continue**, explain why work can continue in the resume note and choose **Resume work**.
Cancel leaves the suspension in place. If the ticket, policy, revision or head changes, reopen the
preview and check the new evidence before selecting again. Missing or conflicting evidence must be
corrected first. A pending review fix or uncertain merge still holds the pull request.

At land, Continue keeps the generation, completed steps and open pull request. It spends zero builds
and never merges. Check the pull request and displayed commit. A new commit needs fresh review and
at least one successful forge check because the earlier build verified a different commit. Skipped and neutral
checks do not count, so in a repository without checks merge such a commit by hand. Wait for all
checks to pass and clear any blocking findings. Even under automatic policy, approve the new land
decision on the dashboard or use its exact tracker command. Earlier answers and pull request reviews
cannot approve it. If the head moves again, approval or merge will fail. Recheck the latest head.
If the factory hands land back to you, **Retry land** opens another decision on the same head,
including under automatic policy. A change to either branch blocks a repair under the old approval.

For an interrupted review or land fix, check the current pull request head and the original repair
targets. Continue uses one repair and keeps the same generation, repair history and completed steps.
The worker starts from the current branch tip, including any human commits. Takeover revoked the old
worker, so its unpublished checkpoint cannot be reused. Verification runs again. A push can succeed
only while the branch still points to the displayed head. The same pull request then returns to review.
Wait for any competing repair to finish before refreshing the preview.

If the fix was already published on the same pull request and review was interrupted, **Continue**
requests fresh review without a new build. Both restarts remain unavailable during that review.
The preview shows the prepared target branch. If it differs from the forge target, check the
pull request before retrying.

For a build before publication, check the step number and the starting commit. The first step and a step following
only empty builds can start from the prepared base. A later step needs the parked bundle from its
predecessor, or its own checkpoint after a failed verification. A changed base or missing required
bundle blocks continuation. Check the prepared branch and the listed run. The worker checks that
it can read the bundle before starting. A verified step keeps its checkpoint while the factory
records its summary. The next build waits for that summary. The interrupted attempt stays revoked.

Allow one run for the retry and one for each later step. For example, retrying step two of four
requires at least three runs. Continue keeps the generation, approvals and completed steps.
A first build subject to approval opens a fresh decision. The retry waits in the normal queue.

Review uses the current work branch tip, including a person's push. A review approval policy opens
a fresh review decision. Once authorized, the reviewer gets a fresh request even for a previously
reviewed commit. A clean review advances normally. Blocking findings follow the usual review fix
rules. If the branch moved while the review decision waited, no review starts and the item waits for you. If the
forge refuses to request the reviewer, the item says why and the factory asks again every 10 minutes. The request itself starts no review: the webhook of the pull request does. An exhausted build allowance still permits review, and fixes draw on the separate repair allowance.

#### Choosing within the run limit

| Choice | What would happen | Minimum build runs |
|---|---|---|
| Continue | Keep this generation, approved work, completed steps and usable checkpoints. Keep the pull request open on its current head. | Zero for fresh review or a land decision. One retry for a build plus one per later step. A standalone fix costs one repair. |
| Go back to the plan decision | Keep the approved drafts in a new generation. Clear execution and checkpoints. Await approval before rebuilding from the configured base. | One per plan step after approval. |
| Start over | Start a generation from the current ticket with fresh drafts and approvals. Discard old progress and checkpoints. | Zero for drafting. The new plan determines the total. |

With five of eight runs spent, three remain. Retrying step two of four can finish exactly
within that allowance if every build succeeds. Returning to the four-step plan needs four runs
and is unavailable. With all eight spent, a delivered item can still request review or a land
decision. A subsequent fix uses the separate repair allowance.

Both restarts leave existing branches intact. During a delivered fix build both are unavailable
even when the head is unchanged. Continue the original repair if the targets still match.
If a choice is disabled, read its reason before acting. Restore access to missing evidence,
check the ticket labels and current policy, and refresh the preview. A missing checkpoint or
changed base can require a separate restart decision. A refresh cannot restore spent runs.
Compare the prepared commit with the prepared base's current head to spot base changes.
Compare the recorded delivered head with the work branch to spot a push. A completed empty step
still counts as completed. Runs spent carry across generations. Plan retries use build runs. Retrying a pull request fix uses another repair.

#### Live verification of Continue at review

**Pending human verification.** The automated matrix uses a simulated forge and worker.
For the live check, use a suspended item at review with a delivered pull request. Prefer a
completed multi-step plan and a previously reviewed head. Record the deployment version,
repository, item link, operator and UTC time. Keep the branch stable during the check.

1. Open the item and its pull request. Copy the first row below from the dashboard, the
   preview and the forge. Include the most recent reviewer request or record its absence.
2. Select **Continue**, enter a note identifying the check and choose **Resume work**.
   Answer a fresh review approval if required. Stop if a plan or build approval appears.
3. As soon as review starts, capture the second row before any findings can trigger a fix.
   Link the new review round or request and the resume event. Write down the note you entered,
   because the item history does not show it.

| Observation (UTC) | Generation | Pull request URL | Work branch and full head SHA | Reviewer request time and round or link | Completed steps | Build runs spent / limit |
|---|---|---|---|---|---|---|
| Before | | | | | | |
| After | | | | | | |

Pass only if a fresh review targets the recorded current head on the same open pull request,
generation and branch, with unchanged completed steps and no new build. Record discrepancies
and keep [the live check](../UNVERIFIED.md#suspended-work-recovery-2026-12-23) pending until
a person records both observations and supporting links.

## 5. The push gate

A pushed branch is not inert. On every forge this project supports, pushing triggers the repository's
CI **using the workflow files on the branch being pushed**, on an unsandboxed runner, holding the
repository's secrets.

So the design's own guaranteed output was its largest hole. The agent's prompt contains untrusted
tracker text. An injected agent commits a modified `.github/workflows/*`. Salvage pushes it before
anything reviews it. CI executes it. Every sandbox control is bypassed by the kernel's own promise.

**Between commit and push, the run plane diffs the branch against its base and refuses a push that
touches a protected path.** A refused push preserves the workspace, classifies the failure, and raises
an attention row naming the paths. It is not a silent skip and it is not a teardown.

**CI configuration is a floor no profile may lower:**

```
.github/workflows/**   .gitlab-ci.yml   .gitlab/**
bitbucket-pipelines.yml   Jenkinsfile   .circleci/**
```

A profile may protect more. No profile may protect less. An operator who genuinely wants
agent-authored CI changes enables that per repository, outside the profile mechanism, having read what
it means.

**How the match works, decided rather than left to the implementer:**

- **Use the JDK's `java.nio.file.PathMatcher` with `glob:` syntax** — it already implements `**`,
  `*`, `?` and character classes, so the product gains no glob dialect of its own and no dependency.
  A first draft said "reuse `PathGlobs`"; that was wrong. `PathGlobs` does the **opposite** job — it
  maps a path *to* the group glob a learned preference is about (`src/foo/Bar.java` → `src/foo/**`).
  It cannot answer "does this path match this glob", which is what a gate needs.
- **Match the diff's changed-path set against the base**, including **both sides of a rename** and
  **deletions**. A deleted workflow file changes what CI does exactly as much as an edited one, and a
  rename that moves a file *into* a protected path is the obvious evasion.
- **The CI floor matches case-insensitively.** `.GitHub/workflows/x.yml` is a different path to git
  and the same path to a case-insensitive filesystem, and the forge will happily run it. Repository
  globs stay case-sensitive, because that is what an operator writing them expects.
- **A refusal names every blocked path**, in the timeline entry and the attention row, with status
  `push_gate_refused` — not "the push was blocked".

This mirrors the never-suppressed SECURITY floor in ADR-027: a learned preference may hide many kinds
of finding and may never hide a security one, because the evidence qualifying a group is itself
manufacturable. Same shape here — the input that would authorise the change is the input under
suspicion.

**The cost, stated plainly:** a run can do correct work and still deliver nothing, and an operator will
sometimes disagree with a refusal. That is the right trade against a failure mode of arbitrary code
execution on a runner holding production secrets.

## 6. Refusals

Every refusal is a **first-class terminal state with its own reason**, in the same vocabulary shape
as ADR-025's `CapRefusal`: a reason, a timeline detail, and an operator note.

| Reason | Meaning |
|---|---|
| `not_eligible` | no matching label, or the phase is `off` in the selected profile |
| `ceiling_clamped` | informational — the item ran at a lower profile than its label asked for |
| `labeller_not_allowed` | the label was applied by an actor outside the work source's allowlist |
| `label_unattributable` | the label's applier could not be established, so it selects nothing |
| `push_gate_refused` | the branch touches a protected path; the workspace is preserved |
| `salvage_failed` | commit or push failed; the workspace is preserved, not torn down |
| `fix_chain_exhausted` | this finding already has the maximum number of fix runs |
| `item_retired` | the tracker issue moved or was deleted, changing the identity it is derived from |
| `entitlement_missing` | the capability is not enabled for this deployment |
| `credentials_exhausted` | the whole pool is out of quota; the row names when capacity returns |
| `budget_exceeded` | a spend, call-count or wall-clock cap would be crossed |
| `gate_expired` | a human approval was never given |
| `protected_path` | the change touches a path the profile does not permit |

**These states must reach the UI's status union, its label map, its pipeline renderer and its chip
filter in the same change that introduces them.** A status the union does not know arrives as runtime
JSON and renders through the default branch — which is the *success* branch — while `tsc` has nothing
to check and every suite stays green. That has happened twice in this codebase; the second time, a
refused review rendered as five green segments under "done".

## 7. The review phase, and why it is not self-review

The factory's pull request is reviewed by the reviewer that already exists, with ADR-019
reconciliation handling round two.

**Configuration rule: the review model and prompt must differ from the build model and prompt.** A
model reviewing its own output shares its blind spots — if it could tell good code from bad, it would
have written the good version. The prior art is unanimous on this: independent reviewers on different
harnesses, and adversarial review with a second model, precisely because they find different things.
### The review fix loop (artyomsv/code-spire#623)

When the forge refuses a repair push, the item waits at review on the reviewed execution. The round
shows a safe category when known. Check the pull request head, branch policy and write access before
continuing. No build retry follows a refusal. Other publication failures have their own hand-off.
Cancellation and Stop still trigger cleanup.

After a temporary refusal, an administrator can choose **Push again** beside **Recheck and resume**
and **Stop** while the worker still has the finished repair. Push again delivers the same commit
on the same pull request. It spends no additional build or model calls. The factory checks current
permissions and path restrictions and reads the branch. If the commit is already there, review
continues without another push. Only the original reviewed head allows a write. If the branch
moved or disappeared, inspect the pull request. An uncertain result waits for reconciliation.

If retries again end with a confirmed temporary refusal on the original head, the same round
can offer Push again once more. Stop releases the build and leaves the pull request open.

Choose **Recheck and resume** to reassess the pull request. This releases a parked build
and withdraws **Push again**. When the factory confirmed that the branch stayed at the reviewed
head, or the push gate prevented publication, a fresh repair can start on that head. It uses the
current findings, checks and conflict evidence. The new build counts toward the same item limits.
The dashboard marks the earlier round as superseded and keeps its run and reason visible.
A permanent forge refusal can also allow Recheck when the worker confirmed the original head.
If the checkpoint disappeared during Push again, the factory checks the exact parked predecessor
and rules out a competing write before allowing a replacement.
A gate refusal never offers **Push again** or starts an automatic retry.

**Upgrading from 0.3.6.** An older round can say the repair stopped even though publication
failed. Choose **Recheck and resume** on the existing item. The factory checks the recorded
refusal and reads the branch. If the internal forge refusal matches the round and the branch
still points to the reviewed commit, the factory can start one fresh repair. It keeps the eight
original targets in the incident's history even if today's problem is a merge conflict.
The discarded workspace cannot be pushed again. Prior usage still counts and an exhausted
limit returns the item to you. A missing or unreadable branch leaves the hand-off in place.
A recorded push, an actual Stop or an unresolved delivery prevents replacement.

With Review `auto` a blocking review no longer waits for a person. The factory builds one fix of every open finding,
the blocking ones first, on the same pull request, verifies it, pushes it and lets the reviewer look again. Each round is one batch from
the head its review held. The loop ends when the repository's rule finds nothing blocking; the item then goes to land. The severity ladder
lowers what blocks from round to round, so the loop does not chase every nit for ever. The loop exists to save people
work: no finding is left for a person on purpose.
Each item has 15 repairs, separate from the builds of its plan (artyomsv/code-spire#767; built, not live-proven). A land fix and a Retry build inside a
repair use them too. The item's wall time, cost and calls end the loop as well, and a `maxRunsPerItem` of 0 stops every build. Each of these limits hands the
item over. A failed run, a stop and a blocking finding the fixer judged wrong hand it over too. A judged-wrong blocking finding
pushes nothing (option A): a fix that skips one would only meet it again in the next review. A judged-wrong lesser
finding is skipped and the rest is pushed. When the fix and
the review run on the same model, the batch records it and the work item page warns: the rule above still applies.
Review `approve` keeps the old behaviour. The bot's own pushes and reviews are machine activity; a person's push takes
the item over. A person's `/fix` must wait while the factory owns the repair. If it was queued first
and pushes while the factory waits, the item is handed over. Readmission stays blocked while the
repair holds the pull request. An interrupted fix build offers Continue. Stop leaves the pull request open.
An item handed over at one of its limits has
one more way: an admin raises its limits ([Rule 4](#rule-4--policy-is-re-resolved-at-every-phase-transition)). The review is then
read again, and a repair starts if it is still needed.

**What starts by itself after a hand-off, and what waits for a person** (artyomsv/code-spire#754, ADR-047 and ADR-048; built, not live-proven).
Every 2 minutes the factory looks at the pull requests of at most 20 items, so with more items one waits for a later pass. It goes on when a fact has changed, not after a time:

| What changed | What the factory does |
|---|---|
| The pull request has a new conflict with its base branch | One repair: it merges the base, is verified, is pushed and is reviewed |
| The review of the commit passed after the hand-off | It asks for the land approval, without a build |
| A failed land fix, and nothing blocks the merge any more | It asks for a new land approval, without a build |

- At most one repair starts by itself for one commit, also when the base branch moves again. It counts as one of the item's 15 repairs.
- A person decides when a person stopped or cancelled the work, rejected a gate or let it expire, set the pull request back to draft, or pushed to the branch. The same holds for
  a finding that the fixer left, protected files, and a land that was handed over without a fix.
- The other ways stay: Recheck, Raise limits, Retry land and Stop. A Recheck also repairs a conflict that appeared after a repair of checks.
- A merge always needs a new approval.
- The page of the item says what the factory waits for, what it tried, and when a person must decide.
- Not noticed: checks that are red in another way than before, and a run that failed for a cause that passed by itself, such as a rate limit. Use Recheck where it is offered.

## 8. The measurement loop

```
work item → agent builds → PR → reviewer finds N findings
                                       │
                             agent fixes → reconcile → verdicts
                                       │
                    review_finding: raised / resolved / dismissed / acknowledged
                                       │
                     analytics + learned memory → better prompts, better profiles
```

Every finding is already stored per round with a verdict, dismissal rates are already computed, and
learned preferences already exist. What the factory adds is the **origin**: this pull request was
written by an agent, at this profile, by this harness, at this cost.

That join — *an agent wrote it × the reviewer found N × a human dismissed M × it cost X* — is what
tells an operator whether raising a repository's ceiling is safe. It is also the honest answer to the
question every autonomy setting begs, and it comes from data the deployment already collects.

**The loop is bounded, and that has to be stated rather than assumed.** A finding on PR-1 spawns a
fix, whose review raises a finding, which spawns another fix. Each hop sits inside its own caps and
the *chain* sits inside none of them — and a fix dispatched outside a work item has no item to count
against.

So a fix run records the **finding it addresses and the review it belongs to**, and dispatch refuses
past N fix runs for one finding **and** past M for one review (FR-F32), checked at the same choke
point as `SpendGate`.

**The per-finding axis alone does not bound the chain above, and the first draft of this paragraph
said it did.** Every hop of that loop raises a *different* finding with a different identity, so a
per-finding counter sees one fix run per finding and never reaches N — the runaway runs free while
the cap reports itself satisfied. The per-review axis is the one that bounds the chain; under
ADR-040 a fix pushes to the reviewed pull request, so the whole chain lives inside one review and
one counter sees all of it. The per-finding axis stays, for the different job it is actually good
at: stopping repeated attempts at one stubborn finding.

## 9. Metrics

Adopted from the observed prior art because they are the right ones:

| Metric | Definition |
|---|---|
| **Cost per merged pull request** | the headline number; everything else explains it |
| **Tokens (or runs) per merged pull request** | the same number's stand-in on an **UNMETERED** deployment, where cost is a flat subscription fee and a money figure says nothing. Without this substitute, an unmetered factory has no way to tell "getting better" from "getting busier" |
| **Autonomy rate** | merged with no steer, no re-run and no human commit |
| **Issue → merge lead time** | median, from admission to merge |
| **Where runs die** | a closed failure-cause discriminator, recorded as data |
| **Where the time goes** | per-phase medians: queue wait, agent work, verify, review wait, merge |

The failure taxonomy is worth copying in full: *provider error, dropped commit, sandbox lost, evicted,
finalize not posted, finalize failed, no model response, out of memory, sandbox unreachable, timed
out.* In the observed deployment the top cause was **provider error** and the second was **dropped
commit** — which is precisely why `finalize` and `destroy` are separate operations.

Three causes this design adds, each because it would otherwise arrive as something misleading:
**`push_gate_refused`** (correct work, deliberately not delivered — not a crash), **`blocked_egress`**
(a host the allowlist did not contain, named — not a mysterious build failure), and
**`credentials_exhausted`** (capacity, with a return time — not an error).
