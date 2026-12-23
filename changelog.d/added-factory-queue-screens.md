---
headline: Work items show what waits for a build slot, its place in the line, and why
refs: artyomsv/code-spire#672
---
- An item that waits for a build slot now says so in the list and on its own page, for example "Waiting for a slot,
  3rd of 5". Before, it looked the same as an item that runs. The place can change: a check goes before a new build, and
  repositories take turns.
- When no run worker takes factory work, the item says that and names what to check.
- The head of the Work items list says how many build slots are in use and how much work waits. Both change on an open
  screen without a reload.
