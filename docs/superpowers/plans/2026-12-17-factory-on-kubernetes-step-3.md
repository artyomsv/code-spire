# The factory on Kubernetes, step 3: agent internet access. Implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** an administrator chooses per repository what a code-writing agent may open: As installed, Off, List or Open.

**Architecture:** the setting is a row of its own, copied into an approved preparation and onto `ExecuteRun`. On Docker it replaces the
mode and hosts of the unit's egress proxy. On Kubernetes List and Open add one pod with a second tinyproxy. Egress records gain a
source and "not reached", and the run page shows them.

**Tech Stack:** Java 25, Quarkus, fabric8, tinyproxy 1.11.2, React Query, Helm.

**Spec:** `docs/superpowers/specs/2026-12-17-factory-on-kubernetes-step-3-design.md`

## Global Constraints

- No builds or tests on the host: each task is verified in CI on the pull request into `feat/factory-on-k8s`.
- At most 300 lines a class (one already over must not grow), 30 a method, 3 parameters, no boolean mode parameter.
- Nothing stored or sent means As installed, and changes no manifest, no binding hash and no Docker behaviour.
- A review, reply, specification or plan never gets the setting.
- Names: alias `spire-web`, port `8891`, role `web`, pod `unit-<d>-web`, policy `unit-<d>-web-policy`.
- Refusals: `agent_internet_needs_egress_proxy`, `agent_internet_needs_unproxied_docker`, `agent_internet_behind_corporate_proxy`.

## Review Focus

1. A host written in capitals, with a space around it, or twice: one clean entry.
2. Choosing As installed again after Open: the next run is as installed.
3. The same host opened by the model proxy and refused by the web proxy: two rows.
4. A cancel between the creation of P, W and U: no pod and no Secret stays.
5. An agent whose only refused host is a package site: the run keeps its own failure cause.

## Task 1: the value and the wire (`spire-contract`)

- Create `work/AgentInternet.java`: `record AgentInternet(Mode mode, List<String> hosts)`, `Mode {OFF, HOSTS, OPEN}`, `MAX_HOSTS = 50`,
  `static boolean validHost(String)`; the constructor strips, lower-cases, sorts and removes doubles, refuses a bad host, hosts
  without `HOSTS`, and `HOSTS` without hosts.
- `RunCommand.ExecuteRun` gains `agentInternet` (null: as installed) and `withAgentInternet`; every wither keeps it.
- `WorkPreparation` gains `agentInternet`; `binding()` appends mode and hosts **only when it is set**. No new version: 6 also carries
  the several-steps rule, so a 7 would give composed plans that rule.
- `RunResult.EgressAttempt` gains `unreached` (absent: false) and `source` (`model` or `web`; absent: `model`).
- Tests: `AgentInternetTest` (valid and invalid hosts, `10.0.0.1`, `2130706433`, `*.com`, `*`, trailing dot), binding unchanged when null,
  changed by mode and by each host, round trips of old JSON, schema snapshot.

## Task 2: the proxies' rules (`spire-runtime`)

- `EgressPolicy` accepts `*.example.com`; `TinyproxyConfig.filterFor` renders it `^.+\.example\.com$`.
- `RunUnitSpec` gains `EgressPolicy web` (null: none) and `withWeb`; `WEB_PROXY_ALIAS`, `WEB_PROXY_PORT`, `WEB_PROXY_ADDRESS`. It needs a model proxy.
  The agent then gets the proxy variables and `NO_PROXY=spire-model,localhost,127.0.0.1,::1`.
- `EgressAttempt` gains `unreached` and `Source {MODEL, WEB}`; `ProxyLogParser` reads `Established connection to host`.
- Tests on lines recorded from the real image: opened, refused, not reached, cut at 256.

## Task 3: the Kubernetes pod (`spire-runtime-k8s`)

- `WebPod`, `UnitPolicies.web` and the extra peer in `UnitPolicies.unit`, the `web` Secret, the alias in `UnitPod`, one deadline for both
  waits in `UnitStart`, `UnitTeardown`, `ProxyRecords`, `KubernetesRuntimeConfig.agentAllowedCidrs`, `UnitRefusals` (read-only unit, corporate proxy).
- Tests: manifests with and without the setting, cancel and failed create, records of both proxies; on kind a listed host by name,
  another refused, no direct way, no API server through W.

## Task 4: the run worker and Docker

- `AgentInternetAccess` turns the setting into the unit's egress or web policy and refuses by name; the Docker arm refuses a web policy.
- `EgressResults`: on Docker a host the harness does not declare is `web`; only a refused `model` host is `BLOCKED_EGRESS`.

## Task 5: the orchestrator

- V149 (numbered V148 until 2026-12-19): `repository_agent_internet`; `run_egress` gains `source` and `unreached`, and its key the source.
- `AgentInternetSettings` (get, save with revision), `AgentInternetResource` (`/api/repositories/{repository}/factory/internet`), the dispatch of
  `/fix` and manual runs, the three places that make a preparation, `WorkRunAssembly` from the approved preparation.
- `GET /api/runs/{id}/sites`.

## Task 6: the dashboard

- The card "What the agent may open" on the Factory tab, the line in the decision evidence, the Sites list on the run page.

## Task 7: chart, documents, proof

- `runWorker.runs.egress.agentCidrs`, the quota 14 pods, 17 CPUs, 18 GiB; README, SECURITY, RUN-TOPOLOGY, UNVERIFIED, ADR-052, HISTORY, sheets, changelog.
- Pull request, CI, Fable review, mole, mutation check, the live proof on the local kind cluster, merge, compare with master.
