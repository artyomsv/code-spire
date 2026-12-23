---
headline: Work items show what waits for a build slot, its place in the line, and why
refs: artyomsv/code-spire#672
---
- An item that waits for a build slot now says so in the list and on its own page, for example "Waiting for a slot,
  3rd of 5". Before, it looked the same as an item that runs. The place is a forecast and can change.
- When run workers are known and none of them takes factory work, the item says that and names what to check.
- The head of the Work items list says how many build slots are in use and how much work waits. An open screen follows
  without a reload while its live updates run.
- All of this starts when a run worker of this version has reported. Until then nothing waits for a slot.
