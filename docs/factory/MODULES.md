# Software Factory — Module Reference

High-level description of every new module: what it does, how it is used, what it depends on, and
which licence it carries under [ADR-021](../DECISIONS.md).

**The invariant is unchanged: no Apache-2.0 module may depend on a service module.** Permissive flows
into restrictive, never the reverse. That is why, for example, the credential pool lives in the
worker and not in `spire-harness` — the same reason the LLM circuit breaker could not live inside
`spire-llm`.

---

## 1. New modules at a glance

| Module | Licence | Kind | Milestone |
|---|---|---|---|
| `spire-harness` | Apache-2.0 | SPI + normalized types | M0 |
| `spire-harness-codex` | Apache-2.0 | adapter | M0 |
| `spire-harness-pi` | Apache-2.0 | adapter | after M5 |
| `spire-harness-opencode` | Apache-2.0 | adapter | later |
| `spire-harness-claude-code` | Apache-2.0 | adapter, review runs only | harness reviews 3b |
| `spire-runtime` | Apache-2.0 | SPI + capabilities | M0 |
| `spire-runtime-docker` | Apache-2.0 | adapter | M0 |
| `spire-runtime-k8s` | Apache-2.0 | adapter, proxied read-only units (reviews, specifications, plans); sign-in pods | M5 slices 1-2, 5 |
| `spire-workspace` | Apache-2.0 | library | M0 |
| `spire-secrets` | Apache-2.0 | library | M1 (debt round) |
| `spire-agent-image` | Apache-2.0 | conformance checker (CLI) | M1 |
| **`spire-publisher`** | **FSL-1.1-ALv2** | **deployable (sidecar image)** | **M0** |
| `spire-worksource` | Apache-2.0 | SPI | M3 |
| `spire-worksource-github` | Apache-2.0 | adapter | M3 |
| `spire-worksource-gitlab` | Apache-2.0 | adapter | M3 |
| `spire-worksource-jira` | Apache-2.0 | adapter | M3 |
| **`spire-run-worker`** | **FSL-1.1-ALv2** | deployable | M0 |

Plus additions to existing modules: `spire-contract` (new events, commands and value types),
`spire-orchestrator` (decider, saga, gates, entitlements), `spire-gateway` (tracker webhooks),
`spire-arch` (extended neutrality check), `spire-ui` (four new screens).

---

## 2. `spire-harness` — the agent-execution SPI

**Purpose.** Define what it means to drive an agentic coding tool, without naming one.

**Owns.** `HarnessAdapter`, `HarnessType`, `HarnessCapabilities`, `HarnessInvocation`, the normalized
`RunEvent` hierarchy, `TerminalOutcome`, `UsageReport`, and `FailureCause`.

**Does not own.** Process spawning, sandboxes, credentials, retry, or cost. An adapter turns an
invocation into argv plus environment, and turns one line of the tool's output into one normalized
event. Everything else belongs to the runtime or the worker.

**Framework-free**, like `spire-contract` and `spire-diff`, and added to
`PureModulesAreFrameworkFreeTest` on arrival. The one permitted exception is the existing
`jackson-annotations` carve-out, and only if these types cross the Kafka wire.

**Why the normalized event type lives here and not in `spire-contract`:** most run events never reach
the domain log (ADR-034). Putting the high-volume vocabulary in the contract module would imply a
durability guarantee that tier does not have.

---

## 3. `spire-harness-codex` — the first arm

**Purpose.** Drive OpenAI Codex CLI (Apache-2.0) non-interactively.

**Shape.** `codex exec --json --sandbox danger-full-access --skip-git-repo-check -C <dir>`, producing
newline-delimited JSON events and an honest process exit code. Capabilities declared: streaming yes,
cancel yes, structured output yes, steer no, resume no.

**Two facts verified against the binary, not the documentation (2026-09-01):** `--ask-for-approval`
does **not** exist in 0.152.0, and the event stream is shaped
`{"type":"item.completed","item":{…}}` / `{"type":"error","message":…}` rather than the
`agent_reasoning` / `exec_command_begin` names the docs suggest. The sandbox mode is
`danger-full-access` because Codex's own sandbox is bubblewrap-based and cannot initialize under
Docker's default seccomp profile — see [RUN-TOPOLOGY.md](./RUN-TOPOLOGY.md) §1.

**Notable.** Codex reaches any OpenAI-compatible endpoint through `model_providers` with `base_url`
and `env_key`, so this arm is not model-locked. It also **ignores `model_provider` set in a
repository's own config**, which is the same defence as ADR-036 and means the adapter must supply
provider configuration from the operator side, never from the checkout.

---

## 4. `spire-harness-pi` — the second arm

**Purpose.** Drive `pi` (MIT), and thereby prove the seam.

**Shape.** `-p` for one-shot, `--mode json` for NDJSON events, and `--mode rpc` for a bidirectional
JSONL session over stdio — the only arm of the four that can carry **steer**. Capabilities: streaming
yes, cancel yes, steer yes, resume yes.

**Notable.** `pi` is not a model vendor; it points at whatever provider credential it is given, so it
uses the existing encrypted LLM provider registry and its runs are fully **metered**. Building this
arm second is what turns `spire-harness` from an assertion into a seam.

---

## 5. `spire-harness-opencode` (later), `spire-harness-claude-code` (review runs)

`opencode` (MIT) is shaped like `pi`: provider-agnostic, `opencode run` headless, with `opencode
serve` available where a plain-text stream is too weak to parse.

Claude Code carries **no open-source licence**, so it is installed into an image, never redistributed,
and is API-key only — Anthropic's Consumer Terms prohibit automated access except via an API key. See
[EXECUTION-LAYER.md](./EXECUTION-LAYER.md) for the quoted terms.

`spire-harness-claude-code` (harness reviews 3b) runs `claude -p --output-format stream-json` for review runs only.
Its adapter refuses, before any container exists, a run that is not behind the model proxy
(`credential_proxy_required`), a run that would load the repository's guidance (`harness_reviews_only`) and a
sign-in (`subscription_not_allowed`). Every run carries `--bare --safe-mode --strict-mcp-config
--disable-slash-commands --setting-sources user`, the most restrictive set measured to load nothing from the reviewed
branch (`CLAUDE.md`, `.claude/` settings, hooks, skills, `.mcp.json`) while the review still works. The agent holds
the placeholder `ANTHROPIC_API_KEY` and reaches only `spire-model:8080`; the model proxy injects the key as
`x-api-key` on `POST /v1/messages` and nothing else. A `result` line decides on its `is_error`, not its
`subtype`: an error result was measured with `"subtype":"success"`. Capabilities: streaming yes, cancel yes, steer
no, resume no, structured output no.

> NOT ALLOWED — kept for history only. Anthropic's terms forbid a third-party product to route requests
> through a Claude subscription or to hold claude.ai tokens:
> https://code.claude.com/docs/en/legal-and-compliance (read 2026-11-08). Claude Code pays with an API key.

---

## 6. `spire-runtime` — the placement SPI

**Purpose.** Define where a workload runs and how its lifecycle is controlled, without naming a
runtime.

**Owns.** `RunRuntime`, `RuntimeType`, `RuntimeCapabilities`, `RunSpec`, `RunHandle`, `Finalization`.

**The load-bearing detail:** `finalize` and `destroy` are separate operations. Salvage — commit,
push, usage extraction, artefact collection — happens in `finalize`; only then may `destroy` run.
Merging them is how completed work gets thrown away, and it was the second most common failure cause
in the observed prior art.

`discoverUnits()` exists because a control plane restart must be able to find sandboxes it no
longer remembers. Both arms can implement it; it simply has to be somebody's job.

---

## 7. `spire-runtime-docker` — the first placement arm

**Purpose.** One sibling container per run, over the Docker socket.

**Capabilities.** Resource limits yes, network policy coarse (deny by default plus an allowlist),
steering per-harness, archival yes, GC yes.

**Security note, stated rather than mitigated:** access to the Docker socket is root-equivalent on
the host. Rootless Docker or Podman narrows it; the Kubernetes arm removes it. This belongs in
`SECURITY.md`, not in a footnote.

---

## 8. `spire-runtime-k8s` — the second placement arm

**Purpose.** Run a review, a specification, a plan or a run that pushes at once (`/fix`) on Kubernetes: no socket, standard `NetworkPolicy`, real resource limits.
Delivered at M5 slice 1 (PR #461; ADR-052; topology in RUN-TOPOLOGY.md §6B.3). Rewritten 2026-11-29: the
arm no longer lands with `spire-harness-pi`, which moved to a later milestone.

**Shape.** A unit is **two pods** and an anchor, not one pod per run: a pod has one network namespace, and a
policy selects pods. `KubernetesRunRuntime implements RunRuntime` and not `PublicationRuntime`, so it never
holds a build. `refusalOf(LaneWork)` refuses a held build, and `UnitRefusals` refuses any unit whose publisher is
neither `spire-publish-none` nor `spire-publish`; both say `kubernetes_cannot_build`. A unit that pushes gets a third
pod after the agent's (`PublishStep`, `PublisherPod`), and `HandoffStore` (`DiskHandoff`: one claim per run) carries the
work between them. `HandoffStore` is the seam for another store.
It uses fabric8's client, reaches no harness (the module never depends on `spire-harness*`; `spire-arch` holds
it) and takes its images, namespace, seal and egress settings from `KubernetesRuntimeConfig`.

**Classes.** `UnitNames` (names and labels from the run id's digest), `UnitRefusals` (what the arm cannot give),
`UnitSecrets` (one Secret per container, plus the inputs), `UnitPolicies` (the per-unit policy pair), `ProxyPod`
and `UnitPod` (the pod builders, with the seal, fetch and fetch-closed init containers), `UnitStart` (the create
order and its waits), `PodLogs` and `Attachments` (log following that ends on close), `UnitSalvage` (outcome from
pod state and exit codes), `UnitTeardown` (cancel, destroy, discover), and `RegistryImageReader` (`describeImage`
over the registry's HTTPS API: bounded bodies, a credential sent only over HTTPS, none on a redirect).

**Slice 2 (PR #462).** `ProxyRecords` (the proxy pod's two logs, capped at the parsers' bound, through the parsers in
`spire-runtime`), `NodePlacement` (the node IP entry, the node canary, the control-plane preference),
`ClusterSelfCheck` (public; `ClusterNotFitException` carries a reason and a detail), `SelfCheckAccess`,
`SelfCheckManifests` (pure), `SelfCheckProbes` and `ContainerReport` (shared with the unit start). The run worker's
side: `KubernetesSealSettings`, `KubernetesSelfCheckSettings` and `KubernetesStartupCheck`. The publisher image gains
`spire-listen`. `CredentialRoute.modelCallPaths` (in `spire-harness`) tells the arm which 401s are a refused
credential.

**Capabilities.** Network policy yes, resource limits yes, native sidecar yes (Kubernetes 1.29 or later), steering
no, archival no, garbage collection no. `egressOf` and `modelProxyOf` read the proxy pod's logs (slice 2). `drainWindow()`
is 60 s and `unitHoldWindow()` covers create and the init deadline; `RunAckBudget` adds both to the review lane and
only the drain to the build lane, which this arm refuses before any unit exists. The fetch proxy closes itself the
start timeout plus the seal deadline plus the init timeout after its pod starts, so the clone keeps the whole init
timeout.

**Slice 5 (PR #467): the sign-in arm.** `KubernetesSignInRuntime` implements `SignInRuntime` for a Codex seat's
sign-in (RUN-TOPOLOGY.md §6B.4). Its classes: `SignInNames` (names and labels from the sign-in id's digest), `SignInPod`
(the pod and its policy, with the seal, the courier and the `signin` container), `SignInWatch` (waiting for start,
exit and gone, and reading the courier's one line) and `SignInFollower` (the log follower on a daemon thread, with
`TerminalText.strip`). The private keys are in the runtime's memory only. The module now depends on `spire-secrets` for
`SealedEnvelope`; `spire-publisher` gains `Courier` and `CourierMain` (the `spire-courier` script). The run worker's
`WorkerSignInRuntime` builds this arm for `SPIRE_RUN_RUNTIME=kubernetes` from the run arm's client and config.

---

## 9. `spire-workspace` — git, as a library

**Purpose.** Everything the run plane does with a repository that is not a network call to a forge:
clone or worktree at an explicit base commit, branch naming, commit detection, push, and the
"commits ahead" check that distinguishes real work from an empty run.

**Where it runs — not in the worker (ADR-039).** This library is linked into the **publisher image**
and runs inside the run pod. The worker holds no workspace and no git at all; that was the design
that made it stateful and broke run recovery.

**Why a module rather than a shell script in the image.** The gate's correctness lives in details a
script gets wrong: rename detection on both sides, deletions counting, case-insensitive matching for
the CI floor. Keeping it as tested Java means `./gradlew test` covers the security-critical part, and
one glob dialect serves the whole product.

**Depends on** a git-push credential handed to the publisher container; it never mints one itself.
**That brokering is DELIVERED** (M0): the FACTORY-role registration's token is packed per command,
unpacked into read and write slots, and used by `PublishRepo.push` against a real remote. Under
ADR-038 the credential belongs to the **dedicated machine account**, never the review bot. Still
missing is a read-scoped clone token — one token serves both legs today (`docs/UNVERIFIED.md` §E).

---

## 9b. `spire-secrets` — one credential scrubber, carrying nothing

Removes a run's credentials from text about to be stored or logged, in the three forms a credential
takes: the literal, percent-encoded inside a URL, and `base64(user:secret)` in a Basic header. The
worker's `RunFailed` details and every failure line the publisher writes both go through it.

**Why a module and not a class in an existing one.** The worker and the publisher shared no module
at all, and the obvious home — `spire-workspace`, which the publisher already depended on — turned
out to be the wrong one for a reason worth recording. That module exposes JGit as `api`, so
depending on it put `org.eclipse.jgit` on the run worker's compile and runtime classpath: the
process whose entire claim is that it runs **no git** (§11, ADR-039) suddenly carried a git library.
A source scan can refuse an import; it cannot refuse a capability that is merely present, so the
build guard added alongside was green while the invariant was gone.

So this module depends on the JDK and nothing else. That is what lets an FSL service and an Apache
library both consume it without either inheriting the other's world, and it is the same argument
`spire-http` was extracted under: one home for a guard, carried by nothing.

**Enforced.** `spire-arch`'s `RunWorkerRunsNoGitTest` fails the build if `spire-run-worker` takes
anything at all from `dev.codespire.workspace` — the allowlist is empty, and an entry there would be
a statement that whatever that module drags onto the classpath is acceptable in a process that must
hold no working copy.

**One behaviour worth knowing.** Every secret is scrubbed, whatever its length.

A floor once skipped anything under eight characters, on the reasoning that redacting a short string
turns every innocent occurrence of it into the marker and leaves an operator a failure detail they
cannot read. That reasoning about readability is right and the trade was wrong: it spent a security
property to buy a legibility one, at the instant the value IS a live credential. Gitea and Forgejo
issue six-character git-over-HTTP passwords, and one was reaching `factory_run.failure_detail`
verbatim.

`MIN_PLAUSIBLE_SECRET_LENGTH` survives only as the threshold for a warning that redacting a short
secret will also hide innocent text — one an operator can act on, where the old silence was not.
There is deliberately no refusal anywhere: "a credential must be eight characters" is a rule about
what an operator may configure, and it would block a working Gitea deployment.

## 9a. `spire-publisher` — the sidecar that gates and pushes

**Purpose.** A small Java program, packaged as its own image, that runs as a **sidecar beside the
agent** for the life of a run. It is the only thing in the pod holding a write credential.

**What it does, in a loop:**

1. Clone the branch from the forge into `/publish` — **its own, pristine copy**.
2. Watch `/handoff` (mounted **read-only**) for new bundle files.
3. `git fetch <bundle>` — objects and refs only.
4. `git diff --name-status -M <base> FETCH_HEAD` → the push gate.
5. Refuse and terminate, or push the branch.
6. Report each outcome as one JSON line on **stdout**, which the worker reads from the log stream.

**What it must never do**, and these are the security properties rather than style preferences:

- never mount or read `/workspace` — the agent's directory,
- never check out a working tree from agent data — fetch, diff, push, object-level only,
- never write to a shared volume,
- never read more than the configured bundle size cap.

**Why a separate image rather than logic in the agent image:** the agent image holds the model
credential and runs untrusted-influenced output; the publisher image holds the write token. Two
images, two credentials, no overlap.

**FSL-licensed**, like the other deployables — it is a running service, not a library.

---

## 10. `spire-worksource` and its arms — the tracker as a queue

**Purpose.** Read a tracker as a work queue and write back to it.

**Owns (M3 slices 5–6).** `WorkSource`, `WorkSourceType`, nested capability/fetch/write result
records, `WorkIssueRef`, `WorkIssueLocation`, `WorkTicket`, `WorkPage`, `LabelEvent`,
`CurrentLabel`, `LabelReconciler`, `WorkSourceIngress` and `WorkSourceSignal`. The SPI is
JDK-only and Apache-2.0; build purity checks reject framework imports. `WorkTicket` is transient
tracker content. Durable workflow events and the pure lifecycle/policy are in `spire-contract`.

**Ticket state.** Use `WorkTicket.state()` from a successful `Fetch.Found` for the requested
stable issue in the configured scope. `trackerStatus` keeps the tracker's original text for
display and provider-specific transition checks. GitHub maps `open` and GitLab maps `opened`
to `OPEN`. Both map `closed` to `CLOSED`. Jira reads `fields.status.statusCategory.key`,
mapping `done` to `CLOSED` and `new` or `indeterminate` to `OPEN`, regardless of the status name.
Missing or unrecognized state and legacy constructors give `UNKNOWN`. A failed read, a
mismatched identity or absence from a listing provides no evidence of closure.

For an existing item, `WorkTicketClosure.beforeRead` binds the source, policy revision, stable
ticket identity, item revision and generation before the tracker request. On a matching
`Fetch.Found` with state `CLOSED`, `reconcile` checks the binding under the authority and item
locks. Only `awaiting_input`, `waiting_approval`, `suspended`, `stopped`, `failed` and
`capability_unavailable` qualify. The closure check reads each distinct delivered pull request from
history outside the transaction. Conflicting URLs for one number block closure.
For individual and batched reads, `WorkDeliveryVerifier` requires a matching number and
URL and either explicit `MERGED` (even without a commit) or `CLOSED` with no commit.
Re-admission uses individual reads and only accepts the latter.

Discovery defers large histories so other tickets can advance. On recheck,
`WorkProposalBatch` charges one request per group of up to 50 deliveries through
`PullRequestSink.readEndedProposals` on GitHub, GitLab and Bitbucket Cloud. Each
group must match the requested numbers exactly. A pause or invalid result discards
the whole attempt. The next attempt reads the ticket again and starts batch
verification from the first group.
Histories too large for a fresh scan window remain unconfirmed.

Under the item lock, the recorded identities must still match the full history and
`WorkClosureSafety` checks the current generation's attempts, runs and effects, restart
closures, review activity and merge observations. Stop can leave an attempt marked
started after its worker has finished. The effect and run must establish that it has
settled. A stopped review can retain its observer attempt once the pull request is closed.

`TICKET_CLOSED_EXTERNALLY` records `completed` with reason `ticket_closed_externally`.
The event's `closureDeliveries` list records each number, URL and merged flag. Older
events replay with an empty list. These observations never establish a factory landing.
The detail view returns the current event's `closureDeliveries` alongside the newest
pull request. The dashboard uses the same detail query on reload and on change notices.
It shows the saved outcomes in the status box and Deliver summary. The pull request
card matches both number and URL before overriding a stale periodic read. Land identifies
external merges without another forge read.
The transaction releases the slot, supersedes open decisions and keeps the phase, attempts,
draft and preparation. It schedules no execution or ticket writes. Label and policy
observations leave the completion intact. This operation is separate from admission and land.

`spire-worksource-github`, `spire-worksource-gitlab` and `spire-worksource-jira` are Apache-2.0
reference arms. Each reuses its existing context client and API connection configuration; the
distinct `PinnedJsonWriter` shares pinned transport and authentication without granting writes
to the context interface. `WorkEffectMarker` binds comment recovery to one opaque effect identity.
Read-only `findComment` and `transitionApplied` inspect an uncertain outcome without resending it.

The orchestrator owns durable coordinate pages and the encrypted tracker outbox. Admission and
candidate removal commit together; scan progress survives process death inside a page. Tracker
effects claim `uncertain` before HTTP and re-read current policy before a pending write. Recovery
can confirm an outcome or retain uncertainty; absent evidence never authorizes another send.
Work-source settings select accounts, repositories and confirmed people and report capabilities.

**Candidate scans.** The list decides what is read (artyomsv/code-spire#638). GitHub, GitLab and Jira
state the label names of each listed ticket. The scanner reads a ticket itself only when a listed
label maps to a profile, when the list does not state its labels, or when the ticket has an item, so a
removed factory label is still seen. A ticket that no factory label ever reached gets no item. A
label that is refused, for its person or its missing applier, does: the item is where the operator
reads why. The scanner and signed deliveries still use two matching issue reads around the
paginated label audit for admission. List data alone cannot authorize work.

Incremental discovery includes closed tickets. GitHub uses `state=all` on every page with
`since` and keeps `state=open` for full discovery. It filters pull requests in both cases.
GitLab pairs `state=all` with `updated_after`. Jira filters by project and update time across
all status categories. Even when the last mapped label disappeared, a listed item gets the
same current ticket read as a signed notification. A closed ticket costs one ticket read
and skips the label audit, admission and recovery. The scanner checks closure before
checkpointing so proposal reads hold no checkpoint locks. A replay sees the new revision.

**A pass asks for changes** (`WorkScanPass`). `WorkSource.listedIssues(cursor, since)` lists the tickets that
changed since the last complete pass began, less ten minutes. The time moves only at the end of a pass
that read everything it had to: a crash, a failed read, a label audit that did not answer or a
ticket set aside after three failures leaves it where it was. Another policy, account or allowlist, a
person's "scan now" and six hours are each followed by a full pass. A "scan now" during a pass gets its own full pass
after it.

**Full passes check unlisted work.** Each page stages listed candidates once per source and stable
issue ID. Removing a candidate records that ID in `work_scan_seen` in the same transaction. The
next page skips those IDs, even after a restart. The last page, including an empty one, also stages
the remaining items stopped by a failed tracker read. A full pass adds every other unfinished item
except ignored and left-out items. Incremental passes skip that extra work. The last checkpoint
clears the IDs and ends the pass. Starting a new pass also clears any old IDs.

**A direct ticket 404 or 410 can leave the queue immediately.** The same client must successfully
list the source after that refusal. GitHub checks the registered repository ID because a different
repository could have taken its name. An empty list suffices. The original page and a check for
another ticket prove nothing. A 401, a 403 or a failure on another endpoint cannot authorize
this skip. Under the current source, policy and candidate checks, the scanner records the seen ID
and removes the candidate together. For listed and closure-only tickets the same checkpoint marks
the pass incomplete, holding the watermark and full pass time. Only an empty batch advances the
cursor. The scanner logs the source ID and status at DEBUG after commit and continues within the
usual limits. Title checks still run after the pass.

The refusal hides that ticket’s title and labels even if the probe lists it. A skip neither
admits work nor records a closure or reopening. If the second intake read fails, the first
read can update visibility and check timestamps. By itself it cannot reconcile workflow state
or replace the stored title and labels. Stopped items and pending closure checks remain eligible
on the next pass. This behavior still needs live verification.

**A refused source keeps its pending page.** On its first ticket refusal, each client checks the
source list once. This costs one extra request. The check ignores the returned rows
so they cannot restore the refused title. If the list also refuses access, or reopening the source
for pending work fails with an access refusal, the scan hides all source titles, reports
`scan_unavailable` and drops the client. It leaves the queue, failure counts, seen IDs and both
cursors intact, including for stopped items. The next scan opens a fresh client and resumes at
the same ticket when access returns.

If the list check times out, fails temporarily or is suppressed because the client already
checked another refusal, the scan reports `scan_unavailable` and retries the same ticket with
a fresh client. A missing check has the same effect. Each check sent costs one request even
if the observation times out during it. A suppressed check costs nothing. A late answer
cannot advance the queue. A rate limit on the ticket or the check goes through `WorkScanWaits`
with the tracker's retry time. The scan sends nothing while a rate or budget wait is active.
An ordinary ticket failure such as HTTP 503 still uses the existing retry allowance.

**Blocked closures get another read.** A matching closed ticket that cannot complete its
item leaves one request in `work_closure_recheck` per source, item and generation (V206).
The last page of an incremental pass adds these requests, even on an empty list. Listed
and recovery reads take precedence. A full pass covers the same tickets independently.
Each check reads the current ticket and repeats the eligibility and delivery checks.
An unavailable read or uncertain delivery leaves the request for another try.

An open read removes only the request token it saw before contacting the tracker.
Completion, retirement, exclusion and a new generation discard requests in the item
transaction. A paused candidate staged solely for that token skips the read if the
request has since changed or disappeared.

A closed ticket costs one ticket request. An open listed or recovery ticket costs two ticket
requests plus the label audit pages. The first read checks closure too. An unlisted ticket checked
only for closure costs one request even when open and cannot authorize admission. These costs
exclude the page list and project checks, recovery artifacts and a possible extra list request
after access loss. The same ticket reads check title access. A title round can move queued closure
checks forward when a long page spans budget windows. A rate limit preserves the candidate and
its tries. Three ordinary failures on a listed or closure-only ticket leave the pass incomplete.

For an open ticket, `WorkScanRecovery` reuses the scan's evidence after
the label receipt and candidate removal commit together. Only the candidate's own policy
events may intervene between the original revision and recovery. A newer stop waits for
a fresh read. An ordinary failure on an unlisted recovery ticket ends its turn for that pass
without holding the watermark. A confirmed 404 or 410 on that recovery ticket also allows the watermark
to advance because each pass adds unlisted stopped items again. A pass that ended normally then checks the titles of 3 tickets that it did not
return (`WorkTitleRecheck`), inside the same request budget. A round
that had no room, or whose pass is still open or failed, goes before a scan when a new window begins or the last round is five minutes ago. Outside the scan, a label audit that did not answer is a tracker that did
not answer: nothing is decided from it. An audit longer than one read takes is `label_audit_too_long` and is not read again.

**A scan waits** (`WorkScanWaits`) when its source has sent 95 requests in five minutes (94 for Jira; the budget is 100, and the rest is for the title checks), when the account's
REST count is under the low mark of the bell, and when a read is refused for a rate limit, a read of a stopped item's specification or plan included. The wait is
in the source's row, with the forge account it was measured for, and the scan goes on at the same page and ticket. Only the
scan waits; the work of the items does not. At most ten tickets are read per sweep (`WorkScanBatch`). One client serves one
listed page and its tickets: a new page builds a new one, which checks that the scope still names the same project.

**Items without a label** (`WorkIdleItems`). A full pass first leaves out (`work_item.left_out`) the items that an
older version made for unlabelled tickets: generation 1, only observations in the history, and no
gate, attempt, run, artifact, tracker write, person or refused label. They leave the lists and counts, keep their
history and page, and come back with the next decision about their ticket.

**Tracker activity.** `WorkActivityPoller` skips retired and completed items and removes idle
`not_eligible` items before selecting the 20 least recently polled items (never polled first,
then by ID for ties). A refused item stays in rotation if it holds a slot or its current
generation has an open gate, a started attempt, a live run, or a pending or successful
delivery. Review and land also stay in rotation because the delivered pull request can
still be open even when policy disables the next phase. The poller checks again before
building a client and when recording the poll time. Idle items keep their timestamps.
The database records the start of each continuous polling interval when the transaction commits.
Delivery claims and outcome updates lock the item row before the delivery row so a
human takeover can acquire both locks in the same order.
Policy observations preserve that start while a run or delivery remains outstanding.
Under the item lock, a response from an earlier interval cannot affect a new gate.
For intervals open during upgrade, the cutoff uses the pre-upgrade history and any
earlier start of a still-live run or delivery.
The upgrade briefly blocks writes to items, gates, attempts, deliveries and runs
while it backfills intervals and installs the change triggers.
Source and client support still determine whether comments are read. Label delivery
and candidate scans run independently of this batch.
See the [factory request comparison](REQUEST-BASELINE.md) for the caller trace,
regression checks and live account measurement procedure.

**Relationship to `spire-context-*`.** The context modules already hold credentials for Jira,
Confluence, GitHub Issues and GitLab Issues and already speak those APIs through the SSRF-guarded
`spire-http` client. The work-source arms reuse those clients. The difference is **rights, not
transport**: a context provider reads an issue as context; a work source also claims, comments and
transitions it. That distinction is what makes Knowledge and Build separate product packs.

**Capability flags matter here.** GitHub and GitLab expose issue audit, comments and state changes.
Jira Cloud exposes complete changelog reads and real workflow transition IDs. The Data Center arm
exposes polling and comments while attribution and recoverable transitions remain unavailable.
Jira uses polling; GitHub and GitLab also normalize authenticated issue webhooks. These are
implemented operation sets, not permission grants. Per-forge live gaps are in `docs/UNVERIFIED.md`.

---

## 11. `spire-run-worker` — the only deployable that opens a sandbox

**Purpose.** Consume run commands, drive a runtime and a harness, stream events, salvage, push, and
report an outcome.

**Owns.**

- The **credential pool** and its rotation state machine (see [EXECUTION-LAYER.md](./EXECUTION-LAYER.md)).
- The **idempotency claim** per `(run_id, slot)`, so a redelivered command never re-spends.
- The **orphan watchdog**.
- Credential injection and redaction.

**Does NOT own, since ADR-039:** any git operation, any workspace, any filesystem state. It creates
the run pod, streams two log channels (agent events, publisher outcomes), records charges, and emits
results. The clone, the gate and the push all happen inside the pod. That is what makes it
**stateless** — and therefore what makes a run recoverable by any replica rather than only by the one
that started it.
- Its own `runworker` schema — its own, not the review worker's `worker` schema — unreachable from
  the orchestrator's role at the database level, the same separation the existing worker already
  proves in the packaged end-to-end checks.

**Explicitly does not own.** Autonomy decisions, gates, budgets or entitlements. Those are read in
the orchestrator before dispatch. A worker that could decide policy is a worker whose compromise
grants policy.

**Consumes** `cs.run-commands` and `cs.run-control`; **produces** `cs.run-results` and
`cs.run-events`; dead-letters to `cs.dlq`. Its own topics, never the reviewer's — `ActionCommand`
declares `reviewId()` as mandatory and a run has a `runId`. Control rides a SEPARATE topic from
commands because a run holds one of the command channel's few slots for its whole duration, so a cancel
delivered there could be read only after the run it cancels had finished.

**FSL-licensed**, like the other three deployables.

---

## 12. Additions to existing modules

### `spire-contract` (Apache-2.0, framework-free)

**Implemented through M3 slice 7.** `WorkPolicy` selects the displayed profile by declared
precedence and bounds every mode and numeric cap by all eligible labels, admission and the current
ceiling. `WorkPolicyLimits` unions protected paths. `WorkItemLifecycle` is the pure phase decider;
`WorkItemEvent`, `WorkGate` and `WorkProgress` carry durable policy, approval and usage facts.

New sealed hierarchy members for the commands, results and domain events in
[ARCHITECTURE.md](./ARCHITECTURE.md) §6, plus value types shared across services: `AutonomyProfile`,
`GateMode`, `PhaseName`, `Entitlements`, `RefusalReason`, and the `ArchivedNotice`-style constant
slots for run claims.

**Contract-snapshot caveat.** The existing snapshot gate renders a nested record component as
`name: TypeName` and does not recurse, so nested wire types are invisible to it — a known tech-debt
entry that has already let two changes through. Every new *nested* type introduced here must be
reviewed by hand until that gate recurses.

### `spire-orchestrator` (FSL)

**Implemented through M3 slice 7.** `WorkItemTransitions` observes tracker evidence outside database
locks, then checks registry revisions and serializes each aggregate decision. Intake, resume,
phase results, dashboard answers and pending tracker writes use that policy boundary. The store
atomically appends encrypted history, query projections and Kafka outbox rows. Gate expiry also
releases reservations and cancels pending tracker effects. `WorkPhaseCapability` refuses execution
until a real executor is bound; slice 8 supplies the prepared artifact/build integration.

`WorkItemLifecycle` decider; `RunSaga` owning staleness and retry; gate open/resolve/expire; the
entitlement check placed **beside** `SpendGate` and the priceability check, so every reason a
dispatch was refused reads in one place.

### `spire-gateway` (FSL)

Tracker webhooks on the existing per-repository keyed registry edge, so a work source registers the
way a forge already does. No new secret-handling shape.

### `spire-arch` (Apache-2.0)

The neutrality scan extends to harness, runtime and work-source names, with the composition roots
allowlisted and reasoned exactly as the SCM ones are. Added in the same commit as the first seam.

### `spire-ui` (FSL)

Four new areas: **Work items** (list, detail, phase timeline), **Runs** (list, detail with lifecycle
strip, live event stream, budget panel, prompt), **Approvals** (open gates, expiring soon), and
**Factory settings** (profiles, label mapping, image allowlist, credential pool health).

**One rule from hard experience:** every new backend status must be added to the UI's status union,
its label map, its pipeline renderer and its chip filter in the same change. A status the union does
not know arrives as runtime JSON, renders through the default branch — which is the *success* branch
— and `tsc` has nothing to check. That has happened twice.
