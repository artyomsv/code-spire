---
headline: A build can run in an agent image with a JDK, so Java is compiled and tested
refs: artyomsv/code-spire#634
---
- The new image `spire-agent-codex-java25` is the Codex agent with JDK 25. Gradle and Maven come from the repository's own wrapper.
- Repositories → Factory → How it builds has a new choice, Agent image. The agent and the check commands of every build of a ticket that is
  prepared after that run in that image, and so does a `/fix`. The approval of a plan shows it and covers it. With no choice nothing changes.
- The deployment lists the names: `SPIRE_FACTORY_TOOLCHAIN_IMAGES` on Docker (none by default), `factory.toolchainImages` in the chart
  (the Java image by default when the chart deploys the run worker).
- The memory and the CPUs of an agent and of a check command can be set: `SPIRE_RUN_AGENT_MEMORY_MIB` and `SPIRE_RUN_AGENT_CPU_MILLIS`, or
  `runWorker.runs.limits` in the chart. The chart refuses a quota that is too small for them.
- An agent that goes through the run's own proxy now also gives it to programs on a JVM, so `./gradlew` can download what the repository's list
  of hosts allows.
- The hosts to open, the memory a Java build needs and the cost are in deploy/README.md, "Builds that compile Java".
- Upgrading on Kubernetes: if your cluster uses a registry of its own, copy the new image there or set `factory.toolchainImages.codex.java25` to `null`.
  Choose no agent image until the orchestrator is updated. Before you go back to an older one, let the tickets prepared with an agent image end.
  See docs/HISTORY.md, "Upgrading from v0.5.0".
