---
headline: The Deliver step shows the state of the pull request and what was pushed to it
---
- The Deliver step of a work item shows whether its pull request on GitHub was a draft, ready for review, merged or closed at the last read. Before, it kept the draft state of the first delivery.
- It also shows the branches, the size, the checks and whether the pull request conflicts with its base. Spire reads a GitHub pull request about every 2 minutes while the item delivers it, waits for its review or lands it, and the page says when it was read.
- Below it is a list of the pushes that Spire recorded in this attempt: the build, the repairs after a review and the land fixes, with the commit and how it ended. A /fix is not in it.
