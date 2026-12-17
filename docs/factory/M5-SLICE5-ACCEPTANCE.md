# M5 slice 5 acceptance record: a Codex seat signed in on Kubernetes pays for a review

M5 slice 5, "a Kubernetes sign-in runtime", has its live proof on a local cluster
([plan](../superpowers/plans/2026-12-01-m5-slice5-seat-signin.md), ADR-052 "Amended 2026-12-01",
[RUN-TOPOLOGY.md](RUN-TOPOLOGY.md) §6B.4). A Codex seat was signed in from the dashboard through one pod in the run
namespace. The pod and its objects were gone afterwards, no log held a token, and the seat then paid for a review.

The slice was built in PR artyomsv/code-spire#467 and PR artyomsv/code-spire#468. The design's two live criteria are
M5-AC-21 (a sign-in from the dashboard; the pod's log holds no token; the pod is gone afterwards) and M5-AC-22 (a review
on that seat at cost 0), in docs/superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md. Both name
`spired.dev`; this proof ran on the operator's machine, and `spired.dev` is the operator's step (docs/ROADMAP.md,
step 1.2).

The proof ran on 2026-12-15 and 2026-12-17.

- **Cluster:** the local kind cluster `spire-slice3`: kind v0.33.0, `kindest/node:v1.37.0`, Calico v3.31.0, one node,
  on Docker Desktop.
- **Run worker:** in the cluster, from the chart's templates. Image `ghcr.io/artyomsv/spire-run-worker:sha-0e49d22` for
  the first sign-in, `sha-f8eceec` (master `f8eceec1`) for the second.
- **Unit images:** `ghcr.io/artyomsv/spire-agent-codex:0.1.4`; the publisher, which holds the courier, at `sha-53a0228`.
- **Rest of the stack:** the dev stack on Docker, rebuilt from master, as in [slice 3's record](M5-SLICE3-ACCEPTANCE.md).

## The checks

Times are UTC.

| Check | What was done | Result |
|---|---|---|
| AC-21, a sign-in | 2026-12-15 20:22: Settings → Harness credentials → Sign in with a Codex subscription, name `TEST-k8s-seat`; the operator approved the device code | every step shown on screen: unit created, placed on a node, checking the network lock, network lock holds, starting the sign-in tool, waiting for the code, waiting for approval, saving. `harness_sign_in` `COMPLETE` at 20:23:15 |
| One seat per account | the same OpenAI account was already the seat `factory-seat-1` | the existing seat was renewed; no new seat was added |
| AC-21, nothing left | the run namespace `spire-runs` read after the sign-in | no sign-in pod, and no sign-in Secret, ConfigMap or NetworkPolicy |
| AC-21, no token in a log | the run worker's and the orchestrator's logs searched | no `eyJ…`, `access_token`, `refresh_token`, `id_token` or `sk-` string |
| AC-22, a review on the seat | 2026-12-15 20:25 to 20:27: "Re-run as full review" of artyomsv/spire-test#122 | one `RECONCILE` run on Kubernetes, `paid_by` `SUBSCRIPTION`; one charge of 124,082 tokens at cost 0, list cost 55,348 millicents (shown, not spent) |
| A code that expires | 2026-12-17 09:02: a second sign-in, not approved | `FAILED`, `sign_in_expired`; the failed state and the "Start again" button worked |
| AC-21, the pod's own logs | 2026-12-17 09:17 to 09:28: Start again, approved; a watcher saved every container log of the pod while it ran | `COMPLETE`. The sign-in tool's log held only the device link and the one-time code. The courier's log held exactly one line: `spire-sealed:v1:` and ciphertext, 6,374 characters |
| AC-21, no token in the pod's logs | both saved logs searched | no `access_token`, `refresh_token`, `id_token`, `eyJ`, `sk-`, `account_id` or `Bearer` |

The first sign-in's pod was deleted before its log could be read. The second sign-in was run with the watcher for
that reason.

This record does not hold the review run's egress record or model proxy log. Slices 3 and 4 read them for seat
reviews on the same cluster: `chatgpt.com` only.

## What the proof found

- **A decline wiped the other open findings.** The review on the seat posted `APPROVE` with two Majors still open: a
  declined finding cleared the rest of the open set in the verdict. PR artyomsv/code-spire#568 fixed it. Re-checked
  live on 2026-12-16 at 18:23: the same re-run posted `CHANGES_REQUESTED`, three findings still open, the decline kept.

## What this proof does not cover

- `spired.dev` and DOKS: the operator's steps (docs/ROADMAP.md, section 1).
- A sign-in on a node that must pull the agent image first.
- The renewal of a seat by the orchestrator in a cluster.
- Two run workers.
- A second, distinct OpenAI account, which adds a new seat row.
