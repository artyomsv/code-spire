---
headline: Raise the limits of a work item that stopped at one
refs: artyomsv/code-spire#755
---
- When a work item stopped at a limit of its profile and no decision is open, an admin can choose **Raise limits** on its page and enter a note. The item takes the current limits of its profile and the ceiling, or gets more builds for itself only, or both. It then goes on from the same phase. At review the pull request is read again, and at land you approve again.
- The branch, the pull request and the finished plan steps stay. Modes, gates and protected paths do not change. Earlier, a higher limit in the profile did not help an item that was already admitted.
- More builds for one item may go over the profile and the ceiling. The history of the item shows who raised the limits, the note, and the old and the new numbers.
- A finished build of an item that stopped because a limit was used up now waits for the approval lifetime of the profile. Only then does the time begin after which its disk is freed (7 days by default). Before, that time began at the stop.
- Update every orchestrator before you raise limits for the first time: an older one loses the extra builds. See docs/HISTORY.md, "Upgrading from v0.6.0".
