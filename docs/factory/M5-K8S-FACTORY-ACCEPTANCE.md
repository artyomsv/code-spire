# The factory on Kubernetes, step 7: acceptance record

The run worker from the chart, and a work item's whole path on two clusters that are not the test cluster, have their
live proof with a stand-in agent
([design](../superpowers/specs/2026-12-19-factory-on-kubernetes-step-7-design.md), ADR-052).

The live checks ran on 2026-12-19, on the operator's machine, for PR artyomsv/code-spire#605. The records of the steps
before are M5-K8S-DRAFTS, M5-K8S-FIX, M5-K8S-INTERNET, M5-K8S-HELD, M5-K8S-VERIFY and M5-K8S-CONTINUED in this folder.

## What was the same in all three parts

- **Orchestrator:** the dev stack's, on a copy of the dev database, as in step 6. Step 7 does not change it, so the
  chart's agent image default was not exercised live; the chart's tests hold it.
- **The agent:** the stand-in of step 3, a script that calls no model and writes one file in each run. Reviews of the
  pull requests it made ran on the real Codex on a seat.
- **The items:** tickets of artyomsv/spire-test labelled `spire:assisted`, preparation `composed`.
- **Images:** the run worker built on that machine from commit `2d3249a7`; the publisher from `198e2278` after the
  fix below; `spire-model-proxy` and `spire-egress-proxy` at `sha-53a0228` from GHCR.

## Part 1: a local kind cluster, the run worker from the chart

The deployment that steps 1 to 6 had changed by hand was replaced by `helm template` of the chart's `run-worker`,
`run-worker-rbac`, `run-namespace` and `configmap` templates with a values file only (the registry, the tag, the
Secret's name, the database, the broker, the identity provider, the run namespace, two proxy images).

| Check | What was seen |
|---|---|
| The Role and the quota | The chart's Role was already what ran (`unchanged`); the quota is the chart's default, 13 claims and 26 GiB. |
| The self-check | It passed in the cluster. Its storage step logged the class a build's disk gets (`standard`) and left no claim. |
| Ticket to pull request | Ticket 168: build, parked, verified `PASSED`, published, pull request artyomsv/spire-test#169, reviewed. No hand edit of the deployment. |

## Part 2: the home cluster (k3s v1.36.2, kube-router, Longhorn, 11 nodes)

Nothing of the production release was touched. Two namespaces were made for the test and removed after it:
`spire-factory-test` (a service account) and `spire-factory-test-runs` (the chart's namespace, `default-deny`, quota,
Role and RoleBinding). The run worker ran on the operator's machine as a container, with a 12-hour token of that
service account (it could not read `spired`), `SPIRE_RUN_K8S_SELF_CHECK=skip`, the API server's service address, a
resolver file that names the cluster's DNS first, and `SPIRE_RUN_K8S_DISK_STORAGE_CLASS=longhorn`: the cluster has two
default classes. The node pulled the publisher and the stand-in from a registry that deletes them after a day.

| Check | What was seen |
|---|---|
| A build on Longhorn | Ticket 170: the proxy pod, the unit pod and the gate ran, and the build was parked: a ConfigMap and a bound claim, no pod, no Secret. |
| **Verify failed, every time** | The prepare pod ended with `Destination path "workspace" already exists and is not an empty directory`, and the item stopped at the verify gate as `verify_unverified`. A new volume's file system holds `lost+found`; a directory on a node's own disk does not, so kind never met it. |
| The fix | `FreshVolume`: the prepare step removes an empty `lost+found` from the checks' disk. With the rebuilt publisher the same item was retried and went through. |
| Retry build | Three builds of one item, each from the checkpoint before it, on Longhorn claims. |
| Ticket to pull request | Build, parked, prepare, checks `PASSED`, publisher pod, pull request artyomsv/spire-test#171. The replaced builds' claims were gone before the namespace was removed. |
| Pod starts | 4 to 31 s from the pod's creation to its first container (a Longhorn volume attaches in that time), against a start timeout of 300 s. |

## Part 3: DOKS staging (Kubernetes v1.37.2, Cilium, `do-block-storage`, 3 nodes)

The same two namespaces and the same host-run worker, with no storage class named: the cluster has one default class,
which binds at once. They were removed after the test, and no volume of theirs was left.

| Check | What was seen |
|---|---|
| A first build whose check fails | Ticket 172: build, parked, prepare and checks on DigitalOcean volumes; the second check exited 1 with one file counted; `verify_failed`. |
| Retry build to a pull request | The retried build read the first build's volume, its checks counted two files and passed, a publisher pod pushed, pull request artyomsv/spire-test#173. |
| A review | The reviews of pull requests artyomsv/spire-test#171 and artyomsv/spire-test#173 ran there as two pods each, on the real Codex, and succeeded. |
| Pod starts | 16 to 28 s from a pod's creation to its first container, the volume's attach included. The defaults are enough; no wait was raised. |
| The seal on Cilium | Every pod's seal passed with the node canary `kubelet`. |

## What the proof did not cover

- **A chart install of the whole release.** Part 1 applied the chart's run worker templates; the other services came
  from the dev stack. Parts 2 and 3 used the chart's namespace objects only, with the worker outside the cluster: the
  self-check, the worker's Role as a pod and the startup probe ran on kind only, and the seal's worker canary showed
  nothing (the machine's address is private, so every policy blocks it).
- **A volume that moves between nodes.** On both clusters the scheduler put every pod of one item on one node. That
  no two pods need one claim on two nodes at once is read from the code. No node was cordoned: on the home cluster
  that would have touched production. (Seen since, on 2026-12-22: PARALLEL-BUILDS-ACCEPTANCE.md, step B.)
- **A model in a build.** The agent was a script. A model's long session, a real package download in a build, the
  charge of a held build and a plan of several steps have no live run on any cluster.
- **A land fix**, the retention's release of a claim after 7 days, a quota that fills, and a lost volume.
- **The home cluster's production release.** It still runs the released version; this branch is not deployed there.

## What stays

Tickets 168, 170 and 172 of artyomsv/spire-test, with pull requests artyomsv/spire-test#169, artyomsv/spire-test#171
and artyomsv/spire-test#173, open. On the local kind cluster the run worker is the chart's, with the fixed publisher.
Nothing is left on the home cluster or on DOKS staging.
