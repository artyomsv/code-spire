---
headline: An approval stays valid after a ticket scan or an unrelated settings save
refs: artyomsv/code-spire#619
---
- An open decision of a work item was refused as stale after any later event, such as a ticket scan
  or late usage accounting, and the item stopped. Such events no longer void the decision.
- A change to what the decision binds still requires a new decision: the policy, the tracker account,
  the people who may answer on the tracker, or the applied labels and who applied them.
- Renaming the source or the account no longer voids a decision.
- When the policy, the authority or the labels change while a verify result waits, a new verify
  decision opens for the same build. Before, the item stopped and the build was lost.
- After a refused answer the dashboard names the reason and offers the replacement decision.
