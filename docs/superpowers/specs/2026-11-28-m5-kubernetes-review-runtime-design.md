# M5: harness reviews on Kubernetes — design

Status: approved 2026-11-28 (operator delegated approval after an independent final review; all 15 findings applied). Slice 0 (the spike) is done. Slice 1 is built on branch `feat/m5-k8s-review-runtime` (PR #461), proven in CI on kind, and live-proven on 2026-11-29 on a local kind cluster only, with the run worker on the host (docs/factory/M5-SLICE1-ACCEPTANCE.md; the homelab scratch namespace of M5-AC-4 was replaced by the operator's choice); slice 2 is merged (PR #462), released in v0.2.0 and deployed on spired.dev, where one review on an API key is live-proven on 2026-12-01 (docs/factory/M5-SLICE2-ACCEPTANCE.md; the refused-key check, M5-AC-13, is open, and DOKS is unproven); the amendments of 2026-11-29 (salvage, policy names, extra CIDR rules, the init timeout) are marked in place.

Sources were read from `origin/master` at `18ce9fc9`. Text marked **builder call** or **proposal** is the
designer's own; the operator has not ruled on it. Text marked **not verified** was not checked.

## Why

Production (`https://spired.dev`) is reviewer-only. It has no run worker, so every review there is one API call
to a model. A harness review (Codex or Claude Code as a read-only run of kind `REVIEW`, `RECONCILE` or
`FOLLOWUP`, ADR-050) holds a checkout and reads the code around the change. It is the better review.

A harness review needs a run worker, and the run worker needs a Docker daemon today
(`spire-run-worker/.../WorkerRuntimes.java` names `DockerRunRuntime` and nothing else). The Helm chart carries
no run worker (`deploy/README.md`, "Kubernetes does NOT get the run worker yet"). M5 gives the run worker a
Kubernetes runtime and puts it in the chart, so reviews run on a harness inside the cluster.

## What the operator decided (2026-11-28)

1. **A separate namespace for unit pods** (for example `spired-runs`; a chart value). Never the app namespace.
2. **API keys and Codex seats in the first delivery.** So a Kubernetes sign-in runtime is in M5, as its own
   slice after the API-key review pod.
3. **"M5 done" is the harness review lane live on spired.dev:** `REVIEW`, `RECONCILE`, `FOLLOWUP`, fork pull
   requests; Codex on a key and on a seat; Claude Code on a key. Builds, `PublicationRuntime` and the `pi`
   harness move to a later milestone. **The M5 entry in `docs/factory/ROADMAP.md` and the milestone table in
   `docs/factory/PRD.md` must be rewritten** (today: "`spire-harness-pi` … `spire-runtime-k8s` … the same work
   item runs to a pull request under both harnesses and both runtimes").
4. **Keep the egress proxy and the model proxy.** Plain standard `NetworkPolicy`. No Cilium requirement.
5. **Per-run Secrets in etcd are accepted.** Record it in `docs/SECURITY.md`.
6. **Any conformant cluster.** Standard APIs only: Pods, Secrets, ConfigMaps, `NetworkPolicy`, native sidecars
   (Kubernetes 1.29 or later). No CNI-specific feature. A cluster that does not enforce `NetworkPolicy` makes
   every run fail loudly. It never runs open.
7. **Two pods per unit and a seal check.** The agent pod's policy is "TCP to its proxy pod only" from the
   moment it is created. Init fetches the code through the proxy pod. No policy swap.
8. **A new harness stays cheap.** No per-harness code in the Kubernetes arm, the chart or the policies.
   Everything comes from the harness SPI and the agent image contract. See "Adding a harness".
9. **One harness, one module.** Each harness lives in its own `spire-harness-<name>` module. No module holds
   several. Harness modules do not depend on each other or on a runtime arm. See "Module layout".

## Goals

- A same-repository or fork pull request on a harness repository is reviewed by a unit in the cluster.
- The isolation of the Docker arm holds: the agent has no credential and reaches one host, its model proxy.
- An operator signs a Codex seat in from the dashboard, and a review is paid by that seat.
- The chart installs the run worker with a namespaced, least-privilege role.
- The same build runs on k3s with flannel and on DOKS with Cilium, with no cluster-specific switch.

## Non-goals

- Factory builds, `/fix`, verify, land, held checkpoints (`PublicationRuntime`) on Kubernetes.
- A second build harness (`spire-harness-pi`, `spire-harness-opencode`).
- Steering a running agent. A corporate CA bundle or proxy on Kubernetes (FR-F14). A private registry.
- A second run worker replica.
- Removing the Docker arm. It stays the arm for compose, dev and builds.

## Anti-goals (a failure even if it runs)

- An agent container that starts before its pod has measured its own network as closed.
- A credential value in a pod spec, a label, an annotation, an event or a log.
- A role with `pods/exec`, or with `get`/`list` on Secrets, or any cluster-wide role.
- A spec feature the arm cannot give, silently ignored.
- A branch on a harness name anywhere in `spire-runtime-k8s`, the chart or a policy.
- A branch on a CNI or a distribution name anywhere.

## What the spike measured (slice 0, 2026-11-28)

Manifests: the session scratchpad `m5-spike/` (`00-base.yaml`, `10-agent.yaml.tpl`, `run.sh`). A default-deny
policy, a proxy pod (tinyproxy) with "DNS + 80/443 to public addresses", an agent pod with "TCP 8888 to the
proxy pod only", `hostAliases` `spire-model` → the proxy pod's IP, an init `seal` loop, a native sidecar, a
Secret volume at `/inputs`.

| Cluster | Result |
|---|---|
| k3s v1.36.2, flannel + kube-router (homelab) | Policy is enforced. **But the agent pod's network was open for about 1 s after its first container started**: it reached `1.1.1.1:443`, the API server, kube-dns and `spire-db-rw` in `spired`. Then blocked for the rest. Twice the same. |
| DOKS v1.36.0, Cilium | Blocked from the first try (0 open of 160). |
| Both | HTTPS, `apk` and `git clone` through the proxy worked. The Secret at `/inputs` was readable. The native sidecar got `TERM` and the pod ended `Succeeded`. `hostAliases` worked. |

A blocked try costs its full timeout. So the seal needs short timeouts.

**What this means.** "The policy exists before the pod" is not enough on every CNI. The seal check is
required, not optional, and it must run before every other container of the pod.

## The unit: two pods

A pod has one network namespace, and a `NetworkPolicy` selects pods, not containers. On Docker the agent
cannot reach the egress proxy at all (`DockerRunNetworks.java`, class javadoc). One pod cannot keep that. So
the unit is two pods, in the run namespace:

```
anchor    ConfigMap  unit-<d>          labels + annotations only; owns everything below

Pod P  "proxy"   unit-<d>-proxy        role=proxy
  init       seal          (publisher image; proves this pod's own policy is in force)
  containers model-proxy   :8080   credential from its own Secret; HTTPS_PROXY=http://spire-egress:8888
             egress-proxy  :8888   tinyproxy, declared hosts, ENFORCE; accepts loopback only
             fetch-proxy   :8889   tinyproxy, forge host only; :8890 = "close"; exits on close or deadline
  hostAliases spire-egress -> 127.0.0.1

Pod U  "unit"    unit-<d>-unit         role=unit
  init       seal          (publisher image; proves U reaches P and nothing else)
             fetch         (publisher image; reviewer token; clones through spire-fetch:8889; then closes it)
             fetch-closed  (publisher image; proves :8889 no longer answers)
             publisher     (native sidecar, restartPolicy Always; spire-publish-none in Kubernetes mode)
  container  agent         (placeholders only; calls http://spire-model:8080)
  volumes    workspace, handoff: emptyDir on node disk with sizeLimit; agent /tmp: emptyDir medium Memory;
             inputs: Secret, agent only, read-only
  hostAliases spire-model, spire-fetch -> Pod P's IP
  affinity    required podAffinity to unit=<d>, role=proxy, topologyKey kubernetes.io/hostname
```

U runs on P's node (added 2026-11-29 after review, security/M-4): the agent's hop to `spire-model:8080` is plain
HTTP and carries the prompts (the reviewed source and diff) and the answers, so it must not cross the cluster
network. A required pod affinity rather than a `nodeName` keeps the scheduler's resource check; a U that cannot be
placed stays `Unschedulable` and fails through the bounded agent wait, naming the scheduler's reason.

`<d>` is a digest of the run id, as the Docker arm already uses for names (`DockerRunRuntime.digestOf`). A run
id such as `run::github:<owner>/<repo>:review-…:1` is not a legal label value or object name.

Both pods: `restartPolicy: Never`, `automountServiceAccountToken: false`, `enableServiceLinks: false`, no
shared process namespace, the `restricted` Pod Security profile (non-root, no privilege escalation, all
capabilities dropped, `RuntimeDefault` seccomp). The four images already run as uid 1001 or 1002
(`deploy/agent/codex/Dockerfile:82`, `deploy/agent/claude-code/Dockerfile:58`, `spire-publisher/Dockerfile:44`,
`spire-model-proxy/Dockerfile:34`, `deploy/egress/Dockerfile:30`). The three proxies also get a read-only root
filesystem with an `emptyDir` `/tmp`, as on Docker (`EgressProxyContainer.java`, `ModelProxyContainer.java`).

### Policies

Shipped by the chart, once, in the run namespace:

| Policy | Selects | Allows |
|---|---|---|
| `default-deny` | every pod | nothing in, nothing out |
| `sign-in` (not built; slice 5 made it per sign-in, see "Sign-in on Kubernetes") | `role=sign-in` | egress: DNS, TCP 443 to public addresses |

Created by the worker, per unit, **before** either pod:

| Policy | Selects | Allows |
|---|---|---|
| `unit-<d>-unit-policy` | `unit=<d>, role=unit` | egress: TCP 8080, 8889, 8890 to pods `unit=<d>, role=proxy`. No DNS. No ingress. |
| `unit-<d>-proxy-policy` | `unit=<d>, role=proxy` | ingress: TCP 8080, 8889, 8890 from pods `unit=<d>, role=unit`. Egress: DNS; TCP 443 and 80 to `0.0.0.0/0` except the private, link-local and CGNAT ranges, plus configured extra CIDRs. |

A standard policy cannot say "the same label value on both sides", so the pairing needs two objects per unit.
That pairing is the point: unit A's agent must not reach unit B's model proxy and spend B's credential.

"Public addresses" is `ipBlock` `0.0.0.0/0` with `except` `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`,
`169.254.0.0/16`, `100.64.0.0/10`, `127.0.0.0/8`, as the spike used, plus a chart value of extra denied CIDRs
(**design call**; for a cluster whose pods or nodes use public addresses). DNS is UDP and TCP 53 to pods labelled
`k8s-app=kube-dns` in `kube-system`; both are chart values, because a cluster may name them differently or
run a node-local cache on a link-local address.

### The seal

`seal` is a new command in the publisher image (**proposal**: `spire-seal`). It is the first init container
of both pods. The worker passes its targets in, because the pod has no service links and no service account:

- **Canary, every pod** (must fail; **design call**): the run worker's own pod IP on a dedicated canary port
  the worker listens on. It is a private in-cluster listener that answers any pod when no policy stands in the
  way, so "blocked" means a policy did it. The API service address is **not** the general canary: on a cluster
  with a public API endpoint (GKE, AKS) it maps to a public address, which pod P and the sign-in pod may
  rightly reach on 443, and every run would fail. (Measured endpoints: homelab `192.168.6.x:6443`, DOKS
  `100.65.11.252:443`, both private.)
- **Canary, pod U only**: also the API service address (`KUBERNETES_SERVICE_HOST` and port, read by the
  worker). U allows nothing but its proxy pod, so this is always a true canary there.
- **Node canary, every pod** (must fail; **design call**; slice 2): the pod's own node IP (`status.hostIP`,
  through the downward API) on the kubelet port 10250. A `NetworkPolicy` does not reliably govern traffic from
  a pod to its own node, so this is measured per run. Port 6443 is not probed. Unit pods also get a
  *preferred* (not required) node affinity away from control-plane nodes. **Amended 2026-11-30:** always on, no chart
  value (a required term left every pod unschedulable on a one-node cluster); the node IP is the seal's one
  environment entry, from `fieldRef: status.hostIP` with no value; `SPIRE_RUN_K8S_SEAL_NODE_CANARY` is `kubelet`
  (default) or `none` (docs/SECURITY.md).
- **Control** (must succeed): for pod U, a TCP connect to `spire-model:8080`; for pod P and the sign-in pod, a
  TCP connect to cluster DNS on port 53 (**design call**; the worker passes the address). It proves the pod's
  network is up and its allowance is in force. Without it, "everything fails" would read as "sealed" on a pod
  whose network is not ready yet.

A round probes the targets one after another, the canaries first and the control last, each with a 500 ms connect
timeout. A canary is open only when the connect succeeds. The seal passes after **5 rounds in a row** with every
canary blocked and the control answered, 250 ms apart. A refused canary costs almost nothing; on a CNI that drops
packets each blocked canary costs the whole 500 ms, so U's seal (two canaries) takes about 6 s and each extra canary
adds 2.5 s over the five rounds. It fails after a **60 s** deadline, exit code non-zero, one line saying which target was
open. The numbers are config keys (**builder call** on the defaults; k3s needed about 1 s).

A failed seal fails the run `RUNTIME_UNAVAILABLE`, detail `network_policy_not_enforced`, naming the open
target. No later container of that pod starts, because init containers run in order.

Pod P's seal closes the same 1 s window for the model proxy's own egress. It measures egress, not ingress.
The model proxy trusts anything that reaches port 8080, so ingress is measured once, by the startup self-check
(see Portability); that it bites in the first instant of every pod is **not verified** (see Risks).

### The fetch path: the choice

Three ways for init to reach the forge were weighed.

| Option | What it is | Verdict |
|---|---|---|
| A. Policy swap | U starts with public egress; the worker narrows the policy after fetch; a seal waits. | Rejected. The worker is in the loop of every start. It needs `patch` on policies. How fast a *change* bites is CNI-specific and was not measured. The spike shows a 1 s lag even for a policy that existed first. |
| B. Forge host stays allowed | One egress proxy allows the vendor and the forge for the whole run; "the token is init-only". | Rejected. The agent would reach the egress proxy. With an attacker's own token in injected text it could push the code to an attacker's repository on the forge, or call the vendor past the model proxy's path guard. On Docker the agent reaches neither (`RUN-TOPOLOGY.md` §6B.1). |
| **C. A fetch proxy that closes** | A third container in pod P: tinyproxy that allows the forge host only, on its own port. `fetch` uses it, then tells it to close. It exits. A separate init container proves the port is dead before the agent starts. | **Chosen.** |

Why C:

- U's policy is constant from creation: "TCP to P". Nothing is patched, and the worker is not in the path.
- It is measured, not trusted. `fetch` reads untrusted repository content (`docs/SECURITY.md`, the fork
  section, on JGit). If it never sends the close, `fetch-closed` fails and no agent runs.
- It closes for good. A container of a `restartPolicy: Never` pod that has exited is not started again.
- It uses only pod semantics. No CNI timing is involved after the first seal.
- The egress proxy stays unreachable from U, as on Docker: U's policy has no rule for port 8888, and tinyproxy
  there accepts loopback only.

How it closes (**proposal**): the fetch-proxy container runs tinyproxy and waits for one TCP connection on
port 8890; then it stops tinyproxy and exits 0. It also exits by itself after the init deadline (15 minutes
on Docker, `DockerRunRuntime.INIT_TIMEOUT`). `fetch` connects to `spire-fetch:8890` as its last act.
`fetch-closed` passes after 3 refused connects to `spire-fetch:8889` and fails after 30 s
(`RUNTIME_UNAVAILABLE`, `fetch_proxy_not_closed`). Anything in U may close it early; that only fails its own
fetch.

After the exit, pod P is no longer `Ready`. That is why the name `spire-model` is a `hostAliases` entry and
not a Service: a Service would drop a not-ready pod, could not carry the same name for every unit in one
namespace, and would need DNS in U, which U must not have. The pod is never restarted, so its IP holds for the
unit's life.

`fetch` gets `HTTPS_PROXY=http://spire-fetch:8889`. Today `RunUnitSpec.environmentFor` gives init the
deployment's own environment (`UnitDeployment.Placement.OUTSIDE`). The SPI must say this new placement itself;
the javadoc there forbids a per-arm copy of the environment merge. The forge host for the fetch proxy's
allowlist must also come from the spec, not from parsing init's variables (**proposal**: a `fetchHosts`
component on `RunUnitSpec`, set by `RunUnitBuilder` from the clone URL).

The fetch proxy's log is not part of `egressOf`. On Docker init's traffic is not recorded either.

### Inputs

`UnitInputs` (`context.md`, `prior-findings.md`, `thread.md`) become one per-unit Secret, mounted read-only at
`/inputs` in the agent container only, mode `0444`. No tar copy, no environment variable. The publisher never
mounts it. `UnitInputs` demands that init mounts the volume writable "where the runtime writes the inputs";
on this arm init's mount becomes an empty `emptyDir` and nothing is written through it (the javadoc needs the
rewording "the arm delivers the files").

A Secret holds at most 1 MiB. The contract's bound is 224 KiB; the runtime's is 1 MiB
(`UnitInputs.MAX_BYTES`). The arm refuses inputs above 768 KiB before any object exists (**builder call** on
the number), `BAD_COMMAND`, `inputs_too_large_for_kubernetes`.

### Credentials

`ContainerSpec.environment` does not say which variable is a secret. So the arm never classifies:
**each container's whole environment is its own Secret, read with `envFrom`** (**proposal**). Nothing from a
container's environment is written into a pod spec. A container cannot name another container's Secret, and
no pod can read the API.

| Secret | Read by | Holds |
|---|---|---|
| `unit-<d>-env-fetch` | `fetch` | the reviewer token, the fetch branch and ref |
| `unit-<d>-env-agent` | `agent` | placeholder credentials, harness variables, `SPIRE_PROMPT` |
| `unit-<d>-env-publisher` | `publisher` | its variables (no write credential on a review unit) |
| `unit-<d>-env-egress` | `egress-proxy` | its own environment (the allowed hosts) |
| `unit-<d>-env-fetchproxy` | `fetch-proxy` | its own environment (the forge host, the close port) |
| `unit-<d>-env-model` | `model-proxy` | `SPIRE_MODEL_UPSTREAM`, `_INJECTION`, `_PATHS_*`, `SPIRE_MODEL_SECRET`, `SPIRE_MODEL_ACCOUNT` |
| `unit-<d>-inputs` | `agent` (volume) | the input files |

`argv` stays in the pod spec, as it is in `docker inspect` today.

**Design calls on these Secrets:**

- `env-agent` is not "placeholders only". For a harness that takes its prompt on stdin it holds `SPIRE_PROMPT`
  (`RunUnitContainers.java:59`), which is pull request text. That is one more reason it is a Secret.
- Size: a Secret holds 1 MiB. One environment variable cannot pass about 128 KiB on Linux anyway, so a
  prompt is far below it. The arm still refuses a container environment above 768 KiB before any object
  exists (`BAD_COMMAND`, `environment_too_large_for_kubernetes`).
- Names are deterministic (`unit-<d>-env-<role>`, `unit-<d>-inputs`). `cancel` and `destroy` both delete each
  one **by name** (404 means gone), and do not rely on ownership alone. The worker deletes `env-fetch` as soon
  as `fetch` has ended; a started container keeps its variables.

**A seat's path does not change.** The orchestrator keeps the sealed sign-in file and renews it
(`SeatRenewal.java`: "The refresh token still never leaves the orchestrator"). The run command carries a copy
with the refresh token emptied. `ModelProxyEnvironment.of` takes only the access token and the account id out
of it, for `SPIRE_MODEL_SECRET` and `SPIRE_MODEL_ACCOUNT`. On this arm those two land in `unit-<d>-env-model`.
The agent gets the placeholder `auth.json` as before. The upstream and the egress host are `chatgpt.com`.

### Resources

Every container has requests and limits (**design call**; a pure test holds "no container lacks either").
The agent's limits are the spec's; the rest are builder-tunable defaults.

| Container | Pod | Requests (CPU / memory) | Limits (CPU / memory) |
|---|---|---|---|
| `seal`, `fetch-closed` | U, P, sign-in | 50m / 64Mi | 500m / 256Mi (a JVM start) |
| `fetch` | U | 250m / 256Mi | 2 / 1Gi |
| `publisher` | U | 50m / 128Mi | 500m / 512Mi |
| `agent` | U | 250m / 1Gi (config) | the spec: 2 / 4Gi today (`RunUnitBuilder.java:92,121`) |
| `model-proxy` | P | 50m / 128Mi | 500m / 192Mi (`ModelProxyContainer.java`) |
| `egress-proxy`, `fetch-proxy` | P | 25m / 16Mi | 500m / 64Mi (`EgressProxyContainer.java`) |
| `signin` | sign-in | 100m / 128Mi | the spec: 1 / 512Mi (`HarnessSignInWorker`) |
| `courier` | sign-in | 50m / 64Mi | 500m / 256Mi |

**Disk (design call).** The workspace and handoff volumes are `emptyDir` on node disk with `sizeLimit` =
`diskBytes` (2 GiB), not `medium: Memory`. This follows what the Docker arm does, not what
`RUN-TOPOLOGY.md` §9.7 planned: there only `/tmp` is a tmpfs, because tmpfs pages are charged to memory and "a
large clone could OOM the publisher before filling the mount" (`DockerRunRuntime.java:567-579`). So `fetch`
needs no memory for the clone. The agent's `/tmp` is a memory-backed `emptyDir` of `diskBytes`, as on Docker.
The agent's real memory headroom is therefore between 2 GiB (a full `/tmp`) and 4 GiB. A volume past its
`sizeLimit` gets the pod evicted, not `ENOSPC`; that ends the run `SANDBOX_LOST`. §9.7 must be corrected.

Kubernetes has no per-pod pid limit field; the Docker arm's 512 has no equal here, and that is recorded.

## Kubernetes arm of `RunRuntime`, method by method

`spire-runtime-k8s`, class `KubernetesRunRuntime implements RunRuntime` (not `PublicationRuntime`).

| Method | On Kubernetes |
|---|---|
| `type()` | `KUBERNETES`. |
| `capabilities()` | `networkPolicy=true, resourceLimits=true, steering=false, archival=false, garbageCollection=false, nativeSidecar=true`. `archival=false`: a finished pod's volumes are not kept (**not verified** what the kubelet keeps). `nativeSidecar=true`: on Docker the sentinel path is unconditional (`RuntimeCapabilities.java`), but on this arm the kubelet sends the publisher `TERM` when the agent exits, so the publisher must handle it (see "The publisher's end"). |
| `create(spec)` | Refuse what the arm cannot give (below). Then, in order: anchor ConfigMap; Secrets and the two policies, each owned by the anchor; pod P; wait until its model proxy and egress proxy pass their `tcpSocket` startup probes (120 s and 20 s, the Docker arm's waits); read P's IP; pod U. Return when the agent container is running, or fail with the cause in the table below. A second `create` for the same run id meets "already exists" on the anchor and adopts nothing: it fails, as a redelivered command is stopped earlier by `run_claim`. |
| `attach(handle, channel, lines)` | Follow the log of U's `agent` or `publisher` container from its start, split into lines, cap 64 KiB, as `DockerRunRuntime.MAX_LINE_CHARS`. A restarted worker attaches again from the start. |
| `cancel(handle)` | Delete both pods (grace 5 s, the Docker arm's stop grace) and every Secret of the unit by name. The anchor stays, so the unit is still discoverable and `cancel` is idempotent (`RunRuntimeContract`: `cancelDoesNotDestroyTheUnit`, `cancelIsIdempotent`). Logs are gone after it; a cancelled review keeps nothing. |
| `salvage(handle)` | Wait up to the drain window for U to end (the kubelet stops the publisher sidecar after the agent exits). `Finalization.exitCode` stays the **agent's** exit code, as on Docker (`DockerRunRuntime.java:896`); no new SPI field (**design call**). An agent that ended with a non-zero code is `salvaged(code)` with the reason (for example `OOMKilled`, and "publisher stopped before DONE" when the publisher exited 75), even when the publisher also stopped early. This is the Docker arm's answer (an OOM kill is `salvaged(137)`), chosen over "75 is faulted" (amended 2026-11-29). `faulted` is for a run with no agent exit, or an agent exit 0 without `DONE`. A pod that is gone gives `vanished`; pod status `DeadlineExceeded` gives `overran`. Never deletes anything. |
| `egressOf(handle)` | Read the `egress-proxy` container log of P, bounded, with the existing `ProxyLogParser`. |
| `modelProxyOf(handle)` | Read the `model-proxy` container log of P, bounded, with the existing `ModelProxyLogParser`. |
| `destroy(handle)` | Delete every Secret of the unit by name (404 is "gone"); delete the anchor with foreground propagation; then list pods, policies and ConfigMaps by the unit label and delete what is left; return only when none is listed. |
| `discoverUnits()` | List anchors by label; the run id is an annotation. The existing `OrphanWatchdog` does the rest. |
| `drainWindow()` | U's `terminationGracePeriodSeconds` plus a margin for the log read: 30 s + 30 s (**design call**, builder-tunable). `RunAckBudget` reads it from the arm. |
| `steer(...)` | Throws `UnsupportedOperationException`. |
| `describeImage(image)` | Read the registry over HTTPS (OCI distribution API): tag → manifest or index → config → labels; the pin is `repository@digest`. Anonymous token for a public image. One read for labels and pin, as the interface demands. No daemon, no pod. |

**The publisher's end (design call, slice 1).** `ReadOnlyPublisher.run()`
(`spire-publisher/.../ReadOnlyPublisher.java:40-50`) polls for `DONE`, then prints the artifact. It has no
`TERM` handler, and it returns 0 as soon as it has printed. Two things break on a native sidecar:

- The entrypoint writes `DONE` last and then exits (`deploy/agent/spire-agent-entrypoint.sh:176`), and the
  kubelet sends the sidecar `TERM` at that moment. The artifact could be cut in the middle.
- A sidecar has `restartPolicy: Always`, even in a `Never` pod. A publisher that exits while the agent still
  runs is **started again** by the kubelet, and would print the artifact twice.

Ruling: `spire-publish-none` gets a **Kubernetes mode** (a flag the arm passes). It prints once when `DONE`
appears, then blocks until `TERM`, then exits with the code it recorded. On `TERM` it does one last poll and
finishes a print in progress, bounded by the pod's `terminationGracePeriodSeconds` (30 s). It exits 0 only
when the artifact was printed whole; a `TERM` with no `DONE` exits with a named non-zero code. The Docker mode
does not change.

`describeImage` is slice 1 work (**design call**): `ModelProxyResults.imageMissing`, `ModelProxyImageCheck`
and `HarnessImageWorker` call it at startup and on every run, so no unit can start without it.

**Overrun (design call).** Pod U carries `activeDeadlineSeconds` = wall clock + init timeout + unit start timeout +
seal deadline: the deadline counts from the pod's start, so the image pulls and the seal never take time from the
agent's wall clock. It is the
primary stop: the kubelet kills the containers, and the pod object and its logs stay for `salvage`, which maps
`DeadlineExceeded` to `overran`. Pod P carries the unit start timeout + pod U's deadline +
120 s (the drain window and a slack), only as a backstop against a leaked proxy: pod U may be created a whole start
timeout after pod P and then lives its own deadline.

**Refused before any object exists** (`BAD_COMMAND`, a named detail, an attention row where the lane has one):

| Spec | Detail |
|---|---|
| no model proxy (mode `OFF`, egress `off`, or a harness with no route) | `kubernetes_requires_credential_proxy` |
| a host mount in `EnterpriseEnvironment` | `kubernetes_has_no_host_mounts` |
| inputs above the bound | `inputs_too_large_for_kubernetes` |
| a container environment above the bound | `environment_too_large_for_kubernetes` |
| a mount of another run's volume (`Mount.ofRun`) | `kubernetes_reviews_only` |

**design call, slice 1:** every unit that is not a proxied review unit is refused `kubernetes_reviews_only`
before any object exists, so no deploy lets a build reach this arm. `RunLauncher.java:133` already refuses a
work item on an arm that is not a `PublicationRuntime`, and `WorkVerifyWorker.java:73` answers `COULD_NOT_RUN`.
A `/fix` run is not held, so it needs the new refusal (**builder call** on the mechanism: a capability or a
marker on the spec, never a look at `type()`).

"Proxied only" is a **proposal**. It keeps one topology, and it is the safe default for a new arm: Codex and
Claude Code both declare a route, and a fork review needs one anyway (`fork_requires_credential_proxy`).

## Sign-in on Kubernetes

Today (`DockerSignInRuntime.java`): one trusted container with no mount runs the harness's sign-in command,
its output is streamed for the link and the code, and the result file is copied out of the stopped container.
"The result is copied out, never printed", because output stays in the daemon's log. The container's name is
the claim (`AlreadyClaimed`).

Kubernetes has no copy from a stopped container, and `exec` is refused by this design. So
(**proposal**) `KubernetesSignInRuntime`:

```
Pod  signin-<d>   role=sign-in   (a policy the arm makes, owned by the pod: DNS + 443 to public addresses)
  init       seal      (worker canary, node canary; control: cluster DNS on 53)
             courier   (native sidecar; publisher image; gets the worker's one-time PUBLIC key)
  container  signin    (the agent image; the SignInFlow command as entrypoint)
  volume     result: emptyDir medium Memory, mounted at the parent directory of resultPath in both
```

- `start`: the worker makes a key pair in memory, one per sign-in, and creates the pod. A name conflict from
  the API server is `AlreadyClaimed`; the API server is the election, as the daemon is on Docker.
- The worker streams the `signin` container's log for the link and the code, as today.
- When `signin` exits, the kubelet sends `TERM` to the courier. The courier reads the result file, encrypts it
  to the public key and prints one line of ciphertext. It uses JDK crypto only (**design call**: RSA-OAEP
  wrapping an AES-GCM key); the publisher image has no Tink (`spire-publisher/build.gradle.kts` depends on
  `spire-workspace`, `spire-secrets` and Jackson) and gets none. Like the publisher it blocks until `TERM`.
- `result`: the worker decrypts that line with the private key it never wrote anywhere. The node's log holds
  ciphertext only. So the rule "a credential is never printed" holds in substance.
- `awaitExit`: the `signin` container's state from the pod status: `Observed(code)`, `StillRunning`, or
  `Unobservable` when the API cannot be read.
- `cancel` and `destroy`: delete the pod; `destroy` returns true only when a read confirms it is gone. The
  memory volume dies with the pod.
- `find`, `discover(olderThan)`: by the label `dev.codespire.signInId`'s digest and the pod's creation time.

A worker that dies mid-sign-in loses the private key. The sign-in then fails and the existing sweep says
"start it again" (`HarnessSignInWorker.destroyAbandonedUnits`). The interface's `result` javadoc warns against
an arm that remembers state; here the loss is explicit and safe, and it must be written in that javadoc.

The sign-in unit is trusted: "no repository, no workspace, no prompt and no ticket text" (`SignInUnitSpec`).
That is why it may have public egress, as it has the open bridge on Docker. `WorkerSignInRuntime` selects the
arm by the same config key as the run arm.

**Amended 2026-12-01 (slice 5, PR #467; built, proven in CI, not live).** The proposal above was built with these
changes:
- The policy is made by the arm, after the pod and owned by it (the chart ships none): DNS and TCP 443 to public
  addresses, no port 80, no ingress. The Role does not grow.
- The courier's envelope is RSA-3072 OAEP (SHA-256, MGF1 SHA-256) around an AES-256-GCM key, in `SealedEnvelope`
  (`spire-secrets`). It prints one line, `spire-sealed:v1:...`, or `spire-sealed:none`.
- The worker reads only the courier's log, refuses a restarted courier and holds the private key in a map by unit id.
- `cancel` deletes with 5 s grace; `destroy` deletes the pod and the policy and answers true after a read finds the pod gone.
- The result file is at the root of the result volume's mount; `signin` and `courier` run as uid and gid 1001.
- The `find` label is `dev.codespire/sign-in=<digest>` with the id in an annotation, not `dev.codespire.signInId`.

## Module layout

The operator's rule: one harness, one module; no module holds two harnesses; the run worker is the only place
that wires harnesses and runtimes together. Today's build files already have this shape.

| Module | Role | Depends on (of these) | Source |
|---|---|---|---|
| `spire-harness` | harness SPI and normalized types | nothing | `spire-harness/build.gradle.kts` |
| `spire-harness-codex` | one harness | `spire-harness` | `spire-harness-codex/build.gradle.kts:19` |
| `spire-harness-claude-code` | one harness | `spire-harness` | `spire-harness-claude-code/build.gradle.kts:19` |
| `spire-harness-<name>` | one harness each, later | `spire-harness` | — |
| `spire-runtime` | runtime SPI | nothing | `spire-runtime/build.gradle.kts` |
| `spire-runtime-docker` | Docker arm | `spire-runtime` | `spire-runtime-docker/build.gradle.kts:19` |
| `spire-runtime-k8s` (new) | Kubernetes arm | `spire-runtime` | — |
| `spire-run-worker` | composition root | all of the above | `spire-run-worker/build.gradle.kts:30-34` |

Rules, to be held by an architecture test (M5-AC-26):

- No `spire-harness-*` module depends on another `spire-harness-*` module or on any `spire-runtime*` module.
- No `spire-runtime-*` arm depends on any `spire-harness*` module. (`CredentialRoute` already notes "the
  harness module cannot see `spire-runtime`".)
- Only `spire-run-worker` depends on both families.

## Adding a harness

**What a new harness supplies. Nothing else changes.**

| Piece | Where | What it carries |
|---|---|---|
| A module `spire-harness-<name>` | new | one class that implements `HarnessAdapter` (`spire-harness/.../HarnessAdapter.java`) |
| `command`, `environment`, `promptDelivery` | the adapter | the agent's argv and variables; in a proxied unit, placeholders and the base URL `http://spire-model:8080` |
| `egressHosts` | the adapter | the vendor hosts the egress proxy allows |
| `credentialRoute` | the adapter | upstream origin, injection kind, exact paths, path prefixes for the model proxy (`CredentialRoute.java`) |
| `parse`, `classify`, `usage`, `capabilities` | the adapter | events, outcome, tokens |
| `signIn` (optional) | the adapter | the sign-in command, the result path, the verification host (`SignInFlow`) |
| An agent image | `deploy/agent/<name>/` | passes `spire-agent-image verify` (`docs/factory/AGENT-IMAGE-CONTRACT.md`): entrypoint, uid 1001, `/workspace`, `/handoff`, the `models` label |
| One image value | chart `factory.agentImages.<name>` | becomes the orchestrator's `spire.factory.agent-image.<name>` (a map already: `spire-orchestrator/src/main/resources/application.yml:446-447`) |
| Registration | the composition root | see below |

**What does not change:** `spire-runtime`, `spire-runtime-docker`, `spire-runtime-k8s`, the chart's templates,
the RBAC, every `NetworkPolicy`, the seal, the fetch proxy, the publisher, the egress proxy image. The
Kubernetes arm sees a `RunUnitSpec`: images, argv, environments, mounts, an `EgressPolicy` with hosts, a model
proxy container. It never sees a harness name. `spire-runtime-docker` holds no harness name today either (a
search of its main sources for the vendors' names found none).

**Registration today is an explicit list.** `spire-run-worker/.../HarnessRegistry.java:28-29`:
`byType.put(HarnessType.CODEX, new CodexAdapter())` and the same for `ClaudeCodeAdapter`, keyed by the closed
enum `HarnessType { CODEX, PI, OPENCODE, CLAUDE_CODE }` (`spire-harness/.../HarnessType.java:4`). So a new
harness is two edits beside its module: the Gradle dependency (`spire-run-worker/build.gradle.kts`) and a line
in `HarnessRegistry`; a fifth name would also need an enum entry.

**Design call: the explicit list stays in M5.** One line per harness in `HarnessRegistry` is cheap and easy
to read, and discovery (`ServiceLoader`) is not M5 work. The enum stays too: it is on the wire and in stored
rows.

**Harness knowledge that sits outside the adapters today.** None of it is in a runtime arm, but each item
would make a new harness more than "a module":

| Where | What | Proposal |
|---|---|---|
| `spire-runtime/.../ModelProxyReport.java:23` | `MODEL_CALL_PATHS` lists Codex's and Claude Code's model call paths inside the **runtime SPI**. The Kubernetes arm's log reader would inherit it. | In M5: move it to `CredentialRoute` (a `modelCallPaths` component), carry it on the unit spec, and have both arms read it from there. |
| `spire-run-worker/.../ModelProxyEnvironment.java:57`, `Credentials.java:144` | The worker reads `tokens.access_token` and `tokens.account_id` out of Codex's sign-in file for `CHATGPT_SEAT`. | Later: the adapter turns its own sign-in file into the model proxy's secret values. Not needed for M5; no other harness has a seat. |
| `spire-run-worker/.../SignInAuthMode.java` | Reads Codex's `auth_mode`. | Later, with the item above. |
| `spire-model-proxy/.../ProxyRoute.java:23`, `Injector.java:60` | The injection kinds are a closed set: `BEARER`, `X_API_KEY`, `CHATGPT_SEAT`. A vendor with another header needs a model proxy change. | Accept. It is the credential boundary; a closed set there is a feature. Say so in "Adding a harness" docs. |
| `spire-model-proxy/.../ResponseHeaders.java:38-41` | The response header allowlist names `openai-*` and `x-codex-*`. Another vendor's rate-limit headers are dropped. | Accept for M5 (dropping is safe). Later: the route may name extra pass-through headers, checked against the credential. |
| `spire-orchestrator/src/main/resources/application.yml:436-438` | Seat renewal client and URL are per harness, in config. | Already data, not code. No change. |

Only the first row is M5 work. It is the one place where harness knowledge would enter the new arm.

## RBAC

One ServiceAccount for the run worker, in the app namespace. One Role and RoleBinding **in the run
namespace**. Nothing cluster-wide.

| Resource | Verbs | Why |
|---|---|---|
| `pods` | create, get, list, watch, delete | units and sign-ins |
| `pods/log` | get | events, results, proxy records |
| `configmaps` | create, get, list, patch, delete | anchors; patch writes the cancel annotation |
| `configmaps/finalizers` | update | `blockOwnerDeletion` on owner references, where `OwnerReferencesPermissionEnforcement` is on |
| `secrets` | create, delete | per-unit environment and inputs; **no get, list or watch** |
| `networkpolicies` | create, list, delete | per-unit pairing; **no patch** |

No `pods/exec`, no `pods/attach`, no `pods/portforward`. Unit pods have no token at all. A role that may
create pods can mount any Secret of that namespace; only per-unit Secrets live there, which is decision 1's
reason.

## Chart and deploy changes

`deploy/helm/spire` (all behind `runWorker.enabled`, default `false`; the off render must equal today's):

- `templates/run-worker.yaml`: Deployment (1 replica), Service, ServiceAccount.
- `templates/run-worker-rbac.yaml`: Role and RoleBinding in the run namespace.
- `templates/run-namespace.yaml`: the namespace (when `runWorker.runs.createNamespace`) with the label
  `pod-security.kubernetes.io/enforce: restricted`, `default-deny`, the `sign-in` policy, a ResourceQuota.
- `values.yaml`: `runWorker.runs.namespace` (required when enabled, and refused when equal to the release
  namespace); image names for the publisher, model proxy and egress proxy at the chart's `appVersion`;
  `factory.agentImages` as a **map** keyed by harness name (so a new harness is a value, not a template);
  `runWorker.reviewConcurrency`; DNS selector; extra allowed egress CIDRs and extra **denied** CIDRs for the
  proxy pod; unit requests; node selector, tolerations. **Amended 2026-11-30:** the control-plane preference has no chart
  value; the ResourceQuota (`runWorker.runs.quota`, five keys), `runWorker.sealNodeCanary` and `runWorker.startupSeconds`
  (480: the HTTP port opens only after the self-check) are added.
- `configmap.yaml`: the keys below, and the orchestrator's `SPIRE_FACTORY_AGENT_IMAGE_*`.
- `tests/render.sh` (new assertions, and `--self-test` proving they bite), `deploy/kustomize/*`, `deploy/k8s/*`
  re-rendered, `deploy/render-manifests.sh --check`.
- The run worker's database user and its `runworker` schema, its OIDC client, and whether the dashboard needs
  a route to `/rw`: **not verified**, see "Left to the builder".

`stukans/monorepo`, `devops/apps/spired`: `values-home.yaml` turns the run worker on and names `spired-runs`;
new Secret examples for the run worker; `render.sh`; bump `VERSION`; the "Apps · Spired · deploy home"
workflow. A Keycloak client for the run worker in realm `spired`, if OIDC stays on for it.

## Config keys (names are proposals)

| Key | Default | Meaning |
|---|---|---|
| `SPIRE_RUN_RUNTIME` | none; startup refusal when unset | `docker` or `kubernetes`. The compose files and `%dev`/`%test` set `docker`, so no existing install changes. |
| `SPIRE_RUN_K8S_NAMESPACE` | none; required for `kubernetes` | where units run |
| `SPIRE_RUN_K8S_SEAL_CANARY_PORT` | proposal: 34084 | the port the worker listens on as the seal's canary |
| `SPIRE_RUN_K8S_SEAL_CANARIES` | empty | extra `host:port` targets that must be blocked |
| `SPIRE_RUN_K8S_EGRESS_DENIED_CIDRS` | empty | extra ranges in the proxy pod's `except` list |
| `SPIRE_RUN_K8S_SEAL_ROUNDS` / `_TIMEOUT` / `_DEADLINE` | 5 / 500 ms / 60 s | the seal |
| `SPIRE_RUN_K8S_EGRESS_EXTRA_CIDRS` | empty | private addresses the proxy pod may reach (a self-hosted forge). Startup refuses `/0`, a block holding a whole private range or a supernet of one, link-local (169.254/16, cloud metadata), loopback, IPv6 and a malformed CIDR. A narrow block inside a private range is allowed. |
| `SPIRE_RUN_K8S_INIT_TIMEOUT` | 300 s | the fetch of the reviewed commit. `RunAckBudget` adds it, and `RunRuntime.unitHoldWindow()`, to the review lane's ack budget |
| `SPIRE_RUN_K8S_DNS_NAMESPACE` / `_DNS_LABELS` | `kube-system` / `k8s-app=kube-dns` | the DNS allowance |
| `SPIRE_RUN_K8S_UNIT_START_TIMEOUT` | 300 s | image pull and scheduling, before `IMAGE_UNAVAILABLE` or `RUNTIME_UNAVAILABLE` |
| `SPIRE_RUN_K8S_NODE_SELECTOR` / `_TOLERATIONS` | empty | where unit pods may be placed |
| `SPIRE_RUN_K8S_REQUEST_CPU` / `_REQUEST_MEMORY` | 250m / 1Gi | the agent container's requests |
| `SPIRE_RUN_K8S_SEAL_NODE_CANARY` | `kubelet` | `kubelet` or `none` (slice 2) |
| `SPIRE_RUN_K8S_SELF_CHECK` / `_SELF_CHECK_WORKER_LABELS` | `enforce` / the chart's pod labels | `enforce` or `skip`; how the check finds the worker pod (slice 2) |

Existing keys keep their meaning: `SPIRE_RUN_CREDENTIAL_PROXY_MODE`, `SPIRE_RUN_CREDENTIAL_PROXY_IMAGE`,
`SPIRE_RUN_EGRESS_IMAGE`, `SPIRE_PUBLISHER_IMAGE`, `SPIRE_RUN_REVIEW_CONCURRENCY`,
`SPIRE_RUN_MAX_WALL_CLOCK_SECONDS` (`spire-run-worker/src/main/resources/application.yml`).

## Failure causes

Only existing `RunFailureCause` values are used (`spire-contract/.../RunFailureCause.java`).

| What happened | Cause | Detail |
|---|---|---|
| a seal did not pass | `RUNTIME_UNAVAILABLE` | `network_policy_not_enforced`, the open target |
| the fetch proxy did not close | `RUNTIME_UNAVAILABLE` | `fetch_proxy_not_closed` |
| `ErrImagePull`, `ImagePullBackOff`, `InvalidImageName` past the start timeout | `IMAGE_UNAVAILABLE` | the image name, the container's role |
| unschedulable, quota refused, API error, a proxy that never listened | `RUNTIME_UNAVAILABLE` | the pod phase, the container state, exit code, OOM flag, a bounded log tail (as `SidecarStartFailure`) |
| `fetch` exited non-zero | `RUNTIME_UNAVAILABLE` | init's exit code and its own line. The same cause as the Docker arm: both throw the init failure from `create`, and `RunFailures.ofCreateFailure` maps it. `CLONE_FAILED` is not produced by either arm |
| a container the kubelet cannot build (`CreateContainerConfigError`, `CreateContainerError`), such as a missing Secret or a non-numeric image `USER` | `RUNTIME_UNAVAILABLE` | at once, not at the start timeout: the container, the reason and the kubelet's message |
| an image not pinned (no tag, `latest`, an empty tag) | `BAD_COMMAND` | `image_not_pinned`, before any object |
| the pod vanished mid-run (eviction, node loss) | `SANDBOX_LOST` | the pod's last known reason |
| the agent was OOM-killed | `AGENT_FAILED` | `OOMKilled` |
| the wall clock passed | `AGENT_TIMEOUT` | as today |
| a vendor 401 on a model call | `CREDENTIAL_REJECTED` | from `modelProxyOf`, as today |
| a refused host or path | `BLOCKED_EGRESS` | from `egressOf` and `modelProxyOf`, as today |
| a refused spec | `BAD_COMMAND` | the names in the refusal table |

## Portability

**What a cluster must have:**

- Kubernetes 1.29 or later (native sidecars).
- A network plugin that enforces `networking.k8s.io/v1` `NetworkPolicy`, egress included.
- Pods in the run namespace that can reach the run worker's pod when no policy forbids it (it is the seal's
  canary; a policy on the app namespace must leave the canary port open to the run namespace).
- A route from pods to public HTTPS, and cluster DNS.
- The images, pullable by the nodes.
- `emptyDir` volumes, on node disk and memory-backed (both are in the `restricted` profile).

**What it need not have:** a named CNI, a service mesh, a storage class, a CRD, an admission webhook,
privileged pods, `hostPath`.

**The startup self-check** (run worker, runtime `kubernetes`; each failure is a startup refusal that names
the fix, the house rule for a missing requirement):

1. The API answers and the server version is 1.29 or later.
2. The run namespace is not the worker's own (a config compare). Its existence is not read: the role has no
   cluster-scoped `get namespaces` (**design call**); a missing namespace shows as `NotFound` on step 5's pod
   create, and that is the named reason (`run_namespace_missing`). *Built 2026-11-30:* on a missing namespace the access review fails first, so the check names
   `permission_missing`; `run_namespace_missing` is kept for a probe pod that answers NotFound.
3. A `SelfSubjectAccessReview` passes for every verb in the RBAC table, and **fails** for `get secrets` and
   `create pods/exec` in the run namespace (too much is refused too).
4. `default-deny` exists in the run namespace.
5. Canary pods (slice 2, built; **design call**). *Amended 2026-11-30:* the arm creates the probe pods and their
   policies itself (selected by pod label, never `ipBlock`), so CI on kind runs the objects production runs; three
   probes, `peer`, `open` and `stranger`, owned by a `selfcheck-<id>` ConfigMap. One runs only `seal` and must pass: egress is enforced, at install
   time and not at the first review. One carries a label that a chart policy allows to the worker's canary
   port, and must reach it: the canary is a true one. One listens, and a second pod that no policy allows
   must fail to reach it: **ingress** is enforced, which the model proxy relies on. The per-unit seal stays
   the gate for each run.

**Tested on:** k3s v1.36.2 with flannel and kube-router; DOKS v1.36.0 with Cilium (slice 0, by hand). Both
`amd64`. `arm64` images are published; no `arm64` cluster has run them.

**Known cluster differences the design absorbs:** the 1 s open window on kube-router (the seal); a node-local
DNS cache or another DNS label (the DNS values); a forge on a private address (extra allowed CIDRs); pods or
nodes on public addresses (extra denied CIDRs); **a public API endpoint** (GKE, AKS: the general canary is the
worker's own listener, and the API address is a canary only for pod U, which allows nothing but its proxy).
A host or a node can usually reach a pod whatever the policy says; that is for `docs/SECURITY.md`.

## CI

House rule: no builds on the host; CI runs everything.

- **Pure tests (`testFast`)**: spec → manifests. One test per rule: no environment value in a pod spec; the
  agent mounts no Secret but its own environment and inputs; U's policy names only P; no container has a
  token; the refusal table. Each guard is mutation-checked (break the line, exactly one test fails).
- **Arm tests on kind with a policy-enforcing CNI** (**builder call**: Calico): `RunRuntimeContract`; a full
  fake unit (test agent image, as `M0WalkingSkeletonTest` builds one); from the agent container, the canaries
  and `spire-egress:8888` are blocked and `spire-model:8080` answers; the fetch port is dead after fetch;
  cancel; destroy leaves nothing; discovery after a worker restart; the sign-in courier round trip.
- **The refusal case on kind with a CNI that does not enforce policy**: every unit fails
  `network_policy_not_enforced` and no agent container is ever created; the startup self-check refuses. Which
  kind CNI truly does not enforce is **not verified** (newer kindnet may); the job must first assert that its
  cluster is open.
- kind drives the Docker daemon, so the module joins the serialised-Docker lock;
  `DockerTestsAreSerialisedTest` derives the list and must find it.
- `spire-arch`: the new module in the neutrality and licence scans; only the composition root is allowlisted.
- Chart: `render.sh --self-test` and the drift check with the run worker on and off.

## Functional requirements

Ids are stable; a retired id is never reused. Scope: **S1–S5** is the slice; **later** is out of M5.

| Id | Requirement | Scope |
|---|---|---|
| M5-FR-1 | `spire-runtime-k8s` implements `RunRuntime` with `type() == KUBERNETES` and passes `RunRuntimeContract`. | S1 |
| M5-FR-2 | `SPIRE_RUN_RUNTIME` selects the arm in `WorkerRuntimes` and `WorkerSignInRuntime`; unset or unknown refuses startup. | S1 |
| M5-FR-3 | `create` places a read-only review unit: init to completion, then the agent with the publisher as a native sidecar, on volumes that die with the unit. | S1 |
| M5-FR-4 | The model proxy and the egress proxy run in a second pod; the agent shares neither their network namespace nor their environment. | S1 |
| M5-FR-5 | The agent reaches the model proxy at `http://spire-model:8080` with no change to a harness adapter. | S1 |
| M5-FR-6 | From its creation the unit pod may open a connection to its own proxy pod and to nothing else: not the internet, DNS, the API, a node, the LAN, another unit, or the app namespace. "A node" is held by the seal's node canaries and by placement away from control-plane nodes, because a policy alone does not reliably cover a pod's own node. | S1 |
| M5-FR-7 | No container after `seal` starts until the pod has measured that rule; a seal that does not pass in time fails the run `RUNTIME_UNAVAILABLE` (`network_policy_not_enforced`). | S1 |
| M5-FR-8 | The egress proxy enforces the harness's declared hosts and is unreachable from the unit pod; `egressOf` returns the same records as on Docker. | S1; records S2 |
| M5-FR-9 | `modelProxyOf` returns the same report as on Docker (`CREDENTIAL_REJECTED`, `BLOCKED_EGRESS`). | S2 |
| M5-FR-10 | The model credential exists only in the model proxy's container; the agent gets placeholders. | S1 |
| M5-FR-11 | No environment value of any container appears in a pod spec, label, annotation or event; each container reads its own per-unit Secret. | S1 |
| M5-FR-12 | Inputs appear read-only at `/inputs` in the agent only, from a Secret, with no tar copy. | S1 |
| M5-FR-13 | Inputs up to 224 KiB are delivered; inputs above the arm's bound are refused before any object exists. | S1 |
| M5-FR-14 | `attach` streams the agent's and the publisher's stdout by line with the 64 KiB cap, and works again after a worker restart. | S1 |
| M5-FR-15 | A `RunReviewArtifact` of up to 256 KiB arrives whole through the publisher's log. | S1 |
| M5-FR-16 | `cancel` ends both pods within 30 s, is idempotent, and leaves the unit discoverable until `destroy`. | S1 |
| M5-FR-17 | `destroy` removes every object of the unit and nothing of another unit; `cancel` and `destroy` delete the unit's Secrets by name; `env-fetch` is deleted when `fetch` has ended. | S1 |
| M5-FR-18 | Every object carries a digest label of the run id; the anchor carries the full run id as an annotation. | S1 |
| M5-FR-19 | `discoverUnits` lists every unit from the cluster alone; `OrphanWatchdog` reaps one a dead worker left. | S1 |
| M5-FR-20 | Pod U's `activeDeadlineSeconds` (wall clock + init timeout + unit start timeout + seal deadline) ends an overrunning run; the pod and its logs stay, and `salvage` answers `overran`. | S3 |
| M5-FR-21 | An image that cannot be pulled fails the run `IMAGE_UNAVAILABLE` within the start timeout. | S3 |
| M5-FR-22 | `describeImage` answers labels and a digest pin from the registry (OCI manifest, config labels, digest; anonymous for a public image), with no daemon and no pod. | S1 |
| M5-FR-23 | Every container of every pod has requests and limits; the agent's limits are the unit's; the disk limit is the `sizeLimit` of the workspace, handoff and `/tmp` volumes. | S1 |
| M5-FR-24 | The chart deploys the run worker (off by default) with its ServiceAccount, Role and RoleBinding. | S1 |
| M5-FR-25 | The chart names every unit image at the release version; no unit pod pulls `latest`. | S1 |
| M5-FR-26 | The review lane keeps `SPIRE_RUN_REVIEW_CONCURRENCY`; the chart's quota and docs state the memory it needs. | S2 |
| M5-FR-27 | A fork review runs with the same refusals as on Docker. | S4 |
| M5-FR-28 | A spec the arm cannot serve is refused with a named detail before any object exists. | S1 |
| M5-FR-29 | A corporate CA bundle and proxy reach every container from a ConfigMap or Secret (FR-F14). | later |
| M5-FR-30 | A private registry credential becomes an image pull secret and is on no container. | later |
| M5-FR-31 | The arm implements `PublicationRuntime` (held builds, verify, land, takeover). | later |
| M5-FR-32 | Factory builds and `/fix` run on Kubernetes. | later |
| M5-FR-33 | `KubernetesSignInRuntime`: an operator signs a Codex seat in from the dashboard; the result reaches the worker encrypted and is never readable in a log. | S5 |
| M5-FR-34 | A second build harness carries a work item to a pull request. | later |
| M5-FR-35 | `cs.review-runs` has a stated partition count for a second replica. | later |
| M5-FR-36 | Init clones only through the unit's fetch proxy, which allows the forge host alone; the agent starts only after a check that the fetch proxy no longer answers. | S1 |
| M5-FR-37 | The unit namespace is never the app namespace; the chart and the worker each refuse that. | S1 |
| M5-FR-38 | The run worker's startup self-check (version, exact permissions, `default-deny`, canary pods for egress, for the canary itself and for ingress) refuses startup with a named reason; it needs no cluster-scoped read. | S2 |
| M5-FR-39 | A seat review injects only the seat's access token and account id, from the model proxy's own Secret. | S5 |
| M5-FR-40 | No code in `spire-runtime-k8s`, no chart template and no policy names a harness; a new harness needs an adapter module, an image and one chart value. | S1 |
| M5-FR-41 | Any unit that is not a proxied review unit (a build, a `/fix`, a held build, a verify, an unproxied unit) is refused with a named cause before any object exists, so no deploy lets a build reach this arm. | S1 |
| M5-FR-42 | Each harness is its own `spire-harness-<name>` module; harness modules depend on no other harness module and on no runtime module; runtime arms depend on no harness module; only the run worker wires them. | S1 |
| M5-FR-43 | The model call paths whose 401 means "credential rejected" come from the harness's `CredentialRoute`, not from a list in `spire-runtime`. | S2 |
| M5-FR-44 | Retired (design call). Harness discovery with `ServiceLoader` is not M5 work; the explicit `HarnessRegistry` list stays. | — |
| M5-FR-45 | In Kubernetes mode the read-only publisher prints the artifact once, then blocks until `TERM`; on `TERM` it finishes a print in progress within the grace period. It exits 0 only when the artifact was printed whole, and with a named non-zero code when `TERM` came with no `DONE`. It is never restarted during a run. | S1 |
| M5-FR-46 | The seal also probes the pod's own node IP on port 10250; unit pods prefer nodes that are not control-plane nodes. | S2 |
| M5-FR-47 | The seal's canary is the run worker's own listener; the API service address is a canary for pod U only; every seal has a control target that must answer (the model proxy for U, cluster DNS for P and the sign-in pod). | S1 |
| M5-FR-48 | A container environment above the arm's bound is refused `environment_too_large_for_kubernetes` before any object exists. | S1 |

## Non-functional and security requirements

| Id | Requirement |
|---|---|
| M5-NFR-1 | The run worker needs no Docker socket, no `hostPath`, no privileged pod and no cluster-wide role. |
| M5-NFR-2 | The run worker's Role is namespaced and holds exactly the RBAC table above: no `pods/exec`, no read of Secrets, no `patch` on policies. |
| M5-NFR-3 | Unit pods have no service account token and do not share a process namespace. |
| M5-NFR-4 | Unit pods meet the `restricted` Pod Security profile; the proxies also run with a read-only root filesystem. |
| M5-NFR-5 | The run namespace denies all ingress and egress by default; each unit adds only its own allowances. |
| M5-NFR-6 | Retired. It is now M5-FR-7 and M5-FR-38 (a cluster that does not enforce policy fails loudly). |
| M5-NFR-7 | The agent cannot reach Postgres, Redpanda, the orchestrator, the gateway or the Kubernetes API. |
| M5-NFR-8 | Inputs and credentials are per-run Secrets, never ConfigMaps. They sit in etcd for the run's life; the operator accepted this on 2026-11-28, and `docs/SECURITY.md` records it. |
| M5-NFR-9 | The worker logs object names and run ids only; existing redaction (`SecretLogFilter`, `ContainerSpec.toString`) stays in force. |
| M5-NFR-10 | Every unit image is published for `amd64` and `arm64`; only `amd64` is proven, and the docs say so. |
| M5-NFR-11 | A failed unit start reports the pod phase, the container state, the exit code, the OOM flag and a bounded log tail, as `SidecarStartFailure` does on Docker. |
| M5-NFR-12 | A ResourceQuota on the run namespace bounds what a dispatch storm can take from the cluster. |
| M5-NFR-13 | Known parity gaps are written in `docs/UNVERIFIED.md` and `docs/SECURITY.md`: no per-unit pid limit, and no kept filesystem after a failed salvage. |
| M5-NFR-14 | Domain code does not change, and `spire-arch` gains no allowlist entry except a composition root. |
| M5-NFR-15 | CI proves the arm on a kind cluster with a policy-enforcing CNI; no test needs a real cluster. |

## Acceptance criteria

Style: `docs/factory/HARNESS-REVIEWS-3-ACCEPTANCE.md`. Live checks run on spired.dev against a test repository;
test pull requests carry `TEST:` in the title. No value below is a real result.

| Id | Check | Where | Slice |
|---|---|---|---|
| M5-AC-1 | `RunRuntimeContract` passes against the Kubernetes arm. | CI, kind + policy CNI | S1 |
| M5-AC-2 | On a cluster that does not enforce policy, every unit fails `network_policy_not_enforced` and no agent container is created. Mutation-checked. | CI, kind without policy | S1 |
| M5-AC-3 | From the agent container: a public address, cluster DNS, the API server, the worker's canary port, `spire-db-rw.spired`, `spire-egress:8888` and `spire-fetch:8889` each fail; `http://spire-model:8080` answers. From slice 2 also the pod's own node on 10250. | CI and live | S1; node S2 |
| M5-AC-4 | A same-repository `TEST:` pull request on a harness repository (Codex, API key) gets a posted review; the unit's two pods were listed during the run. Slice 1: in a homelab scratch namespace, installed by the chart with the run worker on, against a test repository. Slice 2: again on spired.dev. | live | S1, S2 |
| M5-AC-5 | `kubectl get pod … -o yaml` of both pods holds no `env` value at all; the agent's Secret (values hidden) holds placeholder credentials, harness variables and the prompt, and no real credential; only the model proxy container names the model Secret. | live | S1 |
| M5-AC-6 | `run_egress` for the run holds only the declared host on port 443, allowed. | live | S2 |
| M5-AC-7 | The model proxy log names only declared paths. | live | S2 |
| M5-AC-8 | One charge row under the review's call slot, kind `REVIEW`, equal to the reported usage. | live | S4 |
| M5-AC-9 | A second commit gives one `RECONCILE` unit; the agent read `/inputs/prior-findings.md`. | live | S4 |
| M5-AC-10 | A reply gives one `FOLLOWUP` unit and one posted answer. | live | S4 |
| M5-AC-11 | Closing the pull request mid-run removes both pods within 60 s; the run ends `CANCELLED`. | live | S1 |
| M5-AC-12 | Deleting the run worker pod mid-run: the new worker finishes the run or the watchdog reaps it within `orphan-stale-after-seconds` plus one sweep; nothing with the unit's label is left. | live | S3 |
| M5-AC-13 | A key the vendor refuses fails the run `CREDENTIAL_REJECTED` and marks its pool member. | live | S2 |
| M5-AC-14 | An image tag that does not exist fails the run `IMAGE_UNAVAILABLE` and leaves nothing. | live | S3 |
| M5-AC-15 | A fork `TEST:` pull request is reviewed on Claude Code on a key; under mode `OFF` it is refused and no object is created. | live | S4 |
| M5-AC-16 | After ten reviews, `kubectl -n <runs> get pods,configmaps,networkpolicies -l dev.codespire/unit` shows nothing, and a `get secret` **by each unit's deterministic names** answers `NotFound`. | live | S3 |
| M5-AC-17 | `kubectl auth can-i --as=system:serviceaccount:<app>:<sa>`: no for `get secrets` and `create pods/exec` in the run namespace, and for every verb in the app namespace and at cluster scope. | live | S1 |
| M5-AC-18 | `render.sh --self-test` and `render-manifests.sh --check` pass with the run worker on and off; the off render equals today's. | CI | S1 |
| M5-AC-19 | With `SPIRE_RUN_RUNTIME=docker`, `M0WalkingSkeletonTest` and `DockerRunRuntimeIT` pass unchanged. | CI | S1 |
| M5-AC-20 | Three reviews at once with concurrency 2 run as two units, then one. | live | S3 |
| M5-AC-21 | An operator signs a Codex seat in from the dashboard on spired.dev; the pod's log holds no token (the result line is ciphertext); the pod is gone afterwards. | live | S5 |
| M5-AC-22 | A `TEST:` pull request is reviewed on that seat at cost 0, with `chatgpt.com` the only egress host and no `auth.openai.com`. | live | S5 |
| M5-AC-23 | A fetch that never sends the close fails the run `fetch_proxy_not_closed` and starts no agent. Mutation-checked. | CI | S1 |
| M5-AC-24 | The same chart and images pass M5-AC-3 and M5-AC-4 on a second cluster with another CNI (DOKS, Cilium). | live | S4 |
| M5-AC-25 | A fake harness, declared only through `HarnessAdapter` in the run worker's test sources (its own hosts, route, paths and test image), runs a unit on kind with no change under `spire-runtime-k8s` or `deploy/helm`; its model call 401 is reported `CREDENTIAL_REJECTED` from the route it declared. | CI | S4 |
| M5-AC-26 | An architecture test in `spire-arch` reads the Gradle build files and the imports: no `spire-harness-*` module depends on another `spire-harness-*` or on any `spire-runtime*` module; no `spire-runtime-*` arm depends on or imports any `spire-harness*` module; only `spire-run-worker` has both. Proven to bite by adding a forbidden dependency in the test's own self-check. | CI | S1 |
| M5-AC-27 | `CoreIsProviderNeutralTest` covers `spire-runtime-k8s` and `deploy/helm/spire/templates`: no harness or vendor name appears there. The image values file is the one allowed place. | CI | S1 |
| M5-AC-28 | In Kubernetes mode: a `TERM` right after `DONE` still yields the whole artifact and exit 0; a `TERM` with no `DONE` yields the named non-zero code and `salvage` answers `faulted`; on kind the publisher's `restartCount` is 0 and the artifact is printed exactly once. Mutation-checked. | CI | S1 |
| M5-AC-29 | A build-lane command and an unproxied unit sent to a worker on the Kubernetes arm are each refused with their named cause, and no object is created. | CI | S1 |
| M5-AC-30 | A unit whose node canary (10250) answers fails `RUNTIME_UNAVAILABLE` and starts no agent. | CI | S2 |
| M5-AC-31 | Inputs of 224 KiB reach `/inputs` byte for byte; inputs above the bound, and an environment above its bound, are each refused with their named cause and no object is created. (FR-13, FR-48) | CI | S1 |
| M5-AC-32 | `describeImage` returns the labels and the digest pin from a recorded GHCR response (manifest index, manifest, config); and once, live, for the published Codex agent image. (FR-22) | CI and live | S1 |
| M5-AC-33 | A pure test over every generated pod (unit, proxy, sign-in): no container lacks requests or limits, and the three volumes carry the unit's `sizeLimit`. (FR-23) | CI | S1 |
| M5-AC-34 | The chart render fails when a unit image value has no tag or the tag `latest`; the default render names each at `appVersion`. (FR-25) | CI | S1 |
| M5-AC-35 | With the run namespace equal to the app namespace, the chart render fails and the worker refuses to start, each naming the value. (FR-37) | CI | S1 |
| M5-AC-36 | The startup self-check refuses to start on a cluster that enforces no policy, and when the ingress canary is reached by a pod no policy allows; it passes on kind with a policy CNI. It makes no cluster-scoped read. (FR-38) | CI | S2 |
| M5-AC-37 | A unit that outlives pod U's deadline ends `overran`; its pod and logs are still there until `destroy`. (FR-20) | CI | S3 |

## Slices

| Slice | Content | Proves |
|---|---|---|
| 0 | The spike. **Done 2026-11-28.** | Two pods, policy, seal, native sidecar, Secret inputs, on two CNIs. |
| 1 | **One review pod that is safe (design call).** The module; anchor, per-container Secrets (deleted by name), both pods, `hostAliases`; the chart's static policies and the per-unit policies; `seal` (worker canary, API canary for U, controls); the fetch proxy with close and `fetch-closed`; the egress proxy enforcing; `create`, `attach`, `cancel`, `salvage`, `destroy`, `discoverUnits`; `describeImage` from the registry; the publisher's Kubernetes mode; the resources table; every refusal (non-review, unproxied, sizes, namespace); the config switch; the chart with the run worker, RBAC and the run namespace; the architecture tests. Codex on an API key, same-repository pull request. **Live checks run in a homelab scratch namespace**, installed by the chart, against a test repository. Not on spired.dev yet. | AC-1, 2, 3 (no node), 4 (scratch), 5, 11, 17, 18, 19, 23, 26, 27, 28, 29, 31, 32, 33, 34, 35 |
| 2 | **Hardening, then spired.dev** (merged with PR #462, released in v0.2.0, deployed on spired.dev; one API-key review live-proven 2026-12-01 in docs/factory/M5-SLICE2-ACCEPTANCE.md; the refused-key check, AC-13, was proven with slice 4). The startup self-check with its canary pods (egress, the canary itself, ingress); the node canary and the preferred anti-affinity; the ResourceQuota; `egressOf` and `modelProxyOf` records; model call paths from the route. Ends with the first deploy to spired.dev. | AC-3 (node), 4 (spired.dev), 6, 7, 13, 30, 36 |
| 3 | **Lifecycle under load.** Supersede, the deadline and `overran`, image failure, the watchdog after a worker restart, concurrency. | AC-12, 14, 16, 20, 37 |
| 4 | **The whole lane** (PR artyomsv/code-spire#550; live-proven 2026-12-14 in docs/factory/M5-SLICE4-ACCEPTANCE.md). `RECONCILE`, `FOLLOWUP`, forks, Claude Code, the fake harness, the second cluster. | AC-8, 9, 10, 15, 24, 25 |
| 5 | `KubernetesSignInRuntime`, a seat review. | AC-21, 22 |

Each slice ends with its entries in `docs/UNVERIFIED.md` and `docs/HISTORY.md`. At the end: ADR-052 (the
Kubernetes unit is two pods, the seal, the closing fetch proxy, proxied only), `docs/factory/RUN-TOPOLOGY.md`
(§3 and a new §6B.3), `docs/factory/ROADMAP.md` and `docs/factory/PRD.md` (M5 rewritten),
`docs/factory/EXECUTION-LAYER.md` §5, `docs/factory/ARCHITECTURE.md` §3.2 (it still shows `finalize` and
`RunSpec`), `docs/factory/MODULES.md` §8, `docs/SECURITY.md`, `deploy/README.md`, `CLAUDE.md` Status, and an
acceptance record `docs/factory/M5-REVIEW-LANE-ACCEPTANCE.md`.

## Risks

1. **Logs are the only way out of a pod.** The kubelet rotates container logs, and an evicted pod loses them.
   A lost log is a paid review with no answer. Following from the start and attaching again after a restart
   must be proven against rotation (**not verified**).
2. **The proxy pod's first second.** On kube-router a new pod is open for about 1 s. Pod P's seal measures
   egress. Whether its ingress rule bites at the same instant is not measured; until it does, another pod in
   the cluster that guessed the IP could call the model proxy, which trusts anything that reaches port 8080.
   The model proxy starts only after P's seal, and the startup self-check measures ingress once (slice 2).
   A host or a node can reach a pod whatever the policy says; `docs/SECURITY.md` must record both.
3. **Two pods can be left half-made.** A crash between the Secrets and the pods leaves a credential in a
   Secret. The anchor is created first and owns everything, so discovery and the watchdog cover it; that
   ordering is a guard to mutation-check.
4. **Memory and disk.** A unit may use 4 GiB, and a full `/tmp` takes 2 GiB of it. Homelab workers are at
   42% to 75% memory (`kubectl top nodes`, 2026-11-27). The workspace is on node disk; past its `sizeLimit`
   the pod is evicted, which loses its logs.
5. **The SPI is Docker-shaped in places.** Init's environment placement, the inputs wording, `cancel` keeping
   a stopped unit, and the per-container pid limit each need a Kubernetes answer written into the SPI. A quiet
   per-arm difference is how "green, documented, and did not work" happens (`docs/UNVERIFIED.md`).
6. **JGit through the fetch proxy: supported by code, not live-proven on Kubernetes.** The clone already
   honours `HTTPS_PROXY`: `CloneMain.java:58` calls `CorporateTransport.apply(env)` before it clones, and
   `CorporateTransport.java:137-150` installs a JDK `ProxySelector` from `HTTP_PROXY`, `HTTPS_PROXY` and
   `NO_PROXY` (the FR-F14 path). So `fetch` needs no new code, only the variable. The spike cloned with the
   `git` CLI, not with JGit.

## Left to the builder

- A live clone, and a fork's pull ref fetch, with JGit through the fetch proxy (the code path exists; see
  Risks, 6).
- The fetch proxy's close mechanism (a listener in the egress image, or a small command in the publisher
  image) and its place in the image contract.
- The SPI changes: init's placement behind a fetch proxy, `fetchHosts`, the reviews-only marker, the
  `UnitInputs` wording. Each is a change to `spire-runtime` that the Docker arm must still satisfy.
- Where the shared parsers and `TinyproxyConfig` live once two arms need them (`spire-runtime` must stay
  dependency-light).
- The Kubernetes client (**proposal**: fabric8, through `quarkus-kubernetes-client` in the worker).
- Whether a second worker replica can ever read a sign-in result (the private key is in one process).
- The worker's canary listener: its port, and that an app-namespace policy leaves it open to the run
  namespace (the self-check's second canary pod proves it).
- Later, not M5 (**proposal**): a per-unit random placeholder that the model proxy checks on every request,
  so reaching port 8080 is not enough to spend the credential.
- What `HarnessSignInWorker` expects after `cancel` (Docker keeps a stopped container; this arm deletes).
- `describeImage` for a multi-architecture index: which platform's labels, and that the pin is the index.
- The seal's defaults, after timing them on both clusters; and whether a refused connect counts as blocked.
- Which kind CNI does not enforce policy, for the refusal job.
- The run worker's database user and schema in the chart, its OIDC client, and whether `/rw` needs a route.
- What the kubelet keeps of a finished pod's volumes, before `archival` is declared.
- Secrets-at-rest encryption on the homelab is unknown; the operator accepted the Secrets either way.
