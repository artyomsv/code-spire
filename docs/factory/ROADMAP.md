# Software Factory — Roadmap

Build order for the factory. The reviewer's roadmap is [`../ROADMAP.md`](../ROADMAP.md) and is
unchanged; this file owns the factory's sequencing only.

Two rules, borrowed from what works in the reviewer's roadmap:

1. **A milestone is a vertical slice.** It ends at something runnable and observable, never at a
   completed layer.
2. **Nothing is scheduled without a payer.** A capability with no waiting user goes to *Deferred*
   with its price of admission written down.

---

## The shape of the sequence

```
M0 ──► M1 ──► M2 │ M3 ──► M4 │ M5 ──► M6
└── shippable ───┘

M0–M2 is a complete product on its own:
"the reviewer now fixes what it finds."
No tracker, no plan engine, no gates.
```

That is what makes this order safe. The risky infrastructure — sandbox, harness, credential
injection, branch push — is paid for by a feature that stands alone. If M3 onwards never happened,
M0–M2 would still be something nobody else ships.

---

## M0 — Walking skeleton

**Goal:** prove the four unknowns that could sink the project, end to end, in one slice.

| Unknown | Proven by |
|---|---|
| does the sandbox work? | a container starts, holds a workspace, and is destroyed |
| does the harness stream parse? | NDJSON from `codex exec --json` becomes normalized events |
| does credential injection work? | the run authenticates without a credential in any layer or log |
| does the branch land? | a real commit reaches a real remote |

**Precondition — a spike, before this milestone's plan is written.** Does Codex's `workspace-write`
sandbox initialize inside a container? It is Landlock/seccomp-based and host-kernel-dependent, and the
common containerized practice is to disable it and let the container be the boundary. The exit
criterion below names that exact invocation, so the answer changes what M0 builds. Half a day. The
same house rule that put a spike before the auth work, where it overturned two of that plan's
predictions.

**Delivers.** `POST /api/runs` with a fixed prompt → `spire-run-worker` → `spire-runtime-docker` →
`spire-agent-codex` → workspace at an explicit base commit → **gated push**. No tracker, no gates, no
plan, no UI beyond a run row.

Three things land here that look like they belong later, and do not:

- **The push gate (FR-F28).** Retrofitting it means M0 ships the vulnerability and its exit criterion
  celebrates the ungated path.
- **The dedicated machine account (FR-F29).** Everything from M2 onward inherits this identity, and
  the credential work is M0's anyway.
- **`llm_charge`'s run shape** — neutral subject key, extended kind, `runId+attempt` call_ref, plus
  `capability` and `credential_ref`. M0 spends real money, and none of these can be backfilled. The
  argument that put them in M1 applies to M0 with more force.

**Modules.** `spire-harness`, `spire-harness-codex`, `spire-runtime`, `spire-runtime-docker`,
`spire-workspace`, `spire-run-worker`. `spire-arch` neutrality check extended **in the same commit as
the first seam**, with the per-name match modes ARCHITECTURE §10 specifies — an unanchored `pi` would
fail the build on the project's own name.

**Exit criteria — both halves, because the first alone celebrates the ungated path.**

1. A dispatched run against a real repository produces a branch on the real remote containing a commit
   the agent wrote and **authored by the machine account**, with the container destroyed afterwards
   and no credential in any image layer, log line or event payload.
2. A second run whose agent modifies a CI-configuration file is **refused at the push gate**,
   preserves its workspace, and raises an attention row naming the paths.

**Delivered (2026-09-02, PR #95).** Both criteria are proven by `M0WalkingSkeletonTest`
(`spire-run-worker`, `testServices` tier) against real containers — the publisher image built from
this repository, the reference agent entrypoint with a shell script standing in for the model, and a
self-built smart-HTTP git origin on the Docker network behind basic auth — and by runbook
**Mode Q** (`docs/SMOKE-TEST.md`) against a real forge with Codex. "Preserves its workspace" holds
in the sense §5 of RUN-TOPOLOGY gives it: every commit pushed before the gate tripped stays on the
branch; the refused commit itself is destroyed with the unit, as the design says it will be.

What the build taught that the design or the plan had wrong, each fixed in the code rather than
argued around:

- **The plan's automated test could not have run.** It assumed a `file://` origin, which no
  container can reach, and a runtime that fed the prompt on stdin, which none did — Codex declares
  stdin delivery and would have started on an empty prompt, which a script-harness test can never
  notice. The prompt now rides in `SPIRE_PROMPT` and the image entrypoint hands it over from a file
  outside the tree; the origin is a container.
- **The run unit named things nobody had built.** `spire-publisher:latest`, its `spire-clone`
  entrypoint and the codex agent image existed only as strings. `CloneMain` (JGit, read credential
  only, identity written into the workspace, remote removed), `spire-publisher/Dockerfile` and
  `deploy/agent/` are the delivery.
- **The runtime never pulled an image**, so the first CI run failed every container test on a
  runner that had never seen alpine. An operator's agent image is a registry reference by
  definition (FR-F13).
- **Two refusals were missing from the endpoint that spends the money**: a null harness
  credential (the key now comes from the LLM provider registry) and a re-dispatch of an existing
  subject that the worker's claim would have dropped as a redelivery while the operator held a 201.
  Plus the abbreviated `baseCommit` the resource accepted and the publisher's `ObjectId.fromString`
  rejected — after the agent had been paid for.
- **Criterion 2's attention row was in this document and in no plan task.** `RUN_PUSH_GATE_REFUSED`
  names the paths and clears on acknowledgement, like a failed review's row.
- **The neutrality scan's planned regex failed the build on the project's own name**: under `(?i)`,
  `\bPi[A-Z]` is `pipeline`. Case-sensitive for that one clause.
- **FR-F13 is split across M0 and M1** and the PRD now says so.

**FRs:** FR-F1..F4, F11, F13, F28, F29.

---

## M1 — The lifecycle survives reality

**Goal:** a run that meets a hostile world behaves correctly.

**Delivers.**

- Normalized run event stream on `cs.run-events`, tailable live, retained with a TTL.
- **Cancel**; steer where the harness declares the capability.
- **`finalize` before `destroy`** — commit, gate, push, extract usage, collect artefacts. **A failed
  salvage blocks teardown** and preserves the workspace; destroying on a failed push is exactly the
  loss this step exists to prevent.
- **Orphan watchdog** with a real orphan definition: leases carry `owner_id` and `heartbeat_at`, and
  an orphan is a sandbox whose lease is absent or stale past N intervals. Without that, two replicas
  on one daemon means the watchdog reaps a sibling's live hour-long run.
- **Run-worker channel semantics** — ack on receipt, `run_claim` as the sole idempotency mechanism,
  and cancel/steer over `cs.run-control` so a cancel does not queue behind the run it cancels.
- **Failure-cause discriminator** as a column, from a closed set.
- **Credential pool** with least-recently-exhausted rotation, `rejected` and
  `rate_limited` as distinct states in the schema, and `ALL_CREDENTIALS_EXHAUSTED`
  as a first-class refusal with an attention row. **Both states are entered by an operator, not by
  the pipeline** — nothing emits a credential refusal or a distinct rate limit yet, so rotation on
  exhaustion is manual. Guarded by `CredentialRefusalHasNoProducerTest`; tracked in
  `docs/UNVERIFIED.md` §A1–A2.
- Idempotency: intent journalled before dispatch, ambiguity failing closed.
- Enterprise image environment: CA bundle, proxy variables, private registry credentials.
- `spire agent-image verify`, reporting **verified** and **declared** clauses separately.

**Exit criteria.** Killing the control plane mid-run loses no completed work and creates no duplicate
charge. Killing the sandbox mid-run yields a classified failure, not a stall. Exhausting one
credential rotates to the next without re-charging the call.

**Delivered (2026-09-03, PR #96).** Thirteen tasks, each written test-first, mutation-verified and
four-lens reviewed before the next began, then one whole-PR round over all forty commits.
**2549 tests across 299 suites**, both PR tiers green.

Two exit criteria are proven by tests. The third — *exhausting one credential rotates to the next*
— is proven only for the rotation itself: **nothing in the pipeline reports an exhausted
credential**, so the transition is entered by an operator by hand. That gap is guarded by
`CredentialRefusalHasNoProducerTest` and recorded in `docs/UNVERIFIED.md` §A1–A2 rather than
counted as delivered.

What the build taught that the design or the plan had wrong, each fixed in the code rather than
argued around:

- **The plan's own claim about the pipeline was the thing most often wrong.** Three separate
  features shipped green, documented, and inert — the credential pool (the test built the wire
  string by hand, so nothing asked whether the pipeline ever produces it), the corporate CA bundle
  (the test asserted the file is MOUNTED, not that anything trusts it — and the JVM containers read
  neither `SSL_CERT_FILE` nor `NODE_EXTRA_CA_CERTS`), and the conformance checker (the test
  asserted the clause mapping, not the verdict against a real image, and the checker accused three
  conforming clauses). None was found by reading a file. All three were found by reading a PATH.
- **A per-task review cannot see three whole shapes of defect**, which is why the whole-PR round
  exists and should be planned into M2 rather than treated as optional: a fix that lands on one of
  two siblings, a guard whose input can never satisfy it, and a claim in module A about the
  behaviour of module B. The Critical it found — `RunCommandDeserializer` overriding nothing
  while its javadoc promised it never throws — made ONE malformed record on `cs.run-control` a
  worker that could not be cancelled: the outage that topic exists to remove.
- **The security boundary was asserted by nothing.** ADR-039 makes the container the boundary and
  six settings implement it; a repo-wide grep for `withCapDrop`, `no-new-privileges`,
  `withPidsLimit`, `withMemory` and `withNetworkMode` across every test source returned
  nothing. A daemon-driving integration test asserts BEHAVIOURS and never inspects a
  `HostConfig`, so it is blind to these by construction.
- **Two prior reviews can each close half of one hole and leave it open.** Cancel was the worked
  example: one round owned the executing case, another the dispatch-uncertain one, and the gap was
  BEFORE either — `register` runs after `create` returns and `create` blocks on the clone for up
  to fifteen minutes, so a queued or cloning run took a 202 and ran anyway. Closed in PR #106 with
  a durable cancel claim the dispatcher reads before it creates anything; the lesson is why the
  whole-PR round belongs in a plan rather than being optional.
- **The timeout ladder must be derived, not chosen.** A slow LLM call is permitted by one setting
  and killed by another with the same default; `LlmTimeoutBudget` now refuses to start when the
  ack threshold does not exceed what one command may spend, and ADR-019 makes that TWO model calls
  per command, so a budget sized for one looks generous and still stalls.
- **Docker-driving test tasks must be serialised.** Two of them meeting on one daemon produced
  failures whose symptoms ("no such container", a destroy that removed nothing) impersonate the
  exact defects the runtime exists to prevent.

**Left behind, deliberately.** Eight `techdebt/` entries, two of them High: a run unit has no
disk bound, and the cancel gap above. Both were addressed before M2 (PR #106), and the honest
summary is that one closed and one narrowed:

- **The cancel gap is closed.** A durable claim, read before the unit is created AND again once it
  is registered. One read was not enough — `create` blocks on an image pull and an init clone, so
  a cancel arriving in there was written and never looked at again. That first attempt MOVED the
  window rather than closing it, and its own javadoc claimed otherwise.
- **The disk bound is narrowed, not closed.** The agent's `/tmp` is bounded and proven against a
  real kernel; the unit's shared volumes are not, because the only portable enforcement (a
  size-bounded tmpfs) is dropped when the last container using it stops, which would wipe the
  clone between `init` exiting and the agent starting. That residual is refiled as **still High**
  in `techdebt/spire-runtime-docker/2-3-…` and carried as a deployment requirement in
  RUN-TOPOLOGY §9.7. **A reader of this page alone must not start M2 believing no High debt
  survived M1.**

The full dispositions are in `.claude/reviews/global/factory-m1.md` and
`.claude/reviews/global/factory-m1-debt.md`.

**FRs:** FR-F5..F10, F12, F14.

---

## M2 — Deliver, and close the loop

**Goal:** the output becomes a pull request, the trigger becomes a real task, and the existing
reviewer reviews the result.

**Delivers.**

- **Fix a finding.** An existing review finding is dispatchable as a run — from the dashboard, or by
  a `/fix` comment on the pull request. The finding already carries repository, commit, file, line,
  message and suggestion, so it is a complete task specification with no tracker involved. This is
  what turns M0–M2 from infrastructure into a feature.
- **A new `PullRequestSink` port and three adapter implementations.** There is no `Forge` type in this
  codebase — that name came from prior art. The real ports are `ScmIngress` / `DiffSource` /
  `CommentSink`, and **none can open a pull request**; nothing here ever has. This is real work, not
  wiring, and the "M0–M2 is mostly plumbing" argument was too cheap before it was listed.
- **Git-push credentials are DELIVERED, not new work.** M0 shipped them: the FACTORY-role account's
  one token clones and pushes (`RunResource` packs it, `Credentials` unpacks it into read and write
  slots, `PublishRepo` pushes with it, `V44__scm_provider_role.sql` keys the lookup). The per-forge
  question this bullet used to ask was already answered before M0 — see the pre-M0 table below.
  What M2 adds is the **API** call that opens a pull request with the same token.
- The reviewer reviews the result; ADR-019 reconciliation handles round two unchanged. Run cost posted
  on the pull request.
- **Fix-chain accounting (FR-F32), on TWO axes.** The original single axis does not bound the loop
  it names. Counting per **finding** stops retry thrash on one finding, but the runaway the
  requirement describes — a finding spawns a fix, whose review raises a finding, which spawns a fix —
  gives every hop a NEW finding id, so a per-finding counter never reaches N. The chain is bounded
  per **review**, which under ADR-040 is exactly one pull request because a fix pushes to the branch
  the review already watches. Both axes, checked at the same choke point as `SpendGate`.
  Needs a stable finding reference, which `review_finding.id` is NOT — P4 rewrites those rows
  delete-then-insert per `(review_id, round)`. Use `(review_id, thread_ref)`, which is what ADR-019
  reconciliation already keys on.
- **The Runs screen.** The `factory_run` read model is DELIVERED (V43, plus V45/V47/V49–V53).
  Missing is everything an operator can see: there is **no `GET /api/runs` list endpoint** (only
  detail and transcript), and `spire-ui` contains no factory screen at all — dispatch resolution and
  the harness credential pool are `curl` today
  (`techdebt/spire-ui/4-3-three-factory-surfaces-still-have-no-screen.md`).
  **No prompt panel.** V43 leaves the dispatched prompt out of the read model on purpose — it is a
  work item's text, it can quote source, and DATA-MODEL §5 keeps that class of content out of a
  queryable read model. Showing it means storing it encrypted like `run_event.payload`, which is a
  decision, not a panel. Deferred unless someone makes that decision explicitly.

**The fix target is not always a new pull request, and this is a SECURITY-FLOOR change (ADR-040).**
A fix for a finding on an open same-repository pull request pushes to **that pull request's source**
**branch**, because reconciliation is keyed per review and a new pull request is a new review with no
prior run — the original finding could never resolve. Fork pull requests and default-branch findings
get a `spire/` branch and a new pull request, and reconciliation does not join there.

The first draft of this line read as a routing rule. It is not. **M0's publisher refuses that push**
— `PublisherConfig.branch(...)` refuses any branch outside `spire/` and any branch equal to its base,
and its javadoc calls both security controls rather than hygiene, because the publisher holds the
only write credential in the run unit and the push gate judges paths, not refs. Permitting the push
is **ADR-040**: an explicit `existing` mode, never inferred; the destination branch and the default
branch still refused; the proof that a branch really is an open pull request's source branch made by
the ORCHESTRATOR from `review_status`, never by the publisher. A non-fast-forward is a reportable
outcome, never a force push — a human owns that branch.

**Configuration rule enforced here:** the review model and prompt must differ from the build model
and prompt.

**Every `/command` is gated on observe mode — DELIVERED, and it closed the gap rather than routing
around it.** The plan first said `/fix` alone would check `policy.observeOnly()` while `/review` and
`/finding` kept their existing hole as a separate bug. Building it settled the product question the
debt entry had (correctly) refused to decide unilaterally, and the answer went the other way:
**one gate, all commands.**

The reading that would have excused the other two is that an *explicit operator command* overrides a
passive default. It does not survive contact with who can actually type one. The author is gated by
the **per-provider allowlist**, not by operator role — so on a deployment with an empty allowlist
(which means "review everyone", deliberately) *any* commenter can force a paid re-review while the
operator believes the deployment is only watching. The operator's override is the setting they
already own: turn observe mode off.

**It closed three paths, not one, and the other two were found by review rather than by the
plan.** A `/command` was the obvious one. An author **reply** is the widest — an @-mention makes
it eligible regardless of thread ownership AND removes the per-thread turn cap, so where
`/review` lost one paid call this loses an unbounded number; the realistic exposure is not a
fresh deployment but the operator gesture the slider exists for, flipping an ACTIVE deployment
to observe to pause the bot, at which point every thread is still bot-owned. The third is the
**archived-review notice**, which posts a fixed-text comment and runs in `handle()` ahead of the
whole switch — so no gate inside `onManualCommand` could ever have reached it. All three are
now gated in `IntegrationSaga`, deliberately in one file: the defect was enforcement scattered
across classes with one site missed, so "where is observe enforced?" has a single answer.

**One thing is deliberately NOT gated: the operator's own authenticated REST action.** The
dashboard Re-run button and `POST /api/runs` are `spire-admin`, which makes them the operator
exercising a posture they themselves own — the exact actor the allowlist argument above does
not describe. Gating them would leave "go globally active" as the only way to review a single
pull request while evaluating, which is the workflow observe mode exists to serve. So the line
is **SCM-originated triggers are refused; operator REST actions are the override**, and it is
written into `ReviewPolicy`'s javadoc, `application.yml`, `.env.example`, the mode toggle's
own tooltip and SMOKE-TEST Mode B rather than left to be re-derived.

The gate sits **after** the allowlist and **before** the command switch, and both positions are
load-bearing. After the allowlist, because that gate answers whether this person's command counts at
all, and reporting "the deployment is passive" about someone who was never authorized names the
wrong cause. Before the switch, because a command added below it arrives ungated — which is exactly
how `/review` and then `/finding` got in.

**The refusal is silent, and here that is forced rather than chosen.** Every other silent refusal in
this saga argues for its silence: a reply confirms to a prober that a command is wired, and costs an
API call per probe. This one could not reply even if that argument were absent — posting a comment is
the exact thing observe mode forbids, so answering would break the mode in the act of enforcing it.
The timeline records `ManualCommandObserveOnly`, a distinct type from the authorization refusal's
`ManualCommandSkipped`, because an operator reading "nothing happened" needs to know which of the two
it was.

**What M0/M1 added to this milestone that the first draft did not list.** Each is caused by a
decision taken during the build, not by a change of mind here.

| Work | The M0/M1 decision that causes it |
|---|---|
| The `existing` branch mode and its refusals | M0's `BRANCH_NAMESPACE` floor and branch≠base rule |
| A "branch moved" outcome that is re-dispatchable at the new head | M1's `NON_FAST_FORWARD` cause; the publisher clones the base branch and never rebases |
| `attempt > 1` per subject | `RunResource.FIRST_ATTEMPT = 1` and a 409 on any repeat — "M0 runs each subject once". FR-F32's N is unreachable until this moves |
| `review_id` + `finding_ref` + `kind` on `factory_run` (V54) | Nothing today joins a run to a review, so neither the cap nor "run cost on the pull request" can be computed |
| A finding reference on `ReviewDetail.FindingView`, and `GET /api/runs` | The dashboard has no id to dispatch with, and no list to render |
| `ChargeKind.FIX` | `ChargeCall.forRun` hard-coded `BUILD`; V42 already admits `FIX`. Done in M4: the kind is read from `factory_run.kind` |
| The **factory-authored attribute** on the review row | ADR-038 requires it and nothing writes it — zero hits in `.java` or `.sql` |
| Allowing the machine account as a pull-request AUTHOR | ADR-038's role split covers the push identity only. Same-branch fixes are fine (the author stays the human); a NEW factory pull request is skipped by `IntegrationSaga`'s allowlist unless the operator lists the account |
| **`spire-run-worker` in `deploy/`** | It is in no compose file, no GHCR compose and no Helm chart. M2 is the shippable boundary and there is currently no way to ship the factory at all |

**Two prerequisites, before M2 code.**

1. **Run SMOKE-TEST Mode Q against a real forge.** `docs/UNVERIFIED.md` §B records that cancel,
   steer, the watchdog, the push gate and the charge ledger *"have only ever met a WireMock LLM and a
   local origin"*. M2 puts a real finding through every one of them.
2. ~~**Close the observe-mode gap for all three commands at once.**~~ **DONE.** One gate in
   `onManualCommand`, after the allowlist and ahead of the command switch, so `/review`, `/finding`
   and every future command are refused together. The debt entry is retired; the decision and its
   reasoning are recorded above.

**One High debt is carried, not closed.** The run unit's shared workspace volume still has no disk
bound (`techdebt/spire-runtime-docker/2-3-…`, RUN-TOPOLOGY §9.7). M2 **widens its trigger surface**:
today a run starts from an authenticated `POST /api/runs`; after `/fix` it starts from a pull-request
comment by any allowlisted author. Carried deliberately, with §9.7 stated as a deployment
prerequisite.

**Exit criterion.** A finding raised on an open pull request is dispatched as a fix run without a
tracker, pushes to that pull request's source branch under ADR-040's `existing` mode, and the next
review round reconciles the original finding as resolved — with `main` and the pull request's
destination branch proven still refused in that same mode.

**FRs:** FR-F21, F27, F32.

**This is the shippable boundary.** Everything before it is infrastructure; everything after it is
scope. It is not shippable while `spire-run-worker` is absent from `deploy/`, which is why that row
is in the table above.

---

## M3 — Work items, labels and gates

**Goal:** work starts from a ticket, and autonomy is chosen per ticket.

**Delivered; on master since 2026-09-16** (pushed directly by the operator's decision, not merged
through PR #153). All seven criteria are independently verified; [M3-ACCEPTANCE](M3-ACCEPTANCE.md)
maps each to its proving slice and evidence.
Real local-origin tests prove item execution and held-publication recovery; TEST PR #32 separately
proves live standalone /fix. **Production VERIFY and LAND remain unavailable; M4 owns the verifier.**
**No live item-build proof is claimed here;** M3.5 below supplies one. The automated GitLab run-unit network gap remains open
because RunUnitSpec has no network field, and **both factory images remain absent from GHCR**.
Per-forge identity and permission limits remain separate [UNVERIFIED](../UNVERIFIED.md) entries.

**Delivers.** `spire-worksource` plus GitHub Issues, GitLab Issues and Jira arms, reusing the
existing context adapters' clients. Tracker webhooks on the gateway's keyed registry edge.
`work_item` bookkeeping — **not** a mirror. Autonomy profiles, label mapping, the operator ceiling,
and a **per-work-source** actor allowlist. Durable gates answerable from the dashboard, the tracker or
a pull-request review, with expiry. Human takeover. The Work items and Approvals screens.

Two things the first draft assumed and had to be designed instead:

- **`labelEvents` carrying the actor**, not a bare set of label strings. A set has no author, and the
  allowlist rule needs one. Where neither a webhook nor a tracker audit trail can attribute a label,
  it is `UNATTRIBUTED` and **selects nothing** — the alternative is a rule that quietly applies only
  to labels a webhook happened to witness.
- **Policy re-resolved at every phase transition** (FR-F30), with the profile version pinned at
  admission, lowest-label-wins, and retirement when a tracker issue moves repository.

**From the first live `/fix` (2026-09-10): write access is the rule, not a hand-kept list.** The
operator posted `/fix` on their own pull request, in their own repository, and was refused: the
reviewer account's allowlist was empty, and `IntegrationSaga.requestFix` denies by default because
"review everyone" is the right default for one spend-capped model call and the wrong one for a
command that pushes as the machine account. Their objection is recorded here because it is right in
shape and wrong in wording, and M3 owns the actor allowlist that settles it:

- **"The pull request's author should be allowed" is not safe as written.** On a public repository
  that means any stranger — AUTONOMY.md Rule 3's drive-by contributor, verbatim. Half of it is
  already blocked one layer down: `FixTargets.whyNotPushable` refuses a fork, and a stranger's pull
  request is almost always a fork.
- **The rule that IS safe is "the commenter can already push to this repository"** — the owner,
  admins, collaborators, and same-repository authors. For them the command grants no power over the
  code they lack; what it grants is the operator's model spend and a commit signed by the machine
  account, and both are bounded by the spend cap and by FR-F32's per-finding and per-review caps.
  All three forges expose a per-repository permission endpoint that answers it, which is the same
  measurement spec §11 defers for the repository screen.
- **The hand-kept list stays as the override**, for granting the command to somebody with no write
  access, and for taking it away from somebody who has it.

**Exit criteria.** A ticket labelled at each of three profiles produces three visibly different
journeys. A label naming a profile above the ceiling is clamped and says so. A label applied by an
actor outside the allowlist is ignored, **and so is one whose applier cannot be determined**. Lowering
the ceiling stops an in-flight item at its next phase.

**FRs:** FR-F16, F16a, F17, F22..F25, F30.

---

## M3.5 — One ticket to a build

**Goal:** the operator writes one ticket, applies one label, approves one plan, and gets one build.

**Delivered; accepted 2026-10-07.** Build defaults per repository (part B), pricing completeness
(part D), system-composed preparation (part C), the models a harness runs with their thinking
levels (part M), and paying with a Codex subscription seat (part F). The live proof on `spire-test`
built the same change three times, on a subscription at cost 0 and on an API key at a known cost,
and found that Codex cache writes were billed twice (fixed in PR #182).
[M35-ACCEPTANCE](M35-ACCEPTANCE.md) has the runs, the tokens and the cost. Every item build still
stops held at `verify / capability_unavailable`: nothing is pushed and no pull request is opened.
The design is [the M3.5 specification](../superpowers/specs/2026-09-16-factory-m35-one-ticket-to-a-build-design.md).

---

## M4 — Specification, plan and verify

**Goal:** the factory handles work that is bigger than one prompt.

**Slice 1, verify: accepted 2026-10-08 ([record](./M4-VERIFY-ACCEPTANCE.md)).** GitHub reviews followed on
PR #196 (accepted 2026-10-18, [record](./GITHUB-REVIEWS-ACCEPTANCE.md)); land is slice 2, below. The operator's checks run on a clean
copy of the checkpoint, with passed, failed and unverified outcomes, a result gate (Retry build or
Stop), and a retry that starts from the failed checkpoint (ADR-046). Since 2026-12-20 an administrator can also accept a
build whose checks did not run (Accept unverified, artyomsv/code-spire#615). Specifications and multi-step plans
came in slice 3, below.

**Slice 2, land: accepted 2026-10-25 ([record](./LAND-ACCEPTANCE.md); PR #243, ADR-048).** An approved
land merges the delivered pull request at exactly the approved head with the repository's merge method,
deletes the item branch, tells the ticket (a comment by default; closing is a per-repository choice) and
completes the item. A refusal caused by code (a failed check, a conflict, a branch behind its base) runs a
land fix on the same pull request, through verify, delivery and review, to a new land gate, within the
repository's fix attempts (default 3). Any other refusal, or a spent budget, hands the item to the operator
with GitHub's reason, and the operator retries land or stops it. A merge or close by hand on GitHub is
recognised, and a landed item cannot be readmitted. GitHub only; `auto_if_green` stays unwired. The live
proof on `spire-test` merged under both ticket rules, fixed a conflict and merged on a new gate, completed
two hand merges, and handed a ruleset block to the operator; it found that a hand merge went unseen on a
repository with no FACTORY webhook, now caught by the reviewer's close and a 2-minute pull request read.
The failing-check fix, exhausted attempts and Retry land are proven against fakes only.

**Slice 3, specification, plan and steps: accepted 2026-10-27 ([record](./M4-SPEC-PLAN-ACCEPTANCE.md); PR #287
merged as `6583d915`, ADR-049).** A repository whose build setup says `generated` has the factory write the
specification and the plan with short read-only runs on the build's harness, model and payment, post both to the
ticket as a Markdown blockquote and gate them as results (Revise with a note from the dashboard, three per phase).
An approved plan of up to `maxStepsPerPlan` steps builds step by step on one chain of held checkpoints: each step
verifies, a step that commits nothing completes as empty, a lost checkpoint opens the verify gate instead of falling
back to the base, every step's summary is carried into the later steps' prompts, and the last change is delivered as
one pull request. Readmit reuses the approved specification and plan; Regenerate writes them again. `composed`, the
M3.5 copy, stays the default. The live proof on `spire-test` ran four one-line tickets: the whole chain (#70),
Regenerate, Revise and an empty step (#71), the exit criterion (#75) and, after the two fixes the proof made, a
readable specification and a plan that split on its own (#77). Left to fakes: a lost checkpoint, a failed step, the
Revise limit, other models and harnesses; the run row of a step that is not the last keeps `awaiting_delivery`
(`docs/UNVERIFIED.md`).

**Delivers.** The `spec` phase — a vague ticket refined into outcome, context and acceptance
criteria, written back to the tracker. The `plan` phase — decomposition into ordered vertical slices,
one run per step, with a completion gate between steps and an empty-step rule so a step with nothing
to commit does not deadlock. The `verify` phase — repository-declared back-pressure, with
**`unverified`** as a distinct outcome from *passing*.

Plus **step continuity (FR-F31)**: each step's run ends by writing a structured summary — decisions
taken, alternatives rejected, deviations — stored on the work item and prepended to the next step's
prompt. Fresh context per step is the point, but the repository carries *what* was done and never
*why*, so without this a later step contradicts an earlier choice and the completion gate has nothing
to judge against.

**Exit criterion.** A ticket with no acceptance criteria becomes a specification, then a plan of
three or more steps, then three branches that each verify, then one pull request — **and step 3's
prompt demonstrably contains step 1's recorded decision.** **Met on 2026-10-26 by `spire-test` #75**
([record](./M4-SPEC-PLAN-ACCEPTANCE.md)): the steps ran as three checkpoints on one branch (A2), not three
branches.

**FRs:** FR-F18..F20, F31.

---

## M5 — The review lane on Kubernetes

**Goal:** harness reviews (ADR-050) run on a cluster with no Docker socket, so production (`spired.dev`) gets the
better review. One runtime seam gets its second arm; the harness seam waits.

**Rewritten 2026-11-29.** M5 used to be "the same work item runs to a pull request under both harnesses and both
runtimes". The operator chose the review lane first (2026-11-28): builds, `PublicationRuntime` on Kubernetes and a
second build harness (`spire-harness-pi`, `spire-harness-opencode`) move to a later milestone, with their price of
admission unchanged: a user who needs builds on a cluster, or a second build harness. Design:
docs/superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md. Decision: ADR-052.

**Delivers, in slices.**
1. **One review pod that is safe.** `spire-runtime-k8s`: a unit of two pods and an anchor, the seal, a fetch proxy
   that closes, per-container Secrets, per-unit `NetworkPolicy` pairs, the registry read for `describeImage`, the
   publisher's Kubernetes mode, the chart's run worker (off by default) with a namespaced Role. Codex on an API key,
   a same-repository pull request. Built on PR #461; CI-proven on kind; live-proven on 2026-11-29 on a local kind
   cluster with the run worker on the host (factory/M5-SLICE1-ACCEPTANCE.md), which replaced the planned homelab
   scratch namespace by the operator's choice.
2. **Hardening, then `spired.dev`.** The startup self-check with canary pods, the node canary, the model and egress
   records, the ResourceQuota, the first deploy. Merged with artyomsv/code-spire#462; live on the homelab and on
   `spired.dev` (factory/M5-SLICE2-ACCEPTANCE.md).
3. **Lifecycle under load.** Supersede, the deadline, image failure, the watchdog after a restart, concurrency. Merged
   with artyomsv/code-spire#546; live-proven on a local kind cluster (factory/M5-SLICE3-ACCEPTANCE.md).
4. **The whole lane.** `RECONCILE`, `FOLLOWUP`, fork pull requests, Claude Code, a second cluster. Merged with
   artyomsv/code-spire#550; live-proven on a local kind cluster, Cilium in CI, and the self-check on DOKS
   (factory/M5-SLICE4-ACCEPTANCE.md).
5. **A Kubernetes sign-in runtime,** so a Codex seat pays for a review. Merged with artyomsv/code-spire#467 and
   artyomsv/code-spire#468; live-proven on a local kind cluster (factory/M5-SLICE5-ACCEPTANCE.md), not on
   `spired.dev`.

**What is left** is the live proof on `spired.dev`: slice 5 and the exit criterion below. The list is in
[the main roadmap](../ROADMAP.md#what-comes-next-updated-2026-12-15).

**The factory on Kubernetes, started 2026-12-17.** The operator asked for the whole factory there. The steps, each with
its own design: (1) specification and plan runs, live-proven 2026-12-17 on a local kind cluster
(M5-K8S-DRAFTS-ACCEPTANCE.md); (2) a publisher pod and a disk per run, proved
with `/fix`: live-proven 2026-12-17 on a local kind cluster with a stand-in agent (M5-K8S-FIX-ACCEPTANCE.md; docs/superpowers/specs/2026-12-17-factory-on-kubernetes-step-2-design.md); (3) the agent's
internet access as a setting per repository: live-proven 2026-12-17 on a local kind cluster with a stand-in agent (M5-K8S-INTERNET-ACCEPTANCE.md; docs/superpowers/specs/2026-12-17-factory-on-kubernetes-step-3-design.md); (4) held builds and publish: live-proven 2026-12-18 on a local kind cluster with a stand-in agent, up to the verify gate (M5-K8S-HELD-ACCEPTANCE.md; docs/superpowers/specs/2026-12-18-factory-on-kubernetes-step-4-design.md); step 6 must also tell the run worker when an item is over, because a build stopped at a gate keeps its claim today; (5) verify: live-proven 2026-12-18 on a local kind cluster with a stand-in agent, ticket to pull request (M5-K8S-VERIFY-ACCEPTANCE.md; docs/superpowers/specs/2026-12-18-factory-on-kubernetes-step-5-design.md), and part 2, the repository's internet setting for the check commands, built 2026-12-18 (docs/superpowers/specs/2026-12-18-factory-on-kubernetes-step-5b-design.md); (6) plan steps, retry
and land fix; (7) production: the chart names the agent image, the startup check asks for a storage class, one upgrade
note and an operator's guide, with a chart install on local kind, the home cluster (Longhorn) in a test namespace and
one small test on DOKS staging (docs/superpowers/specs/2026-12-19-factory-on-kubernetes-step-7-design.md; live-proven 2026-12-19 with a
stand-in agent, M5-K8S-FACTORY-ACCEPTANCE.md, where the home cluster found that verify failed on every new block volume); (8) S3 as a second store, optional. Design of step 1, with the whole path:
docs/superpowers/specs/2026-12-17-factory-on-kubernetes-step-1-design.md.

**Many builds at once, started 2026-12-22** (artyomsv/code-spire#666), in four parts: (1) **slots**: one run worker has
several factory runs in hand (artyomsv/code-spire#667, artyomsv/code-spire#668, artyomsv/code-spire#669), merged and
live-proven 2026-12-22 with three slots and a stand-in agent on Docker, on local kind and on the home cluster, where a
build's volume moved to another node (PARALLEL-BUILDS-ACCEPTANCE.md, artyomsv/code-spire#670); (2) a fair and visible
queue, merged and live-proven 2026-12-23 with a stand-in agent on local kind (QUEUE-ACCEPTANCE.md, artyomsv/code-spire#671,
artyomsv/code-spire#672); (3) S3 as a second store for waiting builds, of which the setting
(artyomsv/code-spire#673), the messages and tables (artyomsv/code-spire#674), the copy on Kubernetes (artyomsv/code-spire#682), the
readers with the freed disk there (artyomsv/code-spire#683) and the same on Docker (artyomsv/code-spire#675) are live-proven 2026-12-24 with a local MinIO and a
stand-in agent on local kind and on Docker, not with a cloud store (S3-STORAGE-ACCEPTANCE.md, artyomsv/code-spire#676); (4) several
run workers, all three tasks live-proven 2026-12-25 with a stand-in agent. In the first a check names its worker, so two of them do not harm each other's checks and
publications (artyomsv/code-spire#677; two workers ran on local kind, and later on one Docker daemon). The second task is a worker that finishes its work before it stops, on local kind and
on Docker (DRAIN-ACCEPTANCE.md, artyomsv/code-spire#678). In a deploy the new worker takes the new work while the old one
finishes. The third task sends work to a worker with a free slot, so two of them side by side share it, and the chart can run several
(`runWorker.replicas`). Two of them ran on local kind, before the last repairs of the review (SEVERAL-WORKERS-ACCEPTANCE.md, artyomsv/code-spire#679). The fourth task lets run workers on several Docker hosts build (artyomsv/code-spire#680): built with a guide, and live-proven 2026-12-26 with a stand-in agent and two Docker hosts on one PC (SEVERAL-DOCKER-HOSTS-ACCEPTANCE.md).

**Exit criterion.** The harness review lane is live on `spired.dev`: `REVIEW`, `RECONCILE`, `FOLLOWUP` and fork pull
requests; Codex on a key and on a seat; Claude Code on a key. No harness name in the Kubernetes arm, the chart or a
policy, and no new entry in the `spire-arch` allowlist that is not a composition root.

**FRs:** none new; FR-F15 (a second harness arm) moves to the milestone after M5.

---

## M6 — Product modules and telemetry

**Goal:** the platform can be sold in parts and can account for itself.

**Delivers.** `Entitlements` checked at one choke point beside `SpendGate`, with
`entitlement_missing` as a first-class refusal reaching the UI status union. Per-capability metering
read back. Factory telemetry: cost per merged pull request, autonomy rate, issue-to-merge lead time,
where runs die, where the time goes.

**Exit criterion.** A month of operation answers, from stored data alone and without apportionment,
what each capability cost.

**FRs:** FR-F26.

---

## Deliberately not built

Each entry names why, and what would change the answer.

| Not built | Why | Price of admission |
|---|---|---|
| **Campaign controller / multi-repository campaigns** | Durable cross-repository policy execution is a second control plane. No waiting user. | A deployment running work across repositories that a single work item cannot express. |
| **Auto-merge (`land: auto_if_green`)** | The rung exists in the ladder and stays unwired. It needs a risk scorer, protected-path enforcement and a kill switch before it is safe. | An operator who has run at `land: approve` long enough to have dismissal-rate evidence. |
| **Learned routing / dispatch policy** | The corpus is collected; nothing consumes it as an input. A router on low volume learns noise. | Enough outcome-joined runs for a claim to survive its own confidence interval. |
| **Replica dispatch** (N runs, keep the best) | Multiplies spend for an unproven gain, and needs a comparator nobody has written. | A measured case where one frontier run loses to several cheap ones. |
| **Sidecar harness injection** | The better end state; the image contract makes deferring it safe. Node-based harnesses need a bundled runtime. | Repeated friction from customers who cannot rebuild an image per harness update. |
| **A second issue tracker (our own backlog)** | Every customer already has one, and owning a second means owning sync, drift and permissions. | A deployment with no tracker at all that still wants the factory. |
| **An issues CRUD UI** | The tracker is the source of truth; a browser CRUD surface over it buys a sync problem. | — |
| **MCP server management** | Project tooling the agent starts inside the sandbox, with credentials the project supplies. | — |
| **Behaviour validation contracts / monitoring agents** | Recorded from the prior art as a real idea. Nothing to monitor until the factory runs continuously. | The factory running unattended for long enough that drift is a real risk. |
| **Mode-collapse mitigation (generation wiping)** | Only matters for open-ended iterative work, which is not a phase here. | An autonomy workload that iterates towards a goal rather than completing a work item. |

## Pre-M0 questions — closed 2026-09-01

An adversarial review promoted six items from "open question" to "must answer before M0". Five are now
decided; the sixth needs a fact only the operator holds.

| # | Question | Answer | Where |
|---|---|---|---|
| 1 | Does Codex's sandbox initialize inside a container? | **Measured: NO.** Codex ships **bubblewrap**, and Docker's default seccomp refuses the user namespace it needs. (An earlier probe measured Landlock and said yes — wrong primitive.) Decision: keep default seccomp, run `--sandbox danger-full-access`, **the container is the boundary**. And Codex is confirmed to *work* in a container: it answered a prompt and completed a real agentic edit-and-commit on subscription auth. | [RUN-TOPOLOGY §1](./RUN-TOPOLOGY.md) |
| 1b | Where does the workspace live, across replicas and nodes? | **In the run pod, nowhere else** (ADR-039). The pod clones itself, checkpoints continuously to the branch, and is destroyed; the forge is the durable state. The bind-mounted-workspace design made the worker stateful and broke run recovery. | [RUN-TOPOLOGY §2–3](./RUN-TOPOLOGY.md) |
| 2 | Does one token serve both forge API and git push? | **Yes on all three forges** — GitHub App installation token, GitHub PAT, GitLab PAT with `write_repository`, Bitbucket API token. One credential per (machine account, provider); A separate push credential is **reserved by the design and declared in no type** (the name is in these documents and in zero Java files), so a forge that splits them later is an adapter change. Never the review bot's credential; injected per run; never URL-embedded. | [EXECUTION-LAYER §3.4](./EXECUTION-LAYER.md) |
| 3 | The protected-path matcher and refusal surface | **The JDK's `PathMatcher` with `glob:` syntax** — no new dialect, no dependency. (`PathGlobs` was named in a first draft and is the wrong tool: it maps a path *to* a group glob, it does not match one *against* a glob.) Match the changed-path set against base, **both sides of a rename**, **deletions included**; the CI floor matches **case-insensitively**. Refusal is `push_gate_refused`, naming every blocked path. | [AUTONOMY §5](./AUTONOMY.md) |
| 4 | The run charge row's shape | `review_id` → **`subject_id` + `subject_kind`** (`REVIEW`\|`RUN`); `kind` CHECK extended with `SPEC`, `PLAN`, `BUILD`, `FIX`; `CallRefs` gains `run:{runId}:{seq}` (the attempt already lives in the run id, so a second `{attempt}` segment would restate it). Ten existing reads updated in the same migration. A run id in a column named `review_id` was rejected outright. | [ARCHITECTURE §7](./ARCHITECTURE.md) |
| 5 | The run worker's channel semantics | **Its own topics** — `cs.run-commands` / `cs.run-control` / `cs.run-results` — because `ActionCommand` declares `reviewId()` as mandatory and a run has a `runId`; a run id behind a method named `reviewId()` is a name that lies. The worker **writes `run_claim` then acks** (that order — the reverse loses the command on a crash); concurrency is a bounded executor, not consumer parallelism. | [ARCHITECTURE §5.1](./ARCHITECTURE.md) |
| 6 | Subscription-decision provenance | **Closed.** The operator raised it with **OpenAI support** and was told the use is permitted; recorded 2026-09-01. The published terms leave it open, the vendor's support answer settles it for this deployment, and the ticket in the operator's support history is the artifact if it is challenged. | [ADR-031](../DECISIONS.md) |

## Design questions — closed 2026-09-01

All five carried from the first draft are now decided. Each is written here so the reason survives; a
reopened question needs new evidence, not a fresh opinion.

**1. The `spec` phase writes to the tracker, and not to the repository.** A comment on the work item,
plus the structured form on `work_item` for the pipeline's own use. Writing a spec file into the
repository would create a second source of truth against ADR-029, and — worse — a diff the reviewer
must then review, so every specification would cost a review round before any code existed. The
tracker is where the work lives and where the humans already are.

**2. `verify` fails a step, never a work item.** A failed step fails its step; the plan coordinator
spends its retry budget, and what happens after that is a gate decision, not an automatic verdict.
Letting one failed verification kill the work item would discard every completed step, which is the
mistake the plan-run child-retry model already avoids. `unverified` propagates upward as a fact the
gate sees, not as a failure that pre-empts it.

**3. Entitlements are a registry entry the operator sets** — see
[PACKAGING §6](./PACKAGING.md). Not a signed licence file, and the reasoning is worth keeping: a
signed file implies technical enforcement against the operator, needs key management and a revocation
story, and would be theatre on self-hosted software whose database the operator owns. The FSL text is
the enforcement; entitlements make the shape legible and the billing honest.

**4. `spec` and `plan` are single model calls through the existing `LlmProvider`. No sandbox, no
harness.** Both are context-light reasoning that edits no files, and the context they need — the
repository's rules, the symbol index, linked issues — already arrives through `ContextProvider`.
Spending a container and a tool loop on them buys nothing.

Two consequences worth stating. `spec` and `plan` are **metered** through the existing ledger even on
an unmetered Codex deployment, so a deployment always has some real cost signal. And only `build` and
`verify` need a harness at all, which means an operator can run the planning half of the factory
before ever configuring a sandbox.

**5. Licence provenance is a report at `verify`, not a gate at `deliver`** — for now, and the "for
now" is the honest part. A blocking gate needs a scanner with a false-positive rate nobody has
measured, and a gate that cries wolf gets disabled, which is worse than a report nobody promised. So:
`verify` runs a provenance report, the run records its harness and model so any finding is
attributable, and the report rides on the pull request where a human sees it. It becomes a gate when
there is evidence about its accuracy — the same evidence-before-enforcement ladder used everywhere
else here. OpenAI's own terms are why the step exists at all: *"Output generated by code generation
features of our Services, including OpenAI Codex, may be subject to third party licenses."*

## Still open

**Nothing.** All eleven questions carried into this design are closed — five by decision, five by
refusing the more elaborate option or choosing the smaller mechanism, and one (the Codex sandbox) by
measurement. The last, the subscription provenance, was closed by the operator asking OpenAI support.

What remains before M0 is not a question but work: the M0 implementation plan itself.

**The standing obligation is unchanged, and it is not a question.** Vendor terms for automated use
changed twice during 2026, and one of this design's positions rests on a support answer rather than a
published term. Every finding in [EXECUTION-LAYER §2](./EXECUTION-LAYER.md) carries its retrieval
date, and each is re-read before the arm it governs ships.
