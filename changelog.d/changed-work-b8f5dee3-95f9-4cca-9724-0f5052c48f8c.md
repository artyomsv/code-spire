---
headline: Resume an interrupted build or request fresh review without repeating completed steps
---
- Compare continuing, returning to plan approval and starting over in Recheck and resume.
  See the affected pull request, branch heads, remaining build runs and reasons a choice is unavailable.
  Choose Continue at review and enter a note to request a fresh review on the current head.
  The generation, completed steps and pull request stay in place. Review and land decisions
  remain available even when no build runs remain.
- Before publication, check the step, starting commit and minimum remaining builds. Continue retries
  the interrupted step if its starting point is still available and the remaining runs cover the plan.
- Continue an interrupted review or land fix on the same pull request for one build run.
  The retry keeps the repair targets and starts at the current branch tip. Both restarts stay
  unavailable while the fix holds the pull request. Once the fix reaches review on that
  pull request, Continue requests fresh review without spending another build. Review and
  repair can continue on forges without automatic landing support.
- Continue at land asks for a new approval on the current commit without spending a build or merging.
  A changed head needs fresh review and passing forge checks before approval. If the factory
  hands land back to you, Retry land can reopen the decision under automatic policy too.
- Before publication, confirm a return to plan approval to rebuild from step one on the configured
  base. The new generation keeps the approved texts and cumulative usage and drops old checkpoints.
- Choose Start over during an unpublished build to discard the old drafts and approvals and write
  a new specification and plan from the current ticket. Drafting costs no build runs. The new plan
  must fit the remaining runs.
- At suspended review or land, confirm either restart to close the verified old pull request
  once. Its branch and human commits stay intact. A successful rebuild delivers a new pull
  request. If closure is uncertain, verify the original request and refresh the preview to
  finish the reserved restart. The factory never sends a second close.
