---
headline: The Deliver step shows the state of the pull request and what was pushed to it
---
- The Deliver step of a work item shows the last known state of its pull request on GitHub: a draft, ready for review, merged or closed. A merge or a close that the item recorded counts more than an older read. Before, it kept the draft state of the first delivery.
- It also shows the branches and the size when they are known and, while the pull request is open, the checks and a conflict with its base. By default, Spire reads the pull requests of up to 20 items every 2 minutes, while they are delivered, reviewed or landed. The page says when it read this one.
- Below it is a list of the pushes that Spire recorded in this attempt: the build, the repairs after a review and the land fixes, with the commit and, when it is known, how it ended. A /fix is not in it.
