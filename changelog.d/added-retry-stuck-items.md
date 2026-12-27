---
headline: A stuck work item tries again by itself, once, when its cause changed
refs: artyomsv/code-spire#754
---
- On GitHub, a work item that waits after a failed repair can now start one new repair by itself when its pull request has a new conflict with the base branch. When the review of the commit passes later, or nothing blocks the merge any more after a failed repair at land, it asks for the land approval without a build.
- At most one such repair starts for one commit, inside the limits of the item. What a person cancelled, stopped or rejected is never restarted, and a merge still needs your approval.
- Recheck now repairs a conflict that appeared after a repair of failed checks. Before, it said that the conflict was already tried.
- The page of the item says what it waits for, what was tried, and when a person must decide.
- Retry land no longer asks for an approval when the pull request is closed or merged.
- After the update, items that already wait may start a repair within minutes. Stop every old orchestrator first. See docs/HISTORY.md, "Upgrading from v0.6.1".
