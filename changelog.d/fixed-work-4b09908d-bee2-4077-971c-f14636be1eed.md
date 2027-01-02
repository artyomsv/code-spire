---
headline: Clearer tool approval wording, accurate Docker check durations and duplicate registry guidance
refs: artyomsv/code-spire#854
---
- For factory-written plans, the decision box and dialog explain that the app version running when
  approval is registered determines the tool versions. Prepared tickets keep their exact tools across app updates.
- When image preparation leaves too little time to start checks, the run worker logs the cause of the
  timeout, the run ID and the seconds spent preparing images.
- Docker check durations now measure container start through exit or timeout. Image pulls and container
  creation still count toward the shared verify limit.
- When image builders are busy, waiting checks share the queue’s worker count. The queue still checks
  again before reporting that no worker can make the images.
- If two saved registries have the same address and path, the edit form explains that you can delete
  the other row and try again. A refused edit leaves both rows unchanged.
