---
headline: Land names the rule that blocks a merge, and resolves the threads you approve
refs: artyomsv/code-spire#655
---
- An approved land could stop because GitHub blocked the merge, and the dashboard did not say why. The Land step
  now names the rule: open review threads with links, requested changes, a missing approval, a code owner who may
  still have to approve or a required check. A rule that could not be read is named too, and an unknown cause is called unknown.
  An item that stopped before the update can name the rule only after you retry and approve the land again.
- The land decision now lists the reviewer's open threads whose findings do not block approval. After you approve in the dashboard, the bot replies on
  these threads with the reason and resolves them before the merge. A thread that a person opened, where a person spoke last, whose finding blocks by
  then, or that could not be answered within 10 minutes stays open. The findings stay open in the review.
- A land decision that was already open before the update lists no threads, and approving it resolves none. An
  approval from the ticket or from a pull request review resolves none either, because only the dashboard shows the list.
  If GitHub then blocks the merge on open threads, resolve on GitHub the ones that the bot may not close. Then press **Retry land** and approve the new decision in the dashboard.
