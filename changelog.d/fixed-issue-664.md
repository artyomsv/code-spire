---
headline: The factory repairs a pull request that conflicts with its base while its review waits
refs: artyomsv/code-spire#664
---
- A pull request that conflicts with its base branch could wait for checks that never started. With Review on auto, in a
  repository whose reviews wait for checks, the factory can now merge the base branch and resolve the conflict. The same
  run also repairs the failed checks whose error it found.
- An item whose review still waits for checks is picked up without a Recheck. Recheck one that was handed over.
- When the repair run fails, or a limit keeps it from starting, the reason names the conflict.
- With another Review mode, and on a pull request the factory did not make, the wait now says that the pull request
  conflicts, once GitHub has reported it.
- A conflicting pull request with no checks at all can wait about 5 minutes longer for its review.
- Upgrading: roll the orchestrator (migration V158).
