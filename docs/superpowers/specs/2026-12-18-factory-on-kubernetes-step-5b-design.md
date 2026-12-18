# The factory on Kubernetes, step 5 part 2: what the check commands may open

**Status:** approved by the operator and built, 2026-12-18. It replaces "Verify. Its own setting is step 5" of
step 3 and "Docker does not change" of step 5. Follows [step 5](2026-12-18-factory-on-kubernetes-step-5-design.md) and
[step 3](2026-12-17-factory-on-kubernetes-step-3-design.md). Branch `feat/k8s-verify-internet` into `feat/factory-on-k8s`.

## Intent

A repository's setting "What it may open" (`AgentInternet`: none, `OFF`, `HOSTS`, `OPEN`) governs the agent that
writes code. The check commands of a verify run that agent's code, and today the setting does not reach them: on
Kubernetes they have no internet at all, on Docker they have all of it, by accident. After this change the same setting
governs the checks. One setting, because a check runs the same code with the same risk as the agent that wrote it.

## Operator decisions (2026-12-18)

1. Checks are closed by default, and the existing setting applies to them. No second setting.
2. **Docker with no setting keeps today's behaviour** (the default bridge). Only `OFF`, `HOSTS` and `OPEN` change it.
   An upgrade must not break an install whose checks download packages. The form says that the two arms differ.
3. **The arm sets the Java proxy options** for checks behind a proxy: Gradle and Maven read no `HTTPS_PROXY`.
4. **The sites a verify opened are not stored now.** A refused host shows in the failed command's output. Storing them
   needs a wire field, a migration and a screen: a follow-up.

## Goals, non-goals, anti-goals

- Goal: `HOSTS` and `OPEN` let a check download through a proxy that filters by host name; `OFF` closes a check on both arms.
- Goal: no change on the wire and no migration.
- Non-goal: the sites list of a verify; internet for reviews, specifications and plans (never).
- Anti-goal: a checks pod or container that starts while the prepare credential may exist. The order of step 5 stays.
- Anti-goal, on Kubernetes: a check that reaches a private address through the proxy, except the blocks an administrator
  opened for agents, and those for a list of hosts only (as for the agent's pod W). On Docker `OPEN` has no such limit,
  as for the agent today, and the form says so.

## How the setting travels

Nothing new on the wire. `WorkVerifyWorker` already reads the stored `ExecuteWorkRun` of the held build, and
`held.execution().agentInternet()` is the value the plan gate approved (`WorkRunAssembly` binds it from the
preparation). `HeldUnitSuccessors.verifyUnit` maps it into the verify unit. It must not be read from the stored
unit's `web`: that is null for `OFF` and for every unit with no model proxy.

`VerifyUnitSpec` (not a wire record; built for each attempt) gets one component, `CheckInternet internet`, a new record
in `spire-runtime`:

| Setting | `CheckInternet` | Kubernetes | Docker |
|---|---|---|---|
| none | `AS_INSTALLED` | DNS only, as today | the default bridge, as today |
| `OFF` | `CLOSED` | DNS only | network `none` |
| `HOSTS` | `proxied(ENFORCE, hosts)` | pod VW, a list | a network and an egress proxy for the attempt, a list |
| `OPEN` | `proxied(REPORT, {})` | pod VW, any public host | the same, any host |

`CheckInternet` is `(Kind kind, EgressPolicy proxy)` with `proxy` set only for `PROXIED`. The old constructor of
`VerifyUnitSpec` stays and means `AS_INSTALLED`, so no caller changes meaning by accident.

## What a check behind a proxy gets

The arm adds the variables, because the proxy's address is the arm's: `HTTP_PROXY`, `http_proxy`, `HTTPS_PROXY`,
`https_proxy`, `NO_PROXY`/`no_proxy` = `localhost,127.0.0.1,::1`, and `JAVA_TOOL_OPTIONS` with
`-Dhttp.proxyHost`, `-Dhttp.proxyPort`, `-Dhttps.proxyHost`, `-Dhttps.proxyPort` and
`-Dhttp.nonProxyHosts=localhost|127.0.0.1`. One helper in `spire-runtime`, `CheckProxyEnvironment.of(host, port)`,
builds them for both arms. None of the names matches the credential guard of `VerifyUnitSpec`. A check's own variables
are empty today, so nothing is overwritten. Every JVM prints "Picked up JAVA_TOOL_OPTIONS" on its error output, so that
line is in the tail of each such check, and the variable replaces one that the image set. The proxy takes plain HTTP
and CONNECT; CONNECT is limited to ports 443 and 80.

## Kubernetes

For `PROXIED` an attempt has a third pod, VW `unit-<d>-verify-<a>-web`: the egress image as a web proxy, as pod W of a
unit. It holds no code and no credential.

- **Order.** Prepare, then the removal of the prepare Secret, pod and policy (unchanged). Then the Secret
  `unit-<d>-env-verify-web` (the proxy's configuration, no credential), VW's policy and VW. Then a wait until VW's
  proxy has started, bounded by the time the verify has left; it returns VW's IP. A seal or a start that fails is
  "could not run". Then the checks policy and the checks pod. VW never exists beside the prepare credential either.
- **Policies.** VW: ingress from the checks pod of this attempt on the web port only; egress to DNS and public addresses,
  plus the agent's allowed blocks for a list (`ENFORCE`), exactly as `UnitPolicies.web`. Checks: DNS as today, plus the
  web port of VW of this attempt.
- **Placement.** No rule: VW goes where the scheduler puts it, away from the control plane, and may be on another node
  than the checks pod. A unit's pod W shares a node because the agent's pod also speaks plain HTTP to the model proxy;
  a check holds no credential, and the hop to VW carries only what leaves for the internet anyway.
- **Name.** The checks pod gets a host alias `spire-web` to VW's IP, as the unit pod has.
- **Labels and removal.** VW and its policy have the attempt label and the new role `verify-web` (through
  `VerifyUnit.metadata`), so `VerifyObjects.listed` finds them. The Secret's name has no attempt in it, as the verify
  Secret's: `removedOnce` deletes it by name beside that one (the arm may not list Secrets), and the role `verify-web`
  joins the guard of `UnitNames.environmentSecret` and `everySecretName`. Every peer selector of the two policies
  includes the attempt label.
- **Refusals,** before any object: an enterprise upstream proxy with `PROXIED` is `agent_internet_behind_corporate_proxy`
  (the constant of step 3). A refusal is logged at WARN with the run id, as step 5 does for a failed call: the worker
  logs only the class.
- **Time.** VW's start counts against the verify's one time limit. VW goes in the same removal pass, so the hold window
  of step 5 stands.
- **Reuse.** `WebPod` and `UnitPolicies.web` take their metadata, peer, mode, affinity and deadline from a unit today.
  They get a small parameter record so both callers share the pod and the rules; no copy. For a verify the deadline is
  the seconds the verify has left. `UnitSecrets.proxyEnvironment` needs only the enterprise environment, which the
  verify spec has.
- **Quota.** Checks and VW are 2 pods where a build had 3. No chart change.

## Docker

- `AS_INSTALLED`: unchanged.
- `CLOSED`: the check containers are created with network `none`. They get the enterprise trust variables only
  (`enterprise.trustEnvironment()`), not its proxy variables.
- `PROXIED`: for the attempt one internal network and one egress proxy container (`EgressProxyContainer`, given the few
  values it needs and not a whole `RunUnitSpec`). Their names come from the attempt's volume name plus `-net` and
  `-proxy`, never from the run id alone: the held build may still own those. The proxy carries the verify labels, so
  `remove` finds it; `remove` then deletes the attempt's network by name. The proxy sits on the default bridge and
  joins the internal network under its alias; the checks join the internal network only. A check gets the trust
  variables plus the variables above, as `UnitDeployment.through` does for an agent; the proxy forwards to a corporate
  upstream itself.
- An internal network needs Docker Engine 28, as for a run: an older engine ends the verify as "could not run", logged.
- With `spire.run.egress.mode=off` there is no proxy to use. The arm does not know the mode, so
  `HeldUnitSuccessors.verifyUnit` refuses `PROXIED` with `agent_internet_needs_egress_proxy`
  (`AgentInternetAccess.NEEDS_EGRESS_PROXY`), and `WorkVerifyWorker` logs that refusal at WARN with the run id: it logs
  only the class today. `CLOSED` still works.
- The prepare container is unchanged.

## Words on screen

- `InternetStep.tsx`: the hint says "For fixes, manual runs, builds and a build's check commands. Reviews, specifications
  and plans never get it.", and one more line: "With no choice here, check commands have no internet on Kubernetes and
  keep the host's network on Docker."
- `BuildStep.tsx`, the check commands hint: a command that downloads needs "What it may open".
- The decision panel and the ticket text (`WorkDraftComments`) say "the agent and the check commands may open".

## Tests

- `spire-runtime`: `CheckInternetTest` (the kinds, the variables, and the old constructor as installed).
- Run worker: `RunUnitBuilderVerifyTest`: each of the four settings maps to its `CheckInternet`, from the stored execution and never from `unit.web`.
- Kubernetes mock: VW exists only for `PROXIED`; no VW beside the prepare Secret; the checks policy opens DNS and VW only;
  VW's policy for a list and for open; the variables; the refusal behind a corporate proxy; removal takes VW, its policy
  and its Secret; a new attempt removes another attempt's VW.
- kind (`VerifyIT`, Calico and Cilium, with the test site of `WebPodIT`): a check reaches a listed host through VW and is
  refused another; with no setting a check reaches nothing (today's case stays).
- Docker (`DockerVerifyInternetIT`): closed has no network; proxied reaches through the proxy and leaves no network behind; as
  installed is unchanged.
- UI: `InternetStep.test.tsx`, `PlanView.test.tsx`. Kubernetes mock tests are `VerifyWebTest` and `VerifyWebShapeTest`.
- Each guard is broken once in a temporary commit before the last review.

## Live proof

On the local kind cluster with the stand-in agent: a check `npm install` of one small package with a list that names the
registry passes; the same with the registry removed fails with the proxy's refusal in the output; with `OFF` it fails
with no route. The Docker side is proven by its tests in CI only.

## Left to the builder

The names of the parameter record and of small helpers; how the checks policy is built from the unit; the exact wording
of log lines. Not left open: the order, the labels, the refusal names, the variables.

## Not in this change

The sites of a verify (decision 4). Retry build on Kubernetes (step 6). An internet setting for the prepare pod (it has
the publisher's way out and needs no more).
