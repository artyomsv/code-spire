---
headline: A Java build on Docker no longer runs out of threads
refs: artyomsv/code-spire#634
---
- On Docker an agent and a check command may now have 4096 processes and threads, before 512. Gradle with its tests needed more and
  failed with "unable to create native thread". The other containers of a run keep 512. Kubernetes is not changed: there the cluster sets the limit.
