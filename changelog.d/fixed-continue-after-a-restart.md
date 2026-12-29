---
headline: Continue gives a new review also after a restart
refs: artyomsv/code-spire#783
---
- When reviews start after the checks, **Continue** no longer reuses the finished review of the same commit if the orchestrator stops at that moment and GitHub reports the commit first.
- Wait for the end of a review that still runs before you use **Continue** on the same commit. If the orchestrator stops at that moment, the result of the older review can still be taken for the new one.
