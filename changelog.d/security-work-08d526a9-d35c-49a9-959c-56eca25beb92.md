---
headline: Failed messages are stored encrypted
refs: artyomsv/code-spire#809
---
- The messages in Settings → Dead-letter are encrypted in the database now. The first start of the new version also encrypts the old ones.
  A backup from before still holds them in plain text.
- Stop the old orchestrator before the update. The upgrade notes in `docs/HISTORY.md` say how to check that nothing is left in plain text.
- When two people replay the same message at the same time, the second one is refused after the first one succeeded. When a replay ends
  with an error, check first if the message arrived: a second replay can send it again.
