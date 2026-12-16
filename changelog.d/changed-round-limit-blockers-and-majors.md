---
headline: At the round limit the reviewer posts new Blockers and Majors and holds nothing
refs: artyomsv/code-spire#569
---
- From the round limit a new Blocker is posted anywhere, and a new Major on a line changed since the last review.
  Other new findings are counted in the summary and no longer listed.
- Posted findings block at the repository's "Block approval at" level. The limit no longer holds a review as a
  Comment, raises no attention item, and no longer keeps a factory land waiting.
- Upgrade: roll the review worker before the orchestrator. Migration V144 clears the old hold columns.
