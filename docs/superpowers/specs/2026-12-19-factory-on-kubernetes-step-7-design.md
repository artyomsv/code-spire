# The factory on Kubernetes, step 7: production

Status: draft, 2026-12-19. The operator answered both decisions the same day; checked against the code the same day
(no critical fault, five corrections, all below); approved 2026-12-19 ("continue").

## Intent

Steps 1 to 6 made a Kubernetes run worker able to run a whole work item. Every live proof used a local one-node kind
cluster, images built by hand, a deployment changed by hand and a stand-in agent. Step 7 makes the branch
`feat/factory-on-k8s` releasable: an operator installs the chart, changes nothing by hand, and the factory lane works
on the home cluster (k3s, kube-router, the production of `spired.dev`). DOKS is not a deployment target; one small
test there shows the lane works on Cilium and on block storage.

## Goals

1. A chart install with the run worker on needs no hand edit for the factory lane.
2. A cluster that cannot run builds says so at startup, not at the first build.
3. One upgrade note for the whole feature, and documents that say what is released and what is proven.
4. Live proof in three places: a chart install on local kind, the home cluster in a test namespace, a small DOKS test.

## Non-goals

S3 storage (step 8). A second build harness. Two build-lane workers on one run namespace. Bell warnings for the new
failure causes (see Operations).

## What changes

**Chart.**
- The agent image has no usable default: `factory.agentImages` is `{}`, the orchestrator then names
  `spire-agent-codex:latest`, and the arm refuses an unpinned image (`image_not_pinned`). With `runWorker.enabled`
  the chart sets `SPIRE_FACTORY_AGENT_IMAGE_CODEX` to the registry's `spire-agent-codex` at the chart's tag, the way
  it names the publisher and the proxies, unless `factory.agentImages.codex` says otherwise. (As built: no template
  may name a harness, so the default is the value `codex: ""` and a name with no value resolves from its key.) A value an operator set
  wins, so an upgrade changes no image (the released review lane already needs that value; deploy/README.md says so).
  The ConfigMap and the orchestrator both read the map, so the default is one merged map used in both. `spire.runImage`
  names `runWorker.images.<name>` in its error text; it takes the value's path instead. Claude Code is never
  defaulted: it stays `none`. A chart used from git has the tag `edge`, which the helper accepts (it refuses only `latest`
  and no tag); a release sets the tag. `render.sh` holds all of it.
- Values, in seconds, for the four waits that are `extraEnv` only today: unit start (300), seal deadline (60), init
  (300), publish (600). Storage that attaches slowly needs them. Three things depend on them, and the chart keeps each
  in step instead of leaving a startup refusal to find it: the startup probe (at least 120 + unit start + seal, as
  today); the control channel's record age, which `RunAckBudget` wants at least unit start + seal + publish + 5
  minutes (the chart sets it to that when it is more than the default 25 minutes); and the publication permit, 300 s
  from the chart, which must cover a publisher pod's start, attach, seal, clone and push (the chart's default becomes
  the larger of 300 and unit start + seal + 120). The build lane's record age (90 minutes) is checked at render.
  **Not built (ruling while building, 2026-12-19):** the waits stay `extraEnv`. The chart's tests already read them
  from there and check the probe, the worker already refuses a start whose record ages do not fit and names the
  number, and a second way to set them would need all of that twice. deploy/README.md, "Slow storage", lists the five
  numbers together instead. The DOKS test measures whether the defaults are enough; values come if they are not.

**Self-check.** It asks for the claim verbs and never for storage. The worker's Role is namespaced and stays so: it
cannot read storage classes or the quota, and the chart promises no cluster role. So, with the rights it has: when no
class is named, the self-check makes one probe claim, reads the class the cluster gave it, and deletes it. No class
was first a refusal (`no_storage_class`). **Changed in review (artyomsv/code-spire#605):** it is a warning. A review,
a specification and a plan need no disk, so the refusal took the review lane down on a cluster that worked before, and
a cluster may bind a claim with no class to a volume made by hand. Goal 2 is therefore met by a log line, not by a
refused start; a claim the API server refuses (a full quota of
parked builds) decides nothing, so the worker that must publish those builds still starts; the class it got is logged, which is how an operator
sees that a cluster with two default classes picked the one they did not mean (Kubernetes gives the newest). A named
class is not probed: a claim that waits for its first pod looks the same as a claim whose class does not exist. On a
class that binds at once the probe makes and removes one real volume at each worker start.

**Quota.** Room is arithmetic and changes as builds park, so it is checked at render, not at startup: at least 2 claims
and twice the disk size (one unit and its verify).

**Storage guidance (deploy/README.md).** A section "Which storage class": network storage (Longhorn, a cloud's block
storage) lets a parked build outlive its node; node-bound storage (`local-path`) works and loses the build with the
node (`HANDOFF_LOST`, a rebuild) and does not enforce the size. The home cluster has Longhorn and has two default
classes (`local-path` and `longhorn`, read 2026-12-19), so its values set the existing
`runWorker.runs.disk.storageClass` to `longhorn`. Every claim is ReadWriteOnce, and no two pods need one claim on two
nodes at once: a continued build's unit pod is required to sit on its proxy pod's node, and a gate, a publisher and
the verify pods each start after the pod before them has ended. On network storage a later pod on another node waits
for the volume to detach and attach: slower, not broken, and the reason the waits become values.

**Operations (deploy/README.md).** A runbook: the commands that list parked builds, their claims and the quota's use;
what `quota_exceeded`, `HANDOFF_LOST`, `CHECKPOINT_MISSING`, `verify_could_not_run` and
`publication_permit_expired` mean and what to do; how to remove a leaked claim. No new attention rows in this step:
the run and the item already show the reason, and a bell warning is a change in the orchestrator that deserves its own
pull request after the release.

**Documents.** One "Upgrading to the factory on Kubernetes" note in docs/HISTORY.md that replaces the nine scattered
ones as the thing to read: roll the run worker with the publisher image; stop the old orchestrator before the new one
(V149 changes a key); a quota set by hand gains the claim keys; `SPIRE_RUN_HELD_RETENTION=0` first on a Docker worker
that must keep old workspaces. CLAUDE.md, ROADMAP (M5 gains a factory criterion), the stale Role list in
deploy/README.md, the run worker variables that `deploy/.env.example` and the README do not list
(`SPIRE_RUN_K8S_INIT_TIMEOUT`, the retention and its sweep, the disk and publish settings), and an acceptance record
`docs/factory/M5-K8S-FACTORY-ACCEPTANCE.md`.

## Live proof

1. **Local kind, from the chart.** A fresh namespace pair, `helm install` with values only, images from GHCR at the
   branch's `sha-` tag (docker.yml builds them for the pull request's commit). Ticket to pull request, Retry build,
   Stop, `/fix`. A fresh copy of the dev database (the old copy ran the migration under its old number).
2. **The home cluster, in a test namespace.** Nothing of `spired.dev` is touched. The run worker runs on the
   operator's PC and drives a run namespace made for the test (the chart's namespace objects only: default-deny, quota,
   Role, a token for that Role). It shows what kind cannot: several nodes, kube-router, Longhorn. Cases: a
   build parked and published; verify; a retried build; and, with the node of the first build cordoned, a publisher
   and a retried build that start on another node and read the same work.
3. **DOKS, small.** The same host-run worker against a namespace made for the test on the staging cluster (`do-fra1-stukans-staging-fra1`, new and
   empty, operator 2026-12-19), removed after. One build to a pull request and one Retry build, on `do-block-storage`. It measures the attach time against
   the waits. The seal's kubelet canary on Cilium was proven by the self-check in slice 2.

A host-run worker (as in slice 1: a kubeconfig, `SPIRE_RUN_K8S_SELF_CHECK=skip`, `SPIRE_RUN_POD_IP`, the API server's
address and a resolver file with the cluster's DNS) needs nothing in the cluster to call it back. It does not prove the
self-check, the Role of a real install, the startup probe or the seal's worker canary (the PC's address is unreachable
from the cluster, so that canary reads "blocked" and shows nothing). Part 1 proves those on kind only; on kube-router
and Cilium the self-check passed for reviews (slice 2) and is not run again with builds. The record says so.

## Waits for the operator

- A model key that Codex accepts, for one build with a real model (a long model session, a package download through
  the web proxy, the charge of a held build, a plan of several steps). Without it the release states that every
  factory run on Kubernetes was proven with a stand-in.
- The release tag.

## Decisions

1. Storage on the home cluster: Longhorn, which is installed (operator, 2026-12-19). `local-path` stays documented
   with its limits for clusters that have nothing else.
2. The DOKS test uses the staging cluster (operator, 2026-12-19).
