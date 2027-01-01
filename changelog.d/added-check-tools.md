---
headline: Give each check of a build its own tools, such as a JDK, Maven or Node
---
- **Repositories → Factory → How it builds** now has one line for each check. You can add, move and remove a check, and you see the
  order in which they run. Each check can have its own tools. It then runs in an image with only those tools.
- You can pick JDK 17.0.21.1, 21.0.13.1 and 25.0.5.1 (Temurin), GraalVM Community 21.0.2, Maven 3.9.16, Gradle 8.14.9 and 9.9.4, the
  Kotlin compiler 2.5.0, Node 22.24.0 and 24.24.0, Yarn 4.19.0 and pnpm 12.31.0. The form warns about GraalVM: it has no security fixes
  since January 2024.
- Nothing changes until you pick a tool. A check without tools runs in the agent image, as before. A ticket that is already prepared
  keeps what it has.
- On Kubernetes, first select a registry under **Settings → Image registries**. On Docker you can do without one. The run worker takes
  the tools from `ghcr.io`, so it must be able to reach it.
- **Update the orchestrator and every run worker before somebody picks a tool.** An old orchestrator does not know the tools and sends
  such a check to the agent image. An old run worker never runs such a check: with old ones only, the build is not verified.
- The plan decision lists the checks that run after each plan step, above the buttons. The Verify step shows a result for each check, also for the
  checks that a failure stopped.
- The circle of a step is amber while the step waits for a person, and red when a check failed.
