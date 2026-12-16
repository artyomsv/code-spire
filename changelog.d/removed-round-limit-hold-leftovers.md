---
headline: The last of the round limit's hold is removed
---
- Since v0.2.18 the round limit posts Blockers and Majors and holds nothing. For one release the orchestrator still held
  a post from an older review worker as a Comment and kept a factory land waiting on it. That guard is now removed, and
  a migration drops the two columns the hold used.
- Upgrade: stop every running orchestrator before the new one starts (no rolling update this time). The migration
  drops a column that every orchestrator up to v0.2.18 reads. From before v0.2.18, also roll the review worker first.
