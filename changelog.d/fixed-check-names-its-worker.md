---
headline: Two run workers no longer end each other's checks
refs: artyomsv/code-spire#677
---
- Each run worker that takes builds ended every check that it did not run itself, and its clean-up could stop a build that another run worker was checking or delivering.
  A check now names its run worker, and only that one, or one that finds it dead, ends the check.
- A second run worker still adds no speed, and two of them were not tried in a live installation.
- With one run worker too, the clean-up no longer stops a check or a delivery that begins at the same moment.
- When a run worker crashes, its check can be recovered ten minutes (the default) after its last sign of life, no longer after 5 seconds. The next free recovery pass
  then removes its resources and reports "could not run". The check keeps its build slot until then. After a normal stop it takes seconds.
- Before the update, let running builds and checks end, then stop the old run worker. Builds that wait for a decision may stay. The upgrade notes have the steps.
