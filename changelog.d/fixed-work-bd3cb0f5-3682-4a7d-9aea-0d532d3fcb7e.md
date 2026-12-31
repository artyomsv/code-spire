---
headline: A failed message is kept when the database is away
refs: artyomsv/code-spire#812
---
- A message that could not be processed is shown in Settings → Dead-letter. When the database is away at that moment, the app now tries
  every five seconds to store the message. Before, it was lost. Replay it there when the database is back.
- The same failed message no longer appears twice after a restart.
