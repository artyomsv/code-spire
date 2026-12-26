# Several run workers side by side: acceptance record

Two run workers share the factory work of one deployment on Kubernetes, and when one stops or dies the other one goes on. This record holds
the live proof of artyomsv/code-spire#679, part 4 of artyomsv/code-spire#666 (ADR-050, amended 2026-12-24 and 2026-12-25).

The checks ran on 2026-12-25, 19:14 to about 20:53 UTC, on the operator's machine. All times are UTC. **No work was done twice.** Three builds were lost, each
because its worker was killed. One delivery stopped its item although its push had landed, which was known before. The run found one thing that the guide said wrong: a person cannot
always resume the item of a lost build (fault 1).

- **Code:** commit `6ca52e9d2`. **The repairs of the review came after it and did not run live:** `35afb258f`, `7f99decda`, `304d1db20`, `7242221a6`, `137866de2`, `1fe53879d` and the commits after it. They change the last step before a publisher, the
  way back of a takeover that a stop ends, the end of `spire-drain`, one log line, the quota without a drain, and what a stop does when the database fails. Tests cover them.
- **Cluster:** a local kind cluster with 3 nodes (one control plane, two workers), Calico, and disks that are tied to their node. The chart had its own namespaces.
- **The chart:** 1 review slot and 2 build slots for each run worker, the drain on, and the quota that the guide asks for: 27 pods for one run worker, 47 for two. Finished builds stayed on disk.
- **The agent:** a stand-in. No model was called. The items were paid with an API key.
- **The work:** tickets of artyomsv/spire-test. In the text below a number alone is a ticket or a pull request there.

| Check | Result | What was seen |
|---|---|---|
| The render | Passed | The old quota is refused, also with one run worker. The default quota with 2 or 3 run workers is refused, with each key and its least value. 13 run workers are refused. |
| The upgrade from v0.6.0 in two deploys, with nothing running | Passed | First deploy, one run worker: ready after 43 s, V183 ran, the topics went from 1 to 12 partitions. Second deploy, `replicas: 2`: the first pod stayed, the second was ready after 32 s on the other node, and each one read 6 partitions. A build that v0.6.0 had left at its gate was checked and delivered. |
| 7 tickets at one time, 4 slots | Passed | Each run worker got 2, and 3 waited. The page showed "4 of 4 build slots in use, 3 waiting" and the places. A free slot went to the worker that had it. One build was checked by the other worker than its builder. All 7 were delivered, one after a check that failed as ordered and Retry build. |
| SIGKILL of a run worker with two builds at work | Passed, with fault 1 | The container was ready again after 41 s, as a new worker. The two lost builds were reported 10 min 1 s after the kill (`SALVAGE_FAILED`). Until then they held their 2 slots, and two builds waited. The builds of the other worker went on. A finished build of the killed worker was checked by the new one and delivered by the other one. |
| SIGKILL of a run worker while its publisher pod runs | As documented | The push landed. The item stopped 5 min 4 s after the permit with `publication_permit_expired`, with no pull request. 9 min 52 s after the kill the other worker took the publication over and recorded the push. There was one publisher pod and one commit. |
| A run worker drained by hand beside a living one | Passed | `spire-drain` ended with 0 after about 3 s, and the other one read all 12 partitions. The next check and delivery went to that one, with no wait. |
| A permit while both run workers are drained | Passed | Both waited 4 s and gave the permit back. The orchestrator sent another about every 70 s. After a deploy the first new worker got the fourth permit and delivered, with one push and no click. |
| `helm upgrade` with 4 builds at work and one that waits | Passed | The new workers took the waiting build and a check about 4 minutes before the old builds ended. The old pods ended by themselves after 4 min 2 s and 4 min 40 s. Both also delivered for others in that time. Nothing failed, and one run worker stood on each node after it. |
| `kubectl delete pod --force` with a build at work | Passed, with fault 1 | A check was sent to the dead worker 8 s after the delete. The next owner of the partition ran it once, 36 s later. The lost build was reported after 9 min 55 s. |
| `kubectl drain` of both worker nodes, 2 s apart | Passed | The first run worker was evicted at once. The second eviction was refused for 1 min 45 s, also while no node had room for a new pod. It came 5 s after the replacement of the first was ready, while that one still finished its two builds. Both builds were delivered. The drain was limited to the pods of the run worker. |
| Back to one run worker with 3 builds at work | Passed | Kubernetes chose the pod to end. It finished its build and was gone after 2 min 53 s. The smaller quota, deployed after that, replaced no pod. All 3 were delivered. |

**The whole run:** 63 runs and checks, each listed by exactly one worker, and never more than 2 in one worker. 31 publisher pods made 31 pushes, none twice. 30 of them have a pull request. The one without is the killed
delivery. Failed: the three builds of killed workers, and two at the start, because the worker of v0.6.0 did not trust the test's registry.

## Faults found

1. **The item of a lost build cannot go on when an API key pays.** The guide said that a person resumes it. Two items were readmitted, and both stopped at once at `run_usage_unknown`. A second try gave the same.
   Nobody knows what the lost build spent, and the item keeps that mark. No action takes it away. The rule is older than this change; for a subscription seat it was repaired before
   (M4-VERIFY-ACCEPTANCE.md, fault 2). *The guide now says what to do:* a new ticket. The behaviour is the same. A new ticket was not tried.
2. **Each normal delivery logged a warning,** `publication permit was not claimed; ...`, in the worker that came second: 31 lines. It is no fault. *Repaired after this run* in `35afb258f`, and
   not run live: the warning stays for a permit that nobody uses.
3. **No log line names a takeover.** The log does not say that a worker ended the run of a dead one, or that it took a publication over. The run and the database show it. *Not repaired.*
4. **A stop logs a warning** that `run-control-in has been nacked`, because the worker is being shut down: 5 lines, at 5 of 7 stops with a drain. No work was lost by it. *Not repaired.*

**Seen on the way:**
- After `spire-drain` ended with 0, the drained worker writes one health line (DOWN) every 10 s.
- After the node drain both run workers were on one node, because the other one was closed at that moment. The spread is a wish.
- One `helm upgrade` took 57 s and the others 2 to 4 s. The machine was busy, and nobody looked for the cause.

## What the proof did not cover

- **The repairs after `6ca52e9d2`** (above).
- **A model and a subscription seat.** So the resume of a lost build that a seat paid was not tried either.
- **Reviews, specifications and plans, `/fix`, a seat sign-in, a plan of several steps and a land fix** with two run workers.
- **More than two run workers.** Three were only rendered, and three on two nodes were not tried.
- **Disks that can move between nodes,** and builds in an S3 store, with two run workers. Here all pods of one item stayed on one node.
- **An upgrade from v0.6.0 while work runs, an upgrade from v0.6.1, the way back to either,** and `runWorker.drainSeconds: 0`.
- **A frozen worker, a network split, a restart of the broker,** and a broker with access rules.
- **A kill while a worker has a check,** and a permit that is lost at the moment of a stop. In the kill during a delivery it was not seen if the push landed before or after the kill.
- **A build that is sent to a worker that has just died.** One check was, and it ran 36 s later.
- **Two run workers on Docker.**

## What stays

The test's 36 tickets and 30 pull requests are closed and its 31 branches are deleted. Its two namespaces are still on the local cluster with their database, and its services are scaled to 0.
