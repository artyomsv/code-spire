---
headline: Land names the rule that blocks a merge, and resolves the threads you approve
refs: artyomsv/code-spire#655
---
- An approved land could stop because GitHub blocked the merge, and the dashboard did not say why. The Land step
  now names the rule: open review threads with links, requested changes, a missing approval, a code owner who may
  still have to approve or a required check. A rule that could not be read is named too, and an unknown cause is called unknown.
- The land decision now lists the reviewer's open threads whose findings do not block approval. After you approve
  in the dashboard, the bot replies on each one with the reason and resolves it, and then the merge runs. The findings stay open in
  the review. A thread that a person opened, or where a person spoke last, stays open.
- A land decision that was already open before the update lists no threads, and approving it resolves none. An
  approval from the ticket or from a pull request review resolves none either, because only the dashboard shows the list.
