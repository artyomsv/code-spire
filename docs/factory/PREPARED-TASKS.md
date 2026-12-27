# Prepared tracker tasks

M3 accepts an existing specification and a single-step plan. It stores their tracker identities,
content digests and build coordinates, without copying their bodies into work-item history.
The specification and plan must be tickets in the work item's registered source. Reference lookup
resolves a ticket number or key to its stable provider identity through the selected source account.

In the work-item detail, an administrator enters the specification ticket and selects **Read
specification version**. The response shows its current SHA-256 and a single-step JSON plan template.
Put that plan in another tracker ticket's body, with the actual instruction. Enter that plan's key,
the build base branch and full commit, and the configured harness and model. **Check artifact
references** reads both current versions; **Register these versions** validates the plan and stores
the references with the verified operator identity and expected work-item revision.

The plan body is a JSON object with integer `schemaVersion: 1`, `specificationSha256` matching the
selected specification, and exactly one `steps` entry containing a nonempty `id` and `instruction`.
The specification body is nonempty text. Each body is bounded to 49,152 characters; the assembled
prompt is also checked against M2's 65,536-character limit. A failed or mismatched tracker read
grants no authority. A changed artifact requires current registration and a new plan decision.

A generated preparation (M4 slice 3) is registered by the factory itself, under preparation binding version 6
(`STEPS_BINDING`). Version 6 hashes exactly what version 5 hashes, because the plan's digest already covers every step;
it is a validation-rule version. Under it the plan is `schemaVersion: 2`: `specificationSha256` and 1 to
`maxStepsPerPlan` `steps`, each with a unique `id`, a `title` (at most 120 characters), an `instruction` (at most
4,000) and a `doneWhen` (at most 1,000), none blank, the whole plan at most 32 KiB. A version 1 plan is refused under
binding 6, and `schemaVersion: 2` is refused under bindings 1 to 5, which keep exactly one step. A binding-6 plan is
built step by step on one chain of held checkpoints and delivered as one pull request (ADR-049). It is registered only
from an approved specification and plan the factory wrote, never from tracker references; readmission reuses it and
Regenerate discards it. A human-prepared task keeps bindings 1 to 5 and its single step.

The same prepared task follows the selected effective modes:

| Profile example | Plan/build result |
|---|---|
| suggest | Records the references and stops before build; no run. |
| assisted | Opens a durable plan gate; its recorded human approval admits one build. |
| autonomous | Admits one build automatically unless a step names a protected path. |

Names select no implementation branch. Current labels, admission bounds and the ceiling determine
the modes. The gate binds both artifact identities/digests and the base branch, commit, harness and
model. Replacement supersedes the old gate. Artifacts and current authority are read again before
an unstarted build claim is released.

The dispatch transaction records the phase attempt, associated `factory_run` and uncertain effect
claim before calling the M2 launcher. A definite broker miss may retry that same association; an
unacknowledged send waits for its result or the existing authenticated run dispatch-resolution
action. A terminal result has an encrypted durable inbox. Completion is deduplicated by attempt,
including a crash after the aggregate commits and before the inbox acknowledgement commits.
M2 accounts for one agent call per run that could have spent, not the model's internal call count.
Its existing cause-and-usage classification also identifies failures before anything could be bought;
those consume no call and can be readmitted after repair. Unmeasured potential spend blocks further
work; a missing price or charge after execution is never treated as a known zero.

An item that used up a limit stops with `policy_cap_reached`. An admin can raise its limits (ADR-045, amended 2026-12-25). It then
goes on in the same generation with the same preparation, and a plan goes on at its next step. Completed steps are not built
again. Unknown usage is no limit, so raising the limits does not release it.

The builds that `maxRunsPerItem` counts are builds of the plan. Repairs of the pull request, after a review or at land, do not use
them: each item has 15 of its own (ADR-045, amended 2026-12-26).

**Slice 8a execution boundary:** tests replace only the final broker emitter and explicitly declare
the test publication capability. They exercise real artifact reads, transitions, database claims,
M2 assembly and acknowledgement classification. Production item builds remain
`capability_unavailable` until slice 8b supplies a trusted publication hold. Standalone runs retain
their existing path. Production without a verifier stays waiting at verify; test-supplied prior
phase results do not establish an M4 verifier, draft publication or a live-forge journey.

## Protected paths in factory prompts

The mandatory CI patterns and the item's configured patterns appear together in specification,
plan and build prompts, including revisions and retries. Drafts separate work that requires a
person. Builders must skip matching edits even when explicitly requested and report each path
and the omitted work in the step summary's `deviations`. The plan prompt budget reserves the
entire restriction list. The push gate still enforces the policy independently.

## Manual work in generated plans

A generated version 2 plan may include a top-level `operatorActions` array of nonblank strings.
For example, an operator can require individual CI jobs in a repository ruleset and check the
result on a fresh pull request. List that work separately from the executable `steps`. A plan
still needs at least one executable step. The entire JSON document shares the 32 KiB limit.

The review comment and dashboard list operator actions separately. Approval binds the full
plan digest. Only executable steps advance the cursor, consume build runs or trigger checks.
The factory leaves manual work to a person and lists it as outstanding in the pull request
alongside reported deviations. Long descriptions may be shortened. The dashboard retains the
full plan and recorded summaries. Plans without the array continue to work.

## Plan review warnings

The factory checks each executable title, instruction and `doneWhen` against the mandatory CI
patterns and the item's additional restrictions. Matching follows the push gate's case-insensitive
rules. The check includes paths in Markdown code spans. For example, `.github/workflows/ci.yml`
triggers review, while `.github/README.md` only does so if a configured pattern covers it.

A reference anywhere in a step can trigger the warning, even a reminder to leave a file alone.
The plan waits for a person even under `plan: auto`. The dashboard and generated plan comment
identify the step number and path. Use **Revise with a note** to move protected work into
`operatorActions`. The factory checks the revision again and ignores references confined to
manual actions. For a supplied tracker plan, edit the ticket and register the new versions.
Approving a plan leaves the push gate in force.

The decision shows the executable step count and remaining build runs. Five steps with five
runs left leave no retry. Four steps and one manual action leave one spare run, even when the
step limit is four. This budget warning alone allows automatic approval. The factory rejects
generated plans exceeding either the step limit or the remaining build allowance.

## When a plan build touches a protected path

Open **Work items → Needs you → Review the build decision**. The dashboard shows the refused
step, run, paths and change kinds, accepted steps and remaining build runs. The refusal can
occur on the first step or the last allowed run. The factory charges that attempt once and
keeps the plan at the same step. It never verifies or publishes the refused changes.

For example, if step five modifies `.github/workflows/ci.yml` on the fifth of five builds,
the run shows `push_gate_refused`. Steps one through four keep their results and summaries.
The fourth run stays held. Zero remaining builds leaves the decision open with no deadline.

**Retry this step** spends one build run on the same step. The retry starts at the accepted
chain's checkpoint, or at the original base if the step required no checkpoint. Its prompt
explicitly excludes the blocked paths and asks the agent to record omitted edits in the
step summary. The normal push gate and verification rules apply. On success the plan
continues and the pull request includes reported deviations. A repeated refusal opens
a new decision for that attempt.

The dashboard disables Retry when the build allowance or another policy limit is spent,
when fewer build runs are left than steps remain (`retry_runs_short`: a retry would spend
the run the last step needs and lose the accepted steps), when the step limit is lower
than the steps that remain (`retry_steps_short`), usage is unknown, a required checkpoint is unavailable or the complete exclusions cannot
fit in the retry section. An answer also checks that every step left still fits in a
build prompt with the current protected paths (`retry_prompt_too_long`). The factory
checks the checkpoint again before dispatch. If the
worker discovers the bundle is unreadable, the normal missing-checkpoint handling applies
and the worker cannot fall back to the base.

**Deliver accepted steps** sends the accepted changes through the usual delivery and
publication checks. It spends no build run, so it remains an option at zero remaining
builds. In the example, the fourth run publishes steps one through four at the fourth
step's head. Step five and its blocked workflow edit appear as omissions in the pull request.

Delivery requires at least one accepted change and an available bundle. If the accepted
steps ended with empty steps, the latest held bundle carries the changes. The last step
that changed the head supplies the verification result and any recorded acceptance.
The dashboard explains when delivery is unavailable. A missing checkpoint cannot trigger
a rebuild or publication of the refused attempt.

The pull request lists completed steps, empty steps and reported deviations. For partial
delivery it also shows the refused step, blocked changes and any later unbuilt steps,
even when the refused build wrote no summary. Outstanding operator actions remain manual.
Long sections can be shortened. Consult the work item for the full evidence.

**Stop** ends the item without publication and releases held work. Ordinary approvals and
tracker commands cannot answer this decision.

The work item API returns the run, attempt, step and blocked changes under `gate.refusal`
and the accepted steps, budget, actions, `retryUnavailableReason` and `deliveryUnavailableReason`
under `refusalDecision`. An administrator posts to
`/api/approvals/{id}/retry-refusal`, `/api/approvals/{id}/deliver-refusal` or
`/api/approvals/{id}/stop-refusal` with the gate's `expectedVersion`, `generation`,
refused `attemptId`, an `idempotencyKey` and an optional `note`. A stale decision cannot
start another retry, stop a newer build or publish twice. When the policy, the authority or
the labels changed after the decision opened, an answer other than Stop is refused with
`refusal_rebound_requires_new_decision` and the same refusal opens again as a new decision,
bound to the current settings. Stop is always accepted.

After **Deliver accepted steps**, the step list shows the refused step as `refused` and every
later step as `omitted`, through land and any land fix.
