---
headline: Give each check of a build its own tools, such as a JDK, Maven or Node
---
- **Repositories → Factory → How it builds** has one line for each check, in the order in which they run. Each check can have its own
  tools, and then runs in an image with only those. A check without tools runs in the agent image, as before, so nothing changes until
  you pick one.
- You can pick JDK 17.0.21.1, 21.0.13.1 and 25.0.5.1 (Temurin), GraalVM Community 21.0.2, Maven 3.9.16, Gradle 8.14.9 and 9.9.4, the
  Kotlin compiler 2.5.0, Node 22.24.0 and 24.24.0, Yarn 4.19.0 and pnpm 12.31.0. The form warns about known security faults in GraalVM
  and in the npm of both Node versions. You can still pick them.
- **Update the orchestrator and every run worker before somebody picks a tool.** An old orchestrator sends such a check to the agent
  image. With only old run workers the check does not run, and the build is not verified.
- On Kubernetes a build setup with tools cannot be saved until a registry is selected under **Settings → Image registries**. On Docker
  you can do without one. The run worker must be able to reach `ghcr.io`, where the tools are.
- **Approve waiting plans before you save a build setup.** A specification or plan that the factory wrote before the save starts no build
  after it: readmit that item. A ticket that is already prepared keeps what it has.
- The plan decision lists the checks above its buttons, and the Verify step shows a result for each one, also for those that a failure
  stopped. The circle of a step is amber while it waits for a person, and red when a check failed.
