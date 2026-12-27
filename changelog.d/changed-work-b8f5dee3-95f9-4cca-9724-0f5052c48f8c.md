---
headline: Resume an interrupted work item without repeating its completed steps
refs: artyomsv/code-spire#657
---
- On a suspended item, an administrator opens **Recheck and resume** and chooses **Continue**, **Go back to the plan decision** or
  **Start over**. The dialog shows the pull request, the branch heads, the builds that are left, and why a choice is not available.
- Continue during a build, before a pull request exists, repeats the interrupted step. It needs a base branch that has not moved, the
  starting point of the step, and enough builds for the rest of the plan.
- Continue at review asks for a fresh review of the commit in the dialog and uses no build. Do not push before that review starts.
- Continue of an interrupted review fix or land fix uses one repair and works on the same pull request.
- Continue at land (GitHub only) asks for a new approval and uses no build. A new commit needs a fresh review first. A skipped check
  counts as passed there, so look at the checks before you approve.
- The two restarts need a specification and a plan that the factory wrote. At review or land they close the old pull request once and
  keep its branch. When it is not sure that the close worked, look at that pull request, close it by hand if it is open, and
  confirm the same choice again.
- An item that was suspended while its checks or its delivery ran cannot be resumed yet. Use **Stop work item**.
- This was not tried live. The known open points are in artyomsv/code-spire#774.
- Stop every old orchestrator before the update, and reload the dashboard after it. See docs/HISTORY.md, "Upgrading from v0.7.0".
