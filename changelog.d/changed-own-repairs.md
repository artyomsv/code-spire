---
headline: Each work item has 15 repairs of its own, separate from the builds of its plan
refs: artyomsv/code-spire#767
---
- A repair of a pull request, after a review or at land, no longer uses the builds of the plan. A long plan leaves the same number of repairs as a short one.
- "Maximum runs per item" in a profile is now "Maximum builds of the plan", and it counts only these. So an item can start more builds than before. 0 still stops every build, and time, cost and calls still limit both together.
- When an item has used its repairs, an admin can give more to this item only, with Raise limits.
- The page of the item shows how many repairs are used and how many are allowed.
- An item that is under way at the update keeps the builds it used and gets 15 repairs in addition. An item that already stopped at a limit does not go on by itself: choose Raise limits, or Recheck or Retry land where its page offers it.
- Stop every old orchestrator before the update. See docs/HISTORY.md, "Upgrading from v0.6.1".
