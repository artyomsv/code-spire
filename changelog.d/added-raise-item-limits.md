---
headline: Raise the limits of a work item that stopped at one
refs: artyomsv/code-spire#755
---
- When a work item used up a limit, an admin can choose **Raise limits** on its page. The item takes the current limits of its profile and the ceiling, or gets more builds for itself only, or both. It then goes on where it stopped.
- The branch, the pull request and the finished plan steps stay. Modes, gates and protected paths do not change. Earlier, a higher limit in the profile did not help an item that was already admitted.
- More builds for one item may go over the profile and the ceiling. The history of the item shows who raised the limits, the note, and the old and the new numbers.
- A finished build of an item that stopped at a limit now keeps its disk for the approval lifetime of the profile. Before, it was ended at the stop.
- Update every orchestrator before you raise limits for the first time: an older one loses the extra builds. See docs/HISTORY.md, "Upgrading from v0.6.0".
