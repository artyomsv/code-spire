# The factory on Kubernetes, step 3: the agent's internet access

Status: approved by the operator on 2026-12-17, after a check against the code (23 findings, all taken in). Part of [the whole path](2026-12-17-factory-on-kubernetes-step-1-design.md).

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
- **Kubernetes behind a corporate proxy.** List and Open are refused there (`agent_internet_behind_corporate_proxy`): the hosts that
  proxy can reach, and its `NO_PROXY` list, would be open to the agent.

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
| Open | model, and every public host | every host, recorded, whatever `SPIRE_RUN_EGRESS_MODE` says but `off` |

"As installed" exists so that an upgrade changes nothing. With `SPIRE_RUN_EGRESS_MODE=off`, Docker's kill switch, there is no
proxy: Off, List and Open are refused `agent_internet_needs_egress_proxy`, never ignored. An administrator's Open does override a
Docker host set to `enforce`: the setting is the administrator's, and the host's own stop is `off`.

Only the run worker knows these modes, so a save cannot refuse them. The run fails `BAD_COMMAND` with the name above before
anything is created, and the form says that the run worker may refuse the value.

A listed host is a bare name (`registry.npmjs.org`) or `*.` before a name with at least one dot (`*.example.com`, which does not
match `example.com` itself, and does match `a.b.example.com`). The last label starts with a letter, which keeps out every form of an
IP address. No scheme, port or path. At most 50. On Kubernetes the policy allows ports 443 and 80 only; on Docker the proxy
limits the port of HTTPS calls but not of plain HTTP ones, as today.

## Approaches

| | Good | Bad |
|---|---|---|
| **A. A web proxy in a pod of its own (chosen)** | the pod that holds the model credential never handles traffic the agent steers; its policy can be narrower than that pod's | one more pod for such a run |
| B. A fourth container in the proxy pod | no new pod | an untrusted agent talks HTTP to a process that shares loopback and a network policy with the model proxy |
| C. Open the agent's own pod with a policy | nothing new to run | a policy names addresses, not hosts, so List is impossible, nothing is recorded, and the agent gets DNS |

## Design

### 1. Where the setting lives

A table of its own, `repository_agent_internet` (mode `installed`, `off`, `hosts` or `open`; hosts; revision; who and when), in V149 (numbered V148 until 2026-12-19), as
the land setup has one. Not columns of the build setup: that row needs a harness, a model and a base branch, and a repository
that only uses `/fix` has none. The card sits beside the build setup on the repository's Factory tab. No row means As
installed, and choosing As installed again stores that word. The save refuses by name (`agent_internet_invalid`,
`agent_internet_host_invalid`, `agent_internet_hosts_empty`, `agent_internet_changed`) and needs `spire-admin`. It is **never** read
from the repository (`.codespire`), the ticket or a comment: those are what an attacker writes.

**When it is read.** `/fix` and a manual run have no approval, so they read it when they are dispatched. A work item's build uses
what its plan was approved with: the preparation's binding hashes the mode and the hosts when they are set, as it has the model
and the payment, and the approval screen shows them. So a later change cannot open an approved build, and each step of one
plan has the same access. An item approved before the upgrade is As installed.

### 2. On the wire

`ExecuteRun` gains `agentInternet`, a small record (mode and hosts) or null, with a wither; null means As installed, which is what
a run already on the bus decodes to. The record checks its own hosts, so the worker never builds a filter from an unchecked
string. In the run unit it is a component of its own, `web`, null for a stored unit of before: `egress` is the model proxy's list on
Kubernetes, and the two must not mix. Only `/fix`, manual runs and `WorkRunAssembly` set it. `RunUnitBuilder` ignores it for a review or draft unit, and
`UnitRefusals` refuses a read-only unit that has it, so a mistake in the orchestrator cannot open one.

### 3. Docker

No new container. The setting replaces the mode and hosts of the unit's existing egress proxy, per the table above.

### 4. Kubernetes

A run with List or Open gets pod W, and the others stay exactly as they are.

```
Pod W  "web"   unit-<d>-web     role=web
  init       seal        as pod P's: canaries closed, DNS open
  container  web-proxy   :8891  tinyproxy, the same image; List filters by name, Open does not; no credential, no volume but /tmp
```

- **Pod U** gets a host alias `spire-web` for W's address, and the agent gets `HTTP(S)_PROXY=http://spire-web:8891` and
  `NO_PROXY=spire-model,localhost,127.0.0.1,::1`. Measured 2026-12-17 on codex-cli 0.156.1: with it the model call goes to `spire-model`;
  without it every model call goes to the web proxy and the run fails. Local test servers need the other three. Java reads
  none of these variables; an agent image with Java sets its own.
- **U's policy** also allows TCP 8891 to W. The seal of U still proves that everything else is closed. The agent still has no DNS.
- **W's policy:** ingress from its own pod U on 8891; egress to DNS and to public addresses on 443 and 80. The forge's private
  blocks (`egress.extraCidrs`) are **not** added. A new chart value, `runWorker.runs.egress.agentCidrs`, empty by default, names the blocks of
  an internal package registry, and only **List** gets them. So Open never reaches a private address.
- **Placement and order:** W must run on P's node, as U must, because the hop to it is plain HTTP. P and W are made together,
  before U, and one deadline bounds the wait for both, so nothing that is sized from P's start changes.
- **Cancel** names its pods and Secrets one by one, so W is added there; destroy and the watchdog find it by label.
- **The quota** has no spare pod: two reviews, one fix with W, the self-check and a sign-in use 12 of 12 pods, 15.5 of 16 CPUs and
  about 16.2 of 17 GiB. It is raised to 14 pods, 17 CPUs and 18 GiB, and the text that explains it names W.

### 5. What is recorded and shown

An egress record gains its **source** (`model` or `web`; also in the key of `run_egress`, or a host that one proxy opened and the other refused loses a
row) and a third outcome. Today a request the proxy let through counts as allowed even when the network stopped it. The log
parser also reads whether the connection was made: **opened**, **refused** or **not reached**.

On Docker one proxy serves both, so a run with a setting has source `web` for every host the harness does not declare.

A refused or unreached web host never becomes the run's cause: an agent that fails after it tried one more site failed for its own
reason. Today any refused host turns a failed run into `BLOCKED_EGRESS`; that stays for a run with no setting.

The run page gets a **Sites** list; `run_egress` is written today and nothing reads it. `GET /api/runs/{id}/sites`, for viewers and
administrators. The proxy log parser keeps the first 256 hosts of a run, and the list says when it was cut.

## What an operator must know

- **Open lets a steered agent send the repository's code to any site.** On Kubernetes the model credential and the write credential
  are not in its pod. **On Docker's default the agent holds the model credential,** so it could send that too, as it can today. The
  form says both beside Open.
- **List makes it harder to send code out; it does not make it impossible.** The proxy sees a host name only. A host that serves anyone's
  content (`raw.githubusercontent.com`, `*.amazonaws.com`) is nearly open, package sites accept uploads, and a host on a shared CDN may
  lead to others behind it.
- A cluster whose API server has a public address (many managed ones) is reachable in Open, without a credential. `deniedCidrs`
  closes it.
- The web proxy resolves names with the cluster's DNS, so in Open an agent could learn which service names exist. It cannot
  reach them.
- A package's install script runs in the agent's pod with the agent's rights, as it would on a developer's machine. The gate and the
  review still stand between it and the default branch.
- A list does not follow redirects: a download that moves to another host needs that host listed. The Sites list names it.

## Failure behaviour

| What | Result |
|---|---|
| W does not start, or its seal fails | the run fails to start, as for P, before the agent spends anything |
| W dies while the agent works | its calls fail; the run goes on, because the model is reached through P |
| a host that is not listed | the proxy answers 403; recorded as refused |
| the network stops a site the proxy let through | recorded as not reached |
| an old run worker | does not know the field and runs as installed, which on Docker is open. Off and List hold only once every run worker is rolled; roll them before the orchestrator, which is what offers the setting |

## Tests

- The record: valid and invalid hosts, wildcards, the limits. The table: each value on each arm, and that a review or draft unit
  ignores it.
- The binding: each value changes it, an older preparation reads as As installed, and the approval screen shows the value.
- Manifests: without the setting, every manifest is as before. With it, W's policy, that Open has no private block and List has
  only the agent's, and that W has no Secret but its own configuration.
- The log: opened, refused, not reached, from lines of the real tinyproxy 1.11.2; the cut at 256; both sources for one host.
- On kind: an agent with List opens a listed test server by name through W, is refused another, cannot reach it directly, and cannot
  reach the API server or the kubelet through W. Open reaches both servers and still not those two. The run worker uses the chart's Role.
- The form: each value and back to As installed, the host list, the warnings. The run page's Sites list.
- Live: an agent on the local kind cluster runs `npm ci` in a test repository with List, then with the host removed.

## Size

M to L, larger than planned: the approval binding and the true site record were not in the first estimate. Two pull requests are possible (the setting with Docker, then Kubernetes), but one is planned: alone, the first would let an
operator choose a value that Kubernetes refuses.
