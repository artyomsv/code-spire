---
headline: A person's commit is merged only after a check succeeded on it
refs: artyomsv/code-spire#774
---
- After you continue an item on a commit that a person pushed, the factory merges it only when at least one check succeeded on that commit. Skipped and neutral checks do not count. In a repository without checks, merge such a commit by hand.
- When the forge refuses to request the reviewer, the work item now says why, and the factory asks again every 10 minutes. The text also says what starts the review. Before, the item waited for ever. This also covers a reviewer name that GitHub does not know.
- When the branch moved while a review waited for your approval, the review no longer starts on the old commit. The item asks you what to do.
- `/approve` alone on the ticket no longer approves a merge after a person took the item over at land, or a merge of a commit that a person pushed. The reply gives the complete command.
- An item with a generated plan that you take over while its build is checked can now go back to the plan or start over.
- If a restart could not confirm that it closed the old pull request, open "Recheck and resume" again after a moment. Close the pull request by hand only when the dialog calls the close uncertain, and only after you checked its number, author, branches and commit. Keep its branch. If the dialog cannot verify the pull request, leave it alone.
