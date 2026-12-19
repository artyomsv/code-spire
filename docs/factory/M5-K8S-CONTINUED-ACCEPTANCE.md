# The factory on Kubernetes, step 6: acceptance record

A build that continues another build, and an item that is over, have their live proof on Kubernetes with a stand-in
agent ([design](../superpowers/specs/2026-12-19-factory-on-kubernetes-step-6-design.md), ADR-052 amended 2026-12-19).

The live checks ran on 2026-12-19, on the operator's machine, for PRs artyomsv/code-spire#596 (merged) and
artyomsv/code-spire#597.

- **Cluster:** the kind cluster of [slice 3](M5-SLICE3-ACCEPTANCE.md), one node, its storage class on the node's own disk.
- **Run worker:** an image built from commit `a27fabb3` of artyomsv/code-spire#597 on that machine, in the deployment
  of step 5.
- **Orchestrator:** an image built from commit `6047db39` (it holds artyomsv/code-spire#596), on a copy of the dev
  database, which the run worker used too.
- **The agent:** the stand-in of step 3: a script that calls no model and writes one new file,
  `TEST-step3-<time>.txt`, in each run.
- **The items:** tickets artyomsv/spire-test#162 and artyomsv/spire-test#164, labelled `spire:assisted`, preparation
  `composed`. The check commands were `ls TEST-step3-*.txt | wc -l` and `test $(ls TEST-step3-*.txt | wc -l) -ge 2`:
  one build's work fails, the work of two builds passes.

| Check | What was seen |
|---|---|
| A first build whose check fails (ticket 162) | The build was parked, its verify ran, the second check exited 1 with one file counted, and the item stopped at the verify gate, `verify_failed`. |
| Retry build | Answered at that gate. Before this step the arm refused it `kubernetes_cannot_continue_a_build`. A new unit started: the proxy pod first, then the unit pod, both waiting for no volume longer than a first build's do. |
| The retried build has the first build's work | Its verify counted two files and both checks exited 0: the clone had imported the first build's bundle from the first build's claim, and the stand-in added its own file on top. This is the real `spire-clone` import, which the cluster tests replace with a shell script. |
| Ticket to pull request | The retried build was parked, verified `PASSED`, published by a publisher pod, and delivered as pull request artyomsv/spire-test#163 with two commits and two files. The item went on to review. |
| The first build after the retry | Its row in the run worker ended (`finished`): the build that replaced it released it. |
| A Stop at the verify gate (ticket 164) | The item became `stopped`, `verify_stopped_by_operator`. The hold row of its run was sent within seconds, the run worker ended the build (`finished`), and the run shows `cancelled` with an end time. Its claim stays for the retention. |
| Leftovers | After each verify and each build the run namespace held no pod and no Secret; a parked or ended build is an anchor and a claim. |

## What the proof did not cover

- **A plan of several steps.** A plan is written by a model run, and the dev stack's model key is refused for Codex. A
  later step uses the mechanism the retry used (the clone mounts the previous run's claim); what differs is that a step
  whose checkpoint is gone fails `CHECKPOINT_MISSING`, which tests cover.
- **A land fix**, and its verify, on this arm.
- **Placement.** One node: the proxy pod's mount of the old claim could not choose a node.
- **A checkpoint that is gone, lost or being deleted,** a retry that starts from the base on this arm, and the release
  of a stopped build's claim after the retention: tests only.
- **A model.** The agent was a script.

## What stays on the operator's machine

Tickets 162 (with pull request artyomsv/spire-test#163 and its branch) and 164 of artyomsv/spire-test, the stopped
build's anchor and claim in `spire-runs`, the check commands above in the build setup of `spire-test` in the database
copy, and the two images. The dev orchestrator runs the step 6 image on the database copy (operator's choice,
2026-12-19).
