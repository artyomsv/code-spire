---
headline: The limit of threads for Docker agents and checks can be raised, so a Java build fits
refs: artyomsv/code-spire#634
---
- `SPIRE_RUN_AGENT_MAX_TASKS` sets how many processes and threads an agent and a check command may have on Docker. It stays 512 when you do not
  set it. Set it to 4096 for Java builds: Gradle with the tests of this repository needed 555 and failed with "unable to create native thread".
- The clone, prepare and publisher containers keep 512, and the proxies keep 64. On Kubernetes the cluster sets the limit.
