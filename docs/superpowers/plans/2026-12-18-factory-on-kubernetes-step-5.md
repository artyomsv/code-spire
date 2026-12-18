# The factory on Kubernetes, step 5 (verify): implementation plan

**Goal:** a parked build is checked on a Kubernetes run worker, so a passed build is delivered as a pull request.

**Spec:** [the step 5 design](../specs/2026-12-18-factory-on-kubernetes-step-5-design.md). This plan is part 1: checks
with no network. Part 2 (the repository's internet setting for checks) is its own plan and pull request.

**Before it:** PR artyomsv/code-spire#591, the permit's lifetime as a setting.

**Architecture:** `KubernetesRunRuntime.verifyHeld` hands the held unit's anchor to `VerifyUnits`. One attempt is a
claim and two pods made one after the other. Nothing in the run worker or the orchestrator changes: both already read a
`VerifyRun`.

## Global constraints

- No check pod while the Secret `unit-<d>-env-verify`, the prepare pod or its policy may exist.
- The checks pod: no Secret, no service account token, no handoff, a policy that opens DNS only.
- One time limit from the call's start. On a timeout or a stop: read statuses and tails first, delete after.
- The cancel mark of the anchor is never read.
- No new verb in the chart's Role. Claims are listed by label, never read by name. Secrets are deleted by name.
- Classes of 300 lines or fewer, methods of 30 or fewer, 3 parameters or fewer, no boolean mode parameter.

## Review focus

1. A check pod that starts beside the prepare credential (any path: a failed delete, a timeout, a stop during prepare).
2. A timeout whose output is lost because the pod was deleted before its log was read.
3. A check that is reported passed though it did not run (a seal that failed, a pod that is gone, a refused create).
4. The exit code of a kill reported as a check's own exit code.
5. A removal that deletes something of the build, or of another attempt, or leaves the Secret.

## Tasks

### Task 1: one bound for a check's output on both arms

- Create `spire-runtime/.../CheckTail.java` from the Docker arm's rolling tail (200 lines, 2000 characters a line,
  64 KiB). Move its test to `CheckTailTest`.
- `DockerVerifyUnits` uses it. No behaviour changes on Docker.

### Task 2: names, labels and the builders

- `UnitNames`: the Secret role `verify`, in `everySecretName`, so cancel, park and release delete it.
- `VerifyNames`: `unit-<d>-verify-<a>`, the two pods, their policies, the label `dev.codespire/verify-attempt`.
- `VerifyUnit` (spec, config, anchor), `VerifyPods` (claim, Secret, prepare pod, checks pod), `VerifyPolicies`.
- A check gets `GIT_CONFIG_COUNT=1`, `GIT_CONFIG_KEY_0=safe.directory`, `GIT_CONFIG_VALUE_0=/workspace` as plain
  values.
- Test: `VerifyPodsTest` reads both manifests, both policies, the Secret and the claim.

### Task 3: wait, read, remove

- `VerifyWait`: one pod's end as `ENDED`, `TIMED_OUT`, `STOPPED`, `NOT_STARTED` or `GONE`; `mayContinue` each
  second; a start bound of the start timeout and the seal deadline, capped by the time left.
- `VerifyReport`: the `prepared` head; each check's exit code, duration and tail (`tailLines=200`).
- `VerifyObjects`: list by the unit's label and the attempt's label; remove pods first; `removePrepare`.

### Task 4: the flow and its wiring

- `VerifyUnits.run`: refuse, remove leftovers, claim, prepare, remove prepare, checks, result.
- `KubernetesRunRuntime.verifyHeld` and `removeVerify` call it. `unitHoldWindow` is never under a verify's removals.
- `HeldPublication`: a permit removes a verify's leftovers before its mark.
- Tests on the mock API server: `VerifyUnitsTest` (the Docker verify's cases), `VerifyGuardsTest`,
  `VerifyRemovalTest`, `VerifyReportTest`.

### Task 5: the cluster test

- The test unit image gets git and a stand-in `spire-verify-prepare` that fails unless its pod has the credential, a
  read-only handoff and DNS.
- `VerifyIT` with the chart's Role: a checked build that is then published; the first failure; the time limit with
  its output kept; a missing checkpoint.

### Task 6: chart and documents

- The default quota: 13 claims and 26 GiB.
- ADR-052 amendment, RUN-TOPOLOGY, SECURITY, UNVERIFIED, deploy/README, HISTORY, ROADMAP, CLAUDE.md, architecture sheet
  16, a changelog fragment.

## Proof

CI: `fast tests` (`CheckTailTest`), `service tests (docker) + packaging` (`DockerVerifyIT`), the three
`kubernetes arm` jobs (every test above). Then a mutation check of the guards, a whole-branch review, and the live
proof on the local cluster with the real publisher image: a ticket to a passed verify, a pushed branch and a pull request.
