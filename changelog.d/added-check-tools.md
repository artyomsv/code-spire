---
headline: Write each check of a build on its own line, ready for tools of its own
---
- **Repositories → Factory → How it builds** now has one line for each check. You can add, move and remove a check, and you see the
  order in which they run.
- The form can give each check its own tools, such as a JDK or Node. This release has no published tools, so it offers none: every
  check runs in the agent image, as before, and you do not have to change anything.
- The plan decision lists the checks that run after each plan step, above the buttons. The Verify step shows a result for each check, also for the
  checks that a failure stopped.
- The circle of a step is amber while the step waits for a person, and red when a check failed.
