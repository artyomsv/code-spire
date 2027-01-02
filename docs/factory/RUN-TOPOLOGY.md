# Software Factory — Run Topology

How a run is actually executed: what runs where, what data crosses which boundary, and what
guarantees each boundary provides. Decided 2026-09-01 after a measured spike against a real Codex
CLI; the evidence is in §1 and the decision is [ADR-039](../DECISIONS.md).

This document supersedes the bind-mounted-workspace sketch in the first draft of
[ARCHITECTURE.md](./ARCHITECTURE.md), which was wrong for the reasons in §2.

---

## 1. What the spike measured (2026-09-01)

Every line below is an observed result, not a documented claim. Environment: Docker 29.6.2, WSL2
kernel 6.18.33.2, `codex-cli 0.152.0`, image `node:22-bookworm-slim` + `ca-certificates git`.

### 1.1 Codex runs and works inside a container — confirmed

| Check | Result |
|---|---|
| Codex installs and runs in a container | ✅ `codex-cli 0.152.0` |
| Runs as **non-root** | ✅ `uid=1001(agent)` |
| TLS to the model API from inside | ✅ `HTTP 401` from `api.openai.com` — transport fine, key rejected |
| Reaches auth over its own transport | ✅ `401 Unauthorized … url: wss://…` — a real connection, rejected on the credential only |
| Answers a prompt (subscription auth) | ✅ `HELLO WORLD FROM A CONTAINER`, 3,871 tokens |
| Performs an agentic task end to end | ✅ see below |

The agentic run, verified by inspecting the repository rather than trusting the agent's own report:

```
prompt   "fix the spelling Helo to Hello and add type hints, then commit"

greet.py def greet(name: str) -> str:
             return "Hello " + name
commits  00440b1 fix greeting typo
changed  M  greet.py
author   spire-bot <bot@spire>
exit     0                                    (5,847 tokens)
```

**The commit author is the identity the workspace was configured with**, not one the agent chose.
Authorship is a property of the environment we build, which is what ADR-038 needs to be true.

### 1.2 Codex's own sandbox does NOT work in a container — confirmed

Codex ships **`bwrap` (bubblewrap)** in its vendor directory
(`…/codex-linux-x64/vendor/x86_64-unknown-linux-musl/codex-resources/bwrap`). Its Linux sandbox is
bubblewrap-based.

| Container configuration | `bwrap --unshare-all` |
|---|---|
| **default Docker** | ❌ `No permissions to create a new namespace` |
| `--security-opt seccomp=unconfined` | ✅ works |
| `seccomp=unconfined` + `--cap-add SYS_ADMIN` | ✅ works (SYS_ADMIN not required) |

An earlier probe measured **Landlock** (`landlock_create_ruleset` → ABI 7, available under default
seccomp) and concluded the inner sandbox would work. **That probe tested the wrong primitive.**
Landlock's availability is irrelevant because Codex does not use it as its boundary here.

**And Codex does not fail fast when its sandbox cannot work.** All three configurations started
normally and reached the network. The sandbox applies to *model-generated shell commands*, so a
broken inner sandbox surfaces mid-run — or not at all — rather than at launch.

### 1.3 Three CLI facts that contradict the documentation

- **`--ask-for-approval` does not exist** in 0.152.0. The real flags are `-s/--sandbox`
  (`read-only|workspace-write|danger-full-access`), `--approve-for-me`,
  `--dangerously-bypass-approvals-and-sandbox`, `-C/--cd`, `--add-dir`, `--json`,
  `--skip-git-repo-check`, `-o/--output-last-message`, `--output-schema`, `--ephemeral`,
  `--ignore-user-config`, `--oss`, `--local-provider`.
- **The NDJSON shape** is `{"type":"item.completed","item":{…}}` and `{"type":"error","message":…}` —
  not the `agent_reasoning` / `exec_command_begin` names taken from documentation.
- **`ca-certificates` is mandatory** in the agent image. Without it every TLS call fails
  `invalid peer certificate: UnknownIssuer`, and Codex retries silently rather than saying why.

### 1.4 The image needs the repository's toolchain

The agent's own words on the verified run: *"runtime testing wasn't possible because neither `python`
nor `python3` is installed."* An agent that cannot run the repository's tests has no back-pressure,
which is the counterweight the whole design rests on. This confirms the two-dimensional image
problem in [EXECUTION-LAYER §4.3](./EXECUTION-LAYER.md).

### 1.5 The decision that follows

**Keep Docker's default seccomp profile. Run Codex with `--sandbox danger-full-access`. The container
is the boundary.**

Enabling Codex's own sandbox costs the container's seccomp profile — weakening the **outer** boundary
to gain an **inner** one, which is a bad trade when the container already confines writes by mounting
only the workspace.

Leaving `--sandbox workspace-write` set where `bwrap` cannot run is the **worst** option, because
Codex does not fail at startup: the operator would believe in two boundaries, have one, and find out
only when a command ran.

`danger-full-access` means *Codex adds no boundary of its own* — not *there is no boundary*. The
container must therefore be genuinely restrictive: non-root, only the workspace writable, no Docker
socket, dropped capabilities.

---

## 2. Why the bind-mounted workspace was wrong

The first draft had the **worker** clone into its own filesystem and bind-mount it into the agent
container. That is wrong, and worse than it first appears.

| Consequence | Severity |
|---|---|
| The worker becomes **stateful** | design smell |
| Only the replica that started a run can finish it | **recovery bug** |
| A node reschedule mid-run loses the workspace entirely | **data loss** |
| Kubernetes needs RWX shared storage | cost, latency, a new failure domain |

The orphan watchdog specified in [ARCHITECTURE §7](./ARCHITECTURE.md) **cannot salvage a run whose
workspace lived on a dead node**. The design contained a recovery mechanism that its own storage
model defeated.

---

## 3. The topology

**The run environment clones itself, works, and is destroyed. The branch on the forge is the durable
state.**

```
┌─────────────────────────── ONE POD (one run) ────────────────────────────┐
│                                                                          │
│  [init]  fetch          git clone <branch> → /workspace   [READ token]   │
│                                                                          │
│  [main] agent                          [sidecar] publish                 │
│  ├ /workspace  rw                      ├ /publish   rw  (its own clone)  │
│  ├ /handoff    rw                      ├ /handoff   ro                   │
│  └ model credential                    └ WRITE token (machine account)   │
│         │                                       ▲                        │
│         └────────── bundle files ───────────────┘                        │
│                                                                          │
└──────────────────────────────────────────────────────────────────────────┘
        │ stdout: NDJSON events          │ stdout: {"pushed":…,"blocked":…}
        ▼                                ▼
                        spire-run-worker (stateless)
                                    │
                                    ▼
                              cs.run-events / cs.run-results
```

Note what each container **cannot** reach. The agent holds no write token. The publisher cannot see
`/workspace` — it is not mounted. They meet in exactly one place, `/handoff`, and only as files.

**The publisher is a sidecar, not a later step.** Continuous checkpointing (§5) requires it to run
*alongside* the agent. Kubernetes ≥ 1.29 expresses this natively: an initContainer with
`restartPolicy: Always` starts first, runs beside the main container, and terminates when the main
container exits. The agent is the **main** container; the publisher is the **sidecar** — the inverse
of how it reads on the page.

---

## 4. The handoff protocol

### 4.1 Agent side, after every commit

```bash
git bundle create /handoff/tmp  <base>..HEAD
mv /handoff/tmp /handoff/<n>.bundle
```

Two deliberate choices:

- **The `mv` is atomic**, so the publisher never observes a half-written bundle.
- **Always bundled from `base`**, never incrementally. It stays kilobytes, it is idempotent — the
  publisher may read it twice with no consequence — and it removes an entire class of
  "which range did I already ship" bookkeeping.

### 4.2 Publisher side

Working **only** inside its own clean clone, which it made from the forge at start:

```bash
git fetch /handoff/<n>.bundle                  # objects and refs only
git diff --name-status -M <base> FETCH_HEAD    # the gate's input
# gate → refuse, or:
git push origin FETCH_HEAD:refs/heads/<branch>
```

The publisher examines the per-ref status and both diagnostic channels in memory. Only a single
`REJECTED_OTHER_REASON` with `fatal error in commit_refs_rules` or an internal error mentioning `commit_refs_rules` can indicate a temporary
refusal. Evidence of branch movement, access restrictions or policy takes precedence. Missing or
unknown responses are conservative refusals. Transport failures and local path checks stay separate.
Only a safe category and reconciliation evidence leave the publisher on refusal. Success still reports the pushed ref and changed paths.

For review repairs only, the permitted publisher retries an internal refusal twice, after one second
and two seconds. These three seconds of waiting leave most of the minimum 30-second permit for startup,
cloning, gating and network calls. They share the original deadline. A pause that would reach expiry
is skipped along with its retry. Interruption ends retries. Rules, missing access, branch movement,
transport failures and local gate refusals get no retry.

The publisher gates the selected head once with the original merged base tip and both path floors.
Before each write it reads the destination and checks the permit again. The non-force Git update
requires the original reviewed head as its old object ID, even if a different head would allow a
fast-forward. The intended commit already on the branch counts as delivery. A missing or moved
branch blocks the write. The publisher also reads after the final uncertain write, including when
time runs out. Only the original head confirms an unchanged branch.

If the read fails, the worker keeps the publishing claim. Recovery observes the original writer's
log and can launch a separate branch read with no permitted head or validity window. This uses the
existing forge credential and never runs the build or restarts the write budget. Delivery can still
accept success after the permit expires. The observer uses the configured publisher image and
needs no build mounts. Both runtimes check that the writer has ended or is absent before probing.
For a missing writer or an unread Kubernetes publisher log (`PUBLICATION_UNKNOWN`), recovery waits
for permit expiry before probing. If the original head is still present, the failure identifies the
unpublished attempt and records that nothing was pushed. An inconclusive read leaves the claim pending.
Each worker rotates through eligible publications and ready cancellations in pages of 20 by run ID.
A restart resets the cursor. Observation leaves the timestamps used to detect silent hosts intact.

After a forge refusal, the publisher reports `unchanged=true` only after reading the original
head back. A worker that sees an older report without that evidence must reconcile it. A confirmed
internal refusal spends the permit and parks the build in one database update. The worker retains the
encrypted execution, unit, ready result and permit, including the destination, checkpoint,
reviewed head, gate inputs and measured usage. No recovery sweep can claim this row for a push.

The worker checks storage before sending the parked result and checks again at minute intervals.
Docker can recover a stored build without local containers. Kubernetes requires the anchor
bound to the original build even when the store holds the checkpoint. It keeps the spent permit
mark while dropping the finished publisher pod and credentials.
A crash before cleanup leaves the check due. A crash before acknowledgement repeats the notification.
Loss of storage withdraws availability. Revocation after parking queues removal durably, while
a publisher with an uncertain write keeps its claim until observation settles the write.

**Push again.** An explicit administrator request gives the existing run a new delivery ID,
current credentials and a fresh permit window. The delivery sweep sends the stored command.
Broker acknowledgement alone leaves dispatch pending. The coordinator repeats the exact command
until the worker acknowledges its committed claim or reports an outcome. After expiry a replay
can only settle a never-claimed attempt under the build lock. The worker checks the database clock,
binding and predecessor and stores the terminal result before releasing the build. The worker compares its
predecessor to the parked permit under the build lock, checks retained storage and excludes
revoked, expired and competing claims. Only the winning attempt can park or finish publication.

When a worker returns a permit before any push, cleanup clears the publisher ID on the ready
row. The encrypted permit stays so the worker can check the delivery, predecessor and branch
lease before it claims a renewed permit or records its expiry.

Docker names the writer by delivery ID. Kubernetes replaces the previous permit annotation
only after the old writer pod is gone and the anchor still names that attempt. The publisher
checks the exact bundle again against both the build and current path restrictions, retaining
the original branch, head lease and merged base evidence. It reconciles before writing and
uses the same bounded retry and read-only recovery rules as the original publication.

**Recheck.** The item revision serializes Recheck with Push again and Stop. A delivery
still awaiting reconciliation keeps its claim even after expiry. Once the worker has parked
the run, Recheck can retire the spent opportunity and queue a hold for that exact build in
the same transaction as the new review attempt. A replay of the spent permit cannot claim
the parked run. Any new repair gets a separate run and its own publication checks.

**Legacy publication evidence.** In 0.3.6 a held publisher could return a per-ref refusal
inside a failed worker result. Recheck compares the original request, dispatch, verified
checkpoint, delivery refusal and stopped hand-off with the batch, failed run, encrypted
result and spent permit. Both stored diagnostics must name the expected destination and match one of the two rules-service errors above. The run detail shows a safe refusal message. The reader
never resends that permit or attempts to recover a workspace.

The factory reads the branch before locking, then checks the observed item and revision
under lock. A different, missing or unreadable head prevents replacement even if the old
publisher reported a refusal. Neither permit expiry nor workspace removal proves delivery
failed. A conflicting success record or outstanding claim keeps the head protected.

### 4.3 Why this is safe, one line each

| Property | Why it holds |
|---|---|
| Publisher cannot read `/workspace` | not mounted — no hooks, no `.git/config`, nothing of the agent's |
| A bundle carries **objects and refs only** | there is nothing in it to execute; a bundle has no config and no hooks |
| Publisher **never checks out a working tree** | it fetches, diffs trees, pushes — agent data never becomes files on disk |
| `/handoff` is **read-only** to the publisher | it writes nothing to any shared volume |
| Agent holds **no write token** | it physically cannot push, gate or no gate |

The escape this closes is real and well-trodden: git **executes scripts it finds inside a repository**
— `.git/hooks/*`, and config keys such as `core.fsmonitor`, `diff.external`, `filter.*.clean` and
`uploadpack.packObjectsHook`. Anything running `git` with a token inside the agent's folder can be
made to run the agent's code. Defending that by enumerating dangerous keys is a blocklist, and git
has been adding entries to that list for a decade.

> **The rule, stated once:** never run git-with-a-token inside a directory the agent could write to.
> It is not about which pod. It is about which **directory**.

### 4.4 Handoff files and the four publisher commands (M4)

Two files travel beside the bundles. The harness writes `$SPIRE_ARTIFACT` (a specification or plan) and
`$SPIRE_STEP_SUMMARY` (a plan step's decisions, JSON) in its scratch directory; after the final
checkpoint and before `DONE` the entrypoint copies each to `/handoff/artifact.md` and
`/handoff/step-summary.json` (the summary also before each bundle, for a publisher that refuses one), as content and never as a link ([AGENT-IMAGE-CONTRACT.md](./AGENT-IMAGE-CONTRACT.md),
clause `handoff-files`). The publisher reads them as regular files only, without following a link, capped at
32 KiB and 8 KiB, and as UTF-8 only, and reports them as outcome lines (`artifact`, `step_summary`, or
`handoff_file_refused` naming why). It never fails a run over them; the run worker decides.

The publisher image has four sidecar commands, chosen by the run unit and never by anything in the handoff:

| Command | Mode | Pushes | Credential |
|---|---|---|---|
| `spire-publish` | `AUTOMATIC` | every checkpoint, continuously | write |
| `spire-publish-held` | `HELD` | nothing; reports each checkpoint and the step summary | write (clones the base) |
| `spire-publish-permitted` | `PERMITTED` | the one permitted head | write |
| `spire-publish-none` | `READ_ONLY` | nothing, ever; no clone | **none** |

`spire-publish-none` serves specification and plan runs. It waits for `DONE`, reports the artifact and
summary, and counts the bundles by name without reading them: a run that committed anyway is reported
as `repository_changed`, a warning, and its change is discarded with the unit. Holding no credential
is the guard, not the code path: with no secret in its environment it cannot push even if its code
were wrong.

### 4.5 A plan's steps on one chain (M4 slice 3, A2)

Each plan step is its own held run on its own `spire/work-<attempt>` branch name; nothing reaches the forge before
deliver. Step k+1 starts from step k's checkpoint (`fromCheckpoint`), and because the entrypoint bundles `$BASE..HEAD`,
every checkpoint-started run's handoff carries the whole chain. When step k+1 is ready the run worker retires and removes
step k's unit, as it does for any retried build. Deliver publishes through the newest step run that holds a bundle.

Only a run started from the base may be reported empty. A checkpoint-started run that wrote no bundle (an image that
skipped it, a failed `git bundle create`) holds nothing: the held publisher reports no checkpoint, the run fails as
`PUBLISHER_FAILED "no observed checkpoint"`, and step k's unit, the only copy of the chain, is kept for the verify gate.
An empty ready never retires the run it started from, and the orchestrator refuses one that names a start.

A later step's start is required (`checkpointRequired`): there is **no base fallback**. When the unit it names is gone
the worker fails the step as `CHECKPOINT_MISSING` without launching anything, and the orchestrator opens the verify gate.
The held publisher is told the start as `SPIRE_START_HEAD` and refuses a checkpoint that does not descend from it
(`START_NOT_DESCENDED`, no checkpoint line). Step 1, or a step after only empty steps that started from the base, starts
from the base, and its retry keeps today's fallback, since the base is its own start.

A step that commits nothing completes as empty (§6.7). From the base the agent writes no bundle at all; a plan step's
held publisher alone is given `SPIRE_EMPTY_ALLOWED=1` and then reports `checkpoint ... empty: true` at the base after
`DONE`. That unit holds nothing to start from or publish, so the run worker retires it and releases its workspace once
the ready is stored. From a checkpoint the agent still bundles its start, so the publisher reports an ordinary
checkpoint and the orchestrator sees the step's start head; that unit holds the chain and the next step starts from it.

---

## 5. Continuous checkpointing

**The run does not accumulate hours of unprotected work.**

A single handoff at the end means a pod lost at hour three loses everything — which is precisely the
second most common failure in the field data this design learned from (*dropped commit*, 8 of 44).

So the agent commits as it goes and every commit is gated and pushed within seconds:

```
agent commits  →  bundle appears  →  publisher gates  →  push  →  the forge holds it
```

Two layers make the commits happen, because relying on a model to remember is not a mechanism:

1. **The prompt** instructs the agent to commit after each logical step, and to write one line
   describing what it changed to the file named by `SPIRE_SUMMARY`. `RunUnitBuilder` appends this to
   every pushing run's prompt — a fix run's and a build run's alike, whatever the harness's delivery.
   A specification or plan run is never told to commit: its prompt ends instead with the instruction that
   the repository is read-only and the result goes to `$SPIRE_ARTIFACT` (`AgentPrompts`).
2. **An autosave loop in the agent container** commits anything dirty every N minutes. This is safe
   precisely because it runs in the container that holds **no token**. The FINAL autosave uses the
   summary as its commit message; a mid-run one cannot, because nothing has been summarised yet.

> **Layer 1 did not exist until 2026-09-11, and this section claimed it did.** No prompt anywhere
> told an agent to commit, so the autosave was the only writer and every branch the factory had ever
> pushed carried its constant message — `autosave: work in progress` — on work a human was asked to
> review. The mechanism half is what makes the instruction half safe to rely on: an agent that
> forgets still leaves a sentence behind instead of a constant.

### What this buys

- **Crash loss is minutes, not hours.** A new pod clones the branch and continues.
- **The gate becomes fail-fast.** The first commit touching a protected path trips it at minute four
  instead of minute 180 — you stop early and stop cheap.
- **Progress is observable.** The branch moves while the run is alive; no commits for a long stretch
  is a signal. A review can begin before the run ends.

### When the gate trips mid-run

**Terminate the run.** The branch keeps the safe prefix, and the operator sees exactly which commit
tripped it. The alternative — keep running but stop pushing — silently diverges the pod from the
branch, and everything after that point is lost anyway.

### Resuming

A resumed run clones the **branch**, not the base commit, and its prompt says so. What it needs
beyond the code is the *why*, which the code does not carry — that is the step summary (FR-F31).

---

## 6. The gate

### 6.1 How a CI change is identified

One git command and a glob match. Real output, from a repository where an agent modified one workflow,
added another, renamed a third **into** a protected directory, and did some ordinary work:

```
M     .github/workflows/ci.yml
R100  scripts/deploy.yml    .github/workflows/x.yml
A     .gitlab-ci.yml
M     src/Foo.java
```

Three details decide whether this works:

- **`-M` (rename detection).** Without it that third line is an unrelated add plus delete, and a file
  walking into a protected directory is easy to miss. Only the *transition* between two commits shows
  it — which is why this is a diff problem and not a "look at the files" problem.
- **Deletions count.** Removing a CI file changes what CI does as much as editing one.
- **Case-insensitive for the CI floor.** `.GitHub/workflows/` is a different path to git and the same
  file to Windows and macOS, and the forge will run it.

### 6.2 Why the guard cannot be a git hook

| Problem | Detail |
|---|---|
| The agent can delete it | `.git/hooks/pre-push` is a file in the directory the agent writes to |
| One flag skips it | `git push --no-verify` |
| Hooks are not cloned | someone must install it — into the untrusted directory |
| Wrong side of the boundary | a client-side hook asks the pusher to check itself |

A hook may be a convenience. It can never be the control.

### 6.3 The legitimate server-side version

Forge-enforced push rules are the strongest possible place for this check, because nothing in the pod
can touch them: **GitHub push rulesets** (block pushes by file path), **GitLab push rules** (Premium),
and real `pre-receive` hooks on self-hosted GitLab, Bitbucket and Gitea.

They cannot be the primary control — they are the customer's repository settings, they differ per
forge, and some are paywalled — but they are the right **second layer** and the operator
documentation should recommend them.

### 6.4 Why the location of the push is NOT the control

Stated plainly because an earlier draft of this design confused the two:

- **What protects the repository is the gate.** Check the changed paths, refuse if any is protected.
  This works wherever the push happens.
- **The location matters for exactly one thing:** whether the agent can tamper with the gate or reach
  the token. And the relevant unit is the **directory**, not the pod.

Moving the push from one container to another solves nothing by itself.

---

## 6A. The verify unit (M4)

Verify (ADR-046) checks a held build without touching it. Against the kept unit, the run worker
starts:

1. **prepare**, in the publisher image (`spire-verify-prepare`). It clones the base, removes the
   remote, imports the agent's handoff bundles newest first, through the same no-follow copy as the
   publisher, until the gated head resolves, and resets a new volume to exactly that commit. It runs
   nothing the agent wrote.
2. **one check per command**, in the build's agent image, or in an image of its own when the check has tools ("The image of a check", below):
   - `/bin/sh -c <command>` with the entrypoint overridden;
   - only the new volume mounted at `/workspace`;
   - no handoff, no credential, the agent's CPU, memory and `/tmp` limits.

   The first non-zero exit stops the rest.

Every verify resource carries the run id, the hold label, role `verify` and the attempt id. A
hold or a cancel stops it with the build, `destroyHeld` removes it, and discovery never takes a
verify container for the unit. Each check's output is kept as its last 200 lines, each clipped to
2000 characters, at most 64 KiB. The result rides `cs.run-verifications`.

## 6B. The review lane (harness reviews, ADR-050)

A review that runs on a harness is a factory run of kind `REVIEW`, `RECONCILE` or `FOLLOWUP`, and it never
waits behind a build. The run worker reads two command topics:

| Lane | Topic | Group | Concurrency |
|---|---|---|---|
| build | `cs.run-commands` | `spire-run-worker` | `SPIRE_RUN_BUILD_CONCURRENCY` (default 1), its own pool |
| review | `cs.review-runs` | `spire-run-worker-reviews` | `SPIRE_RUN_REVIEW_CONCURRENCY` (default 2), its own pool |

On the build lane a specification, a plan, a build, a `/fix` and a check each take one slot until they end. A cancel, a
hold and a publish permit ride `cs.run-control` and never wait for a slot. A permit runs on a thread of its own, so permits that wait leave the channel's threads to the cancels; its record is acked at its end. At most 20 permits ask the runtime and the database at once (`PermitTurns`); none of them counts while it waits or while its publisher works. The worker's start logs both numbers.

**After a single-node broker restart**, continue to restart the orchestrator and run worker
using the usual drain procedure until recovery is verified for your configuration.
Only omit those restarts in the isolated [per-channel acceptance test](KAFKA-RESTART-ACCEPTANCE.md).
Record each attempt on the [evidence sheet](KAFKA-RESTART-EVIDENCE.md).
Active consumers in those services and the review worker sample every five seconds.
After ten seconds without progress and confirmation of a readable record, the log message
`Kafka channel … refreshed … stationary fetch positions` identifies a retry at the same position.
Check the next handler receipt. A stable group or green health check cannot confirm it.
An idle channel at the end needs no retry. A drain leaves new work closed and keeps control active.
Do not reset offsets. A retry can still miss the default 30-second publication permit.

During drain the [Kafka unread backlog check](KAFKA-RESTART-BASELINE.md#unread-backlog-on-the-orchestrator-and-both-workers)
drops `run-commands-in` (when enabled), `review-runs-in` and `harness-sign-in-commands-in`
as each leaves. No retry reopens them. It still watches `run-control-in`, `build-stores-in`
and `harness-image-commands-in`. After one minute of confirmed unread work on an active
partition, `/q/health/live` and `/q/health` return DOWN with the channel, partition and elapsed
seconds. Delivery clears the entry. Paused partitions and records still awaiting acknowledgement
or commit are excluded. The usual acknowledgement limits and readiness checks still apply.

**Before the worker stops,** it can drain (artyomsv/code-spire#678): `spire-drain <seconds>` in its container. The worker then
refuses each new command before the claim and without an ack, reports 0 slots, and leaves the groups of both lanes and of the seat sign-in, so the broker
gives those commands to the next worker. Runs, checks and sign-ins end in their own time. `cs.run-control` stays open: a cancel, a hold and a permit work as before.
Only the cancel of a sign-in waits for the next worker, because it comes on the topic that starts one.
After the worker has said that it is drained, it takes no permit and takes over no publication. The same holds in a stop. It gives a living worker four seconds to claim the permit (longer in a drain after an earlier permit of the delivery came back as `publisher_not_ready`; only such a return makes the wait longer), then it declines it, and the orchestrator sends another (`PermitHandBack`).
The drain ends when nothing is in hand (`WorkInHand`), or early when the lease heartbeat is past its limit. The worker makes `/tmp/spire-drain` at its start for its own user alone, and uses no link and no directory of
another user. Each call of the script has a directory of its own in there for its question and its answer (`DrainRequests`), so a call that comes later is judged again. A channel that the worker left does not count in its
liveness. The operator runs the drain on Docker. On
Kubernetes the pod's `preStop` hook runs it, so a deploy waits for the old worker's runs while the new worker takes new work. The chart gives it
`runWorker.drainSeconds` (6000), the worker refuses to start when that is shorter than its longest run (`DrainTime`), and 0 switches it off.

What a worker can still owe when a run is over, and whether the drain waits for it:

| Owed | The drain | When the stop comes first |
|---|---|---|
| the result of a build, a plan step, a land fix or a review fix | waits (`UnsentAnswers`) | stored: the next worker sends it |
| the result of a `/fix`, a manual run, a draft, a review or a reply | waits (`OwedResults`) | in memory only: lost, and the log names the run |
| the result of a check, or a check of this worker that has no result yet | waits (`UnsentChecks`) | stored: the next worker sends it, or ends the check |
| a publication whose end is not known, or not sent | waits (`UnsentAnswers`) | stored: the next worker settles it |
| a permit that goes back | waits until that is reported (`DeclinedPermits`) | the permit ends by its time |
| a background publisher image fetch (`PublisherPulls`) | waits while the fetch runs (`WorkInHand`) | an interrupted fetch fails, and a missing result times out at the original eleven-minute deadline |
| the upload of a build to the store | waits, it is part of the build | the build is ended as any cut build |
| the result of a seat sign-in | waits for the sign-in and one more try to send | the orchestrator ends a silent sign-in; sign in again |
| the answer of a cancel or a hold | waits for the run it stops | stored in the claim or the row |
| the release of kept work, its disk, its object in the store, and what a dead worker left | does not wait | rows: any worker does it later |

When the broker does not take an answer, that pass ends. In `OwedResults` this answer then goes to the end of the line, and stored answers come in a random order in each pass. So one that is always refused, too large for example, holds no other back. It keeps the drain open
until the time given to `spire-drain` is over. The script then ends with 1. On Docker the operator decides what comes next. On Kubernetes the stop follows at once. A stop names what is left in the log.
Only a result that can never be sent as it is, too large for example, is replaced by the short `RESULT_UNPUBLISHABLE`. After any other failure the full result is kept.

**A command that waited while no worker took it** is read by the next one, also when the group never saved a place. The worker does not begin a check past its end,
its own limit plus 15 minutes after the claim, because the orchestrator has reported it by then (`VerifyWork.expiresAt`, one moment for both). The cancel of a run on this lane is stored in `run_cancel` and sent again
until the run ends, for one day at most, because a worker reads `cs.run-control` only from its own start on (`RunCancels`).

**When the worker stops,** it first claims nothing more, then ends and reports the sign-ins and the read-only runs (both within
one `SPIRE_RUN_SHUTDOWN_BUDGET`, default 45 s), then waits 5 s for the threads of both pools and interrupts them. A build, a
`/fix` or a check that is interrupted is left as a killed process would leave it: its row, its lease and its unit stay,
and it reports nothing. The next worker reports a check on its first recovery sweep, and a build or a `/fix` when its
lease is old. One case is different: a `/fix` whose result is decided is waited for like a finished review, because its
unit is removed next and nothing else names the run. The worker refuses to start when the budget and that wait do not
fit in the 90 s before the kill, with 30 s kept for the close of the Kafka clients: with the shipped pool settings the budget must be below 52.5 seconds, and below 49.5 with a drain.

The review lane takes the same `execute` and `cancel` claims as the build lane, so a redelivered command
starts no second unit and a cancel that arrives before the start stops it ever starting. It reads from `earliest`,
so a command sent before the group's first assignment, or onto a new partition, is still run; the claims make that
replay safe. Its ack budget follows
the build lane's rule (wall clock + drain + 300 s, or the longest run of the lane when that is more; one record per poll). The concurrency is **per instance**: with
replicas the total multiplies, and `cs.review-runs` needs at least as many partitions as replicas for the extra
instances to receive any. The run worker raises `cs.run-commands` and `cs.review-runs` to `SPIRE_RUN_TOPIC_PARTITIONS` before its
channels start (`RunTopics`; 1 by default, which asks the broker nothing; 12 from the chart). It never lowers a number. A broker
that refuses gets one warning in the log with the commands for a person, and the worker starts. After a cause that can pass, a broker that is away for example, it
tries again each minute, but not in a drain.

**Which worker gets a build** (artyomsv/code-spire#679). A worker says which partitions of `cs.run-commands` it reads and which runs hold its build slots
(`RunWorkerStatus`). `SlotCount` has the rule for whose slot a command takes:

| A command that is open in the database | Counts against |
|---|---|
| listed by a worker at work (seen in the last 90 s, not stopped), and not a finished build | that worker only, with no limit of time |
| still in the last list of a worker that stopped or went silent, or whose partitions all went to workers seen later (it was killed), also when it left the list of another worker later | the total, until its row closes or the hold limit passes. When another host takes builds and that worker's host is known: a worker that gives slots on its host, else nobody |
| a finished build whose item did not go on yet, also when a worker still lists it | the total, for at most 2 minutes from the moment its result was stored. When only some hosts can read the build: the worker there with the most free slots, for the same time |
| never listed, and a worker at work reads the partition it was sent to | that worker, also when another one was chosen: a run until the hold limit passes, a check until its deadline ends it |
| never listed, and sent by key or to a partition that no worker at work reads | the total, with the same two ends |
| gone from the list of its worker for less than 2 minutes | the total: its result is on the way, and its check comes next |
| gone from the list for longer | nothing |

**Several run workers** (artyomsv/code-spire#679; two of them live-proven 2026-12-25 on local kind, SEVERAL-WORKERS-ACCEPTANCE.md). The chart runs `runWorker.replicas` of them, at most one for each of the 12 partitions. Each has all the slots, and the quota must hold them twice for every one
(once for a single worker without a drain). What a dead one leaves is ended by any other of its arm in `WorkRunWorker.recover` (`UnfinishedWork`): first its builds, whose results are sent at once, then its publications. A publisher that may have
pushed is only read, never made a second time.

**On which host a build can be read** (artyomsv/code-spire#680; live-proven with two Docker hosts on one PC, SEVERAL-DOCKER-HOSTS-ACCEPTANCE.md; the set-up is deploy/README.md, "A second Docker host"). The result of a build names the place (`HeldIn.host`, `HostPlace`): one host, or each host of an arm when a build store has it. A check goes to a worker
that can read its build. So does a next step or a retry (`WorkStarts` finds the build that it starts from; the claim asks again). A land fix, a review fix, a first build and a draft go to any host. A row with no free slot on its hosts
waits, and the rows behind it go on (`NoRoomOnItsHost`). `WorkHostWait` ends the wait for a host that takes no work for `SPIRE_FACTORY_HOST_WAIT` (60 minutes) while another one does. A permit goes out only while a worker that can read the build is at work
(`WorkDeliveryHosts`). `HeldPlaces` corrects what the orchestrator knows: the host of the disk names itself, or the whole arm when a store has the build too and no other host gave a permit back for want of it, and after the disk was dropped each worker of the arm names the arm. While another host takes builds too, such a command never goes by its key.

A command can still reach a wrong host, after a rebalance for example. `HeldElsewhere` then answers `RunWorkHeldElsewhere` before the worker lists, claims or starts anything, and `WorkMisplaced` corrects the
place of the build and puts the work back in the line. It does so only for the send that the answer names (`dispatchedAt` of a build, `expiresAt` of a check), and it keeps a place only when no later look is known (`placeOrder`). A Docker host takes the work of another one when the build store has the whole build, or when the disk was dropped and the store is all that is left.

A worker lists a command before its claim, so a second worker that gets it again and refuses it lists it for a moment too. That is why the list of the dead worker is
stronger.

The claim chooses the worker with the most room, writes the partition and the worker (`dispatched_partition`, `dispatched_to`) in its own transaction, and the record goes to that partition. Before
the claim the orchestrator asks the broker, for 2 seconds at most, how many partitions the topic has (`WorkTopic`); one that is gone is never chosen. A partition belongs to the worker that was seen last of those that name it, because the broker gives the partitions of a dead worker
away after about 45 s and its last status counts for 90 s. When no worker names a partition that is there, the record goes to one of the topic's partitions by its id and no worker is stored. When the broker gave no answer, it goes by its key. A `/fix` and a manual run never wait: they
take the free worker, or the least loaded one (`RunPlacement`). It tries the claims' lock five times in 200 ms, so it sees where the last one went, and then chooses without it. A review still goes by its key.

The unit is the read-only topology of §4.4: init clones the pull request with the REVIEWER account's token, the
agent never holds it, and the publisher runs `spire-publish-none` with no write credential. Init clones shallow
(`SPIRE_CLONE_DEPTH`, from the run worker's `SPIRE_RUN_REVIEW_CLONE_DEPTH`, default 100; 0 clones everything): only
the head and the target branch, deepened x4 until the merge base and every commit above it on both sides are whole,
and past 1600 every branch whole (`ShallowReviewClone`). A full clone of a large repository took 56 to 59 s of a 75 s
start (homelab, 2026-12-15). History below the merge base is absent, so an agent's own `git log` or `git blame`
stops there; a prior head that is not above the merge base reads as missing and the prompt falls back to the whole
pull request. Builds, land fixes and forks always clone everything (a fork's pull ref is fetched with JGit's object check, which a
shallow fetch fails). Since step 5 the
execution's `protectedBranch` is the pull request's target branch, and init receives it as `SPIRE_FETCH_BRANCH`, as a
land fix's init does: it keeps that branch as `refs/spire-base/<target>`, so the agent, which has no remote, can diff
the change against it and read the repository's rules from it rather than from the change. The agent and the publisher
are both told the review's artifact cap (`SPIRE_ARTIFACT_MAX_BYTES=262144`; a draft keeps 32 KiB), so the agent image
does not cut a review's answer at its own 32 KiB. The publisher writes the artifact as
ordered parts on separate outcome lines, each small enough that its JSON-escaped line stays under the 64 KiB line
cap. The worker reassembles them and refuses a gap or a duplicate; a total over the cap comes back as an over-cap
answer with no text, which is charged, never a lost run.

Since step 6 a review unit also has an `inputs` volume: the files the review worker prepared (`context.md` and, on a
re-review, `prior-findings.md`; a reply run, since step 7, gets `thread.md` only, and its answer may end with `DECISION: withdrawn`, `stands` or `fixed`, which the post step reads and never posts — round-aware re-review slice 3) that ride `ExecuteReviewRun`. A reply's answer is the file at `$SPIRE_ARTIFACT`, as any review's is; only a `FOLLOWUP` run whose file is missing or blank falls back to the harness's last final message of 40 characters or more (`HarnessAdapter.finalMessage`, Claude Code's `result` text), read from the agent's stdout and scrubbed and capped like the file, and only when no tool call of the run wrote the answer file (`AnswerFile.writtenBy`: a redirect or `tee` into it, any heredoc delimited `SPIRE_REPLY`, or a file-writing tool on its path; naming it is no write) and the message does not name it (`AnswerFile.namedIn`). Init mounts it writable at `/inputs`, and the runtime
copies the files into the created init container as a tar (mode `0444`, owned by root) before init starts, so init's
mount is the volume's only writer. The agent mounts it read-only, so what it read is what it was handed. The publisher
never mounts it, not even read-only: it never needs the inputs, and the files carry text (an issue body, a prior
finding) that only the agent was told to read. A review unit's publisher is `spire-publish-none` with no write
credential; the rule is the unit's, not the review's, so it holds just the same for a publisher that does hold one.
`RunUnitSpec` refuses any other wiring, so no arm can grant what Docker
refuses. The files are never an environment variable, which `docker inspect` prints and Linux caps at 128 KiB. A
review with no inputs still gets the volume, empty. The runtime bounds the files at 1 MiB in total, above the
contract's 224 KiB. The Docker arm copies them in as a tar; the Kubernetes arm (§6B.3) delivers them as a Secret volume.

The run worker only runs a review. The review worker prepares the inputs before the run (`PrepareHarnessReview`, answered
by `HarnessReviewPrepared`) and parses the answer after it (`FinishHarnessReview`, answered by
`HarnessReviewGenerated`), both on `cs.commands` and `cs.results`, so the review's outcome is applied on its ordered
consumer. The run worker's `RunReviewArtifact` reaches the orchestrator on `cs.run-results` as before.

From round 2 (round-aware re-review, slice 2) a lead run's preamble names the last reviewed head and diffs from it
(`git diff <head> HEAD`), says how to list the pull request's own files, and falls back to the merge-base command when
the head is not in the checkout. The prepare names the head (`HarnessReviewPrepared.deltaFrom`) only when the forge
confirmed it is an ancestor; the launch writes it only from round 2 and only as a commit id. Round 1, an unknown delta
and agent-entry runs keep the merge-base command.

A supersede cancels the live review runs of the review round it ended (rounds, not commits: a forced re-run keeps the
head), and a closed pull request cancels every live review run, with `CancelRun`. A run still being funded has no row
yet, so the orchestrator admits a review run's row under an advisory lock per review that the cancellation also takes:
the admission refuses the run when the pull request is no longer `OPEN` or its round has ended (V108,
`review_run_superseded`), and sends only after its row commits.

### 6B.1 The model proxy (harness reviews step 3)

`spire.run.credential-proxy.mode` (`SPIRE_RUN_CREDENTIAL_PROXY_MODE`) is `OFF`, `REVIEWS` (review-lane units only) or
`ALL` (the default since 2026-12-22: factory builds too); with the egress mode `off` no unit is proxied.

**An API key is never in an agent.** A run on an API key whose unit would have no model proxy is refused: the mode does not
proxy its kind, the egress mode is `off`, or the harness declares no route. The run fails `BAD_COMMAND` with the detail
`credential_proxy_required` before a container or a secret exists (`AgentCredential.direct`, where every unproxied unit
passes). A review is then `refused` with an attention row, a reply is `FollowUpRefused`, and the run page says what to
change. A run on a subscription seat is not refused: without a model proxy its agent holds the sign-in file, which has no
refresh token. A fork keeps its own refusal (§6B.2).

A proxied unit without web access gets one more container, the model proxy
(`spire-model-proxy`, image `SPIRE_RUN_CREDENTIAL_PROXY_IMAGE`, default `spire-model-proxy:latest`), and a second
internal network:

```
agent network (internal):   agent ── model proxy ("spire-model:8080")
model network (internal):            model proxy ── egress proxy ("spire-egress") ── vendor
```

A unit with web access gets a web proxy too, `spire-web:8891` on the agent network (below, "On Docker the web proxy").

- The **agent** is on the agent network only. It is handed placeholder credential values and the deployment's trust. It
  gets no proxy variables, unless the unit has a web proxy: then `HTTPS_PROXY=http://spire-web:8891` and
  `NO_PROXY=spire-model,localhost,127.0.0.1,::1`; its harness calls `http://spire-model:8080` in plain HTTP. It
  cannot reach the egress proxy: the egress proxy is not on its network.
- The **model proxy** is on both. It drops every credential header the agent sends (`Authorization`, `x-api-key`,
  `chatgpt-account-id`, `Cookie`, `Proxy-Authorization`), injects the real one (a bearer API key, an `x-api-key`, or a
  seat's access token with its account id), and forwards only the route's paths: exact paths for an API key
  (`/v1/responses`, `/v1/models`), whole-segment prefixes for a seat (`/backend-api/codex/`, `/backend-api/wham/`),
  with the seat's model call `/backend-api/codex/responses` also named exactly. A route names its model calls on
  `CredentialRoute.modelCallPaths` (each one of its exact paths, at least one); the run worker counts a refused
  credential (`CREDENTIAL_REJECTED`) only on those paths, whichever arm read the proxy's log. A
  path with `..`, a `.` segment, `//`, a backslash, a `%` escape or any reserved character is refused before matching.
  It refuses methods other than GET and POST (405), an absolute-form target (403) and an upgrade or `CONNECT` (501). A
  401 or 403 from the vendor reaches the agent with a fixed body. Every other answer is passed on failing closed
  (review of PR #394, security/H-1): only an allowlist of headers (`content-type`, `cache-control`, `retry-after`,
  `retry-after-ms`, the request ids, `openai-model`, `openai-version`, `openai-processing-ms` and the `x-ratelimit-`
  and `x-codex-` families), and of those none whose value holds the credential; never `location`; the vendor is asked
  for `Accept-Encoding: identity` and an encoded body is refused with a 502; and every body, whatever its status,
  streams through a mask that replaces the secret and a seat's account id with `spire-model-withheld`, split across
  chunks or not, holding back only a tail that may begin one. A vendor failing mid-stream breaks the agent's
  connection rather than ending the body cleanly. It reaches the vendor
  over HTTP/1.1 through `HTTPS_PROXY`, trusting the deployment's bundle. Its sandbox matches the egress proxy's:
  `cap-drop ALL`, `no-new-privileges`, a read-only root with an 8 MiB `/tmp`, 192 MiB, half a CPU and 64 pids. It
  mounts nothing of the unit's, and the credential is an environment variable of that container only, never a label.
- **What a request may cost** (review of PR #394, security/M-1): 8 requests at once (a ninth is answered 503); an
  8 MiB request body, read whole before the vendor is contacted (a declared or counted excess is answered 413); a
  request's head and body within 30 s of its first byte, at most 100 headers in 64 KiB, and 32 open connections (the
  JDK server's bounds); 10 minutes for the vendor's response headers, 10 minutes between two bytes of its body and
  60 minutes for one response (a stalled or endless body breaks the agent's response). The run's wall clock, which
  kills the whole unit, stays the outer bound.
- The **egress proxy** is on the model network only, and for a proxied unit it **enforces** the harness's declared
  hosts whatever the global egress mode, so `report` does not open the way to the model.

Since PR #485 (2026-12-02) it also writes `spire-limit <route> <status> at=<epochSeconds> [<name>=<number> ...]` for every 429 and for a changed set of `x-codex-*` numbers: plain numbers only, at most 16 pairs, never a token, an account id or a body (docs/CONTRACT.md). An old run worker ignores the line.

It also writes `spire-request <route> <status> id=<id>`, the vendor's id for an answer, which a failed run names for the
vendor's support (docs/CONTRACT.md).

The model proxy writes one `spire-model <METHOD> <route> -> <status|refused|aborted>` line per request, and nothing
else about it but the two lines above. The route is never the agent's target (review of PR #394, security/M-2): it is the exact path the
route declares, a declared prefix and `*` (`/backend-api/codex/*`), or `<refused>` for every refused request; the
line is bounded to visible ASCII where it is written, and the container's log is rotated at three files of 2 MiB. `aborted` means the response did not finish: the vendor failed mid-response, or the client hung up
before the body ended, or a request whose body never arrived. The live acceptance saw the second twice, on
`GET /backend-api/codex/models` in a run that succeeded (`spire-test` #100, docs/factory/HARNESS-REVIEWS-3-ACCEPTANCE.md), so an `aborted` line alone is no
failure. The worker reads that log once the agent is gone (`ModelProxyReport`) and uses it only for a run that
failed anyway: a 401 on a model call path (`/v1/responses`, `/backend-api/codex/responses`, `/v1/messages`) fails the run as
`CREDENTIAL_REJECTED`, which marks the pool member; a refused request fails it as `BLOCKED_EGRESS`, the detail
saying the model proxy refused a request the harness does not declare (`<refused>`, never the path); a 403 keeps the adapter's own cause (and names no path). Before the unit is created the
worker checks the image for proxied units only. Under `ALL` that includes builds.
A failed check stops the run with `IMAGE_UNAVAILABLE`. Find the run ID in the run-worker log.
One WARN repeats the failure detail, including `SPIRE_RUN_CREDENTIAL_PROXY_IMAGE`, the category
and any HTTP status. Both omit addresses, credentials, reply text and exception details.
The startup check logs separately. For an unclassified failure (`UNKNOWN`), check that
the proxy image was built locally or that the runtime can pull the configured image.

On Kubernetes the initial 401 can lead to a bearer challenge. Only a direct 404 for the requested
tag or digest means the image was missing. A 404 from the token service, a redirect target,
a platform manifest or a configuration blob means the registry could not be read. A 200 with
`DIGEST`, `SIZE` or `INVALID_DATA` means the worker refused the returned content.

The run keeps its factory slot during the Kubernetes lookup. A timeout, lost connection,
429 or 5xx can repeat just that GET twice, including token requests and redirected reads.
The worker keeps the first successful manifest pin and checks downstream digests. Each
document is limited to 4 MiB and each token reply to 64 KiB. Up to three redirect hops
carry no registry credentials. A redirect from HTTPS to HTTP ends the check.

Allow up to 90 seconds overall, including at most 30 seconds per attempt through the
last body byte. Retry waits default to 250 ms and 750 ms. A valid `Retry-After` replaces
the default only if the full wait fits the remaining two-second sleep allowance and
leaves time to send again. Otherwise the check fails immediately. A recovered check
starts the unit normally and produces no terminal WARN.

**Generated specifications and plans.** Once the worker returns a terminal failure, the
orchestrator classifies its run cause with the review restart allowlist. Even a definitive
image 404 can therefore lead to a fresh run with cause `IMAGE_UNAVAILABLE`. A rejected
credential never does. The failed attempt releases its slot. Its `work_prepare_effect` row
holds the item revision after the decision, retry ordinal and earliest start. Each generation
allows two starts in each phase, one minute after the first transient failure and five minutes
after the next. The draft sweep checks up to five due retries separately from ordinary
preparation every 20 seconds by default. A backlog or a busy queue can delay execution.

After observing the ticket outside the lock, the sweep validates the schedule against the
locked history, completed attempt and current inputs. Consuming the wait, appending
`PHASE_STARTED` and queuing a fresh effect commit together. The unique `transient_of` link
counts starts across revisions. Only validation uses `retry_of`. A restart can pick up the
wait or the queued effect. A stop, suspension or superseding decision cancels the wait.
A permanent cause or exhausted budget leaves `draft_run_failed` for a person.

On the work-item page, expand **Specification runs** or **Plan runs** to match the failed
run ID with the worker warning. Registry retries all belong to that same run. A transient
draft retry gets its own link when dispatched. The earliest start disappears when the
factory queues the attempt or cancels the wait. Validation retries have their own label.
When no further run is scheduled at `draft_run_failed`, correct the underlying problem and
re-admit under current policy with **Regenerate specification and plan**, or stop the item.

The runtime starts the model proxy and waits up to 120 s for it to listen before the agent starts (the egress proxy
waits 20 s). It listened in about 2 s in the live acceptance; once it was running and not seen listening within the
earlier 30 s, cause unknown, and the run failed `RUNTIME_UNAVAILABLE` with nothing more to say. A sidecar that exits
first or never listens now fails the run with its state, exit code and OOMKilled flag, and the last 20 lines (at most
2 KiB) of its own log: for the model proxy, request lines and start-up refusals that name a variable, never a value.

The adapter declares the route (`HarnessAdapter.credentialRoute`); a harness that declares none cannot
run on an API key. Two declare one:

- **Codex:** a custom model provider at `http://spire-model:8080` and, on a seat, a generated placeholder
  `auth.json`.
- **Claude Code (harness reviews 3b):** `https://api.anthropic.com`, the key injected as `x-api-key`, the exact path
  `/v1/messages` and nothing else (a measured review called no other; the model list is not read by a run). The
  agent gets `ANTHROPIC_API_KEY=TEST-PLACEHOLDER`, `ANTHROPIC_BASE_URL=http://spire-model:8080` and
  `CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC=1`, and its egress host is `api.anthropic.com`. A 401 on
  `/v1/messages` is a model call's 401 like the others. Claude Code runs only proxied: the adapter refuses an
  unproxied invocation (`credential_proxy_required`), one that loads the repository's guidance
  (`harness_reviews_only`) and one holding a sign-in (`subscription_not_allowed`) before a container exists, and the
  launch reports each as `BAD_COMMAND`. So under `OFF`, or with egress `off`, a Claude Code review fails at the
  worker. Every run carries `--bare --safe-mode --strict-mcp-config --disable-slash-commands --setting-sources user`,
  measured on Claude Code 2.1.319 to load nothing from the reviewed branch: without them a `settings.local.json`
  `env` entry alone moved the agent's traffic off the model proxy
  ([3b acceptance](HARNESS-REVIEWS-3B-ACCEPTANCE.md)). It pays with an API key only:

  > NOT ALLOWED — kept for history only. Anthropic's terms forbid a third-party product to route requests
  > through a Claude subscription or to hold claude.ai tokens:
  > https://code.claude.com/docs/en/legal-and-compliance (read 2026-11-08). Claude Code pays with an API key.

Two subnets per proxied unit roughly halve how many proxied units can run at once before Docker's default address
pool runs out. The Docker arm builds this topology with two networks; the Kubernetes arm builds its own, with two pods (§6B.3).

### 6B.2 Fork pull requests (harness reviews step 8)

A pull request is untrusted when it is a fork or its fork status is unknown. Its head is on no branch of the base
repository, so its review is the command `ExecuteUntrustedReviewRun` (its own wire discriminator, so a run worker from
before step 8 drops it), carrying the forge's own ref for the head: `refs/pull/<n>/head` or
`refs/merge-requests/<iid>/head`. The unit is the §6B unit with three differences:

- Init gets `SPIRE_FETCH_REF` as well as `SPIRE_FETCH_BRANCH`. After the clone it fetches that ref (object checking on;
  3 attempts, 2 s apart, any transport error counts) and checks out the commit onto the local branch
  `spire/review-<prId>`. The fork's own branch name never reaches the unit. Absent after the third try, init fails
  `CLONE_FAILED` naming the commit and the ref. The target branch is still kept as `refs/spire-base/<target>`, so the
  rules still come from it.
- The unit must have a model proxy (§6B.1). The run worker refuses an untrusted unit before it builds one, when
  the mode does not proxy reviews, egress is off or the arm has no route, however the run is paid, with
  `BAD_COMMAND` and the detail `fork_requires_credential_proxy`, before a container exists. That holds for Codex and
  Claude Code. The review is `refused` with an attention row; a reply is `FollowUpRefused`. With
  `SPIRE_RUN_CREDENTIAL_PROXY_MODE=OFF` every fork review is refused this way.
- Nothing else about the lane changes: the same topic, claims, artifact, charge and cancellation.

Bitbucket Cloud and Data Center have no pull ref this step uses, so an untrusted pull request there is refused
`fork_pull_request_has_no_pull_ref` before any dispatch. A re-review of a fork judges against the current code: the
prior head is reachable only when the new head still contains it, so a prior head the clone cannot reach reads as it does on a trusted pull request
whose head was force-pushed away. The pull ref is not retained in the workspace beyond the local branch and
`refs/spire-head/pull`. The fork path is live-proven on `spire-test` #106 (docs/factory/HARNESS-REVIEWS-8-ACCEPTANCE.md);
GitLab, the Bitbucket refusal and lagging, force-pushed or deleted heads are proven against fakes only
(docs/UNVERIFIED.md, the step 8 entry).

### 6B.3 The Kubernetes review unit (M5 slice 1, ADR-052)

On Kubernetes a unit is two pods in the run namespace, plus an anchor. One pod has one network namespace, and a
`NetworkPolicy` selects pods, not containers, so one pod cannot keep what Docker keeps: an agent that cannot
reach the egress proxy.

```
anchor    ConfigMap  unit-<d>          labels and annotations only; owns every object below

Pod P  "proxy"   unit-<d>-proxy        role=proxy
  init       seal          proves P's own egress is closed to the canaries and open to DNS
  containers model-proxy   :8080   credential from its own Secret; reaches the vendor through spire-egress:8888
             egress-proxy  :8888   tinyproxy, the declared hosts, ENFORCE; accepts loopback only
             fetch-proxy   :8889   tinyproxy, the forge host only; :8890 is "close"; exits on close or deadline
  hostAliases spire-egress -> 127.0.0.1

Pod U  "unit"    unit-<d>-unit         role=unit
  init       seal          proves U reaches P and nothing else
             fetch         the reviewer token; clones through spire-fetch:8889; then closes the fetch proxy
             fetch-closed  proves :8889 no longer answers
             publisher     native sidecar (restartPolicy Always); spire-publish-none in Kubernetes mode
  container  agent         placeholders only; calls http://spire-model:8080
  volumes    workspace, handoff: emptyDir on node disk; agent /tmp: emptyDir in memory; inputs: Secret, agent only
  hostAliases spire-model, spire-fetch -> Pod P's IP
  affinity    required podAffinity to unit=<d>, role=proxy on kubernetes.io/hostname: U runs on P's node
```

`<d>` is the digest of the run id (`UnitNames.digest`), the same idea as the Docker arm's names. A run id is not a
legal object name or label value.

**One node.** The agent's calls to `spire-model:8080` are plain HTTP and carry the prompts and the answers, so U
is created with a required pod affinity to its own P, keyed on the node's hostname: the hop never leaves the node.
An affinity, not a `nodeName`, so the scheduler still checks the node's resources. The web pod W has the same rule.

**A full node** (artyomsv/code-spire#763). The scheduler places the small P first and does not know that the larger U
must follow it. So P can be on a node with no room for U, while another node has room. `PairStart` handles this:

- When U (or W) is `Unschedulable` for 60 seconds, the arm removes P, U and W and makes them again. The pod that starts a
  move has no node and no container status. Its delete names the version that was read, so the API server refuses it
  when the scheduler was faster, and then nothing is removed. After that delete the running P and W are removed too,
  although they have a node: no agent has started, so no work is lost.
- The time of W counts from the moment P has a node, also while P's proxies still start. P and W are then read in turn, so
  the API server gets no more requests than for one pod.
- The scheduler chooses the node of U's own claim before it writes U's node. So U is not moved while that claim's
  annotation `volume.kubernetes.io/selected-node` names P's node. A bound volume alone says nothing: some classes
  bind at once. The claim is read before U is deleted and again when U is gone. When it got P's node in between, P and W
  stay, and only U is made again beside them.
- When the claim's node is not P's node, U can never start beside P if the disk is tied to its node or is not made yet. The
  scheduler can write that node after both reads. The arm then makes the pods again with P bound to the claim's node
  (`In` on `metadata.name`). Network storage that is already bound could also be mounted on another node. The claim does
  not show that, and the Role may not read volumes, so the arm follows the annotation there too.
- The new P has a required node affinity that leaves out the full node, by `metadata.name`. That is the value of
  `spec.nodeName`. The hostname label can be another one, and the chart's Role may not read nodes.
- The new pods are made only when the old ones are gone, because the names are the same and U holds P's address. The
  anchor, the Secrets, the policies and the claim stay. The policies select by label, so they hold for the new pods, and
  each new pod runs its own seal. The cancel mark is read before and after the new P is made.
- A P that leaves out nodes or is bound to one node has a rule. The rule is checked at each refusal that lasts (20 seconds
  for P, 60 for U and W), and the claim is read again. A rule that can not help any more is dropped. The table has every
  state (`NodeRule`; `NodeRuleTest` walks through all of them):

  | The present pods | The claim names no node | The claim names P's node | The claim names another node |
  |---|---|---|---|
  | Free, and fewer than two moves used | U or W refused: leave out P's node. With too little time: stay | Stay | Go to that node |
  | Leaves out nodes | U or W refused: leave out one more node, two at most. P refused, both used, or too little time: go back to any node | Stay | Go to that node |
  | Bound to the disk's node | The same as the line above | Stay | Go to that node |
  | Free, and both moves used | Stay | Stay | Go to that node |

  The pods follow the disk two times at most. After that a pair with a rule goes back to any node, and a free pair stays.
  A move is a pair that leaves out one more node. The way back keeps the moves that are left, because another node can have
  room some minutes later. So one create makes **at most 8 new pairs** after the first one: two moves and two that follow
  the disk, each with one way back. The claim is read once more when the old pods are gone. When the time or the disk's
  node went away during that removal, a free pair is made again without a rule. That uses up its moves and counts as one
  time that it followed the disk, so the number stays.
- A free pair that waits can still start when room comes on its node. When only U was removed and the pair then stays, U
  alone is made again. That is not a new pair, and it happens at most one time in 60 seconds.
- The whole wait does not grow. The agent's limit (start timeout + seal deadline + init timeout, 11 minutes by default)
  begins once, and the moves use a part of it. A pair that leaves out a node needs 80 seconds: 20 to see that no other
  node takes P, and 60 to start after the way back. This time is read again when the old pods are gone, because their
  removal can be slow. With less left the new pair goes to any node at once. In the last 60 seconds no refused U or W moves
  the unit. A refused P goes back until 20 seconds before the end, because it can start nowhere under its rule. At its end
  the unit fails `RUNTIME_UNAVAILABLE`, and the detail starts with "no node with room was found" and has the scheduler's message.
- A missing image of P fails the unit after 120 seconds, as before. This time goes on when P is made again or when W has no
  room, and it ends when the container starts.
- The start timeout of the first P and W begins when their pods are created, as before. A slow create takes nothing from it.
- With a start timeout below 5 minutes the 60 seconds are a fifth of it, and the 20 seconds are never more than that. The
  time that must be left is shorter in the same way.

**A forge on another port.** The fetch proxy and P's policy allow CONNECT to 443 and 80 only, so a unit whose clone
remote names any other port (`https://forge.example:8443/...`) is refused `kubernetes_forge_port_not_supported`
before any object exists.

**API errors.** A failed call to the API server reaches the worker (its log and the run row) as the arm's own
exception, naming the call and the answer's code and reason (`RuntimeCallFailedException`, or `UnitNotStarted` from
`create`); fabric8's message, with the API server's URL, the request path and the raw Status, is never attached.

**Policies.** The chart ships `default-deny` (every pod in the run namespace); a sign-in pod's policy is made by the worker (§6B.4). The worker creates two
per unit before either pod, each owned by the anchor: `unit-<d>-unit-policy` (U may open TCP 8080, 8889 and 8890 to
P, nothing else, no DNS) and `unit-<d>-proxy-policy` (P accepts those ports from U only; it may reach DNS and TCP
443 and 80 on public addresses). A standard policy cannot say "the same label value on both sides", so two objects
pair the two pods. That pairing stops unit A's agent from spending unit B's credential.

**The seal.** Measured on kube-router (2026-11-28), a new pod's network is open for about one second after its
first container starts, although the policy existed first. So the first init container of each pod, `spire-seal`
from the publisher image, probes canaries that must be blocked and one control that must answer. A round connects
to each target in turn, the control last, with a 500 ms timeout (on a CNI that drops packets, each blocked canary
costs the whole timeout: about 6 s for U); the seal passes after 5 rounds in a row, 250 ms apart, and fails
after 60 s (`RUNTIME_UNAVAILABLE`, `network_policy_not_enforced`, naming the open target). The canaries are the run
worker's own pod IP on its canary port, for U the API server's service address, and (slice 2) for both pods the
node canary: the pod's own node, `$(SPIRE_NODE_IP):10250`, the kubelet, which always listens. The node IP is the
seal's one environment entry, from `fieldRef: status.hostIP`, with no value. Canaries must be IP literals; an
IPv6-only node address is refused, so the run fails closed. `SPIRE_RUN_K8S_SEAL_NODE_CANARY=none` leaves the node
canary out (docs/SECURITY.md says what that gives up). The node canary matters most for P: P's other canary is the
worker's listener, and when that is absent P would read as sealed on a cluster that enforces nothing. The control is
`spire-model:8080` for U and cluster DNS for P. A target the seal cannot measure reports Unproven, never sealed.
No other container of the pod starts until the seal passes. Measured 2026-11-30 under default-deny: kube-router
refuses the kubelet connect at once (after the known open first second), Cilium drops it; the seal reads both as
closed.

**Placement.** Both pods carry a preferred node affinity (weight 100) away from nodes labelled as control plane. It
is only a preference: on a one-node cluster a required term would leave every pod unschedulable. U keeps its
required affinity to P's node. P also prefers (weight 100) a node with no other unit's proxy pod, so units spread over
the nodes. Without it the scheduler put all 44 units of one evening on one of five homelab workers (the one with the
most free requests that also held the unit images), where eight clones at once slowed each start by half (2026-12-15).

**The self-check.** Before the run worker takes a run it checks the cluster once (`KubernetesStartupCheck`,
`ClusterSelfCheck`), after its seal listener is up and before the messaging channels start; the HTTP port opens
after it, so the chart's startup probe (`runWorker.startupSeconds`, 480) must cover a JVM start of 120 s plus
`SPIRE_RUN_K8S_UNIT_START_TIMEOUT` (300 s) plus `SPIRE_RUN_K8S_SEAL_DEADLINE` (60 s); raise it with either of them.
The steps, in order, and the reason each refuses with: the server version is 1.29 or later (`kubernetes_too_old`); a
`SelfSubjectAccessReview` passes for every verb of the chart Role (`permission_missing`) and fails for `get secrets`
and `list`/`watch secrets`, `create` on `pods/exec`, `pods/attach` and `pods/portforward`, `patch pods/ephemeralcontainers` and
`patch networkpolicies` (`permission_excess`); the run namespace exists (`run_namespace_missing`); `default-deny` is
in it (`default_deny_missing`). Then it removes self-check objects older than twice the start timeout plus the seal
deadline plus 60 s, and never younger than 10 minutes (a worker killed mid-check). When the deployment names no
storage class it makes one claim with no class and writes the class the API server gave it to the log; none is a
warning and never a refusal, because a worker that only reviews needs no disk (the Role cannot read storage classes;
a claim the API server refuses, such as on a full quota, says nothing). Then it
runs three probes, each a pod running only `spire-seal`, all owned by a `selfcheck-<id>` ConfigMap and selected by
pod labels (never `ipBlock`): `peer` (a policy shuts it) must not reach the worker's canary
(`egress_not_enforced`); `open` (a policy lets it through) must reach it (`canary_unreachable`); `stranger` must not
reach a listener (`spire-listen`, in the publisher image) that only the peer may reach (`ingress_not_enforced`).
Anything else that goes wrong is `self_check_unfinished`. The check's own objects are removed whatever happened.
`SPIRE_RUN_K8S_SELF_CHECK=skip` (a worker outside the cluster) runs none of it and logs a warning; the chart never
sets it. The per-unit seal stays the gate for each run. The worker's labels are
`SPIRE_RUN_K8S_SELF_CHECK_WORKER_LABELS` (default the chart's pod labels).

**Records.** `egressOf` and `modelProxyOf` read the proxy pod's `egress-proxy` and `model-proxy` logs
(`ProxyRecords`), capped at the parsers' 8 MiB bound, with the parsers shared with the Docker arm
(`spire-runtime`). A missing proxy pod (404) is no record. The kubelet's own TCP startup probe, which tinyproxy
refuses, is not an egress attempt. A cancel deletes pod P before the worker reads, so a cancelled unit has no
record here; Docker keeps its containers until destroy.

**The fetch.** U's policy never changes. `fetch` clones through the fetch proxy in P (`HTTPS_PROXY`), and its last
act is a connect to port 8890. The fetch proxy's close listener opens before tinyproxy accepts (a close that finds
no listener would fail the run), the proxy stops and the container exits, and a container of a `Never` pod that has
exited is not started again. `fetch-closed` then proves that port 8889 refuses three connects in a row, within 30
s (`fetch_proxy_not_closed` otherwise). The agent starts only after that. The egress proxy stays out of the agent's
reach, as on Docker: U has no rule for port 8888, and tinyproxy there accepts loopback only. The fetch proxy's log
is not part of `egressOf`; init's traffic is not recorded on Docker either.

**Secrets.** Each container's whole environment is its own Secret, read with `envFrom` (`unit-<d>-env-fetch`,
`-agent`, `-publisher`, `-model`, `-egress`, `-fetchproxy`), and the inputs are `unit-<d>-inputs`, mounted at
`/inputs` read-only in the agent only. The pod specs hold no credential value. The arm names every Secret by rule,
so `cancel` and `destroy` delete them by name, and the anchor owns them as a second line.

**The publisher's end.** The kubelet sends a sidecar `TERM` when the agent exits, and restarts a sidecar that exits
while the agent still runs. `spire-publish-none --stay-until-term` prints the artifact once when `DONE` appears,
then blocks until `TERM`. A `TERM` before `DONE` exits 75. The Docker mode is unchanged.

**A unit that pushes (step 2 of the factory on Kubernetes).** `/fix` and a manual run have `spire-publish` as their
publisher. It needs the forge and the write credential, and the agent's pod may have neither, so it gets a pod of its own:

```
claim     PVC  unit-<d>-handoff         ReadWriteOnce, runWorker.runs.disk; the agent writes it, pod B reads it

Pod B  "publisher"  unit-<d>-publish    role=publisher; made only after pod U has ended
  init       seal          proves B's egress is closed to the canaries and open to DNS
  container  publisher     spire-publish --agent-ended: reads /handoff read-only, clones, gates, pushes, exits
```

Pod U then has no publisher and its `/handoff` is the claim. `PublishStep` holds the publisher's environment in the
worker's memory. The clone's Secret holds the same token, so the worker deletes it as the agent starts and fails the unit
if it cannot. When the agent's pod has ended and the run was not cancelled, it makes the policy
`unit-<d>-publish-policy` (DNS, and 443 and 80 to public addresses and the extra CIDRs, no ingress), the Secret and
pod B, waits for its end, reads its log once and deletes the Secret. Pod B may use another node. Its whole life is bound
by the start timeout, the seal deadline and `SPIRE_RUN_K8S_PUBLISH_TIMEOUT` (600 s), and `RunAckBudget` counts that. A
publisher that never ran fails the run with its reason; one whose end is not known (killed, gone, over time) fails it
`SALVAGE_FAILED`, which is not retried, because the work may be on the forge. If the worker dies while pod B works, the
watchdog leaves the unit until B ends, or until B is 2 minutes past its whole time (a pod that was never placed, a lost
node), and then reports what B printed or that nothing was pushed. When B is gone with its log (a forced drain), its policy
still shows that there was one, and the run is `SALVAGE_FAILED`, not retried. If it dies while the agent works, nothing was
pushed and the run is `SANDBOX_LOST`: the Docker arm, whose publisher runs beside the agent, would have pushed the part
that was committed.

**A unit whose agent may open the web (step 3 of the factory on Kubernetes).** A repository's internet setting of List or Open
adds a pod, for runs that write code only (`RunUnitSpec.web`):

```
Pod W  "web"     unit-<d>-web           role=web; on pod P's node, as pod U is
  init       seal          proves W's egress is closed to the canaries and open to DNS
  container  web-proxy     :8891   tinyproxy; the listed hosts (ENFORCE) or every host (REPORT); no credential
```

The agent gets `HTTPS_PROXY=http://spire-web:8891` and `NO_PROXY=spire-model,localhost,127.0.0.1,::1`, so a model call still goes
to pod P (measured with codex-cli 0.156.1: with an empty `NO_PROXY` it goes to the web proxy and the run fails). Two policies:
`unit-<d>-to-web-policy` lets U reach W, and `unit-<d>-web-policy` lets W reach DNS and 443 and 80 on public addresses, plus
`runWorker.runs.egress.agentCidrs` for a list. It is a pod of its own so that traffic the agent chooses never meets the
pod that holds the model credential. W's log joins `egressOf` as source `web`; a refused or unreached web host is never the run's
failure cause. Off adds no pod. An agent that has a proxy, W or on an unproxied unit
the egress proxy, also gets it as `JAVA_TOOL_OPTIONS` (since 2026-12-24), because a JVM reads no proxy variable; `spire-model` is in
its `http.nonProxyHosts`. Maven 3.9 and later and Yarn 2 or later need more: in that variable an option for Maven 3.9 and one for Maven 4, each with one that
keeps its logger quiet, and `YARN_HTTP_PROXY` and `YARN_HTTPS_PROXY`. Yarn has no list of direct hosts, and it never calls `spire-model`. All of them come from
`CheckProxyEnvironment.ofTools`, for the checks too. The model proxy never gets these variables.

**On Docker** the web proxy is one more container of the unit, label role `web`, from the egress proxy's image, with the same
address `http://spire-web:8891`. It is on the default bridge and the agent's network, never on the model proxy's second network,
and holds no model or forge credential. Its configuration can hold the corporate proxy's authentication.
It stops with the run. What it lets through, for a run that writes code:

| Repository setting | Egress mode `report` | Egress mode `enforce` |
|---|---|---|
| none | every host: a Docker build had that before its credential left the agent | no web proxy |
| Off | no web proxy | no web proxy |
| List | the listed hosts | the listed hosts |
| Open | every host | every host |

A unit with no model proxy (a seat's, when the mode does not proxy it) has one egress proxy, and there the setting replaces that
proxy's mode and hosts. Without an egress proxy (`off`) any setting is refused, `agent_internet_needs_egress_proxy`.

**A held build (step 4 of the factory on Kubernetes).** A work item's first build is a unit that writes to the claim, as a
run that pushes does, and its late pod is a gate:

```
createHeld   the anchor carries dev.codespire/publication-hold: <binding>; the claim carries the label
agent        pod U ends; its work is on the claim
Pod G  "gate"    unit-<d>-gate          role=gate; seal, then spire-publish-held --agent-ended
                                        reads /handoff read-only, clones, gates each bundle, prints the checkpoint,
                                        then sends one bundle to the build store, when one is selected
         once more                      when its answer was lost: the first pod is removed, and the second gets no link
confirm      the run worker asks the store for the object's size, and writes stored_at
park         every pod, Secret and policy of the unit is deleted; the anchor and the claim stay
drop         with stored_at written, and after the ready was sent, the claim is deleted too; the anchor stays
   ... a decision, hours or days later; the worker may have restarted ...
publishHeld  dev.codespire/publication-permit: <permit id> is written on the anchor, then
Pod B  "publish" unit-<d>-publish       spire-publish-permitted: checks the head against the permit, pushes
destroyHeld  the anchor is deleted, and the claim with it
```

The gate holds the write credential, as the Docker arm's held publisher does; its Secret is made after pod U has ended and
deleted when the gate ends. A gate that did not end cleanly is no ready build, whatever checkpoint line was read
(`PUBLISHER_FAILED`, never `SALVAGE_FAILED`: a gate cannot have pushed), unless a second gate answers (below). A build that keeps a pod or a Secret is not parked
and is not ready either. While parked the unit is the anchor and the claim, so a permit needs nothing from a worker's memory:
`publishHeld` rebuilds the unit from the spec the worker stored and the anchor it reads. A repeated permit observes the pod
that exists. A pod that is gone with the permit on the anchor, or whose end cannot be read, ends the publication as
`PUBLICATION_UNKNOWN`, final; a pod that never started and was deleted clears the permit, and the next recovery tries
again; a claim that is gone, lost, or whose pod no node can mount ends it as `HANDOFF_LOST`. A publication never reads the
cancel mark, and when the anchor carries a permit a cancel leaves pod B, and its Secret only while pod B is at work: the watchdog cancels every abandoned
held unit at each sweep. `destroy` refuses a held unit.

For a review repair, explicit Stop or revocation terminates a running publisher even when the watchdog
would spare it. If the writer's answer is unknown, recovery waits for the writer to end and uses a
separate `-observe` pod for the branch read. The writer's permit mark stays in place. Recovery never
creates another writer for this repair attempt.

**The copy in the build store** (artyomsv/code-spire#682, ADR-053). The gate's Secret then also has a signed link that writes one object, the
build's data key, and `SPIRE_STORE_BUDGET_SECONDS`: the publish timeout, less one minute and less what was used before the pod was
made. `SPIRE_STORE_UNTIL_EPOCH_SECONDS` gives the same end as a moment, for a pod that starts late; the earlier one counts. The upload runs in a
thread of its own after the last checkpoint line, and the gate ends with the exit code that it had before.
**A second gate.** When the gate's pod is gone, was killed, was over its time, or left a log without its answer, the worker asks whether the build may
still be published and then calls `gateAgain`. The arm deletes the first pod and its Secret and waits up to 60 s until the pod is gone, because a pod that is
still there may hold the claim. Then it makes the same gate again, without a link and without a key, and its answer is the build's. The policy of the
two is the same one, so it stays. There is no second gate when the first never started, when the first cannot be removed, after a cancel, or when the worker stops. A
worker that dies between the two leaves the unit to recovery, as it does during the first. The second gate has a time of its own of the same length, and
`RunAckBudget` counts both. The active time of a ready build ends before the first gate pod is made, so none of this counts against the time limit of the ticket.
The ready says `heldIn` = the store only after the run worker has seen the object with the size that the gate gave. Else it says the
disk and why, and the claim stays.

**A build without a claim** (artyomsv/code-spire#683). When the store has the build, the worker saves the ready, sends it, then deletes the claim, and writes
`handoff_dropped_at`. With an `http` store it waits until the link of the upload has ended, 45 minutes or more, looks up an IPv4 address of the store for a clone, and opens the whole object; until then the readers use the disk. The unit is then its anchor alone, which carries the hold and the permit. Its readers mount no claim of it:

| Reader | How it reaches the store | When the store is silent |
|---|---|---|
| the clone of a build that starts from it | through the fetch proxy of its pod P, which gets the store as a second host and port | the build is not sent (below). When the store goes silent later, the run fails with `RUNTIME_UNAVAILABLE` before its clone or in it, and never starts from the base |
| the prepare pod of a check | directly, by the rule for a store | the check could not run |
| pod B of a permit | directly, by the same rule | the permit is given back and the build waits |

**The orchestrator asks first.** Before it takes Retry build, and before it sends a build that starts from a stored one, it asks the store of that build
(`WorkRetryStores`). No answer refuses the retry with `build_store_silent` and leaves its gate open, or leaves the waiting build `pending`; the rows behind it are
sent. Nothing asks for a land fix or a review fix, which clone the branch. `RUNTIME_UNAVAILABLE` is the cause of a run that could not start.
`STORE_UNAVAILABLE` is what a container writes when it could not read the store, so it can be in the detail of the run only when the clone ran.

A stored build that starts from another stored one mounts nothing in the seal of pod P either, so the scheduler is free. To give a permit back the
arm clears it on the anchor and then removes pod B, for up to 60 s. It refuses while pod B still runs. The report goes to the orchestrator before that, because the permit goes on to end. When it could not be
done, the next permit does it before it is claimed, and is not taken when it fails again. The next permit also removes an ended pod B
that has no permit on the anchor, and stops when that one still runs. The four pods with trusted code
(proxy, gate, publisher, prepare) get one more egress rule when the chart names `runWorker.runs.egress.store`.

**The build store on Docker** (artyomsv/code-spire#675). The unit of a held build stays on the daemon while the build waits. With a store selected this is added:

```
gate         spire-publish-held names the one bundle (store_bundle); it gets no link
upload       spire-<d>-store, role store-upload: spire-handoff-store, /handoff read-only; at most 11 minutes; then removed. A refused removal is logged, and the
             container stays with its link and data key until the next removal of the build
confirm      the run worker asks the store for the object's size, and writes stored_at
drop         after the ready is saved and sent: every container, volume and network of the run is removed; handoff_dropped_at
   ... a decision, hours or days later ...
publishHeld  spire-<d>-publish-<attempt>  mounts nothing of the build; it gets a link for reading and the data key
```

The place is chosen by the same rule as on Kubernetes (`StoredReads`). A clone needs the handoff volume; a check and a publisher need the ended agent and the first publisher too.
An unmounted reader reaches the store from Docker's default bridge. Docker has no anchor to keep a permit on, so the row of the build
remembers what its publisher did. A worker that finds a publication that has not ended does this:

| `publish_from` | `publisher_started_at` | What is on the daemon | What happens |
|---|---|---|---|
| null | null | anything | the place is chosen, and written when a store has the build, then as below |
| `STORE` | null | no publisher, or one that was only made | it is made if needed, the mark is written, and it starts |
| `STORE` | set | its publisher | it is read to its end; no other one is made. When it never started, the permit is given back |
| `STORE` | set | no publisher | `PUBLISHER_FAILED` with `PUBLICATION_UNKNOWN`: it may have pushed |
| `DISK` | null | the whole unit | it is made if needed, the mark is written, and it starts |
| `DISK` | set | the whole unit and its publisher | it is read to its end. When it was only made, it starts now |
| `DISK` | set | no publisher | `PUBLISHER_FAILED` with `PUBLICATION_UNKNOWN`: it may have pushed |
| `DISK` | set or null | not the whole unit, but its publisher | it is read to its end |
| `DISK` | null | not the whole unit, and no publisher | nothing was started: the permit is given back, and the next one chooses again. When the mark comes meanwhile, the claim stays |

A row that an older run worker claimed has no `permit_issued_at`. It counts as `DISK` with the mark set, because nobody knows whether its publisher started.
With Disk selected the table is the same: the mark writes `DISK` into the row.
When a build has neither a container nor a network left and no store has it, no list of the daemon names it. A row with the mark is then looked at by its
run id, so its end is still reported (`HeldUnits.recoverable`). In a row without the mark nothing was started, and the orchestrator ends the delivery
when the permit ends. When the permit ended longer ago than the stale time and no living worker has the lease, the run worker ends the row as
`PUBLISHER_FAILED` (`UnstartedPublication`), and the retention can release what is left. A mark that comes at the same moment wins or finds the row ended.

All this is for the host that claimed the permit (`published_on`): another one cannot see the publisher. On Kubernetes it leaves the row alone. On Docker it only ends the row, after 12 stale times without a sign of life of the row and when no run worker of that host is alive (`LostPublication`): `PUBLICATION_UNKNOWN` with the mark set, "nothing was pushed"
without it. It never looks for a publisher and never makes one. A worker does this only after it wrote its own heartbeat for one stale time: after an outage of the database every other host looks silent. What a check or a publisher left on a host is removed by a worker of that host (`GuestUnits`, table `work_guest`).

A publisher that says `STORE_UNAVAILABLE` has pushed nothing. The Kubernetes arm says `PUBLISHER_NOT_READY` for a publisher that it did not start, when the policy was not in place in 20 seconds, or in 5 for one that reads the disk (`LatePolicy`). Both give the permit back, and only the first blames the store. The row goes back to `ready` and the report is owed, in one transaction; then
the report is sent; then the container is removed. When it could not be removed, a later pass of the run worker (`LeftPublishers`) or the next
permit does it, the next permit before it is claimed.

**A verify of a parked build (step 5, 2026-12-18).** One attempt is a claim of its own, `unit-<d>-verify-<a>` (`<a>` is
8 hex digits of the attempt id's digest), and two pods that use it one after the other. Every object carries the unit's
label, the label `dev.codespire/verify-attempt` and the anchor as its owner. Only the pull Secret has another owner: the claim of the attempt.

| Pod | Role label | What it runs | What it holds | Its policy |
|---|---|---|---|---|
| `…-prepare` | `verify-prepare` | a seal, then `spire-verify-prepare` (publisher image) | the Secret `unit-<d>-env-verify-<a>` (the forge's read credential, which can push), the handoff claim read-only, the verify claim | DNS, public addresses, the forge's blocks; no ingress |
| `…-checks` | `verify` | a seal, then each command as an init container and the last as the pod's container (`/bin/sh -c`, in `/workspace`; each command in the image with its own tools when it has some, else in the agent image) | the verify claim and a memory `/tmp`; no token, no handoff, and no Secret in a container. With a login for its images it names the Secret `unit-<d>-verify-pull-<a>` for the kubelet | DNS only; no ingress |

The order is the guard: the prepare pod ends, its exit code and its `prepared` line are read, the Secret is deleted by
name (a delete that the API server accepts is the proof, because the Role may not read one), the pod and its policy are
deleted and waited for, and only then is the checks pod made. If the Secret cannot be deleted, the verify ends as "could not
run" and no check runs. The kubelet runs init containers in order and stops at the first that fails, so the arm needs no
container of its own. A check gets three plain variables that name `/workspace` as git's safe directory, because the
claim's root belongs to root.

One time limit, from the call's start, covers both pods; each pod's own deadline is what is left of it. A pod that
cannot start (no node, no image, a configuration error) is named after the start timeout and the seal deadline, not at the
time limit. On a timeout or a stop the statuses and the last lines are read first and the pod is deleted after: a deleted
pod has no log. The check that ran at the limit gets no exit code. Tails are the last 200 lines, bounded as on Docker
(`CheckTail`). `removeVerify` deletes the pods first, then the Secrets, the policies and the claim, until none is
listed. Each attempt has its own Secrets, so a late removal of one attempt cannot take the credential of the next. The
Role may not list Secrets, so a cancel, a park and a release find the attempts by their claims (`VerifySecrets`): an
attempt's claim is made before its Secrets and deleted after them. A permit removes any verify leftover before it writes its mark, because a verify pod left on another node would
hold the handoff claim. A cancel deletes the Secret and leaves the verify's pods. A watchdog
does not cancel a build that somebody checks.

**Who owns a check** (artyomsv/code-spire#677). The row of a running check names its worker (`owner_id`) and the worker's last sign of life
(`owner_seen_at`, renewed with the lease heartbeat, every 30 s). Every 5 s each worker ends the checks that it owns and does not run any more,
and those whose owner was silent for longer than `SPIRE_RUN_ORPHAN_STALE_AFTER_SECONDS` (600), but not a silent check of a build that the other arm holds: it
could not remove its containers. It first makes itself the owner with one
conditional update, so of two workers one ends the check. An owner that lost its row makes nothing more and drops its result. A worker that
stops gives its checks up, and the next pass of a worker of the build's arm ends them. The watchdog takes the lock of the held build, and stops the build only when no worker
checks or publishes it (`HeldStops`). A claim that comes meanwhile waits. A silent check counts as in use until a worker took it over and answered for it. A
worker with the build lane off waits longer: it ends a check only after 12 times the stale time (2 hours) of silence, and only when its own arm holds the
build. After the same time the watchdog does not keep the build for the check any more. A build that was never finished follows the same thought: a worker of
its arm stops it and calls it abandoned after one stale time, one of the other arm, which can stop nothing there, only after 12.

An attempt removes only its own objects before it starts. It asks for its row before it makes anything, and again when its claim (Kubernetes) or its container
(Docker) exists and nothing with a credential has started. On Docker it also asks before the
start of the checks' egress proxy and of each check. Whoever takes the check over removes that claim or container, and without it no container with a credential
starts.

Two run workers of one version on one run namespace, or on one Docker daemon, do not harm each other's checks and publications. A second one gets work of its own when
the topic has a partition for it (§6B). Two of them ran live on Kubernetes (SEVERAL-WORKERS-ACCEPTANCE.md), and on one Docker daemon on 2026-12-26 (SEVERAL-DOCKER-HOSTS-ACCEPTANCE.md).

**One user of a held build at a time** (`HeldBuildUsers`, artyomsv/code-spire#667), on every arm. A check, a build that
starts from the held build and a publication each take one database lock per held build at their claim
(`HeldBuildRows`), and the claim says who is let in. On Docker they also share a second lock, of the build on their own host. It is taken by the name of the host and by the id of its daemon, because two names can be on one daemon.
A removal or a stop there has that one for itself while the daemon works, so no other host waits for the daemon (`lockForRemoval`). The claim says:

- A check is refused when the build is published or retired, or when another build starts from it. Its row is stored
  finished with "could not run" in the claim, and it made nothing.
- A build that starts from the held build is refused when that one is being published or waits for its removal, or when
  another build already starts from it. It is stored finished with `RUNTIME_UNAVAILABLE`, detail `held_build_in_use`, and nothing is created.
- A permit is judged as a whole first: its binding, head and time, a cancel, a revocation, and a build that starts from
  the same work. One that is not good publishes nothing and ends no check. Its time is read after the lock, and it waits
  for the lock no longer than it is valid.

Whoever is let in then ends the checks in its way: those that run, and those that ended and whose removal failed
(`runworker.work_verify.cleaned_at` is null). It removes each check until a removal succeeds that began after the row
said that the check is over: the row is written before the check's first object, so objects alone prove nothing. A
permit claims again after that. A build that waited asks again whether it was cancelled or revoked, and a check asks
again the same of the build it checks. A build that could
not end the check creates nothing and fails with `held_build_in_use`.

A check that is ended this way, or by a stop of its build, is reported as "could not run" and never as a failed check:
its exit code can be the kill's. A worker of another runtime arm cannot see the build's objects, so it leaves the
removal owed.

The wait gives up after 3 minutes, a permit's at its expiry if that is sooner, and nothing starts after that. A removal
that has already begun is not interrupted: on Kubernetes one can take a minute, so the answer can come that much later.

**The image of a check.** Each check can have an image of its own, and `VerifyUnitSpec.pull` is the login for it.
The run worker makes the images of checks with tools before this attempt has a container or a pod (`CheckImages`), one image for equal tools.
The claim row is there already, and what older attempts left is removed first. A pull from a registry comes later, just before its check: the prepare step
has run then, and so have the checks before it. So `check_image_unavailable` does not always mean that nothing ran.

| The command has | Docker | Kubernetes |
|---|---|---|
| a registry | saved there, and pulled by digest with its login | the same |
| no registry, or a login that cannot be opened | loaded into the daemon, and named by its image id | `check_image_unavailable` |

An image that cannot be made is `check_image_unavailable`, also on Docker when a registry is selected and refuses: the operator chose it, so its fault
is shown. An image that is already in the daemon is used only when its id is the one that this image must have: the digest of its
configuration, or of its manifest when the daemon has the containerd image store. A check never runs in the agent image in place of its own.

Image preparation, pulls and checks share one verify time limit. The unit gets the time left after the worker prepares the images
and confirms the verify is still wanted. If preparation times out or less than one second remains after that confirmation,
the worker returns `timed_out` with no checks. It logs one warning with the run ID and the seconds spent preparing images,
excluding the final confirmation. For example, `verify for run example timed out due to image preparation (59.250 seconds)`.
If at least one second remained when the images were ready and the final ownership check left less,
the warning identifies that check as the cause. The seconds still measure image preparation alone.
A later pull can also time out. Docker inspects local image IDs before checking the deadline.
A missing local image gives `check_image_unavailable` even if the deadline has passed.

On Docker, each check reports milliseconds from the container start request through exit or timeout.
Fetching its image and creating its container use the shared verify budget before that measurement begins.
The measurement ends before cleanup and log collection. A check skipped because its image could not be
fetched reports zero milliseconds. When a nonzero exit reaches the worker after the deadline, the worker
uses Docker’s finish time to check whether the container exited in time. It keeps the failure unless
Docker confirms the check finished at or after the deadline.

The drain, record age and quota stay the same. Each second the worker asks whether the build is still wanted and the check is still its own. Five
of these questions in a row may fail, for example while the database starts again. What was saved or loaded stays, so the next try does not make it again. No
lock of the database is held meanwhile, and two workers that make the same image write the same bytes.

That login is for the images that the run worker made for this verify (`ImagePull`), and for no other one. Docker pulls every other image with `SPIRE_RUN_REGISTRY_*`, the agent image
on the same registry too. An image that
was loaded into the daemon (`LocalImages`, Docker only) has no digest in a registry: its id names it, and it is never pulled. On Kubernetes
every image comes from a registry. A pod that names a pull Secret does not get the `imagePullSecrets` of the run namespace's default service
account, and a private agent or publisher image can need those. So the checks pod names them too, beside its own. The run worker may not read
the account: it takes them from the prepare pod of the attempt, which names none and so came back from the API server with those of the account (`AttemptPull`).
The pull Secret names each image by its host and its path and never by the host alone, so the kubelet does not offer the saved login for the agent image or the publisher image
on the same registry. It compares the start of the path: a repository whose name begins with `…/spire-check` gets the login too. Docker Hub works in the same way.
A publisher image that cannot be pulled for the seal keeps the pod from its start, and that is not `imageUnavailable`.
The owner of the pull Secret is the claim of the attempt alone. An older run worker that takes the attempt over does not know the Secret, but it
deletes the claim, and then the cluster deletes the Secret. With the anchor as a second owner it would stay until the build is released.
`VerifyRun.imageUnavailable` says that a check did not run because its image did not come; the checks before it keep their results.
That is a missing image, a refused login, or a registry that does not answer. Docker waits for 10 minutes. Kubernetes waits for 2
minutes after a refusal, and for `SPIRE_RUN_K8S_UNIT_START_TIMEOUT` when the kubelet says nothing. The time limit of the verify can
end each wait earlier, and then the reason is `timed_out`.
A pull that works but is slow looks the same on Kubernetes, because the kubelet says nothing while it pulls. Without another setting a pull of more
than 5 minutes reads as a missing image, and the kubelet pulls one image at a time, so the time that it pulls for another pod counts too. An
operator can raise `SPIRE_RUN_K8S_UNIT_START_TIMEOUT` (with the numbers that must follow it, deploy/README.md, "Slow storage"), use a registry near the cluster, or run
the check again: the node keeps the layers that it has completed.

**What the checks may open** follows the repository's internet setting (`VerifyUnitSpec.internet`, read from the held
build's own command). With no setting, and with Off, the checks pod's policy opens DNS only. With a list or with Open
the attempt has a third pod, `unit-<d>-verify-<a>-web` (role `verify-web`): the egress image as a web proxy with the
Secret `unit-<d>-env-verify-web-<a>`, which is its configuration and no credential. It is made after the prepare Secret,
pod and policy are gone, and the checks pod is made only once it listens. Its policy takes the checks pod of the same
attempt on port 8891 and reaches DNS and public addresses, and for a list the blocks opened for agents. The checks
policy adds that one port. The checks get the proxy variables, `JAVA_TOOL_OPTIONS`, the two `YARN_` variables and a host alias `spire-web`. The two
pods may be on two nodes. Behind a corporate proxy a list and Open are refused (`agent_internet_behind_corporate_proxy`).
On Docker, with no setting the check containers keep the default bridge; Off is network `none`; a list or Open is one
internal network and one egress proxy, both named for the attempt and removed with it.

**What this arm refuses.** It runs proxied units: reviews, specification and plan runs (since 2026-12-17; no inputs,
`SPIRE_RUN_CREDENTIAL_PROXY_MODE=ALL`), units that push at once, and a work item's builds (the first since 2026-12-18; a later plan step, a retried build and a
land fix since 2026-12-19). A build that starts from a checkpoint mounts the previous run's claim read-only in its
`fetch` init container, as the volume `checkpoint`, and its proxy pod mounts the same claim in `seal` so the scheduler
puts both pods where the claim is; a checkpoint that is gone or is being deleted is found before any object. Any other unit is
refused `BAD_COMMAND` before an object exists: `kubernetes_cannot_build` (a publisher other than `spire-publish-none`,
`spire-publish` and `spire-publish-held`, or a mount of another run's volume that is not the one checkpoint of a held build's clone), `kubernetes_held_unit_needs_a_hold`, `kubernetes_requires_credential_proxy`, `kubernetes_has_no_host_mounts`, `kubernetes_requires_fetch_host`,
`inputs_too_large_for_kubernetes` (768 KiB), `environment_too_large_for_kubernetes` and `image_not_pinned` (no tag,
`latest` or an empty tag, unless a digest pins it). The run namespace is never
the worker's own. There is no per-unit pid limit; the Docker arm's (`SPIRE_RUN_AGENT_MAX_TASKS` for an agent and a check, 512 for its helpers) has no equal here.

**How a unit ends when something breaks (slice 3).** An image problem fails the start after 120 s, or after the start
timeout when that is shorter, as `IMAGE_UNAVAILABLE`; an invalid image name fails it at once. A failed start deletes the whole unit; the anchor stays only when a
delete was refused. A pod with the `DisruptionTarget` condition, or a pod reason other than its deadline, is
`SANDBOX_LOST`, unless the agent had handed off (in a disrupted pod: the publisher exited 0 too) or the pod was evicted for
filling its own volume (then the agent's exit stays the outcome, and the
detail names the volume). The watchdog reads an abandoned unit once and stops an agent that still
runs (`salvageAbandoned`). A run worker that stops cancels its open read-only units (specification and plan runs too, on both arms) and reports each one `WORKER_FAILED`
(`worker_stopped`), sending every report before it waits for any; the next worker's watchdog removes what is left and
reports nothing. A review or draft unit that is lost after its answer reached the run worker (live, or by one more read of
the publisher's log) delivers that answer, as a run whose agent exited 0, unless the agent ended with its own non-zero
exit (not a kill by signal, 137 or 143): that exit decides, disrupted pod or not. A review whose agent has already
ended keeps its own result: the stop waits for that report with the time left of its budget (`SPIRE_RUN_SHUTDOWN_BUDGET`,
default 45 s, below the 90 s stop grace), and its unit is stopped and left for the next worker.

The unit was first live-proven on a local kind cluster with the run worker on the host (2026-11-29,
docs/factory/M5-SLICE1-ACCEPTANCE.md). Slice 2's node canary was measured by a probe pod on the homelab and on DOKS
(2026-11-30). The chart's deployment and its self-check ran in a homelab namespace and on `spired.dev` (2026-12-01,
docs/factory/M5-SLICE2-ACCEPTANCE.md), and the endings above on a local kind cluster (2026-12-14,
docs/factory/M5-SLICE3-ACCEPTANCE.md). DOKS is unproven (docs/UNVERIFIED.md). Design:
docs/superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md.

### 6B.4 The sign-in pod (M5 slice 5, ADR-052)

A Codex seat is signed in from the dashboard. On Docker one trusted container runs the harness's sign-in command and
the result file is copied out of the stopped container. Kubernetes has no such copy, and `exec` is refused, so the
file leaves the pod as ciphertext in a log line. One pod, `signin-<digest>`, in the run namespace:

```
Pod  signin-<d>   role=sign-in   restartPolicy Never   no service account token
  init       seal      (worker canary, node canary, cluster DNS control; no API canary)
             courier   (native sidecar; publisher image; --file <result path> --public-key <one-time key>)
  container  signin    (the agent image, pinned; the sign-in command as entrypoint; no environment)
  volume     result    (emptyDir, medium Memory, sizeLimit = the disk bytes; at the result path's parent;
                        writable in signin, read-only in courier)
Policy signin-<d>   owned by the pod   egress: DNS + TCP 443 to public addresses   no ingress   no port 80
```

- **The order.** The seal comes first and the courier second, so nothing that holds the file starts on an open
  network. The sign-in command starts after the seal. The worker creates the pod, then the policy (owned by the created
  pod), then waits for `signin` to run, within the unit start timeout plus the seal deadline and never past the wall
  clock. A seal that exits 3 is `network_policy_not_enforced`.
- **The policy.** DNS (cluster DNS, port 53) and TCP 443 to `0.0.0.0/0` except the private ranges and the denied CIDRs.
  The vendor's device flow needs the vendor's host, so the pod may reach any public address on 443. It is trusted: no
  repository, no workspace, no prompt and no ticket text (`SignInUnitSpec`). The pod carries no `dev.codespire/unit`
  label, so no run unit's policy applies to it.
- **The log.** The worker follows `signin`'s log for the link and the code, with terminal escapes stripped. A
  follower that cannot open its watch fails the start with a named reason, logged by the worker.
- **The result.** When `signin` exits, the kubelet sends `TERM` to the courier. It waits for `TERM`, then reads
  the file once and prints one line. The worker reads only the courier's log (128 KiB at most), accepts one `spire-sealed:none` or
  `spire-sealed:v1:` line and opens it with the private key it holds in memory. A courier that restarted is an arm
  fault, never a result.
- **The ends.** `awaitExit` reads `signin`'s state (`Observed`, `StillRunning`, or `Unobservable` when the pod is gone or
  the API cannot be read). `cancel` deletes the pod with 5 s grace. `destroy` deletes the pod and the policy by name
  and returns true only when a read finds the pod gone (30 s at most). `discover` finds pods with `role=sign-in` by
  their annotation and age, for the worker's sweep after a restart; the private keys do not survive one.
- **The pod's own deadline** is the wall clock plus the start timeout plus the seal deadline plus 60 s.
- **Ack, progress and heartbeat (PR #468).** The worker acks a sign-in command on receipt and runs it on its own thread, so
  a long wait never holds the Kafka record. It sends `Progress` for each step the arm sees (unit created, placed, seal
  running, seal passed, tool starting, waiting for the code), then waiting for approval and collecting, and repeats the
  current step every 20 s while it owns the sign-in. The orchestrator stores the step and the beat; a sign-in with a beat and
  none for 90 s ends `worker_lost`. On SIGTERM the worker cancels each owned pod and sends `worker_stopped`. A start failure
  after the pod exists is named: `image_unavailable`, `policy_not_enforced`, `start_window_spent`, `sign_in_unit_failed`.

Read in CI on kind with a script in place of the vendor's tool (docs/UNVERIFIED.md, "Seat sign-in on Kubernetes,
slice 5"). Not live-proven.

## 7. What leaves the pod, and how

**Nothing is extracted.** Every output leaves as a log stream, which Docker and Kubernetes both
provide natively — no `exec`, no file copy, no shared storage between pod and worker.

| # | From → To | What | Mechanism |
|---|---|---|---|
| 1 | worker → pod | RunSpec: image, argv, branch, base commit, credentials | pod/container spec |
| 2 | forge → `/workspace` | the repository | `git clone` (read token) |
| 3 | agent → `/handoff` | bundles | files on a shared volume |
| 4 | publisher → forge | the push | `git push` (write token) |
| 5 | agent → worker | NDJSON run events | container stdout |
| 6 | publisher → worker | `{"pushed":…,"changed":[…],"blocked":[…]}` | container stdout |

This is what keeps the worker **stateless**: it holds no run state and no filesystem, so any replica
can observe or salvage any run.

### 7.1 The agent's egress hosts (measured 2026-11-01)

The agent reaches the network only through its unit's egress proxy, which allows the hosts the harness
declares (`HarnessAdapter.egressHosts`). Codex's hosts were measured live in report mode on the dev stack
(`spire-test` #85 on a seat and #87 on an API key, every host on port 443, none refused):

| Host | Seat | API key |
|---|---|---|
| `chatgpt.com` | yes | yes |
| `ab.chatgpt.com` | yes | yes |
| `api.openai.com` | no | yes |
| `github.com` | no | yes |
| `sdmntprcentralus`, `sdmntprsouthcentralus`, `sdmntprwestus` `.oaiusercontent.com` | yes | no |

Some of these calls are features a run never needs. Every `codex exec` now carries
`-c features.plugins=false -c analytics.enabled=false`: plugins call `github.com`, `api.github.com` and
`chatgpt.com`, and analytics calls `ab.chatgpt.com`. A seat run also carries `-c features.apps=false` and, since
2026-12-30, `-c features.statsig_gates=false`: Codex 0.180.0 added a call to `/backend-api/wham/statsig/bootstrap`.
With them off, Codex declares:

- **API key:** `api.openai.com`.
- **Seat:** `chatgpt.com` only. Re-measured in harness reviews step 4 (`spire-test` #91, three seat runs): with
  apps, plugins and analytics off, a seat called no `oaiusercontent.com` content host. The step 5 live proof, in
  report mode, called `chatgpt.com` alone on a seat and `api.openai.com` alone on an API key
  (docs/factory/HARNESS-REVIEWS-5-ACCEPTANCE.md).

`auth.openai.com` is never declared: the orchestrator empties a seat's refresh token, so a run has nothing
to renew. Which paths a long run adds is not settled
(docs/UNVERIFIED.md).

In a model-proxied unit (§6B.1) these hosts are the model proxy's, not the agent's: the agent reaches only the model
proxy, the egress proxy records and enforces the model proxy's calls, and the model proxy itself narrows each host to
the route's paths. A redirect, a WebSocket upgrade and a seat's `oaiusercontent.com` content host have not been
measured through it (docs/UNVERIFIED.md).

---

## 8. Credentials

Two tokens, different scopes, different containers — **the design. Not what ships.**

> **Today one machine-account secret fills both slots.** `Credentials.scm` packs the
> same secret as the clone credential and the push credential, so the init container holds a token
> that can write. The isolation that DOES hold is the one the agent is on the other side of: the
> agent gets no git credential at all, JGit persists none under the workspace, and the remote is
> removed after the clone — so nothing the model can influence ever sees either. What is not yet
> true is the second line of defence, a clone token that could not push even if it leaked.
>
> Closing it needs a forge-specific read scope (a GitHub fine-grained PAT with `contents:read`,
> a GitLab `read_repository` token) packed as a second envelope. Tracked in
> `docs/UNVERIFIED.md` §E. A separate push credential is reserved by the design and is a field in
> no type today — the name appears in these documents and in zero Java files.

| Credential | Container | Scope | Notes |
|---|---|---|---|
| clone token | `fetch` init | read-only **by design; today the write token** | the AGENT never holds anything that can write; the init container currently does |
| model credential | `agent`, or the model proxy in a proxied unit | model API only | subscription `auth.json` or API key (ADR-031); in a proxied unit (§6B.1, every unit by default) the agent holds a placeholder and the model proxy holds the key, or only a seat's access token and account id |
| push token | `publish` | write, **machine account** (ADR-038) | never the review bot's |

The residual risk, stated rather than hidden: **a write credential lives in the run pod.** For a
self-hosted deployment on a cluster the operator controls, that is an accepted trade for a topology
with no shared storage and no stateful worker. What it buys back is that the credential is
unreachable *through git* — the realistic path — because the publisher never touches agent-controlled
directories.

---

## 9. Hard requirements this creates

1. **Cap the bundle size.** An agent can write an object bomb; an unbounded read is a
   denial-of-service on the publisher.
2. **The publisher never checks out a working tree.** Fetch, diff, push — object-level only.
3. **`/handoff` is read-only to the publisher**, and `/publish` is not mounted into the agent.
4. **`ca-certificates` in every agent image**, or every TLS call fails silently-ish.
5. **Kubernetes ≥ 1.29** for native sidecar termination. Below that, the publisher needs an explicit
   sentinel file to know the agent finished.
6. **The agent image carries the repository's toolchain**, or `verify` cannot run and back-pressure
   does not exist.
7. **Give the worker's container runtime a disk the fleet can afford to lose**, because on the
   Docker arm the unit's shared volumes are not bounded and cannot portably be.

   `RunUnitSpec.diskBytes` is enforced — memory, CPU, process count and now disk are all declared,
   and "unlimited is not a limit" refuses a spec without one. What differs is how much of it an arm
   can spend. A size-bounded **tmpfs** is the only enforcement that travels (a write past `size=`
   gets `ENOSPC`, identically on Docker Desktop for Windows and macOS, native Linux and rootless
   Docker). On **Kubernetes** (corrected 2026-11-29) the shared `workspace` and `handoff` volumes are
   `emptyDir` on **node disk** with `sizeLimit` = `diskBytes`, not memory: tmpfs pages are charged to the
   memory limit, and a large clone could OOM the publisher before it filled the mount. Only the agent's
   `/tmp` is a memory-backed `emptyDir` (`medium: Memory`, `sizeLimit`), as on Docker. A volume past its
   `sizeLimit` does not give `ENOSPC`: the kubelet evicts the pod, and the run ends `SANDBOX_LOST` with its
   logs gone. What `/tmp` holds, up to 2 GiB, is taken from the agent's memory limit (`SPIRE_RUN_AGENT_MEMORY_MIB`, chart
   `runWorker.runs.limits.memory`). At the default of 4 GiB a full `/tmp` leaves about 2 GiB; a lower limit can be used up
   before `/tmp` reaches its own size.

   On **Docker** it covers `/tmp` only. Two things were measured rather than assumed:
   `--storage-opt size=` needs xfs with `pquota` and so fails at container creation on Docker
   Desktop (overlay2 on ext4); and a tmpfs-backed local volume is dropped when the last container
   using it stops, so a tmpfs `/workspace` would wipe the clone between `init` exiting and the agent
   starting — §3's ordering makes those sequential. A broken run in place of an unbounded one.

   So until a keeper container or an overlapped init lands
   (`techdebt/spire-runtime-docker/2-3-…`), one run can still fill the daemon's disk and take every
   concurrent run with it. Run that daemon on a dedicated disk, or on an xfs `pquota` root so
   `--storage-opt size=` becomes available. **This is a deployment property this project cannot
   enforce in code**, which is what this section is for.

---

## 10. Token usage is telemetry — except where it now gates spend

> **Corrected 2026-09-02 (M1 Task 4).** This section was written when nothing read a run's usage,
> and its title said so. A run now writes to `llm_charge`, and `SpendWindow` reads that ledger with
> no subject filter — so the number below IS an input to a refusal decision, for runs and for
> reviews alike. Everything the section says about *why* usage is worth having still holds; what
> changed is that it is no longer only telemetry, and the trust question that raises is stated at
> the end of this section rather than left implied.

An earlier draft called incremental usage reporting an open question that blocked M1, on the grounds
that a killed run's spend would go unrecorded. **That framing is wrong for the mode this deployment
actually runs in.**

Codex is used on a **subscription**. There is no per-token bill, so a run that dies before reporting
its usage has not lost anyone money — the money was a flat fee already paid. `pricing_mode` is
`UNMETERED` (ADR-031), and ADR-023's rule still applies for a smaller reason: a missing count is
recorded as **UNKNOWN**, never as zero, because zero would be a claim nobody measured.

### What usage is still worth having

| Purpose | Why it matters under a subscription |
|---|---|
| **Substitute headline metric** | "Cost per merged pull request" is meaningless when cost is a flat fee. **Tokens — or runs — per merged pull request** is the analogue, and it is the number that tells an operator whether the factory is getting better or just busier. |
| **Waste detection** | A run that burned 200k tokens and produced nothing is a strong signal even when it "cost nothing". |
| **Cross-arm comparison** | The moment a metered arm exists (pi on an API key), comparable numbers are needed to choose between them. |
| **Future API-key mode** | ADR-031 requires every arm to also work on an API key. In that mode this becomes accounting again — for that mode only. |

**What it is NOT needed for:** credential rotation. The pool rotates on the vendor's own
rate-limit/quota response, not on a token count, so the operationally important mechanism does not
depend on this at all.

### The cheap mechanism, which fits the design already

**Usage rides the checkpoint stream, exactly like commits.** The agent container writes the
last-known usage beside each bundle in `/handoff`, so a killed pod still leaves whatever was known at
the last checkpoint. For a harness that reports per turn, that captures nearly everything; for one
that reports only at the end, it captures nothing — and records UNKNOWN, honestly.

Costs nothing to build, and it means the answer to "does Codex report incrementally" changes how much
data we get rather than whether the mechanism exists.

### Measured — 2026-09-01, codex-cli 0.146.0

**Usage is reported on `turn.completed`, one report per turn.** That much is measured. So a run
killed mid-turn loses only the turn in flight, and the `/handoff` mechanism above captures the rest.

**Whether each report is CUMULATIVE or an INCREMENT is not measured — it is inferred**, and the
distinction is flagged here rather than buried because the two readings differ by a factor of
roughly the turn count. Both captured runs contained exactly one turn, and a single-turn
observation cannot tell the two apart: it takes counts growing across two turns of one real run.
`CodexAdapter.usage()` takes the **last** report, which is correct under the cumulative reading and
under-reports a multi-turn run under the other.

Rather than leave the assumption unguarded, the adapter **falsifies it where it can**: cumulative
totals are non-decreasing, so a report smaller than one before it disproves the reading, and the run
is then recorded as an unreconciled `TOTAL` instead of silently taking whichever number the
assumption selects. That converts a wrong guess into a visible degradation. It does not convert it
into a right answer — a multi-turn run is still the measurement needed.

The real event vocabulary, captured from two live runs rather than read from documentation:

| Envelope `type` | Nested `item.type` | Carries |
|---|---|---|
| `thread.started` | — | `thread_id` |
| `turn.started` | — | nothing |
| `item.started` | `command_execution` | `command`, `aggregated_output`, `exit_code` (null while running), `status` |
| `item.completed` | `command_execution` | same, with a real `exit_code` |
| `item.completed` | `agent_message` | `text` |
| `turn.completed` | — | `usage{input_tokens, cached_input_tokens, cache_write_input_tokens, output_tokens, reasoning_output_tokens}` |
| `error` | — | `message` (documented envelope; not observed in these runs) |

**Three things this overturned in the M0 plan**, each of which would have shipped as a silent defect:

- **The planned usage envelope does not exist.** Task 2 specified `{"type":"token_count",…}`.
  `parse` written to that would have extracted usage from *no run at all* — the ledger recording
  UNKNOWN forever while the feature looked installed.
- **`command_execution` arrives twice**, started and completed. Mapping both to one event kind
  doubles every shell command on an operator's timeline.
- **Cached tokens are a subset, and the numbers are large.** One measured turn reported
  `input_tokens: 14064` of which `cached_input_tokens: 9984`. Recording both raw gives 24048 for a
  call that used 14064 — a 71% overstatement, worst on the runs that were cheapest.
  `TokenUsageMapper.openAi` in spire-llm already subtracts for this reason; `CodexAdapter` follows it.

- **Cache writes are a subset of input too (measured 2026-09-27).** The first run to report a
  non-zero `cache_write_input_tokens` (work item 38, an API-key build with 11 tool calls) settled it.
  Its Codex session log gives `total_tokens` equal to input plus output, and one turn's
  `input_tokens: 14804` is `cached_input_tokens: 14616` + `cache_write_input_tokens: 185` + 3
  plain. The adapter had read the cache write as *additional*, as Anthropic reports cache creation;
  that billed the run's 14801 cache-write tokens twice and recorded its cost about 43% above what it
  was. `CodexAdapter` now subtracts both parts from input, and a turn whose parts add up to more
  than input degrades to an unreconciled total.

**Two limits left open, deliberately.** The cumulative-versus-incremental question above is the
first. Second, the `--json` stream carries **no total**, so the independent cross-check
`TokenUsageMapper` performs against `totalTokenCount()` is unavailable here — a mis-partition cannot
be caught by arithmetic, only by a contradiction between the vendor's own fields. The session log
Codex writes in the agent's home does carry `total_tokens`, which is how the cache-write reading
was settled; the adapter does not read that file.

**What would settle the first: one deliberate multi-turn run**, captured with `--json`, its
`turn.completed` lines compared against each other. That is a run to make on purpose, not a thing to
wait for. Until it exists, the cumulative reading may not be cited as measured — and this section is
the record of which is which.

**Version note.** The plan states its flag set was verified against codex-cli **0.152.0**; the
binary available for this measurement was **0.146.0**. Every flag the adapter uses was re-checked
against `codex exec --help` on 0.146.0 and is present. `--ask-for-approval` is absent on both.

---


### Where this number comes from, and why that matters now

**The agent reports its own usage.** The harness adapter parses it from the agent container's
stdout, and the agent runs shell at full access inside that container by design — so the count is
self-reported by the least trusted component in the system. That was harmless while it was
telemetry. It is not harmless now that it moves a cap.

Two directions, both reachable by a prompt-injected or simply buggy agent writing a plausible usage
line to its own stdout:

- **Over-report.** On a metered model a fabricated multi-billion-token count prices high enough for
  `SpendGate` to answer `CAP_REACHED` for every paid call until the rolling window drains — which
  takes out the reviewer as well as the factory. One run, denying service to the whole deployment.
- **Under-report.** A smaller later figure trips the harness's own shrink detection, degrading the
  run to an `UNKNOWN` line whose cost is NULL and therefore skipped by `SUM`. The run's real spend
  leaves the money axis; only the call count still sees it.

**`SPIRE_RUN_MAX_REPORTED_TOKENS` bounds the first of those.** A run reporting more than the
ceiling has its usage recorded as `UNKNOWN` rather than priced, so a fabricated number cannot buy
a deployment-wide refusal. Unset means unlimited, matching every other cap in ADR-025 — this is a
hardening control an operator opts into with a number only they can know, not a correctness
control with a default the code could invent.

The under-report direction is **not** closed, and cannot be from inside: nothing in the run unit
can distinguish an honest small report from a dishonest one. Only reconciliation against the
provider's own billing or usage API can, and that is tracked as debt rather than claimed here. The
call-count axis is the partial mitigation that already exists — it counts a run whatever the run
says it spent, which is exactly why ADR-025 insisted on having both axes.

## 11. Appendix — the verified agent image

This is the image the §1 results were produced with. It is the starting point for
`spire-agent-codex`, not a sketch.

```dockerfile
FROM node:22-bookworm-slim

# ca-certificates is NOT optional. Without it every TLS call fails
# "invalid peer certificate: UnknownIssuer", and Codex retries silently rather than saying why.
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends \
        ca-certificates git openssh-client \
    && rm -rf /var/lib/apt/lists/*

RUN npm i -g @openai/codex && npm cache clean --force

RUN useradd -m -u 1001 -s /bin/bash agent
USER 1001:1001
ENV HOME=/home/agent SPIRE_WORKSPACE=/workspace
WORKDIR /workspace
```

The shipped image is `deploy/agent/codex/Dockerfile`, which is this appendix plus the entrypoint.
**`deploy/agent/spire-agent-entrypoint.sh` is the image contract in executable form**: it runs the
harness argv it is given with the prompt on stdin (from `$SPIRE_PROMPT`, written to a file outside
the working tree and unset before the harness starts, so an autosave can never commit it), commits
anything dirty and bundles `$SPIRE_BASE_COMMIT..HEAD` onto `/handoff` every `$SPIRE_AUTOSAVE_SECONDS`
(§5) and once more when the harness exits (§4.1), and writes `DONE` last. Bundles are written to a
dotted temp name and renamed, so a half-written file never matches `*.bundle`. The mount points are
created in the image owned by the agent user, because a fresh named volume inherits the ownership of
the directory it is mounted over — without that the volume is root's and the agent cannot write its
own workspace. The **repository's own toolchain** (§1.4) remains the operator's image to build `FROM`
this one.

Subscription auth is supplied by copying the operator's `auth.json` into `$HOME/.codex/` at start —
mounted read-only from the registry and copied, because Codex refreshes the token and needs the file
writable.

## 12. What this changes elsewhere

| Document | Change |
|---|---|
| [ARCHITECTURE.md](./ARCHITECTURE.md) §7 | the bind-mount sketch is superseded by this document |
| [MODULES.md](./MODULES.md) | `spire-workspace` runs in the **publisher image**, not the worker; new `spire-publisher` |
| [EXECUTION-LAYER.md](./EXECUTION-LAYER.md) §5.1 | the Landlock probe is replaced by the measured bubblewrap result |
| [ROADMAP.md](./ROADMAP.md) M0 | Tasks 3, 6 and 8 of the M0 plan are reworked around this topology |
| `SECURITY.md` | the git-config execution class, and the two-token split |
