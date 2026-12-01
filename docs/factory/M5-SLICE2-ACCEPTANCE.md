# M5 slice 2 acceptance record: the first chart install and the first review on spired.dev

M5 slice 2, "hardening, then spired.dev", has its live proof
([slice 2 plan](../superpowers/plans/2026-11-30-m5-slice2-hardening.md), Tasks 9 and 10;
[design](../superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md), ADR-052 amended 2026-11-30, and
[RUN-TOPOLOGY.md](RUN-TOPOLOGY.md) §6B.3). The chart installed the run worker in a cluster for the first time, the
run worker's startup self-check passed and refused a cluster without `default-deny`, release v0.2.0 was deployed to
`spired.dev`, and a harness review ran there as two pods and posted its review.

The slice's code is PR [#462](https://github.com/artyomsv/code-spire/pull/462), merged on 2026-12-01 as `eeca6f3c`.
Every step that changed a cluster, a release, another repository or the database was done or approved by the operator.

## Setup

- **Cluster:** the homelab, k3s v1.36.2 with kube-router. The scratch install (Task 9) and `spired.dev` (Task 10)
  ran on the same cluster, in different namespaces.
- **Scratch install:** namespace `spired-m5-scratch`, run namespace `spired-m5-scratch-runs`, the chart's `simple`
  preset, images `sha-eeca6f3` (master after the merge of #462), `runWorker.enabled=true`, ingress off. The run worker
  ran inside the cluster under the chart's ServiceAccount and Role, with its pod IP from the downward API.
- **spired.dev:** release v0.2.0, namespace `spired`, run namespace `spired-runs`. The run worker used a new client
  `spire-run-worker` in the production realm and its secret, both added by the operator.
- **Repository reviewed:** `artyomsv/code-spire` itself. "Review with" Harness, Codex, paid with an `openai` API key
  that the operator added under Settings → Harness credentials.

## The node canary on two real clusters (Task 1, step 4, 2026-11-30)

Before the node canary was built, a throwaway pod on each cluster tried TCP to its own node's kubelet port
(`status.hostIP:10250`) ten times, 0.5 s apart, with `nc -w 2`. One namespace had `default-deny`, one had no policy.
Both namespaces were deleted afterwards (PR #462's description holds the same table).

| Cluster | Network plugin | `default-deny` | No policy |
|---|---|---|---|
| The homelab, k3s | kube-router | try 0 reached (the known open first second), tries 1 to 9 refused at once | 10 of 10 reached |
| A DOKS cluster | Cilium | 10 of 10 blocked (timed out) | 10 of 10 reached |

So kube-router refuses the connection (fast) after an open first second, and Cilium drops it (a timeout). The seal
reads both as closed. Neither cluster needs `SPIRE_RUN_K8S_SEAL_NODE_CANARY=none`; both keep the default `kubelet`.
This is one pod and one series of tries per cluster.

## Task 9: the first chart install, in a homelab scratch namespace (2026-12-01)

`helm upgrade --install spire deploy/helm/spire -n spired-m5-scratch -f deploy/helm/spire/values-simple.yaml` with
`image.tag=sha-eeca6f3`, `runWorker.enabled=true`, `runWorker.runs.namespace=spired-m5-scratch-runs` and
`ingress.enabled=false`.

| Read | Result |
|---|---|
| Install | succeeded. The gateway, orchestrator, review worker and run worker each restarted twice while Postgres started, then ran |
| Self-check | passed about 10 s after the JVM booted (`selfCheckId` `18eeea3d`); no refusal |
| Self-check objects after it | none left in `spired-m5-scratch-runs` |
| Run namespace | ResourceQuota `spire-run-units` (pods 10, requests 2 CPU / 4Gi, limits 12 CPU / 12Gi), `default-deny`, Pod Security `restricted` |
| Startup probe | 10 s × 48 (480 s) |
| `get`, `list`, `watch secrets` in the run namespace | no |
| `pods/exec`, `pods/attach`, `pods/portforward`, `pods/ephemeralcontainers` in the run namespace (read with `--subresource`) | no |
| `get pods/log` in the run namespace | yes |
| `create pods` in the app namespace | no |
| `get nodes` | no |
| `create pods` in the run namespace | yes |

All `kubectl auth can-i` reads were made as `system:serviceaccount:spired-m5-scratch:spire-run-worker`.

**The plan's RBAC read was wrong.** Task 9 step 6 says `kubectl auth can-i create pods/exec`. `kubectl` reads that as
the pod named `exec`, so it answered yes, which is the right answer for `create pods`. The correct read is
`kubectl auth can-i create pods --subresource=exec`, and it answered no. The table above uses the `--subresource` form.

**The negative.** The operator deleted `default-deny` from `spired-m5-scratch-runs` and restarted the run worker. The
new pod refused to start and named `default_deny_missing`; the old pod kept serving until it was replaced. A second
`helm upgrade` restored `default-deny`, and the run worker then started.

**Cleanup.** `helm uninstall`, then both namespaces deleted; their persistent volumes were gone too.

**Not read.** On which nodes the self-check's probe pods ran: they were removed before the read.

## Task 10: release v0.2.0 and the deploy to spired.dev (2026-12-01)

- **Release.** The tag `v0.2.0` was pushed on the operator's word. Workflow run
  [46545342181](https://github.com/artyomsv/code-spire/actions/runs/46545342181) (`release.yml`) passed and published
  the images and the chart `spire-0.2.0.tgz`.
- **The deployment repository.** The operator's deployment repository took the change in its pull request 1603,
  merged by the operator. It found two things the plan did not foresee: the kustomization's namespace transformer
  would have moved the run namespace's objects into `spired`, so it now sets only an unset namespace (`unsetOnly`);
  and the first deploy needs a step that creates the namespaces first. Deploy run 46552515018 succeeded.
- **The reads after the deploy.** All five deployments were 1/1 at `0.2.0`. The run worker's self-check passed on
  `spired.dev`, and it started in 17 s. `spired-runs` held the Role, the RoleBinding, `default-deny` and the quota.
- **Version in the logs.** The run worker logged its version as `0.1.0-SNAPSHOT`, as every service did: no workflow
  passed a version to the build. PR [#464](https://github.com/artyomsv/code-spire/pull/464) stamps the release version
  into the images (merged as `508afd20`). It shows from the next release; `0.2.0` still logs `0.1.0-SNAPSHOT`.

## The first harness review on Kubernetes: PR #464

PR #464 itself was the review's subject. Its three heads:

| Head | Commit | What happened |
|---|---|---|
| `934b3028` | the change | Round 1. The unit ran end to end as two pods on one worker node and the agent answered (366 characters, about 80 s). The answer was **dropped**: see below |
| `dabaf13a` | `MUTATION:` commit, pushed at 01:50:54 UTC | Round 2 waited for checks (`waiting_for_checks`). The checks went red, so the head was skipped, as designed |
| `b69f8d71` | the revert | Round 3. Run `review-464-b69f8d71ab3e-ecf93934:1` posted the review |

**Round 3, the proof (M5-AC-4).** The run started at 02:29:13 UTC on the same worker node and answered at 02:30:24
(377 characters, about 70 s). The bot `code-spire-mole` posted `APPROVED` on `b69f8d71` at 02:30:27, and the label
`review: approved` replaced `review: ci-failed`. The unit's objects were removed after the run.

**The egress record (M5-AC-6).** With the operator's OK, a read-only query on the primary database:
`select host, port, allowed from orchestrator.run_egress where run_id = '…review-464-b69f8d71ab3e-ecf93934:1'` returned one
row, `api.openai.com | 443 | allowed`. No other host.

**Not captured.** The model proxy's log (M5-AC-7): the unit's pods were removed before it was read. The seal's
arguments (plan step 7's `jsonpath` read of the first init container): not read.

**The node canary setting (M5-AC-3, the node part).** Read live on `spired.dev` on 2026-12-01 (read-only `kubectl`):
the `spire-run-worker` Deployment's environment has `SPIRE_RUN_K8S_SEAL_NODE_CANARY=kubelet`, and
`SPIRE_RUN_K8S_SELF_CHECK` is not set. The unit's pods passed their seals with that setting in effect: the agent ran
and answered. The seal's arguments in a live unit pod were not read.

### Round 1 was dropped: two bugs

1. **A new head that waits for checks does not cancel the previous round's run.** The mutation push at 01:50:54
   opened round 2 as `waiting_for_checks` and left round 1's run going. Round 1's answer then arrived for a round that
   was no longer current, and was dropped: the model calls were made and their answer was not used. A superseded
   round's runs are meant to be cancelled (V108); this path did not do it. Fixed by #466: the lifecycle published
   every domain event with sequence `-1`, so the supersede listener counted no round and cancelled nothing, on any
   path; the published envelope now carries its stored sequence. A live cancel by a push is not yet observed.
2. **The review detail shows an older round's run line under the newest head.** The page showed the newest head's
   state with round 1's run line. A display fault; still open.

## The acceptance map

| Criterion | What it asks | Result |
|---|---|---|
| M5-AC-3, the node part | the pod's own node on 10250 fails from the unit | **CI** (`NodeReachIT`, `OpenClusterIT`, `ProxyPodTest`); the assumption **measured** on the homelab and a DOKS cluster (above). **Live, the setting**: the deployed run worker has `SPIRE_RUN_K8S_SEAL_NODE_CANARY=kubelet`, and the review's unit passed its seals with it in effect. The seal's arguments in a live unit pod were not read |
| M5-AC-4 on spired.dev | a harness pull request gets a posted review; the two pods were listed | **Live**: PR #464, run `review-464-b69f8d71ab3e-ecf93934:1`, `APPROVED`; both pods were listed on one worker node |
| M5-AC-6 | `run_egress` holds only the declared host on 443, allowed | **Live**: one row, `api.openai.com`, 443, allowed |
| M5-AC-7 | the model proxy log names only declared paths | **CI only** (`ProxyRecordsIT`). Live: not captured |
| M5-AC-13 | a refused key fails the run `CREDENTIAL_REJECTED` and marks its pool member | **CI only** (`ProxyRecordsIT`, `ModelProxyReportTest`). Live: not done, deferred by the operator to the next pull request |
| M5-AC-30 | a unit whose node canary answers fails `RUNTIME_UNAVAILABLE` | **CI** (`OpenClusterIT`), as the criterion asks |
| M5-AC-36 | the self-check refuses an unfit cluster and passes a fit one | **CI** (`ClusterSelfCheckIT`, `ClusterSelfCheckOpenIT`, `KubernetesStartupCheckTest`) and **live**: passed on the homelab scratch install and on `spired.dev`; refused `default_deny_missing` when `default-deny` was deleted |
| M5-FR-26, the quota | | **Live, present**: `spire-run-units` in both run namespaces. No run has hit it |

## What this proof does not cover

- **A refused key on Kubernetes** (M5-AC-13): `CREDENTIAL_REJECTED` and the mark. Deferred by the operator to the next
  pull request.
- **The model proxy log** of a live unit (M5-AC-7): not captured.
- **The seal's arguments** in a live unit pod (the deployed setting `kubelet` was read), and the nodes of the
  self-check's probe pods: not read.
- **A DOKS install.** DOKS was measured by the probe pod only; no chart, self-check or run has been there.
- **A seat on Kubernetes** (slice 5), and re-reviews, replies, forks and Claude Code on this arm (slice 4).
- **More than one review.** One answered review and one dropped one, both small, on one cluster.

## Afterwards

The scratch namespaces were removed. The run worker stays deployed on `spired.dev`. #466 fixed the round that was
not cancelled; the refused-key check runs after it.
