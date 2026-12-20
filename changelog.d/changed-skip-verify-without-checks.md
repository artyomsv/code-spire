---
headline: With no check commands and verify on auto, a work item no longer stops
refs: artyomsv/code-spire#615
---
- A repository with no check commands used to stop after every build and wait for a person. When the
  profile sets verify to `auto`, the item now goes on by itself: the next plan step builds, or the
  pull request opens. The build stays "not checked", and the history and the pull request say so.
- With verify on `approve` a person is still asked. A failed check, a missing tool or a time limit
  still stops in every mode.
- A decision that is already open stays open: answer it once with **Accept unverified**.
