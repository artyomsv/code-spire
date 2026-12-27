# A run whose first node is full: acceptance record

The live proof of artyomsv/code-spire#763: on Kubernetes a run moves to another node when the node of its proxy pod has no room for its unit pod. How it works is in RUN-TOPOLOGY.md §6B.3, "A full node".

It ran two times on 2026-12-27 on the operator's machine. All times are UTC.

- **Cluster:** kind with three nodes (a control plane with its taint and two workers), Calico, local-path disks that wait for the first pod.
- **Set-up:** the chart with one run worker and three build slots, a stand-in agent, no model. A filler pod left 170m CPU on a node: enough for the proxy pod (100m), and not for the unit pod (300m).
- **First run,** 00:33 to 01:11, commit `0722faaad`. **Second run,** 01:16 to 01:33, commit `09ee8b9c7`, after the repairs of the review. After that commit the second review found four faults. Their repairs came after both live runs, and no live run has them (below).

| Case | Run | Result | What was seen |
|---|---|---|---|
| No node is full | 2 | Passed | 38 s from the first pod to the agent (40 s in the first run). No move. |
| The first node is full: a build moves | 1 and 2 | Passed | Refused, moved after about 62 s, and the agent ran 35 to 39 s after the move on the other node. The build went on to its pull request, and nothing of the unit was left. |
| The same with a web pod | 2 | Passed | All three pods moved. Through the new web proxy the host of the list answered, and another host was refused. |
| The proxy pod fits and the web pod does not | 2 | Passed | The web pod was refused and the unit moved before a unit pod was made. |
| All nodes full, then one gets room | 1 and 2 | Passed | Two moves, then back to any node after about 20 s. The agent ran 24 and 27 s after its node got room. |
| All nodes full to the end | 1 | Passed | With start and init timeouts of 60 s the run failed after 3 minutes, not later than without moves: `RUNTIME_UNAVAILABLE`, "no node with room was found", with the scheduler's words. |
| A stop during a move | 1 and 2 | Passed | Four moments, two of them inside the removal. All was gone in 0.7 to 2.8 s, no new pod was made, and it stayed so 8 s later. |
| The disk of a new build | 1 and 2 | Passed | The claim had no node through the refusal and the move. Then it got its disk on the new node. |
| Retry build, with its checkpoint on the full node | 1 | Passed | No other node can take the proxy pod, so the pods went back and waited. The agent ran 25 s after the room came, and it read the checkpoint. |

## Good to know

- **Pods that went back stay on their node.** In the first run another node got room for 48 s, and the unit did not take it.
- **A unit that cannot move loses some seconds.** In the retry no unit pod stood in the scheduler's line for 35 s.
- **A run that is stopped in a move** says "the agent reported RUNTIME_UNAVAILABLE", although no agent ran. The worker's log can still say "made again on another node" there, because it writes the line before it looks for the stop.

## What the proof did not cover

- The repairs of the second review: a web pod without room while the proxies still start, the time that is kept for the way back, the way to the node of the disk, and the start of the first proxies' time. A mock API server and unit tests cover them.
- The words of the log: a move no longer has its number ("move 1 of 2") in the line.
- The unit pod made again alone, when its disk gets a node during the removal. No run came into that path; a mock API server tests it.
- Network storage, a cluster that adds nodes by itself, and a third worker node with room after two full ones.
- The 11 minutes of the default limit: the case above used shorter timeouts.
- A review, a specification, a plan and a `/fix`. They start with the same code.
- The home cluster, `spired.dev` and DOKS.
