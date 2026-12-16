---
headline: The last of the round limit's hold is removed
---
- Since v0.2.18 the round limit posts Blockers and Majors and holds nothing. For one release the orchestrator still held
  a post from an older review worker as a Comment and kept a factory land waiting on it. That guard is now removed, and
  a migration drops the two columns the hold used.
- Upgrade from before v0.2.18: roll the review worker before the orchestrator, and stop every orchestrator from before
  v0.2.18 before the new one starts. The migration drops a column such an orchestrator reads.
