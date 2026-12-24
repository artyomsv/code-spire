---
headline: Docker agents and checks get a higher limit of threads, so a Java build fits
refs: artyomsv/code-spire#634
---
- On Docker an agent and a check command may now have 4096 processes and threads, before 512. Gradle with the tests of this repository
  needed 555 and failed with "unable to create native thread". `SPIRE_RUN_AGENT_MAX_TASKS` changes the number: lower it on a small host.
- The clone, prepare and publisher containers keep 512, and the proxies keep 64. On Kubernetes the cluster sets the limit.
