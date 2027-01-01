# The agent image contract (FR-F13)

A run unit's agent container is **your** image. Code Spire ships two reference ones
(`deploy/agent/codex/Dockerfile`, and `deploy/agent/claude-code/Dockerfile` for Claude Code reviews) and they are
references, never a requirement: any image that satisfies the clauses below can run a factory job.

The Claude Code image is opt-in: `SPIRE_FACTORY_AGENT_IMAGE_CLAUDE_CODE` unset leaves it at `none`, which the
orchestrator reads as not configured. It reviews pull requests only, behind the per-run model proxy, and pays with an
Anthropic API key.

> NOT ALLOWED — kept for history only. Anthropic's terms forbid a third-party product to route requests
> through a Claude subscription or to hold claude.ai tokens:
> https://code.claude.com/docs/en/legal-and-compliance (read 2026-11-08). Claude Code pays with an API key.

This page is the contract. `spire-agent-image verify <image>` checks it, and
`ContractAndCheckerAgreeTest` fails the build if this page and that command ever disagree — every
clause here has a check, and no check is undocumented.

## Why the report has two halves

The command reports **verified** clauses and **declared** clauses separately, and never mixes them.

A verified clause is one the checker actually proved, by inspecting the image or by running it. A
declared clause is one the image *claims* through a label and the checker **cannot** prove — because
proving it would need something the checker does not have, most often your repository.

A conformance report that blends the two is a report you cannot act on. "Toolchain: OK" reads as
proof; if it only means "the label was present", then an image that declares a toolchain it does not
have passes, and the first thing that notices is a run that has already been paid for.

---

## The run-time interface

These are the six variables a run sets and the three your entrypoint exports, and the handoff clauses below are only passable
by an image that honours them. An earlier version of this page listed the clauses and not the
interface — so an image written from the contract ALONE failed three of them with nothing here
to explain why. A contract that is not sufficient to build against is not doing its job.

| Variable | Meaning |
|---|---|
| `SPIRE_PROMPT` | The work item. Your entrypoint must deliver it to the harness on **stdin**, and must not put it on argv. |
| `SPIRE_WORKSPACE` | The checkout to work in. `/workspace` unless set. |
| `SPIRE_HANDOFF` | Where bundles and `DONE` are written. `/handoff` unless set. |
| `SPIRE_BASE_COMMIT` | The commit the workspace starts at. **Required** — a bundle is `$SPIRE_BASE_COMMIT..HEAD` and there is no safe guess, so the reference entrypoint refuses to start without it. |
| `SPIRE_AUTOSAVE_SECONDS` | How often to checkpoint while the harness runs. A default is fine. |
| `SPIRE_SUMMARY` | **Exported by your entrypoint, not given to it.** A path OUTSIDE the workspace that the harness may write one line to: what it changed, in its own words. Your final checkpoint uses that line as its commit message; a mid-run one must not, because nothing has been summarised yet. Absent or blank falls back to a generic message. |
| `SPIRE_ARTIFACT` | **Exported by your entrypoint, not given to it.** A path OUTSIDE the workspace where a specification or plan run writes its result. After the final checkpoint and before `DONE`, your entrypoint copies it, if it exists, to `$SPIRE_HANDOFF/artifact.md`. Capped at 32 KiB, or at `SPIRE_ARTIFACT_MAX_BYTES` when a run sets it. Control characters other than newline and tab are dropped; text that still passes one 64 Ki-character outcome line once JSON-escaped is refused as `TOO_LARGE`. |
| `SPIRE_ARTIFACT_MAX_BYTES` | The artifact's cap in bytes, set only on a review run (262144, `RunReviewArtifact.MAX_TEXT_BYTES`): a review's answer may be larger than a draft's. Your entrypoint copies at most one byte past it, so an oversize stays detectable. Unset means 32768; the reference entrypoint also keeps 32768, with one line on stderr, for a value that is not a positive integer. |
| `SPIRE_STEP_SUMMARY` | **Exported by your entrypoint, not given to it.** A path OUTSIDE the workspace where a plan step writes its decisions as one JSON object, `{"decisions": [...], "alternativesRejected": [...], "deviations": [...]}`, each a list of strings. Copied, if it exists, to `$SPIRE_HANDOFF/step-summary.json` before each bundle is given its `.bundle` name, and again before `DONE`: a publisher that refuses a bundle reads the summary at once and does not wait for `DONE`. Capped at 8 KiB; the run worker keeps at most 20 items of 500 characters per list. |

Every plan step's prompt names `SPIRE_STEP_SUMMARY`, gives that shape and those limits, and asks for the file also
when the step changed nothing; it names no path, for the same reason as `SPIRE_SUMMARY`.

Everything the dispatched prompt says about `SPIRE_SUMMARY` is written against this contract, so an
image that does not export it simply gets the fallback message — no run fails over it. Keep the file
out of the working tree for the same reason the prompt is kept out: an autosave must never commit it.

`SPIRE_ARTIFACT` and `SPIRE_STEP_SUMMARY` are optional in the same way, with one difference: a
specification or plan run whose artifact never reaches the handoff fails (`ARTIFACT_MISSING`), and a
plan step without a summary completes with "no decisions recorded". The publisher reads both handoff
files as **regular files only, never followed**: a link, a pipe, a directory, a file over its cap or
text that is not UTF-8 is refused, never read. So copy the content, never the link: the reference
entrypoint uses `head -c` (the cap plus one byte, so an oversize is still refused rather than
truncated) into a temporary name on the handoff and renames it into place.

The harness argv arrives as the container **command**, so your entrypoint receives it as
`$@` and runs it. Everything else — committing, bundling, writing `DONE` —
is the entrypoint's job. `deploy/agent/spire-agent-entrypoint.sh` is a working
implementation you may copy or replace.

A review run also mounts `/inputs` **read-only**: the files the prompt names (`context.md`, and on a re-review
`prior-findings.md`), owned by root with mode `0444`. Your image must not need to write there, nor need the
directory to exist outside a review run; any image whose run user can read a world-readable file can read them.

---

## Verified clauses

Each has a stable id. `spire-agent-image verify` prints the id, so a failure is greppable.

### `entrypoint` — the image has an entrypoint

The image must declare an `ENTRYPOINT`. Code Spire passes the harness argv as the container's
command, so an image with no entrypoint runs the harness directly and none of the handoff protocol
below happens — the run produces nothing and reports success.

*Verified by:* reading the image config.

### `non-root` — the image does not run as root

`USER` must be set to something other than `root` or `0`. The agent container runs untrusted model
output at full shell access; root in the container is a materially larger blast radius against the
kernel, and the reference image uses uid 1001.

USER must be numeric (uid), e.g. 1001, optionally with a group (`1001:1001`). A name such as `agent` is
refused: Kubernetes checks `runAsNonRoot` against the image's uid and cannot check a name, so the container would
never start there.

*Verified by:* reading the image config.

### `mount-points` — `/workspace` and `/handoff` exist and belong to the run user

Both directories must exist in the image and be owned by the uid the image runs as. A fresh named
volume mounted onto a directory inherits that directory's ownership — so if they are root's, the
agent cannot write its own workspace and cannot produce a bundle. The symptom is a run that clones
correctly and then does nothing.

*Verified by:* running the image and testing that the run user both owns and can write them.
Ownership as well as writability, because root can write a 1001-owned directory — so
writability alone passes the one image where the mismatch is real, and that mismatch is exactly
what makes git refuse the workspace as dubiously owned.

On Kubernetes the image cannot meet this: the kubelet creates an emptyDir as `root:root 0777` whatever the image
says. The Kubernetes arm therefore puts `safe.directory` for each directory init wrote into the agent's environment
Secret (`GIT_CONFIG_COUNT`, `GIT_CONFIG_KEY_<n>`, `GIT_CONFIG_VALUE_<n>`). These override any `GIT_CONFIG_*` the
image's own `ENV` sets, so an image keeps its git configuration in `/etc/gitconfig`, not in `GIT_CONFIG_*` variables.
The image's git must honour `safe.directory` from the command scope (`-c` and these variables), which older git does
not: Ubuntu 22.04's 2.34 reads it only from system and global config. The Codex and Claude Code images carry Debian
trixie's git 2.47, which honours it (live run on 2026-12-16).

### `git` — a git binary is on `PATH`

The handoff is git bundles. Without `git` the entrypoint's `checkpoint` silently produces nothing,
which reads as "the agent made no changes".

*Verified by:* running the image.

### `ca-certificates` — the image has a system trust store

Without it every TLS call fails with `invalid peer certificate: UnknownIssuer`, and at least one
harness retries silently rather than saying why (RUN-TOPOLOGY §9.4). A corporate deployment replaces
this store at run time (FR-F14), but an image with none at all fails before that can help.

*Verified by:* running the image.

### `shell` — the image has `/bin/sh`

Verify (M4) runs each of the repository's check commands in this image as `/bin/sh -c <command>`, with
your entrypoint overridden (a check with tools of its own runs in another image), so a check is the operator's command line and nothing else. Without a shell
every check fails to start, and the build is reported as unverified, never as passed.

*Verified by:* running the image.

### `uid-1001` — the image runs as uid 1001

The verify workspace is a clean copy of the build's checkpoint, written by the publisher image as uid
1001. A check that runs as another uid cannot write its build output there. The contract asks for 1001
exactly, not merely "not root".

*Verified by:* running the image.

### `prompt-on-stdin` — the harness receives the prompt on stdin

The work item reaches the harness on standard input, never on argv. A prompt on argv is visible in the host's process list to every user on the machine, can be swept
into a commit by the autosave, and sits where a quoting mistake becomes command injection. It is
NOT about `docker inspect`, which prints the environment too — an earlier version
of this page gave that as the reason, and it does not hold.

*Verified by:* running the image with a stub harness that echoes what it read.

### `handoff-bundles` — commits leave as bundles on `/handoff`

When the harness exits, the entrypoint must write at least one `*.bundle` to `/handoff` for any
commit the harness made. The agent container holds no git credential, so a bundle is the only way
work leaves it.

A run that starts from a checkpoint (a later plan step, or a retry) has commits since
`$SPIRE_BASE_COMMIT` before the harness runs, so it must write a bundle even when the harness made
none. The reference entrypoint does, because it always bundles `$SPIRE_BASE_COMMIT..HEAD`. Without
one the run holds nothing and fails as `PUBLISHER_FAILED "no observed checkpoint"`; only a run from
the base is reported empty.

*Verified by:* running the image with a stub harness that makes one commit.

### `handoff-done-last` — `DONE` is written after the last bundle

The publisher treats `DONE` as "the agent has finished and everything it produced is here". Written
early, the publisher drains and exits while the final bundle is still being written, and the run
reports the previous checkpoint as its result.

*Verified by:* running the image and comparing modification order.

### `handoff-files` — the artifact and step summary reach `/handoff` before `DONE`

When the harness wrote `$SPIRE_ARTIFACT` or `$SPIRE_STEP_SUMMARY`, the entrypoint must copy each to
`/handoff/artifact.md` and `/handoff/step-summary.json` as a regular file, before it writes `DONE`. The
publisher reads them when `DONE` appears and then exits, so a file copied later is never read, and a
link is refused rather than followed.

Copy the step summary before each bundle too. The checker does not test that: an image that copies it only before `DONE`
passes, and a refused build then shows no summary.

*Verified by:* running the image with a stub harness that writes both files, then checking that each
is a regular file on `/handoff` and no newer than `DONE`. Compared to the nanosecond; a tie passes,
because a conforming entrypoint can write its last file and `DONE` within one tick of the file
system's clock.

---

## Declared clauses

These are labels. The checker reports whether the label is present and **never** reports it as
verified.

### `toolchain` — `dev.codespire.agent.toolchain`

What the image can build. The reference Codex image declares `node`; an image for a Java repository would
declare something else. The published `spire-agent-codex-java25` declares `java25`. An operator lists such
an image by name in `SPIRE_FACTORY_TOOLCHAIN_IMAGES`, and a repository's build setup picks the name (deploy/README.md, "Builds that compile Java"); the
orchestrator does not compare the name with this label. An image that declares nothing is reported as `(no label)` and still conforms — nothing checked it either way.

*Why it cannot be verified:* "carries the repository's toolchain" is a claim about a pairing of an
image and a repository. The checker has the image and no repository, so any generic check it could
run — is there a compiler? — would pass for images that cannot build your code and fail for images
that can.

### `harness` — `dev.codespire.agent.harness`

Which harness the image provides, matching a `HarnessAdapter` name (`codex`, `claude_code`).

*Why it cannot be verified:* the checker can see that *a* command exists; it cannot tell whether it
behaves as that harness without a model credential and a paid call. Running one to find out would
make a conformance check cost money.

### `models` — `dev.codespire.agent.models`

Which models this image's harness can run, and which thinking levels each one allows. **Base64 of a
JSON array**, one object per model:

| Key | Meaning |
|---|---|
| `s` | slug — what the harness is given as its model name |
| `n` | display name — what an operator reads |
| `d` | that model's own default thinking level |
| `e` | the thinking levels this model allows |
| `v` | `list` or `hide` — the vendor's own "show this one" flag |
| `p` | the vendor's own ordering |

*Why base64:* the value is JSON, and it has to survive a Dockerfile, a shell, `docker inspect` output
and a Kubernetes manifest without a quote being eaten anywhere. `spire-agent-image verify` decodes it
before printing, so a report shows JSON rather than base64.

*Why the factory needs it:* without it, a build setup can only offer every model somebody typed into
the LLM catalogue — and those are different lists. Measured on 2026-09-18, the reference image's Codex
and this deployment's catalogue had **two models in common**, so the screen offered models that could
not run and hid every one that could.

*Why a label and not a question:* asking the image means running it, and on Kubernetes that means
scheduling a pod to fill in a dropdown. Reading an image's labels is the one thing every runtime must
already do, because it cannot pull otherwise.

*Why it cannot drift:* the value is generated FROM the binary in the image, during the build that
installs it, and sealed into the same artifact. A new CLI version produces a new image and a new
label; they ship or fail together.

*Why it cannot be verified:* proving a model runs means calling the vendor once per model, with a
credential, for money.

**An image without it still conforms.** The factory then has no model list for that image and says so,
rather than guessing. `deploy/agent/build-codex.sh` is what produces it for the reference image — a
plain `docker build` of the same Dockerfile leaves it empty, because a `LABEL` cannot read a `RUN`'s
output and the value must exist before the build that carries it.

The label is declared, never required. The Claude Code image ships without it: Claude Code has no command that
prints its models, and it runs any Anthropic API model by name, so the orchestrator takes that harness's offer from
the model catalog instead (`HarnessPolicy.offersFromCatalog`): every enabled `anthropic` model in
`ai-catalog/v1/catalog.yaml` and in Settings → AI providers → Models, at the thinking levels the catalog's `harness`
block states for it (none without one). A new Claude model is a catalog change, not an image rebuild, and a
name of another vendor is refused `model_not_run_by_harness`. (Until 2026-11-20
the list was a hand-kept `deploy/agent/claude-code/models.json` baked in by `build-claude-code.sh`.)

---

## What conformance does not promise

Passing every clause means the image can participate in the protocol. It does not mean a run will
succeed: the toolchain may be wrong for the repository, the harness may be misconfigured, and the
model may refuse. Those are run outcomes, and the factory reports them as such.
