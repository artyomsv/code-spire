# The factory on Kubernetes, step 3: the agent's internet access

Status: draft, waits for the operator's approval. Part of [the whole path](2026-12-17-factory-on-kubernetes-step-1-design.md).

## Intent

An agent that writes code often needs packages. On Kubernetes it reaches its model and nothing else, so `npm ci` fails. Each
repository gets a setting that says what its agent may open.

**The operator's decisions (2026-12-17):** a host list and open internet are both possible; the setting is per repository, in
the dashboard, beside the build setup.

## Goals

- An administrator chooses **As installed**, **Off**, **List** or **Open** for a repository.
- The setting covers the runs that write code: `/fix`, manual runs and held builds (held builds reach Kubernetes in step 4).
- The run page shows the sites the agent asked for and the ones that were refused, so a person knows what to add to a list.

## Not in this step

- **Reviews, replies, specifications and plans.** They never get internet: a review may hold a stranger's code.
- **Verify.** Its own setting is step 5.
- **Tools in the agent image.** The Codex image has Node, npm and git only, no Java, Python or Go. Internet access alone does not
  make a Java build run; that needs an agent image with the tools, which a deployment can already name.
- **Docker with the credential proxy on `ALL`.** Such a build has no way out today either. List and Open are refused there by
  name (`agent_internet_needs_unproxied_docker`). `ALL` is not Docker's default.

## How it is today

| Where | What a build's agent can open |
|---|---|
| Docker, default | every host through the unit's egress proxy, which records it (`SPIRE_RUN_EGRESS_MODE=report`) |
| Docker, `enforce` | the harness's own hosts |
| Kubernetes | `spire-model:8080` only; no DNS |

## The setting

| Value | Kubernetes | Docker (agent holds the credential) |
|---|---|---|
| As installed (default, nothing stored) | model only, as today | as `SPIRE_RUN_EGRESS_MODE` says, as today |
| Off | model only | the harness's hosts, enforced |
| List | model, and the listed hosts | the harness's hosts and the listed ones, enforced |
| Open | model, and every public host | every host, recorded |

"As installed" exists so that an upgrade changes nothing. With `SPIRE_RUN_EGRESS_MODE=off`, Docker's kill switch, there is no
proxy to enforce with: Off and List are refused `agent_internet_needs_egress_proxy`, never ignored.

A listed host is a bare name (`registry.npmjs.org`) or `*.` before a name with at least one dot (`*.example.com`, which does not
match `example.com` itself). No scheme, port, path or IP address. At most 50. Ports 443 and 80 only, as today.

## Approaches

| | Good | Bad |
|---|---|---|
| **A. A web proxy in a pod of its own (chosen)** | the pod that holds the model credential never handles traffic the agent steers; its policy can be narrower than that pod's | one more pod for such a run |
| B. A fourth container in the proxy pod | no new pod | an untrusted agent talks HTTP to a process that shares loopback and a network policy with the model proxy |
| C. Open the agent's own pod with a policy | nothing new to run | a policy names addresses, not hosts, so List is impossible, nothing is recorded, and the agent gets DNS |

## Design

### 1. Where the setting lives

`repository_build_defaults` gains `agent_internet` (`off`, `hosts`, `open`, or null for As installed) and `agent_internet_hosts`
(text array), in V148. The build setup's form, API and revision carry them; the save refuses by name
(`agent_internet_invalid`, `agent_internet_host_invalid`, `agent_internet_hosts_empty`). A form that does not send the field keeps
what is stored, as `preparation` does. It needs `spire-admin`, like the rest of that form. It is **never** read from the repository
(`.codespire`), the ticket or a comment: those are what an attacker writes.

It is read when the run is dispatched, so a change applies to the next run. A repository with no build setup is As installed.

### 2. On the wire

`ExecuteRun` gains `agentInternet`, a small record (mode and hosts) or null, with a wither; null means As installed, which is what
a run already on the bus decodes to. The record checks its own hosts, so the worker never builds a filter from an unchecked
string. Only `/fix`, manual runs and `WorkRunAssembly` set it. `RunUnitBuilder` ignores it for a review or draft unit, so a mistake
in the orchestrator cannot open one.

### 3. Docker

No new container. The setting replaces the mode and hosts of the unit's existing egress proxy, per the table above.

### 4. Kubernetes

A run with List or Open gets pod W, and the others stay exactly as they are.

```
Pod W  "web"   unit-<d>-web     role=web
  init       seal        as pod P's: canaries closed, DNS open
  container  web-proxy   :8891  tinyproxy, the same image; List filters by name, Open does not; no credential, no volume but /tmp
```

- **Pod U** gets a host alias `spire-web` for W's address, and the agent gets `HTTP(S)_PROXY=http://spire-web:8891`, `NO_PROXY=spire-model`
  and the same for Java tools (`JAVA_TOOL_OPTIONS`). The fetch and the model proxy do not use W.
- **U's policy** also allows TCP 8891 to W. The seal of U still proves that everything else is closed. The agent still has no DNS.
- **W's policy:** ingress from its own pod U on 8891; egress to DNS and to public addresses on 443 and 80. The private blocks of
  `runWorker.runs.egress.extraCidrs` are added for **List** (an internal package registry that the operator named), and for **Open**
  only when the deployment has a corporate proxy to chain to. So Open never reaches the private network.
- **Order:** W is made with P, before U, because U needs its address. Cancel, destroy, the failed-create path and the watchdog
  cover W as they cover P. W's deadline is P's.
- **The quota** stays at 12 pods: such a run uses 3 pods, then the publisher's. `limits.cpu` and `limits.memory` are checked again.

### 5. What is recorded and shown

`egressOf` returns the model's calls and the web proxy's. A refused web host is recorded and shown, and never becomes the run's
cause: an agent that fails after it tried one more site failed for its own reason. `BLOCKED_EGRESS` keeps its meaning for the
harness's own hosts. The run page gets a **Sites** list from `run_egress`, which nothing shows today: host, and opened or refused.
The last 200 hosts of a run are kept.

## What an operator must know

- **Open lets a steered agent send the repository's code to any site.** The model credential and the write credential are not in its
  pod, so it cannot send those. The form says this beside Open.
- **List is by host name.** A host that serves anyone's content (`raw.githubusercontent.com`, `*.amazonaws.com`) is nearly open. Package
  sites accept uploads too. The form says so.
- A package's install script runs in the agent's pod with the agent's rights, as it would on a developer's machine. The gate and the
  review still stand between it and the default branch.
- An attached host list does not follow redirects: a download that moves to another host needs that host listed. The Sites list names it.

## Failure behaviour

| What | Result |
|---|---|
| W does not start, or its seal fails | the run fails to start, as for P, before the agent spends anything |
| W dies while the agent works | its calls fail; the run goes on, because the model is reached through P |
| a host that is not listed | the proxy answers 403; recorded as refused |
| an old run worker | does not know the field and runs as installed; roll the run worker before the orchestrator |

## Tests

- The record: valid and invalid hosts, wildcards, the limits. The table: each value on each arm, and that a review or draft unit
  ignores it.
- Manifests: without the setting, every manifest is byte for byte as before. With it, W's policy, that Open has no extra block, that
  List has, that W has no Secret but its own configuration.
- On kind: an agent with List opens a listed test server by name through W, is refused another, cannot reach it directly, and cannot
  reach the API server or the kubelet through W. Open reaches both servers and still not those two. The run worker uses the chart's Role.
- The form: each value, the host list, the warnings. The run page's Sites list.
- Live: an agent on the local kind cluster runs `npm ci` in a test repository with List, then with the host removed.

## Size

M. Two pull requests are possible (the setting with Docker, then Kubernetes), but one is planned: alone, the first would let an
operator choose a value that Kubernetes refuses.
