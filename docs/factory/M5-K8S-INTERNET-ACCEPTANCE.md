# The factory on Kubernetes, step 3: acceptance record

What a repository lets its agent open has its live proof on Kubernetes, with a stand-in agent
([design](../superpowers/specs/2026-12-17-factory-on-kubernetes-step-3-design.md), ADR-052 amended 2026-12-17).

The live checks ran on 2026-12-17, on the operator's machine, for PR artyomsv/code-spire#589.

- **Cluster:** the kind cluster of [slice 3](M5-SLICE3-ACCEPTANCE.md), Kubernetes v1.37.0, Calico v3.31.0, one node.
- **Run worker:** the chart's templates of this branch, with a run worker image built from commit `3a2755a0` on that machine.
  The cluster's Role was older than the chart's, and the new worker's self-check refused to start (`permission_missing`) until
  the chart's Role was applied.
- **Other unit images:** the publisher of step 2, `spire-model-proxy` and `spire-egress-proxy` at `sha-53a0228` from GHCR. The
  web proxy is that same egress image.
- **Orchestrator:** this branch, on a copy of the dev database, so V149 (numbered V148 until 2026-12-19) ran on real data. Each run was a manual run
  (`POST /api/runs`) on `artyomsv/spire-test`, after a save of the setting through `PUT …/factory/internet`.

**The agent was a stand-in.** The node's agent image had its `codex` command replaced by a script that calls no model. It
runs `npm install is-number@7.0.0` from the real npm registry, asks for `example.com:443`, and commits what happened in one
file. The clone, the proxies, the policies, the disk, the publisher and the push are the real ones.

## The live checks

| Setting | Pods of the unit | `npm install` | `example.com` | The run's sites |
|---|---|---|---|---|
| List: `registry.npmjs.org` | U, P, W, then B | installed | failed | `registry.npmjs.org` opened |
| List: `example.com` | U, P, W, then B | failed, 403 | opened | `registry.npmjs.org` refused, `example.com` opened |
| Open | U, P, W, then B | installed | opened | both opened |
| Off | U, P, then B | failed, no name resolved | failed | none |
| As installed | U, P, then B | failed, no name resolved | failed | none |

- With a web pod the agent had `HTTPS_PROXY=http://spire-web:8891` and `NO_PROXY=spire-model,localhost,127.0.0.1,::1`; with none
  it had no proxy variable.
- A unit with a web pod had four policies beside `default-deny` while its agent ran (`unit`, `proxy`, `to-web`, `web`); one
  without had two.
- Every run pushed its branch and ended `succeeded`: a refused package site did not become the run's failure.
- `GET /api/runs/{id}/sites` answered the second run's two sites with `refused` and `opened`, source `web`.
- Each push opened a pull request, and the reviewer reviewed it on the same worker with the real Codex. **A review unit had no
  web pod and no web policy**, while the repository's setting was a list or open.
- About three minutes after the last run the run namespace held no pod, Secret, ConfigMap, policy or claim of a unit, and the
  worker's log held no token-shaped string.

## The checks in CI

- `WebPodIT` runs the unit with its web pod on kind with the chart's own Role, on Calico and on Cilium: a listed site is
  reached by name, an unlisted one is refused, the agent cannot reach the site without the proxy, and the API server is not
  reachable in Open. On Cilium an allowed block does not open a pod of the same cluster, as deploy/README.md says.
- **The guards.** One commit broke eleven lines. Seventeen tests turned red, at least one for each line, and it was reverted.

## What this proof does not cover

- **The dashboard.** The setting was saved and read through the API. The card, the line on the decision and the Sites list were
  not seen in a browser.
- A work item's build with an approved setting, and the refusal of a plan after a save (tests only): held builds are step 4.
- A model that installs packages by its own choice. The Docker arm, where the setting changes the unit's one proxy.
- `agentCidrs` with a real internal registry; a site that is allowed and not reached; the homelab, DOKS and `spired.dev`.
