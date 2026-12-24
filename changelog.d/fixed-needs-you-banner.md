---
headline: Needs you no longer counts work items that the factory is preparing by itself
refs: artyomsv/code-spire#613
---
- A ticket the factory is about to copy or write a specification or plan for is shown as **Preparing** under **Running**. If that
  step fails, the item returns to **Needs you** with the reason.
- The **Needs you** banner shows the ticket and its title apart from the button for the next action, so a title no longer
  reads as a message of the dashboard.
- In `GET /api/work-items`, these items are filtered and counted as `preparing` and no longer as `awaiting_input`.
