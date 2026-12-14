# M5 slice 3 acceptance record: a review on Kubernetes ends early, once, and with its real cause

M5 slice 3, "lifecycle under load", has its live proof ([plan](../superpowers/plans/2026-12-14-m5-slice3-lifecycle.md),
ADR-052 "Amended 2026-12-14", [RUN-TOPOLOGY.md](RUN-TOPOLOGY.md) §6B.3). On `artyomsv/spire-test`, a run worker deployed
by the chart was stopped, killed, evicted from and starved of an image while it reviewed pull requests. Each review had
one result with the right cause, nothing of a unit stayed in the cluster, and automatic restart ran the review again.

The proof ran on 2026-12-14, on the operator's machine, from PR artyomsv/code-spire#546 at `19e28bb1`.

- **Cluster:** kind v0.33.0, `kindest/node:v1.37.0`, Calico v3.31.0, one node, on Docker Desktop.
- **Run worker:** **in** the cluster, from the chart's own templates (`run-worker`, `run-worker-rbac`, `run-namespace`,
  `configmap`), with the chart's default quota, review concurrency 2 and node canary `kubelet`. The image was built by
  hand from the branch. The startup self-check ran and passed.
- **Unit images:** `spire-publisher`, `spire-model-proxy` and `spire-egress-proxy` at `sha-09bdea0`,
  `spire-agent-codex:0.1.4`, all from GHCR.
- **Rest of the stack:** the dev stack's Postgres, Kafka, Keycloak, orchestrator, gateway and review worker. The kind
  node joined the dev stack's Docker network, and three Services without selectors named its addresses.
- **Repository:** "Review with" Harness, Codex, `gpt-6-astra`, on the seat `factory-seat-1`. Every run was a first review.

## The checks

Times are UTC. "Ended" is the run row's end.

| Check | What was done | Result |
|---|---|---|
| A plain review | artyomsv/spire-test#122 | started 16:37:26, ended 16:39:14, `CHANGES_REQUESTED` posted; no unit object left |
| AC-7, declared paths only | the model proxy's log of that review | `POST /backend-api/codex/responses` (8), `GET /backend-api/wham/*` (3), `GET /backend-api/codex/*` (2, aborted); the egress proxy saw `chatgpt.com:443` only |
| Clean stop | `kubectl delete pod` on the worker at 16:40:30, agent running (artyomsv/spire-test#123) | `WORKER_FAILED`, `worker_stopped`, at 16:40:31; the unit pods gone by 16:40:37; the worker stopped in 22 s of its 60 s; one result |
| The restart after it | nothing; "Automatic restart" was due at 16:55:31 | a new round ran 16:55:45 to 16:57:26 and posted |
| AC-12, hard kill | `--grace-period=0 --force` at 16:43:36, agent running (artyomsv/spire-test#124) | no result from the killed worker; the next worker's watchdog reported `SANDBOX_LOST` at 16:53:43, 10 min 7 s later, once; nothing of the unit left |
| AC-20, three at once | artyomsv/spire-test#125, #126, #127 opened together | never more than two of their units at a time; the third started 2 s after the first ended; all three posted |
| New push | a commit at 16:48:56, agent running (artyomsv/spire-test#128) | the old unit pod was gone 11 s later, its run `CANCELLED`; the new head was reviewed |
| Eviction | the Eviction API on the unit pod at 16:53:38 (artyomsv/spire-test#130) | condition `DisruptionTarget`, reason `EvictionByEvictionAPI`; `SANDBOX_LOST` naming it at 16:54:10 |
| AC-14, missing image | the agent image removed from the node and `ghcr.io` made unreachable for the node only (artyomsv/spire-test#131) | `IMAGE_UNAVAILABLE` 2 min 45 s after the launch, the unit gone at once, one result, no charge |
| AC-16, after ten reviews | the namespace listed, and each unit's Secret names asked for | no pod and no Secret of any unit; see "The anchor" below |

Automatic restart also ran the killed (17:09:17), the evicted (17:09:18) and the missing-image review (17:15:45, with the
image back) again, each about 15 minutes after its failure; all three posted a review.

Every run had exactly one final result on `cs.run-results`. Finished reviews were charged once, at cost 0 on the seat.
A run that was stopped, killed or evicted after its agent started has one charge with no price, because its usage is
unknown.

**The anchor.** After a clean stop or a cancel, the unit's anchor ConfigMap and its two policies stay until the
watchdog's sweep: here 4 to 9 minutes after the end. They hold no credential. This is the design.

## What differed from the plan

- **AC-14** was to use an agent image tag that does not exist. The orchestrator reads the image from the registry before
  it launches, so such a tag may never reach the cluster. Removing the node's copy and its way to the registry tests the
  same kubelet states (`ErrImagePull`, `ImagePullBackOff`) behind a launch that was accepted.
- **AC-13,** a refused key, did not run: no refused key was at hand. `CREDENTIAL_REJECTED` on Kubernetes stays unproven.

## What this proof does not cover

- **An abandoned agent that still runs at the sweep.** The killed worker's agent finished (exit 0) before the lease went
  stale at 600 s. Stopping a running one is proven on kind in CI only.
- A drain, a preemption, a lost node, and a unit that fills its own volume: proven by written pod states only.
- The stop with the broker away, or with many open reviews.
- A second run worker, DOKS, the homelab, `spired.dev`, an API key, Claude Code, re-reviews, replies and forks.

## Afterwards

The test pull requests were left open.
