---
headline: Needs you no longer counts work items that the factory is preparing by itself
refs: artyomsv/code-spire#613
---
- A ticket the factory is about to copy or write a specification or plan for is shown as **Preparing** under **Running**. If the
  factory cannot start that step, for example because the build setup is missing, the item returns to **Needs you** with the reason. An
  item that the factory stops later is still under **Stopped**.
- The **Needs you** banner shows the ticket, its repository and its title apart from the button for the next action, so a title no
  longer reads as a message of the dashboard. It names up to three items of the page on screen,
  also ones that it only counted before, with a **View item** button.
- In `GET /api/work-items`, these items are filtered and counted as `preparing` and no longer as `awaiting_input`.
