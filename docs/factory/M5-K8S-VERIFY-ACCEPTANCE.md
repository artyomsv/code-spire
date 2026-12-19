# The factory on Kubernetes, step 5: acceptance record

A ticket has reached a pull request on a Kubernetes run worker, with a stand-in agent
([design](../superpowers/specs/2026-12-18-factory-on-kubernetes-step-5-design.md), ADR-052 amended 2026-12-18).

The live checks ran on 2026-12-18, on the operator's machine, for PR artyomsv/code-spire#592.

- **Cluster:** the kind cluster of [slice 3](M5-SLICE3-ACCEPTANCE.md), Kubernetes v1.37.0, Calico v3.31.0, one node, its
  storage class on the node's own disk.
- **Run worker:** an image built from commit `531f652a` on that machine, with the publisher image of commit `9f18a640`
  (this step does not change the publisher; it holds the real `spire-verify-prepare`). The deployment of
  [step 4](M5-K8S-HELD-ACCEPTANCE.md) was changed by hand: the image, and a quota of 13 claims and 26 GiB.
- **Orchestrator:** the code of commit `531f652a` on a copy of the dev database, with
  `SPIRE_WORK_PUBLICATION_PERMIT_SECONDS=300`.
- **The items:** tickets artyomsv/spire-test#153, #155, #156 and #157, each labelled `spire:assisted`, on a build setup
  with preparation `composed`. The check commands were changed through the API before each ticket. The plan gate was
  approved through the API.

**The agent was a stand-in.** The node's agent image had its `codex` command replaced by a script that calls no model
and commits one file. The checks ran in that image. The clone, the proxies, the policies, the disks, the gate, the park,
the prepare program and the publisher are the real ones.

## The live checks

| Check | What was seen |
|---|---|
| Ticket to pull request (#153) | Build, gate and park as in step 4. Then the verify: a claim, the prepare pod with the Secret `env-verify` and its policy; 12 s later no Secret and no prepare pod, and the checks pod with its own policy. Three checks exited 0. 6 s after the verify's objects were gone the publisher pod of the permit ran, and pull request artyomsv/spire-test#154 was opened with the one commit that was checked (`cf5bd01e`). The build's claim and anchor were then gone. From the plan approval to the pull request: 3 minutes 20 seconds. |
| The real prepare program | It cloned from GitHub over HTTPS in its pod and reported the head that the checks then saw: the second check's `git log` printed `cf5bd01`, the stored head. |
| Git in a check | `git log` and `git status` worked in the checks pod: the safe directory setting is enough. |
| No credential beside the checks | At no sample of the run namespace (every 3 s) did a checks pod exist with the Secret `env-verify`, the prepare pod or the prepare policy. |
| After the pull request | The reviewer reviewed #154 as a unit on the same cluster and approved it, and the item stopped at its land gate. |
| A failed check (#155) | `echo TEST-about-to-fail; exit 3` as the second of three commands: exit code 3 with its output line, the third command did not run, outcome `FAILED`, reason `check_failed`. The item stopped at the verify gate. No pull request, no branch. |
| A missing tool (#156) | `TEST-no-such-tool --version`: exit code 127 with the shell's "not found" line, outcome `UNVERIFIED`, reason `tool_missing`. |
| A worker restart during a check (#157) | The deployment was rolled 16 s after the checks pod ran `sleep 150`. 11 s after the new worker was ready the checks pod, its policy and the verify claim were gone, and the item stopped at the verify gate as `UNVERIFIED`, `verify_could_not_run`. Nothing was pushed, and the build stayed parked. |
| Leftovers | After each of the four verifies the run namespace held no pod, no Secret, no policy and no claim of a verify. |

## What the proof found

No defect in the code of this step. Three things to know:

1. **A restart does not continue a verify.** The answer for #157 was "could not run", and it listed the first check with no
   exit code although that check had ended with 0 before the restart. The operator sees one attempt that did not finish.
2. **A check's duration is reported as 0** for every check that ended within a second: the kubelet's times have whole
   seconds. No check that ran longer ended by itself in this proof.
3. **The reviewer's unit is not part of this step,** but it ran on the same cluster straight after the pull request, so
   the item reached its land gate with no Docker host.

## What this does not prove

- **A model.** The agent was a script, and the checks were shell commands that need no network.
- **The time limit and a stop, live.** Both ran on kind in CI and against the mock API server.
- **An eviction of the checks pod, a full quota, a pod that no node can take.** Against the mock API server only.
- **Retry build.** Refused on this arm until step 6: after #155, #156 and #157 only Stop works.
- **Land.** #153 was left at its land gate.
- **Another node, network storage.** One node, local storage.
- **The dashboard.** Every action was an API call or a ticket.

## Part 2: what the check commands may open

The repository's internet setting for the check commands
([design](../superpowers/specs/2026-12-18-factory-on-kubernetes-step-5b-design.md)) had its live checks on 2026-12-18,
on the same cluster, for PR artyomsv/code-spire#593. The run worker was an image built from commit `b2cf4fb1`; the
orchestrator was the one of part 1 (the ticket text of part 2 was not in it). The agent was the same stand-in. The
setting was changed through the API before each ticket. The check command was
`npm install is-number@7.0.0` in `/tmp`, after a command that printed the proxy variable.

| Check | What was seen |
|---|---|
| A list that names the registry (#158) | After the prepare pod and its Secret were gone: the Secret `env-verify-web`, the policy and the pod `verify-<a>-web`; 6 s later the checks pod and its policy beside it. The check printed `http://spire-web:8891` as its proxy, npm added the package, and the outcome was `PASSED`. The build was pushed as pull request artyomsv/spire-test#160 and reached its land gate. |
| A list without the registry (#159) | The same three objects. npm ended with a 403 from the proxy, exit code 1, outcome `FAILED`, `check_failed`. The item stopped at the verify gate. |
| Off (#161) | No web pod, no web Secret, no proxy variable. npm ended with a network error after 138 s, exit code 1, `check_failed`. |
| Leftovers | After each of the three verifies the run namespace held no pod, no Secret and no policy of a verify. |
| A check's duration | The 138 s of the third case were reported as 138,000 ms: a check longer than a second has its duration. |

Not proven by this part: a Gradle or Maven download through `JAVA_TOOL_OPTIONS`, Open, a web proxy pod on another
node than the checks pod (one node), a corporate proxy, the Docker arm (its tests in CI only), and the screens.

## What stays on the operator's machine

The parked builds of #151, #155, #156 and #157 (one ConfigMap and one 2 GiB claim each in `spire-runs`), the open tickets
#150, #151, #153, #155, #156 and #157, the open pull request artyomsv/spire-test#154 with its branch, the build setup of
`spire-test` in the database copy (check commands of the last test), and the changed run worker deployment. After
part 2 also: the parked builds and open tickets of #159 and #161, the open ticket #158 with pull request
artyomsv/spire-test#160, the internet setting of `spire-test` in the database copy (Off), and the run worker image of
part 2. The dev
orchestrator runs this branch on the database copy.
