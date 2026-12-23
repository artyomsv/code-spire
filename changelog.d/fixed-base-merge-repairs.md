---
headline: A repair of a merge conflict no longer fails on protected files the base branch changed
refs: artyomsv/code-spire#694
---
- When a factory pull request conflicts with its base branch, the merge is now made before the agent starts.
  The agent only resolves the files that conflict, and the base's own changes to protected files arrive untouched.
  A repair for land works the same way, and merges the base branch as it is now.
- A repair that leaves conflict marks in a file is never pushed. The run names the files.
- A handed-over repair says why: it lists the protected files it changed, or says that the merge is not finished.
  What the fixer left is shown even when the build was refused.
- Recheck tries a failed conflict repair again on the same commit, within the limits of the item.
- Upgrading: update the run worker and its publisher image before the orchestrator.
