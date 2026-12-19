# The factory on Kubernetes, step 7: production

Status: draft, 2026-12-19. The operator answered both decisions the same day; the design waits for approval.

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
  it names the publisher and the proxies, unless `factory.agentImages.codex` says otherwise. `render.sh` holds it.
- Values for the four waits that are `extraEnv` only today: unit start, seal deadline, init, publish. Block storage
  that attaches slowly needs them, and `render.sh` checks them against the startup probe.

**Self-check.** It asks for the claim verbs and never for storage. It gains: the storage class the worker will use
exists (the named one, or exactly one default; two defaults are refused with both names, because which one a claim
gets then depends on the cluster's version), and the quota has room for one unit's claims. A refusal is one
sentence, as the others are. A class that binds at once (not `WaitForFirstConsumer`) is a warning in the log.

**Storage guidance (deploy/README.md).** A section "Which storage class": network storage (Longhorn, a cloud's block
storage) lets a parked build outlive its node; node-bound storage (`local-path`) works and loses the build with the
node (`HANDOFF_LOST`, a rebuild) and does not enforce the size. The home cluster has Longhorn and has two default
classes (`local-path` and `longhorn`, read 2026-12-19), so its values name `longhorn`. Longhorn binds at once
(`Immediate`): the volume follows the pod, so the self-check's warning about a class that binds at once names the
case it is about (a zonal class), not every such class.

**Operations (deploy/README.md).** A runbook: the commands that list parked builds, their claims and the quota's use;
what `quota_exceeded`, `HANDOFF_LOST`, `CHECKPOINT_MISSING`, `verify_could_not_run` and
`publication_permit_expired` mean and what to do; how to remove a leaked claim. No new attention rows in this step:
the run and the item already show the reason, and a bell warning is a change in the orchestrator that deserves its own
pull request after the release.

**Documents.** One "Upgrading to the factory on Kubernetes" note in docs/HISTORY.md that replaces the nine scattered
ones as the thing to read: roll the run worker with the publisher image; stop the old orchestrator before the new one
(V149 changes a key); a quota set by hand gains the claim keys; `SPIRE_RUN_HELD_RETENTION=0` first on a Docker worker
that must keep old workspaces. CLAUDE.md, ROADMAP (M5 gains a factory criterion), the stale Role list in
deploy/README.md, and an acceptance record `docs/factory/M5-K8S-FACTORY-ACCEPTANCE.md`.

## Live proof

1. **Local kind, from the chart.** A fresh namespace pair, `helm install` with values only, images from GHCR at the
   branch's `sha-` tag (docker.yml builds them for the pull request's commit). Ticket to pull request, Retry build,
   Stop, `/fix`. A fresh copy of the dev database (the old copy ran the migration under its old number).
2. **The home cluster, in a test namespace.** Nothing of `spired.dev` is touched. The run worker runs on the
   operator's PC and drives a run namespace made for the test (the chart's namespace objects only: default-deny, quota,
   Role, a token for that Role). It shows what kind cannot: several nodes, kube-router, Longhorn. Cases: a
   build parked on one node and published from it; verify; a retried build placed on the claim's node; the claim's
   node cordoned: on Longhorn the next pod must start on another node and read the same work.
3. **DOKS, small.** The same host-run worker against a namespace made for the test on the staging cluster (`do-fra1-stukans-staging-fra1`, new and
   empty, operator 2026-12-19), removed after. One build to a pull request and one Retry build, on `do-block-storage`. It measures the attach time against
   the waits. The seal's kubelet canary on Cilium was proven by the self-check in slice 2.

A host-run worker skips the in-cluster self-check and its seal cannot use the worker's own address as a canary; both
are proven by part 1 and by slice 2, and the record says so.

## Waits for the operator

- A model key that Codex accepts, for one build with a real model (a long model session, a package download through
  the web proxy, the charge of a held build, a plan of several steps). Without it the release states that every
  factory run on Kubernetes was proven with a stand-in.
- The release tag.

## Decisions

1. Storage on the home cluster: Longhorn, which is installed (operator, 2026-12-19). `local-path` stays documented
   with its limits for clusters that have nothing else.
2. The DOKS test uses the staging cluster (operator, 2026-12-19).
