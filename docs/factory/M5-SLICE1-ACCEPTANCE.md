# M5 slice 1 acceptance record: one review unit on Kubernetes

M5 slice 1, "one safe review pod on Kubernetes", has its first live proof
([slice 1 plan](../superpowers/plans/2026-11-28-m5-slice1-k8s-review-pod.md),
[design](../superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md), ADR-052, and
[RUN-TOPOLOGY.md](RUN-TOPOLOGY.md) §6B.3). On `artyomsv/spire-test`, a harness review ran as two pods on a Kubernetes
cluster, posted its review, and a closed pull request removed its unit within seconds.

The proof ran on 2026-11-29, on the operator's machine, from PR #461 at `a79af21a`. It is a local proof, not a
deployment: the plan's homelab scratch namespace was replaced, by the operator's choice, with a local cluster.

- **Cluster:** kind v0.33.0, node image `kindest/node:v1.37.0`, Calico v3.31.0 (the CI job's setup), on Docker Desktop.
  Run namespace `spire-m5-runs` with `default-deny` and `pod-security.kubernetes.io/enforce: restricted`, applied by hand.
- **Run worker:** in dev mode on the host, outside the cluster, with `SPIRE_RUN_RUNTIME=kubernetes`, a kubeconfig for the
  kind cluster, `SPIRE_RUN_POD_IP` set to the host's address as seen from the node, and the API canary
  `10.96.0.1:443`. The worker reads the cluster DNS from `/etc/resolv.conf`; on Windows a one-line stand-in file
  (`nameserver 10.96.0.10`) was placed and removed after the proof. To repeat this setup on slice 2 or later, also set
  `SPIRE_RUN_K8S_SELF_CHECK=skip`: the startup self-check needs the worker's own pod, namespace and pod labels, which
  a host-run worker does not have, so without it the worker refuses to start.
- **Images:** `spire-publisher` and `spire-egress-proxy` built locally from the branch and loaded into kind;
  `ghcr.io/artyomsv/spire-model-proxy:0.1.8` and `ghcr.io/artyomsv/spire-agent-codex:0.1.4` pulled by the node.
- **Rest of the stack:** the dev stack's orchestrator, gateway, review worker and UI containers, unchanged by this branch.
- **Repository:** "Review with" Harness, Codex, model `gpt-6-astra`.

The chart did not deploy the run worker, so its Role and its run namespace templates were not exercised here (the CI
test `ChartRoleIT` runs a unit under the chart's Role).

## The checks

| | 1. API-key review | 2. Seat review | 3. Close during review |
|---|---|---|---|
| Pull request | [#115](https://github.com/artyomsv/spire-test/pull/115), heads `71c6aa5c` and `1c5ab26f` | [#115](https://github.com/artyomsv/spire-test/pull/115), head `07b61e61` | [#116](https://github.com/artyomsv/spire-test/pull/116) |
| Run | `…:review-115-71c6aa5ce335-57633c32:1` and the round for `1c5ab26f` | `run::github:artyomsv/spire-test:review-115-07b61e6120fd-a966d2d2:1` | `run::github:artyomsv/spire-test:review-116-19ed1fb154d6-c1cfaa6c:1` |
| Paid with | `API_KEY` (`openai-api`) | `SUBSCRIPTION` (`factory-seat-1`) | `SUBSCRIPTION` |
| Outcome | failed `MODEL_UNAVAILABLE`, "exit 1, no output" | succeeded, 09:41:44–09:43:13 UTC | cancelled, `CANCELLED` |
| Review posted | none | `APPROVED` on `07b61e61` | none |

### 1. API-key review: the vendor refused the key

The unit started as designed: the proxy pod's seal, its three proxies, then the unit pod's seal, `fetch` (a clone of
the pull request through the fetch proxy), `fetch-closed`, the publisher and the agent. The fetch proxy's container
ended after the close, so the proxy pod reported 2 of 3 ready, as designed.

The agent's log, captured on the second round, showed six `POST http://spire-model:8080/v1/responses` calls answered
`401 Unauthorized: spire-model: the vendor refused the credential`. The model proxy logged six
`POST /v1/responses -> 401`; the egress proxy logged one `CONNECT api.openai.com:443` from `127.0.0.1` and an
established connection. So the agent reached the vendor only through its model proxy, and the key was refused by the
vendor. The same key had last been used successfully on 2026-11-09.

The run ended `MODEL_UNAVAILABLE`, not `CREDENTIAL_REJECTED`, and the key was not marked: the arm's `modelProxyOf`
returns nothing yet (slice 2; docs/UNVERIFIED.md, the slice 1 entry).

The egress proxy also logged one refused connection from the node's address before the run: the kubelet's TCP startup
probe on port 8888. The proxy accepts loopback only, so it refused the probe and still passed it.

### 2. Seat review: a posted review

| Read | Result |
|---|---|
| Pods during the run | `unit-47d09d618d5d27e9-proxy` and `unit-47d09d618d5d27e9-unit`, with the anchor and the two policies |
| `env` entries in either pod spec | none; every container reads only its own Secret through `envFrom` |
| Secret per container | `fetch` → `-env-fetch`; `publisher` → `-env-publisher`; `agent` → `-env-agent`; `model-proxy` → `-env-model`; `egress-proxy` → `-env-egress`; `fetch-proxy` → `-env-fetchproxy`; `seal` and `fetch-closed` → none |
| `automountServiceAccountToken` | `false` on both pods |
| `/inputs` | mounted in `fetch` (an empty directory) and `agent` (the inputs Secret) only |
| Restarts | 0 for every container, the publisher (a native sidecar) included |
| Model proxy log | `POST /backend-api/codex/responses -> 200` (6), `GET /backend-api/wham/* -> 200` (3), and three `aborted` reads at the end of the run |
| Egress proxy log | `CONNECT chatgpt.com:443` only |
| Publisher | one `artifact` event |
| After the run | no pod, anchor, policy or Secret of the unit left in the namespace |

The Secret values were never read. The agent's Secret holding only placeholders is proven by `UnitSecretsTest` in CI,
not by this check.

### 3. Close during review

#116 was opened, its agent was running 25 s later, and the pull request was closed at 09:49:38 UTC. Both pods were
gone 11 s later, the run ended `cancelled`, and no unit Secret was left. The anchor and the two policies stayed, as the
cancel path keeps them for `destroy`; the orphan sweep removed them about 4 minutes later.

## Findings checks (second session, same day)

The operator then replaced the refused key: the old `openai-api` was deleted and a new `openai` key was added in
Settings → Harness credentials (adding a key checks only its HTTPS address, not the key). The dev stack's orchestrator,
gateway and review worker were rebuilt from the branch at `c69d0f3d`, and the kind cluster and the run worker were set
up again as above. Two pull requests with deliberate defects were opened, each a first review:

| | 4. Findings on an API key | 5. Findings on a seat |
|---|---|---|
| Pull request | [#117](https://github.com/artyomsv/spire-test/pull/117), head `a3681d27`: an order total with a `<=` loop bound, no null check on `items`, a division by a possibly zero count | [#118](https://github.com/artyomsv/spire-test/pull/118), head `bf877f40`: 1-based paging computed as `page * pageSize`, a page count rounded down |
| Paid with | `API_KEY` (the new key) | `SUBSCRIPTION` (`factory-seat-1`) |
| Outcome | succeeded, 11:17:54–11:21:08 UTC | succeeded, 11:22:49–11:24:26 UTC |
| Review posted | `CHANGES_REQUESTED`, 4 inline findings: the loop bound (line 10, MAJOR), the null `items` (line 18, MAJOR), the zero count (line 19, MINOR), and money held in floating point against the target branch's rules (line 4, MAJOR) | `CHANGES_REQUESTED`, 2 inline findings: the skipped first page (line 9, MAJOR) and the lost final page (line 15, MAJOR) |
| Model proxy log | `POST /v1/responses -> 200` (6) | `POST /backend-api/codex/responses -> 200` (7), `GET /backend-api/wham/* -> 200` (3), three `aborted` reads |
| Egress proxy log | `CONNECT api.openai.com:443` only; the kubelet's probe refused | `CONNECT chatgpt.com:443` only |
| After the run | no unit object left | no unit object left |

Every planted defect was found on both payment paths. The rule-based finding on #117 shows the agent read the target
branch's `.codespire` from inside the unit.

## What this proof does not cover

- The homelab cluster (k3s, kube-router), DOKS (Cilium) and `spired.dev`: no unit has run there. The seal's reason to
  exist, a new pod's open first second, was measured on k3s by the spike only.
- The chart's run worker Deployment, Role and run namespace in a real install.
- A run worker inside the cluster: here it ran on the host, so its own pod IP, the downward API and an in-cluster
  service account were not used.
- A rejected key's `CREDENTIAL_REJECTED` and its mark, and any egress record from this arm (slice 2).
- Re-reviews, replies, forks and Claude Code (slice 4); seat sign-in on Kubernetes (slice 5).

## Afterwards

All four pull requests were closed and their branches deleted. The kind cluster, the stand-in `resolv.conf` and the
local run worker were removed after each session. The repository's paid-with setting, switched to `API_KEY` for checks
1 and 4, was set back to `SUBSCRIPTION`. Two empty folders made for the stand-in, `C:\etc` and `E:\etc`, remain.
