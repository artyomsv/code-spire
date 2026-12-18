# The factory on Kubernetes, step 4: acceptance record

A work item's first build has its live proof on Kubernetes up to the verify gate, with a stand-in agent
([design](../superpowers/specs/2026-12-18-factory-on-kubernetes-step-4-design.md), ADR-052 amended 2026-12-18).

The live checks ran on 2026-12-18, on the operator's machine, for PR artyomsv/code-spire#590.

- **Cluster:** the kind cluster of [slice 3](M5-SLICE3-ACCEPTANCE.md), Kubernetes v1.37.0, Calico v3.31.0, one node, its
  storage class on the node's own disk.
- **Run worker:** an image built from commit `c997ead6` on that machine, with the publisher image of commit `9f18a640`. The
  deployment of step 3 was changed by hand: the two images, the retention variable, and a quota of 12 claims and 24 GiB.
  The chart's Role did not change in this step.
- **Other unit images:** `spire-model-proxy` and `spire-egress-proxy` at `sha-53a0228` from GHCR.
- **Orchestrator:** the code of step 3 (this step does not change it), on a copy of the dev database. The run worker used
  the same copy, so its V6 ran on real rows: 42 builds from before got the arm that held them.
- **The items:** tickets artyomsv/spire-test#150, #151 and #152, each labelled `spire:assisted`, on a build setup changed
  to `composed` so that no specification or plan run was needed. The plan gate was approved through the API.

**The agent was a stand-in.** The node's agent image had its `codex` command replaced by a script that calls no model
and commits one file. The clone, the proxies, the policies, the disk, the gate and the park are the real ones.

## The live checks

| Check | What was seen |
|---|---|
| A first build | Pod P, then pod U, with the claim bound when U was placed. The `fetch` Secret was gone when the agent ran. No publisher Secret existed while the agent ran. |
| The gate | When U had ended: pod `gate`, the policy `gate-policy` and the publisher Secret. The gate ended after 13 s. |
| Parked | 7 s later the run namespace held no pod, no Secret and no policy of the unit: only the anchor and the bound claim. The anchor carried `dev.codespire/publication-hold`, the claim the label. |
| Nothing pushed | The forge had no branch for the build. The run worker's row was `ready`, held by this arm. |
| The item | `verify / waiting_approval / verify_unverified` 6 s after the park: verify answered that it could not run, as designed until step 5. |
| A worker restart | The deployment was rolled. The new worker's watchdog cancelled the abandoned unit (`dev.codespire/cancelled` on the anchor). The anchor, the claim and the `ready` row stayed, and nothing else appeared. |
| Retry build | Answered at the verify gate of #151. The retry was refused before any object: `BAD_COMMAND`, `kubernetes_cannot_continue_a_build`. The first build stayed parked. |
| Release after the retention | #152 was stopped at its verify gate and its ticket closed; the close made the row `finished`. Its `updated_at` was then set 8 days back **by hand in the database copy**, and the sweep interval to 1 minute. The next sweep deleted that unit's anchor and claim, wrote `released_at`, and logged the release. The parked build of #151 was not touched. |

## What the proof found

1. **A work item's build was refused `kubernetes_requires_fetch_host`** (#150). Every other kind of unit named its forge
   as the host its clone may reach; a held build did not. The cluster test sets that host by hand, so CI was green.
   Fixed in `c997ead6` with a test of the builder.
2. **The test cluster's run worker used the dev database, not the copy.** Found before the new worker started, so V6
   ran on the copy only.
3. **A build whose item is stopped at a gate, or whose retry fails, stays `ready` on the run worker for ever.** The
   orchestrator tells the run worker to end a build only on a takeover, a retired item or an ended pull request. A Stop
   at the verify gate (#152) and a refused retry (#151) sent nothing, so the retention never sees those builds and each
   keeps its claim. Closing the ticket ended #152's build. Not fixed here: it needs the orchestrator to say that an item
   is over, which belongs with step 6. This was so on Docker before; on Kubernetes each such build counts against the quota.

## What this does not prove

- **A push.** No permit was given: verify cannot pass on this arm until step 5. The publisher pod of a permit ran on kind
  in CI with a stand-in, and the real publisher's push is tested against a git origin in `spire-publisher`.
- **A model.** The agent was a script.
- **The retention's own clock.** The row's end time was set by hand; the selection by age is proven against a test database.
- **Another node, network storage, a lost claim.** One node, local storage.
- **The dashboard.** Every action was an API call or a ticket.

## What stays on the operator's machine

The parked build of #151 (one ConfigMap and one 2 GiB claim in `spire-runs`), the open tickets #150 and #151, the build
setup of `spire-test` in the database copy (`composed`), and the changed run worker deployment (sweep every minute, the
database copy).
