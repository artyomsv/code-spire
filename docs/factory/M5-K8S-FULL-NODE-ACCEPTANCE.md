# A run whose first node is full: acceptance record

The live proof of artyomsv/code-spire#763: on Kubernetes a run moves to another node when the node of its proxy pod has no room for its unit pod. How it works is in RUN-TOPOLOGY.md §6B.3, "A full node".

It ran four times on 2026-12-27 on the operator's machine. All times are UTC.

- **Cluster:** kind with three nodes (a control plane with its taint and two workers), Calico, local-path disks that wait for the first pod.
- **Set-up:** the chart with one run worker and three build slots, a stand-in agent, no model. A filler pod left 170m CPU on a node: enough for the proxy pod (100m), and not for the unit pod (300m).
- **First run,** 00:33 to 01:11, commit `0722faaad`. **Second run,** 01:16 to 01:33, commit `09ee8b9c7`, after the repairs of the first review. **Third run,** 02:44 to 02:59, commit `7a478a748`, after the repairs of the second review. **Fourth run,** 04:36 to 05:03, commit `7e62d5caa`, after the repairs of the third review. After that commit only tests, documents and updates of libraries from master changed.

| Case | Run | Result | What was seen |
|---|---|---|---|
| No node is full | all | Passed | 38 to 41 s from the first pod to the agent. No move. |
| The first node is full: a build moves | all | Passed | Refused, moved after about 62 s, and the agent ran 35 to 47 s after the move on the other node. The build went on to its pull request, and nothing of the unit was left. |
| The same with a web pod | 2 | Passed | All three pods moved. Through the new web proxy the host of the list answered, and another host was refused. |
| The proxy pod fits and the web pod does not | 2 to 4 | Passed | The web pod was refused and the unit moved before a unit pod was made. Since the third run its 60 seconds count while the proxies still start. |
| The disk is on another node than the proxy pod | 3 and 4 | Passed | The node was written on the claim by hand while the new proxy pod started. The unit pod was refused, the pods were made again on the node of the disk, and the agent ran 35 s later. |
| The disk loses its node while the proxy pod waits there | 4 | Passed | The name was taken off the claim by hand, with the cluster's disk maker stopped for that time. The next pair was free 17 s later, and the agent ran 40 s after that. |
| After the way back the other node gets room | 4 | Passed | One of two moves was used. The pair left its full node for the free one 57 s after the room came, and the agent ran there 38 s later. |
| All nodes full, then one gets room | all | Passed | Two moves, then back to any node after about 20 s: 3 new pairs, and 8 is the limit. The agent ran 24 to 30 s after its node got room. |
| All nodes full to the end | 1 | Passed | With start and init timeouts of 60 s the run failed after 3 minutes, not later than without moves: `RUNTIME_UNAVAILABLE`, "no node with room was found", with the scheduler's words. |
| A stop during a move | all | Passed | Six moments, four of them inside the removal. All was gone in 0.7 to 3.7 s, no new pod was made, and it stayed so 8 s later. |
| The disk of a new build | 1 and 2 | Passed | The claim had no node through the refusal and the move. Then it got its disk on the new node. |
| Retry build, with its checkpoint on the full node | 1 | Passed | No other node can take the proxy pod, so the pods went back and waited. The agent ran 25 s after the room came, and it read the checkpoint. |

## Good to know

- **Pods that went back stay on their node when both moves are used.** A pair with a move left tries once more. In the first run another node got room for 48 s, and the unit did not take it.
- **A unit that cannot move loses some seconds.** In the retry no unit pod stood in the scheduler's line for 35 s. This gap can come two times, because the unit tries once more after the first way back.
- **A run that is stopped in a move** says "the agent reported RUNTIME_UNAVAILABLE", although no agent ran. The worker's log can still say "made again on another node" there, because it writes the line before it looks for the stop.

## What the proof did not cover

- A removal that uses up the time, the limit of 8 new pairs, and a pair that follows its disk two times. A table test over all states and a mock API server cover them.
- That a scheduler makes such a late choice for the disk by itself, or that a storage takes it back: in the cases above a person did it.
- The disk's node is full too, and the way to that node after both moves. A mock API server tests them.
- A missing proxy image across moves, and the last 80 seconds of the time limit. Unit tests and a mock API server cover them.
- The unit pod made again alone, when its disk gets a node during the removal. No run came into that path; a mock API server tests it.
- Network storage, a cluster that adds nodes by itself, and a third worker node with room after two full ones.
- The 11 minutes of the default limit: the case above used shorter timeouts.
- A review, a specification, a plan and a `/fix`. They start with the same code.
- The home cluster, `spired.dev` and DOKS.
