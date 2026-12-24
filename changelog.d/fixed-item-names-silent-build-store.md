---
headline: A work item says that its delivery waits for a build store that does not answer
refs: artyomsv/code-spire#676
---
- When the store of a finished build gave no answer, only the bell said so, and the item's Deliver step said that the
  phase has started. The step now says that the store gives no answer and that the delivery goes on when it answers.
