# The factory on Kubernetes, step 1: acceptance record

Specification and plan runs on a Kubernetes run worker have their live proof
([design](../superpowers/specs/2026-12-17-factory-on-kubernetes-step-1-design.md), ADR-052 amended 2026-12-17).

The live checks ran on 2026-12-17, on the operator's machine, for PR artyomsv/code-spire#587.

- **Cluster:** the kind cluster of [slice 3](M5-SLICE3-ACCEPTANCE.md), Kubernetes v1.37.0, Calico v3.31.0, one node.
- **Run worker:** the chart's templates with the image name replaced by one built from commit `012c0cb9` on that machine.
  The commits after it move one line into a named method, move tests and change documents.
- **Unit images:** `spire-publisher`, `spire-model-proxy` and `spire-egress-proxy` at `sha-53a0228`,
  `spire-agent-codex:0.1.4`, from GHCR.
- **Rest of the stack:** the dev stack on Docker. Repository `artyomsv/spire-test`, preparation `generated`, Codex
  `gpt-6-astra` on a subscription seat.

## The live checks

Times are UTC.

| Check | What was done | Result |
|---|---|---|
| A specification | artyomsv/spire-test#137, one label | one `SPEC` run as two pods, 72 s, cost 0; the specification was posted to the ticket; `chatgpt.com` only |
| A plan | the same ticket | one `PLAN` run, 72 s, cost 0; the item waited for approval; `chatgpt.com` only |
| The credential | `auth.json` read inside the plan's agent, names and lengths only | the access token's claims are `exp`, `spire_placeholder` and the vendor's; the refresh token is empty |
| The network | connections tried from inside the plan's agent | `github.com`, `chatgpt.com`, `1.1.1.1` and an address of GitHub timed out; `spire-model:8080` opened |
| A build | the plan approved on the ticket | `BAD_COMMAND`, `kubernetes_cannot_build`, a few seconds after the approval; no pod was seen |
| A worker stopped in a draft | artyomsv/spire-test#138, the worker's pod deleted while the agent ran | `worker_stopped` was read 2 s later; both pods were gone 7 s after the delete; the anchor stayed for the watchdog and was gone when read 9 minutes later |
| The build lane off | `SPIRE_RUN_BUILD_LANE=off` set on the running Deployment | the worker started and warned; the group `spire-run-worker` had no member |
| A Docker worker beside it | three tickets at once, artyomsv/spire-test#139 to artyomsv/spire-test#141 | three specifications, plans, builds and verifies; three pull requests (artyomsv/spire-test#142 to artyomsv/spire-test#144), reviewed; the Kubernetes worker's log names none of the builds |

The plans were approved, and the land gates were left open: nothing was merged.

## The checks in CI

- `DraftOnKindIT` runs a specification unit on kind, on Calico and on Cilium, with a stand-in clone and agent.
- **The guards.** One commit broke seven lines (run 50060972063). Seven tests turned red, one for each line, and it was
  reverted.

## What this proof does not cover

- A draft run on the homelab, on DOKS or on `spired.dev`, on an API key, or on Claude Code (refused by its policy).
- A large repository, the quota under load, and the very small stop window (docs/UNVERIFIED.md).
- The fault itself: a Kubernetes worker with its build lane on beside a Docker one was not run again.
