---
headline: A new outage of the tracker gets its own two hours
refs: artyomsv/code-spire#827
---
- Work that waits for a tracker without an answer stops after two hours. When three hours or more lie between two failed reads, the two
  hours start again.
