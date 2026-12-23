# Several factory runs at a time: acceptance record

One run worker runs several builds at once, on Docker and on Kubernetes, and the pods of one build may use different
nodes. This record holds the live proof of part 1 of artyomsv/code-spire#666 (artyomsv/code-spire#670; the decisions are
in ADR-050 and ADR-052, amended 2026-12-22).

The checks ran on 2026-12-22 and 2026-12-23. All times are UTC.

## What was the same in all four parts

- **The stack:** an own Compose project on the operator's machine (own database, own broker, own identity provider), made
  from `deploy/compose.ghcr.yml`. The dev stack beside it was not changed.
- **Images:** those that CI built from master `dee9ca7a` (`sha-dee9ca7`), the run worker and the publisher too. Nothing
  of the product was built or changed by hand.
- **The agent:** a stand-in, a script in the place of the Codex program. It calls no model, waits as long as the ticket
  says, and writes one file and one check script. The harness key was a fake one, so no model was paid. The stand-in
  reports two tokens, because a build that reports none stops at its gate with `run_usage_unknown` (seen in a first
  round, whose tickets were closed).
- **The checks:** one command, `sh TEST-p670-check.sh`. It counts the stand-in's files and can be told to wait or to fail.
- **The items:** tickets of artyomsv/spire-test whose titles start with `TEST`, a profile that lets every phase go on
  alone to a draft pull request, and preparation `composed`.
- **The reviews of step A:** the repository was set to review on the same harness, so the stand-in answered them too, with
  no findings. The test stack has no public address: the `opened` event was built from GitHub's own answer for the pull
  request, signed with the test stack's secret and sent to its gateway.

## A. Parallel builds

Docker, `SPIRE_RUN_BUILD_CONCURRENCY=3`. The worker logged `run slots of this worker: 2 for reviews (SPIRE_RUN_REVIEW_CONCURRENCY), 3 for factory runs (SPIRE_RUN_BUILD_CONCURRENCY)`.

| Check | What was seen |
|---|---|
| Three builds together | Tickets 191, 192, 193 and 194. The agents of the first three started at 22:07:07, 22:07:29 and 22:07:39. The fourth stayed `queued` with no container. The worker's log shows three `build-runs` threads at work. It names no run id for a build that goes well, so the three ids come from the database and the containers' labels. |
| A review beside a full house | Pull request artyomsv/spire-test#195 was opened at 22:07:48. Its review run started at 22:07:54, its agent at 22:08:15, and the review ended at 22:08:58. In that time three builds ran and one waited. |
| Cancel with full slots | The build of 191 was cancelled at 22:08:37 and ended `CANCELLED` at 22:08:40. The build that waited had its agent at 22:09:03. |
| Ticket to pull request | The other three passed their check and reached a draft pull request: artyomsv/spire-test#196, artyomsv/spire-test#197 and artyomsv/spire-test#198. |

The same on a local kind cluster (Kubernetes 1.37, Calico), with the run worker from the chart's templates,
`runWorker.buildConcurrency: 3` and the quota that the guide gives for three slots:

| Check | What was seen |
|---|---|
| The start | The self-check passed and the worker was ready. |
| Three builds together | Tickets 199, 200 and 201: three agents started at 22:17:11 and 22:17:12. Ticket 202 stayed `queued` with no object, and its agent started at 22:21:33. |
| Gates, checks and deliveries together | Three gate pods ran at once, then two checks beside the fourth build. The third check waited about 45 s for a slot. Two publisher pods ran beside them; they take no slot. |
| Ticket to pull request | All four: artyomsv/spire-test#203, artyomsv/spire-test#204, artyomsv/spire-test#205 and artyomsv/spire-test#206. No pod, Secret or claim was left in the run namespace. |

## B. A build whose pods change node

The home cluster (k3s v1.36.2, kube-router, Longhorn, 11 nodes), in two namespaces made for the test:
`spire-parallel-test` (a service account) and `spire-parallel-test-runs` (the chart's namespace objects, the default
quota). The run worker ran on the operator's machine as a container, as in M5-K8S-FACTORY-ACCEPTANCE.md, part 2: a
12-hour token of that service account (it could not read the pods or Secrets of `spired`), 3 slots,
`SPIRE_RUN_K8S_SELF_CHECK=skip` and `SPIRE_RUN_K8S_DISK_STORAGE_CLASS=longhorn`. Three watches (pods, events, pods as
JSON) wrote to files from before the first ticket to the end.

The scheduler moved two of three builds by itself. No throwaway worker image was needed.

| Item | Proxy and unit pod | Gate | Prepare | Checks | Publisher | Result |
|---|---|---|---|---|---|---|
| 219 | worker-04 | **worker-02** | worker-02 | worker-02 | worker-02 | artyomsv/spire-test#223 |
| 220 | worker-02 | worker-02 | worker-02 | worker-02 | worker-02 | artyomsv/spire-test#222 |
| 221, first build | worker-05 | **worker-02** | worker-02 | worker-02 | none | the check failed, as ordered |
| 221, Retry build | worker-02 | worker-02 | worker-02 | worker-02 | worker-02 | artyomsv/spire-test#224 |

| Check | What was seen |
|---|---|
| Three builds together | Three agents started between 23:17:32 and 23:17:35, on three nodes, inside the default quota (one build slot's quota; no review ran beside them). |
| One claim on two nodes | The claim of 219 was mounted by its unit pod on worker-04 and then by its gate, prepare and publisher pods on worker-02. The item reached its pull request. |
| `FailedAttachVolume` | Two events, one for each build that moved (23:20:05 and 23:20:08), both `Multi-Attach error ... Volume is already exclusively attached to one node`. The unit pod had ended and its volume was not yet detached. Both gates started without help, 16 and 17 s after their creation. |
| Retry build | The new proxy pod mounted the first build's claim and stood on worker-02, where that claim was last used. The new unit counted two files, passed and was delivered. |
| Pod starts | From creation to the first container: 2 to 3 s for a proxy pod with no disk, 11 s for one that reads an old claim, 11 to 13 s for a unit pod, 2 to 17 s for a gate, 14 s for a prepare pod, 1 to 11 s for a checks pod, 11 to 12 s for a publisher. The start timeout is 300 s. |
| After it | No pod, claim, Secret or volume was left. Both namespaces were deleted. |

All fifteen pods that came after a unit pod ran on one node, worker-02, although the units themselves were spread. The code gives only the
proxy pod a wish to stand apart, so gates, checks and publishers of many builds can meet on one node.

## C. A quota with room for two claims

The kind cluster of step A, 2 slots, and `persistentvolumeclaims` of the quota set to 2 by hand after the install.

| Check | What was seen |
|---|---|
| Two builds park | Tickets 207 and 208 were built and parked. Each kept one claim, so the quota was full. |
| The first check | Item 207 stopped at the verify gate as `verify_unverified`, with the reason `verify_could_not_run` and no check in the list. The gate does not say why. The worker's log does: `the verify disk of run ... could not be created: the API server answered 403 (Forbidden, quota_exceeded)`. Item 208 went the same way 10 s later. No pod or Secret was left. |
| A third build | Ticket 209: the run failed after 1 s with `RUNTIME_UNAVAILABLE` and the detail `could not create the unit ... 403 (Forbidden, quota_exceeded)`, and the item is `build / failed / phase_failed`. Nothing tried it again. |
| The quota put back | Retry build on 207 read the parked build's claim, passed its check and reached artyomsv/spire-test#210. Stop on 208 ended the item; its claim stayed for the retention, as designed. |

## D. A late check beside a retry

Docker, 2 slots, a check limit of 60 s.

**The case of the plan did not happen, and with one worker and one free slot it cannot.** Item 211 was built, and its check was sent at
22:41 while two builds of 23 minutes held both slots. At 22:57:59 the orchestrator gave up (`sent no result within its
limit; reported as could not run`), and Retry build was pressed at 22:58:07. At 23:01:54 a slot came free. The topic
has one partition, so the worker took the older record first: the late check, not the retry. The check had no
other user of its build beside it, so it was let in, made its volume, its prepare container and its check container,
and ended at 23:02:08. The orchestrator ignored its answer (`matches no open verify attempt; ignored`). The retry
started after it and reached artyomsv/spire-test#215. Nothing was damaged; the check's 14 s were wasted.

So the answer "could not run" to a check that comes after its build's retry is proven in CI only.

**The other meeting, a retry that finds the check still running, was tried too.** To save the wait, the creation time
of the check's row was set back by 30 minutes in the test's own database; everything else was the product.

| Time | What was seen |
|---|---|
| 23:07:28 | The check of item 216 starts; it is ordered to take 240 s. |
| 23:08:03 | The orchestrator gives up on it. The gate opens; the check still runs. |
| 23:08:06 | Retry build is pressed. The second slot is free and takes it. |
| 23:08:08 | The worker ends the check: its container dies and is removed with the prepare container, and its row is `finished` and cleaned. |
| 23:08:26 | The retry's agent starts, after the removal. The item reached artyomsv/spire-test#218. |

## Faults found

None stopped a build. artyomsv/code-spire#690 fixed all four on 2026-12-23. The fixes are tested in CI and not
live-proven; each entry says what changed.

1. **A warning every 2 seconds for each busy slot.** `BlockedThreadChecker` logs `Thread Thread[build-runs-1,5,main] has
   been blocked for ... ms, time limit is 60000 ms` with a full stack, about 5 KB, from the first minute of every build
   to its end. With three slots that was 784 lines and 4 MB in 16 minutes, and it hides the worker's own lines. A review slot
   does the same. A long wait is normal there. *Fixed:* a slot may be busy as long as its lane allows before the warning.
2. **A held build is "stopped" again every 5 minutes.** `OrphanWatchdog` logs `publication is held; stopped the abandoned
   processes and retained their workspace` for each kept build, on Docker with one `could not be killed` warning for
   each of its ended containers. It goes on as long as the build is kept. *Fixed:* a kept build with no running process
   is passed by in silence; one that still runs is stopped and named.
3. **The gate does not name a full quota.** `verify_could_not_run` is all that an operator sees, and a third build fails for good
   although room may come back a minute later (step C). *Fixed in part:* the gate says `runtime_quota_full` and the run page
   says what to do. Nothing is tried again by itself yet (artyomsv/code-spire#671).
4. **The packaged run worker could not use the Docker socket on Docker Desktop.** It runs as user 1001. It started, but
   it could read no unit image until the container was given group 0 (`group_add: ["0"]`). The guide does not say so.
   *Fixed:* `deploy/README.md` says how to find the socket's group and how to add it.

## What the proof did not cover

- **A check that comes after its build's retry** (step D), and a retry that mounts a checkpoint last used on another node.
- **A model.** Each agent was a script, so the load of three real agents on a host or a node was not measured.
- **A worker that stops or restarts under several builds.** No worker was stopped while a build ran.
- **More than three slots,** three builds beside two reviews on a cluster, and several deliveries at the smallest quota.
- **A plan of several steps, a land fix,** and the retention's release of a claim after 7 days.
- **The self-check and the worker's Role as a pod on the home cluster,** and DOKS with more than one slot.

## What stays

Nothing on the home cluster. The tickets (186 to 189, 191 to 194, 199 to 202, 207 to 209, 211 to 213, 216 and 219 to 221) and the
pull requests of artyomsv/spire-test are closed, and their branches and the test's label are deleted. The test's
stack, kind cluster, images and units are removed. The dev stack listens to the same test repository, so its work item
list holds 22 rows for these tickets, none of which it built.
