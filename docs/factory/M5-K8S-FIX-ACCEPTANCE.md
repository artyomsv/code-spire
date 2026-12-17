# The factory on Kubernetes, step 2: acceptance record

A run that pushes, on a Kubernetes run worker, has its live proof for everything except the model
([design](../superpowers/specs/2026-12-17-factory-on-kubernetes-step-2-design.md), ADR-052 and ADR-039 amended 2026-12-17).

The live checks ran on 2026-12-17, on the operator's machine, for PR artyomsv/code-spire#588.

- **Cluster:** the kind cluster of [slice 3](M5-SLICE3-ACCEPTANCE.md), Kubernetes v1.37.0, Calico v3.31.0, one node, storage
  class `standard` (local-path).
- **Run worker:** the chart's templates with the image names replaced by a run worker and a publisher built from commit
  `14b67c85` on that machine. The one code change after it keeps Codex's error text (below).
- **Other unit images:** `spire-model-proxy` and `spire-egress-proxy` at `sha-53a0228`, `spire-agent-codex:0.1.4`, from GHCR.
- **Rest of the stack:** the dev stack on Docker, repository `artyomsv/spire-test`. Each run was a `/fix` reply to a finding.

**The agent was a stand-in in every run that pushed.** `/fix` pays with an API key only, and OpenAI refuses the one at hand for
Codex. The first three runs show that refusal. For the others the node's agent image had its `codex` command replaced: a
fix makes one real edit with `sed` and calls no model; a login and a review still go to the real Codex. The entrypoint, its
commits and bundles, the clone, the disk, the publisher and the push are the real ones.

## The live checks

Times are UTC.

| Check | What was done | Result |
|---|---|---|
| A model that refuses | artyomsv/spire-test#122 to artyomsv/spire-test#124, the real Codex on an API key | the vendor answered 400; the publisher pod ran and said `nothing_to_publish`; `MODEL_UNAVAILABLE` kept as the cause; nothing left |
| A push | artyomsv/spire-test#127 | 80 s from dispatch to result; the commit is on the pull request; the publisher pod was made 2.6 s after the agent ended, ran for 11 s and used 83 MB at most in one-second samples |
| The credentials | the Secrets in the run namespace, listed about 4 times a second | the clone's was gone 0.3 s after the agent was first seen running; the publisher's was first seen after the agent had ended, and gone about 1 s after the publisher ended |
| A refused path | artyomsv/spire-test#131, the stand-in also added a workflow file | `push_gate_refused` naming the file; no commit |
| A worker stopped while the agent works | artyomsv/spire-test#125, the worker's pod deleted | `worker_stopped` 1.5 s later; no commit |
| A cancel while the agent works | artyomsv/spire-test#126, the cancel put on `cs.run-control` by hand | `CANCELLED` 7 s later; no commit |
| A worker killed while the publisher works | artyomsv/spire-test#129, the worker's pod deleted with no grace | the commit was pushed all the same; the next worker reported it 10 minutes later as `delivered_unfinished` with the branch; nothing left |
| The next review | artyomsv/spire-test#127 and artyomsv/spire-test#129 | each push was re-reviewed on the same worker, on the real Codex |

After a cancel or a worker stop the pods and Secrets go at once. The claim, the anchor and the policies stay until the
watchdog's sweep, up to about 10 minutes, and count against the quota of 4 claims until then.

**An attached disk between two nodes** was measured without Code Spire, in a test namespace of a homelab cluster (k3s v1.36.2,
Longhorn): two pods with the units' security settings, one claim. The first wrote a file as user 1001 and ended; its ended
pod stayed. The second, on another node, read the file through a read-only mount 35 s after it was made. The cluster first
logged `Multi-Attach error` and one failed attach, then attached the disk. The namespace and the disk were deleted.

**A fault found here.** A run the vendor refuses said only "exit 1, no output". `CodexOutcomes` can name the error since
slice 4, but `RunEventFold` dropped the error event before it got there, so no real run ever showed it. The fold now keeps the
last one; proven by a test, not live.

## The checks in CI

- `PushingUnitIT` runs the three pods on kind with the chart's own Role, on Calico and on Cilium, with a stand-in publisher.
- **The guards.** One commit broke eleven lines. Thirteen tests turned red, at least one for each line, and it was reverted.

## What this proof does not cover

- A fix written by a model on Kubernetes, and what it costs.
- A whole run on an attached disk or with the publisher on another node; DOKS; `spired.dev`.
- A large repository, a full claim quota, two run workers (docs/UNVERIFIED.md).
