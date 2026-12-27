---
headline: A run on Kubernetes starts on another node when its first node is full
refs: artyomsv/code-spire#763
---
- A run has a small proxy pod and a larger pod for the agent, and both must be on one node. When the first node had room for the small one only, the run waited about 11 minutes and failed. Now its pods are made again on another node after one minute without room, at most two times. After that they may go to every node again, and they wait there.
- When no node has room, the run waits as long as before. The message then starts with "no node with room was found" and has the words of the scheduler.
- There is no new setting, and the run worker needs no new right in the cluster.
